package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingProgressProvider
import com.nuvio.app.features.tracking.TrackingProgressSnapshot
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktHistory
import com.nuvio.app.features.watchprogress.WatchProgressSourceTraktPlayback
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watchprogress.resolvedProgressKey
import com.nuvio.app.features.watchprogress.withResolvedProgressKey
import com.nuvio.app.features.watchprogress.shouldUseAsCompletedSeedForContinueWatching
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

object TraktTrackingProgressProvider : TrackingProgressProvider {
    private data class OptimisticProgressRecord(
        val key: String,
        val entry: WatchProgressEntry,
        val expiresAtEpochMs: Long,
    )

    private val log = Logger.withTag("TraktProgressPort")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = SynchronizedObject()
    private val resolving = mutableSetOf<String>()
    private val removals = mutableMapOf<String, Long>()
    private val optimisticProgress = mutableMapOf<String, OptimisticProgressRecord>()
    private var pendingOfflineCompletionLookup: (WatchProgressEntry) -> Boolean = { false }
    private val mappingSemaphore = Semaphore(MAPPING_CONCURRENCY)
    private val version = MutableStateFlow(0L)

    override val providerId: TrackingProviderId = TrackingProviderId.TRAKT
    override val changes: Flow<Unit> = combine(
        TraktSyncRepository.state,
        TraktSyncRepository.projection,
        version,
        TraktAddonEpisodeCache.version,
    ) { _, _, _, _ -> Unit }
    override val ownsCompletedHistoryProjection: Boolean = true
    override fun showIdSiblings() = TraktSyncRepository.projection.value.showIdSiblings

    override fun continueWatchingCutoffEpochMs(daysCap: Int, nowEpochMs: Long): Long? {
        val normalizedDaysCap = normalizeTraktContinueWatchingDaysCap(daysCap)
        if (normalizedDaysCap == TRAKT_CONTINUE_WATCHING_DAYS_CAP_ALL) return null
        return nowEpochMs - normalizedDaysCap.toLong() * MILLIS_PER_DAY
    }

    override fun shouldUseAsNextUpSeed(entry: WatchProgressEntry, nowEpochMs: Long): Boolean {
        if (!entry.shouldUseAsCompletedSeedForContinueWatching()) return false
        if (entry.source != WatchProgressSourceTraktPlayback) return true

        val explicitPercent = entry.normalizedProgressPercent ?: return false
        if (explicitPercent < TRAKT_PLAYBACK_NEXT_UP_SEED_PERCENT_THRESHOLD) return false

        val traktState = TraktSyncRepository.state.value
        val remoteLoaded = traktState.hasLoaded && traktState.snapshot.isInitialized && traktState.errorMessage == null
        if (!remoteLoaded && hasOptimisticProgressFor(entry)) {
            return true
        }

        val ageMs = nowEpochMs - entry.lastUpdatedEpochMs
        return ageMs in 0..OPTIMISTIC_NEXT_UP_SEED_WINDOW_MS
    }

    override suspend fun prepareNextUpProgressEntries(
        entries: List<WatchProgressEntry>,
        contentId: String,
    ): List<WatchProgressEntry> = entries.map { entry ->
        if (entry.parentMetaId != contentId) {
            entry
        } else {
            val season = entry.seasonNumber
            val episode = entry.episodeNumber
            val mapping = if (season != null && episode != null) {
                addonEpisode(entry.parentMetaId, season, episode, entry.episodeTitle)
            } else {
                null
            }
            mapping?.let(entry::inAddonNumbering) ?: entry
        }
    }

    override fun ensureLoaded() {
        TraktSyncRepository.ensureLoaded()
        TraktSyncRepository.refreshAsync(TrackingRefreshIntent.AUTOMATIC)
    }

    override fun onProfileChanged() {
        synchronized(lock) {
            resolving.clear()
            removals.clear()
            optimisticProgress.clear()
        }
        TraktWatchedEpisodeMappings.clear()
        TraktAddonEpisodeCache.clear()
        version.update { it + 1 }
    }

    override fun clearLocalState() = onProfileChanged()

    override fun onActivated() {
        TraktSyncRepository.ensureLoaded()
        TraktSyncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED)
    }

    override suspend fun refresh(force: Boolean, sourceChanged: Boolean) {
        TraktSyncRepository.refresh(
            if (force || sourceChanged) TrackingRefreshIntent.USER_INITIATED else TrackingRefreshIntent.AUTOMATIC,
        )
    }

    override fun snapshot(): TrackingProgressSnapshot {
        val state = TraktSyncRepository.state.value
        val projection = TraktSyncRepository.projection.value
        ContinueWatchingPreferencesRepository.ensureLoaded()
        val useFurthest = ContinueWatchingPreferencesRepository.uiState.value.upNextFromFurthestEpisode
        val now = TraktPlatformClock.nowEpochMs()
        val activeOptimistic = activeOptimisticEntries(now)
        val optimisticKeys = activeOptimistic.mapTo(HashSet()) { it.resolvedProgressKey() }

        var historyCount = 0
        val progress = projection.progress.filter { entry ->
            if (entry.source == WatchProgressSourceTraktHistory) {
                historyCount += 1
                if (historyCount > MAX_RECENT_HISTORY_SHOWS) return@filter false
            }
            entry.resolvedProgressKey() !in optimisticKeys
        }
        val inProgress = progress.filter { !it.isCompleted && it.seasonNumber != null && it.episodeNumber != null }
        resolveInBackground(inProgress)
        TraktWatchedEpisodeMappings.resolveAsync(inProgress.map(WatchProgressEntry::parentMetaId))
        val entries = (activeOptimistic + progress.map(::withKnownAddonEpisode) + projection.nextUp(useFurthest))
            .filterNot { entry -> isRemoved(entry, now) }
        return TrackingProgressSnapshot(
            entries = entries,
            hasLoadedRemoteProgress = state.hasLoaded && state.snapshot.isInitialized,
            errorMessage = state.errorMessage,
        )
    }

    override suspend fun removeProgress(entries: Collection<WatchProgressEntry>) {
        entries
            .filter { entry -> isTraktCompatibleId(entry.parentMetaId) }
            .distinctBy { entry -> Triple(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber) }
            .forEach { entry ->
                try {
                    TraktHistoryService.removePlayback(
                        contentId = entry.parentMetaId,
                        season = entry.seasonNumber,
                        episode = entry.episodeNumber,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    log.e(error) { "Failed to remove Trakt progress for ${entry.parentMetaId}" }
                }
            }
    }

    override fun applyOptimisticRemoval(entries: Collection<WatchProgressEntry>) {
        val expiresAt = TraktPlatformClock.nowEpochMs() + OPTIMISTIC_REMOVAL_TTL_MS
        synchronized(lock) {
            entries.forEach { entry ->
                removals[removalKey(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber)] = expiresAt
                val key = entry.resolvedProgressKey()
                optimisticProgress.remove(key)
            }
        }
        version.update { it + 1 }
    }

    override fun applyOptimisticProgress(entry: WatchProgressEntry) {
        val normalized = entry.withResolvedProgressKey()
        val key = normalized.resolvedProgressKey()
        val now = TraktPlatformClock.nowEpochMs()
        synchronized(lock) {
            removals.remove(removalKey(normalized.parentMetaId, normalized.seasonNumber, normalized.episodeNumber))
            optimisticProgress[key] = OptimisticProgressRecord(
                key = key,
                entry = normalized,
                expiresAtEpochMs = now + OPTIMISTIC_NEXT_UP_SEED_WINDOW_MS,
            )
        }
        version.update { it + 1 }
    }

    internal fun seedOfflineOptimisticProgress(entry: WatchProgressEntry) {
        applyOptimisticProgress(entry)
    }

    internal fun hasOptimisticProgressFor(entry: WatchProgressEntry): Boolean {
        val now = TraktPlatformClock.nowEpochMs()
        val key = entry.withResolvedProgressKey().resolvedProgressKey()
        return synchronized(lock) {
            pruneOptimisticLocked(now)
            key in optimisticProgress
        }
    }

    override fun normalizeParentContentId(parentContentId: String, videoId: String?): String =
        resolveEffectiveContentId(parentContentId, videoId)

    override suspend fun refreshEpisodeProgress(contentId: String, forceRefresh: Boolean) {
        TraktSyncRepository.refresh(
            if (forceRefresh) TrackingRefreshIntent.USER_INITIATED else TrackingRefreshIntent.AUTOMATIC,
        )
        TraktWatchedEpisodeMappings.resolve(contentId)
    }

    override fun isHiddenFromProgress(contentId: String): Boolean =
        TraktSyncRepository.projection.value.isHidden(contentId)

    override fun bindPendingOfflineCompletionLookup(lookup: (WatchProgressEntry) -> Boolean) {
        synchronized(lock) {
            pendingOfflineCompletionLookup = lookup
        }
    }

    override fun isEntryConfirmedWatchedRemotely(entry: WatchProgressEntry): Boolean {
        val state = TraktSyncRepository.state.value
        if (!state.hasLoaded || !state.snapshot.isInitialized) return false
        val projection = TraktSyncRepository.projection.value
        val season = entry.seasonNumber
        val episode = entry.episodeNumber
        val rawId = entry.parentMetaId.trim()
        val canonicalId = traktCanonicalContentId(rawId)
        val siblings = projection.showIdSiblings[rawId].orEmpty() + projection.showIdSiblings[canonicalId].orEmpty()
        val candidateIds = (listOf(rawId, canonicalId) + siblings)
            .filter { it.isNotBlank() && it != AMBIGUOUS_SIBLING }
            .distinct()

        if (season == null || episode == null) {
            return candidateIds.any { it in projection.watchedMovieIds }
        }

        val watchedShow = projection.watchedShowKeys(entry.parentMetaId)
            ?: candidateIds.firstNotNullOfOrNull { projection.watchedShowKeys(it) }
            ?: return false
        val (showKeys, watchedTraktEpisodes) = watchedShow
        if ((season to episode) in watchedTraktEpisodes) return true

        val mappings = TraktWatchedEpisodeMappings.remapped.value
        return showKeys.any { showKey ->
            val mappedForShow = mappings[showKey] ?: return@any false
            watchedTraktEpisodes.any { traktPair ->
                val addonEntry = mappedForShow[traktPair] ?: return@any false
                addonEntry.season == season && addonEntry.episode == episode
            }
        }
    }

    override suspend fun syncPendingOfflineCompletions(
        profileId: Int,
        entries: List<WatchProgressEntry>,
    ): Set<String> {
        if (entries.isEmpty()) return emptySet()
        TraktAuthRepository.ensureLoaded()
        if (!TraktAuthRepository.isAuthenticated.value) return emptySet()
        TraktSyncRepository.awaitLoaded()

        val nowMs = TraktPlatformClock.nowEpochMs()
        val alreadyConfirmed = mutableListOf<WatchProgressEntry>()
        val toPush = mutableListOf<WatchProgressEntry>()
        for (entry in entries) {
            val normalized = entry.normalizedCompletion()
            if (!normalized.isEffectivelyCompleted) continue
            if (isEntryConfirmedWatchedRemotely(normalized)) {
                alreadyConfirmed += normalized
            } else if (isTraktCompatibleId(normalized.parentMetaId)) {
                val ageMs = nowMs - normalized.lastUpdatedEpochMs
                if (ageMs !in 0L until TRAKT_OFFLINE_COMPLETION_FLUSH_GRACE_MS) {
                    toPush += normalized
                }
            }
        }

        val pushedKeys = linkedSetOf<String>()
        if (toPush.isNotEmpty()) {
            val watchedItems = toPush.map { entry ->
                WatchedItem(
                    id = entry.parentMetaId,
                    type = entry.parentMetaType,
                    name = entry.title,
                    poster = entry.poster,
                    season = entry.seasonNumber,
                    episode = entry.episodeNumber,
                    videoId = entry.videoId,
                    markedAtEpochMs = entry.lastUpdatedEpochMs,
                )
            }
            val pushSucceeded = TraktHistoryService.addToHistoryWithResult(watchedItems)
            if (pushSucceeded) {
                toPush.forEach { entry ->
                    pushedKeys += entry.resolvedProgressKey()
                    if (hasMatchingRemotePlayback(entry)) {
                        runCatching {
                            TraktHistoryService.removePlayback(
                                contentId = entry.parentMetaId,
                                season = entry.seasonNumber,
                                episode = entry.episodeNumber,
                            )
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                            log.w { "Failed to clear playback for synced completion ${entry.parentMetaId}: ${error.message}" }
                        }
                    }
                }
            }
        }

        alreadyConfirmed.forEach { confirmed ->
            if (hasMatchingRemotePlayback(confirmed)) {
                runCatching {
                    TraktHistoryService.removePlayback(
                        contentId = confirmed.parentMetaId,
                        season = confirmed.seasonNumber,
                        episode = confirmed.episodeNumber,
                    )
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    log.w { "Failed to clear stale playback for ${confirmed.parentMetaId}: ${error.message}" }
                }
            }
        }

        return pushedKeys
    }

    private fun hasMatchingRemotePlayback(entry: WatchProgressEntry): Boolean {
        val canonicalTarget = traktCanonicalContentId(entry.parentMetaId)
        val targetSeason = entry.seasonNumber
        val targetEpisode = entry.episodeNumber
        return TraktSyncRepository.projection.value.progress.any { remote ->
            if (remote.source != WatchProgressSourceTraktPlayback || remote.isEffectivelyCompleted) {
                return@any false
            }
            traktCanonicalContentId(remote.parentMetaId) == canonicalTarget &&
                remote.seasonNumber == targetSeason &&
                remote.episodeNumber == targetEpisode
        }
    }

    private fun activeOptimisticEntries(now: Long): List<WatchProgressEntry> = synchronized(lock) {
        pruneOptimisticLocked(now)
        optimisticProgress.values.map { it.entry }
    }

    private fun pruneOptimisticLocked(now: Long) {
        if (optimisticProgress.isEmpty()) return
        val iterator = optimisticProgress.entries.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next().value
            if (isEntryConfirmedWatchedRemotely(record.entry)) {
                iterator.remove()
                continue
            }
            val withinShortTtl = now <= record.expiresAtEpochMs
            val protectedOffline = pendingOfflineCompletionLookup(record.entry) &&
                now <= record.entry.lastUpdatedEpochMs + OPTIMISTIC_OFFLINE_COMPLETION_PROTECTION_MS
            if (!withinShortTtl && !protectedOffline) {
                iterator.remove()
            }
        }
    }

    private fun isRemoved(entry: WatchProgressEntry, now: Long): Boolean = synchronized(lock) {
        if (removals.isEmpty()) return@synchronized false
        removals.entries.removeAll { it.value <= now }
        if (entry.source != WatchProgressSourceTraktPlayback) return@synchronized false
        removalKey(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber) in removals ||
            removalKey(entry.parentMetaId, null, null) in removals
    }

    private fun removalKey(contentId: String, season: Int?, episode: Int?): String =
        "${traktCanonicalContentId(contentId)}|${season ?: -1}|${episode ?: -1}"

    private fun withKnownAddonEpisode(entry: WatchProgressEntry): WatchProgressEntry {
        if (entry.isCompleted) return entry
        val season = entry.seasonNumber ?: return entry
        val episode = entry.episodeNumber ?: return entry
        val addon = TraktAddonEpisodeCache.known(entry.parentMetaId, season, episode)?.entry ?: return entry
        return entry.inAddonNumbering(addon)
    }

    private fun resolveInBackground(entries: List<WatchProgressEntry>) {
        val pending = synchronized(lock) {
            entries.filter { entry ->
                val key = addonEpisodeKey(entry.parentMetaId, entry.seasonNumber!!, entry.episodeNumber!!)
                TraktAddonEpisodeCache.known(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber) == null &&
                    resolving.add(key)
            }
        }
        if (pending.isEmpty()) return
        scope.launch {
            var changed = false
            pending.forEach { entry ->
                val key = addonEpisodeKey(entry.parentMetaId, entry.seasonNumber!!, entry.episodeNumber!!)
                try {
                    val mapped = mappingSemaphore.withPermit {
                        addonEpisode(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber, entry.episodeTitle)
                    }
                    if (mapped != null) changed = true
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                } finally {
                    synchronized(lock) { resolving.remove(key) }
                }
            }
            if (changed) version.update { it + 1 }
        }
    }

    private suspend fun addonEpisode(
        contentId: String,
        season: Int,
        episode: Int,
        episodeTitle: String?,
    ): EpisodeMappingEntry? {
        val resolution = try {
            TraktAddonEpisodeCache.resolve(contentId, season, episode, episodeTitle)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return null
        }
        return (resolution as? AddonEpisodeResolution.Mapped)?.entry
    }

    private fun addonEpisodeKey(contentId: String, season: Int, episode: Int): String =
        "${ProfileRepository.activeProfileId}|${contentId.trim()}|$season|$episode"
}

private fun WatchProgressEntry.inAddonNumbering(addon: EpisodeMappingEntry): WatchProgressEntry =
    copy(
        seasonNumber = addon.season,
        episodeNumber = addon.episode,
        videoId = addon.videoId?.takeIf(String::isNotBlank) ?: buildPlaybackVideoId(
            parentMetaId = parentMetaId,
            seasonNumber = addon.season,
            episodeNumber = addon.episode,
            fallbackVideoId = videoId,
        ),
        episodeTitle = addon.title ?: episodeTitle,
    )

private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1_000L
private const val OPTIMISTIC_NEXT_UP_SEED_WINDOW_MS = 3L * 60L * 1_000L
private const val OPTIMISTIC_OFFLINE_COMPLETION_PROTECTION_MS = 24L * 60L * 60L * 1_000L
private const val OPTIMISTIC_REMOVAL_TTL_MS = 3L * 60L * 1_000L
private const val TRAKT_OFFLINE_COMPLETION_FLUSH_GRACE_MS = 15_000L
private const val TRAKT_PLAYBACK_NEXT_UP_SEED_PERCENT_THRESHOLD = 90f
private const val MAX_RECENT_HISTORY_SHOWS = 300
private const val MAPPING_CONCURRENCY = 4
