package com.nuvio.app.features.downloads

import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.player.DeviceLanguagePreferences
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSubtitleCueParser
import com.nuvio.app.features.player.SubtitleAddonRequest
import com.nuvio.app.features.player.SubtitleLanguageMatching
import com.nuvio.app.features.player.SubtitleRequestExtras
import com.nuvio.app.features.player.addonSubtitleRequests
import com.nuvio.app.features.player.buildSubtitleRequestUrl
import com.nuvio.app.features.player.getLanguageLabelForCode
import com.nuvio.app.features.player.normalizeLanguageCode
import com.nuvio.app.features.player.resolvePreferredSubtitleLanguageTargets
import com.nuvio.app.features.player.sourceFilenameFromUrl
import com.nuvio.app.features.streams.StreamSubtitle
import com.nuvio.app.features.tmdb.TmdbService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_addon_subtitle_display_format
import org.jetbrains.compose.resources.getString

private const val DEFAULT_OPENSUBTITLES_FALLBACK_MANIFEST = "https://opensubtitles-v3.strem.io/manifest.json"
private const val OPENSUBTITLES_FALLBACK_ADDON_ID = "opensubtitles-v3-fallback"
private const val OPENSUBTITLES_FALLBACK_ADDON_NAME = "OpenSubtitles"
private const val MAX_SUBTITLE_RESPONSE_BYTES = 4 * 1024 * 1024
private const val ADDON_REQUEST_TIMEOUT_MS = 10_000L
private const val SUBTITLE_DOWNLOAD_TIMEOUT_MS = 15_000L
private const val SUBTITLE_RETRY_DELAY_MS = 800L
private const val MAX_RETRY_AFTER_MS = 3_000L
private const val SUBTITLE_BATCH_SIZE = 3
private const val SUBTITLE_BATCH_PAUSE_MS = 150L
private const val ADDON_READY_WAIT_MS = 5_000L
private const val MAX_PREFERRED_PER_LANGUAGE = 10
private const val MAX_OTHER_PER_LANGUAGE = 3
private const val MAX_TOTAL_DOWNLOADED_SUBTITLES = 40

internal data class LocalVideoHash(
    val hash: String?,
    val fileSize: Long,
)

internal data class DownloadSubtitleSummary(
    val trackCount: Int = 0,
    val languages: List<String> = emptyList(),
    val searched: Boolean = false,
)

internal data class DownloadSubtitleSearchResult(
    val addedCount: Int,
    val totalCount: Int,
    val languages: List<String>,
    val hadErrors: Boolean,
    val attemptedSources: Int,
)

internal object DownloadSubtitles {
    private val json = Json { ignoreUnknownKeys = true }
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    internal var openSubtitlesFallbackManifestUrl: String = DEFAULT_OPENSUBTITLES_FALLBACK_MANIFEST
    internal var liveAddonRequestsProvider: (type: String, videoId: String, extras: SubtitleRequestExtras?) -> List<SubtitleAddonRequest> =
        ::addonSubtitleRequests
    internal var imdbIdResolver: suspend (tmdbId: Int, mediaType: String) -> String? = { tmdbId, mediaType ->
        runCatching { TmdbService.tmdbToImdb(tmdbId = tmdbId, mediaType = mediaType) }.getOrNull()
    }
    internal var preferredLanguagesProvider: () -> List<String> = {
        runCatching {
            val settings = PlayerSettingsRepository.uiState.value
            resolvePreferredSubtitleLanguageTargets(
                preferredSubtitleLanguage = settings.preferredSubtitleLanguage,
                secondaryPreferredSubtitleLanguage = settings.secondaryPreferredSubtitleLanguage,
                deviceLanguages = DeviceLanguagePreferences.preferredLanguageCodes(),
            )
        }.getOrDefault(emptyList())
    }

    internal fun resetSeamsForTesting() {
        openSubtitlesFallbackManifestUrl = DEFAULT_OPENSUBTITLES_FALLBACK_MANIFEST
        liveAddonRequestsProvider = ::addonSubtitleRequests
        imdbIdResolver = { tmdbId, mediaType ->
            runCatching { TmdbService.tmdbToImdb(tmdbId = tmdbId, mediaType = mediaType) }.getOrNull()
        }
        preferredLanguagesProvider = {
            runCatching {
                val settings = PlayerSettingsRepository.uiState.value
                resolvePreferredSubtitleLanguageTargets(
                    preferredSubtitleLanguage = settings.preferredSubtitleLanguage,
                    secondaryPreferredSubtitleLanguage = settings.secondaryPreferredSubtitleLanguage,
                    deviceLanguages = DeviceLanguagePreferences.preferredLanguageCodes(),
                )
            }.getOrDefault(emptyList())
        }
    }

    suspend fun prepare(
        item: DownloadItem,
        localVideoUri: String,
        allowLocalHashPass: Boolean = false,
    ): Unit = withContext(Dispatchers.Default) {
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        val saved = manifest.tracks.filter { storage.localFileUri(it.fileName) != null }.toMutableList()

        if (!allowLocalHashPass) {
            if (manifest.complete && saved.size == manifest.tracks.size) return@withContext
            val resolvedVideoId = resolveSubtitleVideoId(item)
            val extras = buildInitialExtras(item)
            val requests = collectRequests(
                item = item,
                resolvedVideoId = resolvedVideoId,
                extras = extras,
                preferEnriched = false,
                includeFallbackWhenNoAddons = item.sourceSubtitles.isEmpty(),
            )
            executeDownloadPass(
                storage = storage,
                item = item,
                requests = requests,
                saved = saved,
                markLocalHashSearched = manifest.searchedWithLocalHash,
            )
            return@withContext
        }

        val localHash = runCatching { storage.computeLocalVideoHash() }.getOrNull()
        if (
            manifest.complete &&
            saved.size == manifest.tracks.size &&
            saved.isNotEmpty() &&
            (manifest.searchedWithLocalHash || localHash?.hash == null)
        ) {
            return@withContext
        }

        val resolvedVideoId = resolveSubtitleVideoId(item)
        val enrichedExtras = buildLocalExtras(item, localHash)
        val requests = collectRequests(
            item = item,
            resolvedVideoId = resolvedVideoId,
            extras = enrichedExtras,
            preferEnriched = localHash?.hash != null,
            includeFallbackWhenNoAddons = true,
        )
        executeDownloadPass(
            storage = storage,
            item = item,
            requests = requests,
            saved = saved,
            markLocalHashSearched = manifest.searchedWithLocalHash || (localHash?.hash != null),
        )
    }

    suspend fun searchNow(
        item: DownloadItem,
        localVideoUri: String,
    ): DownloadSubtitleSearchResult = withContext(Dispatchers.Default) {
        awaitEnabledAddonsIfRefreshing()
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        val saved = manifest.tracks.filter { storage.localFileUri(it.fileName) != null }.toMutableList()
        val initialCount = saved.size

        val resolvedVideoId = resolveSubtitleVideoId(item)
        val localHash = runCatching { storage.computeLocalVideoHash() }.getOrNull()
        val enrichedExtras = buildLocalExtras(item, localHash)
        val primaryRequests = collectRequests(
            item = item,
            resolvedVideoId = resolvedVideoId,
            extras = enrichedExtras,
            preferEnriched = localHash?.hash != null,
            includeFallbackWhenNoAddons = false,
        )

        val fallbackRequest = fallbackRequestIfEligible(
            contentType = item.contentType,
            resolvedVideoId = resolvedVideoId,
            extras = enrichedExtras,
        )

        var attemptedSources = 0
        var hadErrors = false
        val discoveredAddonSubtitles = mutableListOf<StreamSubtitle>()

        if (primaryRequests.isNotEmpty()) {
            attemptedSources += primaryRequests.size
            val outcome = loadDownloadAddonSubtitles(primaryRequests, forceRefresh = true)
            hadErrors = hadErrors || outcome.hadFailure
            discoveredAddonSubtitles += outcome.subtitles
        }

        if (
            fallbackRequest != null &&
            (primaryRequests.isEmpty() || discoveredAddonSubtitles.isEmpty()) &&
            primaryRequests.none { it.addonId == OPENSUBTITLES_FALLBACK_ADDON_ID }
        ) {
            attemptedSources += 1
            val fallbackOutcome = loadDownloadAddonSubtitles(listOf(fallbackRequest), forceRefresh = true)
            hadErrors = hadErrors || fallbackOutcome.hadFailure
            discoveredAddonSubtitles += fallbackOutcome.subtitles
        }

        val pending = prioritizeAndCapSubtitles(
            sourceSubtitles = item.sourceSubtitles,
            addonSubtitles = discoveredAddonSubtitles,
            savedUrls = saved.map { it.sourceUrl }.toSet(),
            savedCount = saved.size,
            preferredLanguages = preferredLanguagesProvider(),
        )
        downloadPendingBatches(
            storage = storage,
            pending = pending,
            saved = saved,
            markLocalHashSearched = manifest.searchedWithLocalHash || (localHash?.hash != null),
        )

        currentCoroutineContext().ensureActive()
        val complete = !hadErrors
        val searchedWithLocalHash = manifest.searchedWithLocalHash || (localHash?.hash != null)
        runCatching {
            storage.write(
                "manifest.json",
                json.encodeToString(
                    SubtitleManifest(
                        complete = complete,
                        searchedWithLocalHash = searchedWithLocalHash,
                        tracks = saved.toList(),
                    ),
                ),
            )
        }
        _revision.update { it + 1 }

        DownloadSubtitleSearchResult(
            addedCount = (saved.size - initialCount).coerceAtLeast(0),
            totalCount = saved.size,
            languages = saved.map { it.language }.distinct(),
            hadErrors = hadErrors,
            attemptedSources = attemptedSources,
        )
    }

    fun summary(localVideoUri: String?): DownloadSubtitleSummary {
        if (localVideoUri.isNullOrBlank() || !localVideoUri.startsWith("file:")) {
            return DownloadSubtitleSummary()
        }
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        val tracks = manifest.tracks.filter { storage.localFileUri(it.fileName) != null }
        return DownloadSubtitleSummary(
            trackCount = tracks.size,
            languages = tracks.map { it.language }.distinct(),
            searched = manifest.complete || manifest.searchedWithLocalHash || tracks.isNotEmpty(),
        )
    }

    fun localSubtitles(localVideoUri: String): List<StreamSubtitle> {
        if (!localVideoUri.startsWith("file:")) return emptyList()
        val storage = DownloadSubtitleStorage(localVideoUri)
        return readManifest(storage).tracks.mapNotNull { track ->
            val uri = storage.localFileUri(track.fileName) ?: return@mapNotNull null
            StreamSubtitle(url = uri, language = track.language, name = track.name)
        }
    }

    private suspend fun executeDownloadPass(
        storage: DownloadSubtitleStorage,
        item: DownloadItem,
        requests: List<SubtitleAddonRequest>,
        saved: MutableList<DownloadedSubtitle>,
        markLocalHashSearched: Boolean,
    ) {
        val addonOutcome = if (requests.isNotEmpty()) {
            loadDownloadAddonSubtitles(requests)
        } else {
            AddonFetchOutcome(emptyList(), hadFailure = false)
        }
        val pending = prioritizeAndCapSubtitles(
            sourceSubtitles = item.sourceSubtitles,
            addonSubtitles = addonOutcome.subtitles,
            savedUrls = saved.map { it.sourceUrl }.toSet(),
            savedCount = saved.size,
            preferredLanguages = preferredLanguagesProvider(),
        )
        downloadPendingBatches(
            storage = storage,
            pending = pending,
            saved = saved,
            markLocalHashSearched = markLocalHashSearched,
        )
        currentCoroutineContext().ensureActive()
        runCatching {
            storage.write(
                "manifest.json",
                json.encodeToString(
                    SubtitleManifest(
                        complete = !addonOutcome.hadFailure,
                        searchedWithLocalHash = markLocalHashSearched,
                        tracks = saved.toList(),
                    ),
                ),
            )
        }
        _revision.update { it + 1 }
    }

    private suspend fun downloadPendingBatches(
        storage: DownloadSubtitleStorage,
        pending: List<StreamSubtitle>,
        saved: MutableList<DownloadedSubtitle>,
        markLocalHashSearched: Boolean,
    ) {
        var nextFileIndex = (saved.maxOfOrNull { it.fileName.substringBefore('.').toIntOrNull() ?: -1 } ?: -1) + 1
        val batches = pending.chunked(SUBTITLE_BATCH_SIZE)
        val shouldThrottle = pending.size > SUBTITLE_BATCH_SIZE * 2
        batches.forEachIndexed { batchIndex, batch ->
            if (batchIndex > 0 && shouldThrottle) {
                delay(SUBTITLE_BATCH_PAUSE_MS)
            }
            val fetched = coroutineScope {
                batch.map { subtitle ->
                    async {
                        val body = fetchSubtitleBodyWithRetry(subtitle)
                        subtitle to body
                    }
                }.awaitAll()
            }
            var wroteAny = false
            for ((subtitle, body) in fetched) {
                currentCoroutineContext().ensureActive()
                if (body == null) continue
                val extension = PlayerSubtitleCueParser.fileExtension(body, subtitle.url)
                val fileName = "${nextFileIndex++}.$extension"
                try {
                    storage.write(fileName, body)
                    saved += DownloadedSubtitle(subtitle.url, fileName, subtitle.language, subtitle.name)
                    storage.write(
                        "manifest.json",
                        json.encodeToString(
                            SubtitleManifest(
                                complete = false,
                                searchedWithLocalHash = markLocalHashSearched,
                                tracks = saved.toList(),
                            ),
                        ),
                    )
                    wroteAny = true
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                }
            }
            if (wroteAny) {
                _revision.update { it + 1 }
            }
        }
    }

    private suspend fun fetchSubtitleBodyWithRetry(subtitle: StreamSubtitle): String? {
        val requestHeaders = buildMap {
            if (subtitle.headers.orEmpty().keys.none { it.equals("Accept", ignoreCase = true) }) {
                put("Accept", "*/*")
            }
            putAll(subtitle.headers.orEmpty())
        }
        repeat(2) { attempt ->
            try {
                val response = withTimeoutOrNull(SUBTITLE_DOWNLOAD_TIMEOUT_MS) {
                    httpRequestRaw(
                        method = "GET",
                        url = subtitle.url,
                        headers = requestHeaders,
                        body = "",
                        maxResponseBodyBytes = MAX_SUBTITLE_RESPONSE_BYTES,
                    )
                }
                if (response == null) {
                    if (attempt == 0) {
                        delay(SUBTITLE_RETRY_DELAY_MS)
                        return@repeat
                    }
                    return null
                }
                if (response.status in 200..299) {
                    return response.body.takeIf {
                        it.isNotBlank() && PlayerSubtitleCueParser.parse(it, subtitle.url).isNotEmpty()
                    }
                }
                val retryable = response.status == 408 || response.status == 429 || response.status in 500..599
                if (retryable && attempt == 0) {
                    val retryAfterMs = response.headers.entries
                        .firstOrNull { (key, _) -> key.equals("retry-after", ignoreCase = true) }
                        ?.value
                        ?.trim()
                        ?.toLongOrNull()
                        ?.let { (it * 1_000L).coerceIn(0L, MAX_RETRY_AFTER_MS) }
                        ?: SUBTITLE_RETRY_DELAY_MS
                    delay(retryAfterMs)
                    return@repeat
                }
                return null
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (attempt == 0) {
                    delay(SUBTITLE_RETRY_DELAY_MS)
                } else {
                    return null
                }
            }
        }
        return null
    }

    private suspend fun loadDownloadAddonSubtitles(
        requests: List<SubtitleAddonRequest>,
        forceRefresh: Boolean = false,
    ): AddonFetchOutcome = supervisorScope {
        val results = requests.map { request ->
            async {
                try {
                    val text = withTimeoutOrNull(ADDON_REQUEST_TIMEOUT_MS) {
                        fetchAddonResponseText(request.url, forceRefresh = forceRefresh)
                    }
                    if (text == null) {
                        AddonRequestResult(emptyList(), failed = true)
                    } else {
                        AddonRequestResult(parseDownloadAddonSubtitles(text, request), failed = false)
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    AddonRequestResult(emptyList(), failed = true)
                }
            }
        }.awaitAll()
        AddonFetchOutcome(
            subtitles = results.flatMap { it.subtitles },
            hadFailure = results.any { it.failed },
        )
    }

    private suspend fun parseDownloadAddonSubtitles(
        response: String,
        request: SubtitleAddonRequest,
    ): List<StreamSubtitle> {
        val subtitles = Json.parseToJsonElement(response).jsonObject["subtitles"]?.jsonArray.orEmpty()
        return subtitles.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val url = obj.stringValue("url") ?: return@mapIndexedNotNull null
            val rawLanguage = listOf("lang", "language", "languageCode", "locale", "label")
                .firstNotNullOfOrNull(obj::stringValue) ?: "unknown"
            val normalizedLanguage = normalizeLanguageCode(rawLanguage) ?: rawLanguage
            val display = runCatching {
                getString(
                    Res.string.player_addon_subtitle_display_format,
                    getLanguageLabelForCode(rawLanguage),
                    request.addonName,
                )
            }.getOrElse {
                "${getLanguageLabelForCode(rawLanguage)} (${request.addonName})"
            }
            StreamSubtitle(
                url = url,
                language = normalizedLanguage,
                name = display,
            )
        }
    }

    private suspend fun awaitEnabledAddonsIfRefreshing() {
        try {
            withContext(Dispatchers.Main.immediate) {
                AddonRepository.initialize()
                val current = AddonRepository.uiState.value.addons.enabledAddons()
                if (current.none { it.manifest == null && it.isRefreshing }) return@withContext
                withTimeoutOrNull(ADDON_READY_WAIT_MS) {
                    AddonRepository.uiState.first { state ->
                        state.addons.enabledAddons().none { it.manifest == null && it.isRefreshing }
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
        }
    }

    private suspend fun resolveSubtitleVideoId(item: DownloadItem): String {
        val raw = item.videoId.trim()
        if (!raw.startsWith("tmdb:", ignoreCase = true)) return raw
        val parts = raw.split(':')
        val tmdbId = parts.getOrNull(1)?.toIntOrNull() ?: return raw
        val suffix = if (parts.size > 2) ":" + parts.drop(2).joinToString(":") else ""
        val mediaType = if (
            item.isEpisode ||
            item.contentType.equals("series", ignoreCase = true) ||
            item.contentType.equals("tv", ignoreCase = true)
        ) {
            "series"
        } else {
            "movie"
        }
        val imdbId = try {
            imdbIdResolver(tmdbId, mediaType)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        }?.takeIf { it.startsWith("tt", ignoreCase = true) }
            ?: return raw
        return "$imdbId$suffix"
    }

    private fun buildInitialExtras(item: DownloadItem): SubtitleRequestExtras? {
        val filename = item.torrentFilename?.takeIf { it.isNotBlank() }
            ?: item.sourceUrl.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                ?.let(::sourceFilenameFromUrl)
        return SubtitleRequestExtras(
            filename = filename,
            videoSize = item.totalBytes?.takeIf { it > 0L },
        ).takeIf { it.toPathSegment() != null }
    }

    private fun buildLocalExtras(
        item: DownloadItem,
        localHash: LocalVideoHash?,
    ): SubtitleRequestExtras? {
        val filename = item.torrentFilename?.takeIf { it.isNotBlank() }
            ?: item.sourceUrl.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                ?.let(::sourceFilenameFromUrl)
            ?: item.fileName.takeIf { it.isNotBlank() }
        return SubtitleRequestExtras(
            filename = filename,
            videoSize = localHash?.fileSize?.takeIf { it > 0L } ?: item.totalBytes?.takeIf { it > 0L },
            videoHash = localHash?.hash?.takeIf { it.isNotBlank() },
        ).takeIf { it.toPathSegment() != null }
    }

    private fun collectRequests(
        item: DownloadItem,
        resolvedVideoId: String,
        extras: SubtitleRequestExtras?,
        preferEnriched: Boolean,
        includeFallbackWhenNoAddons: Boolean,
    ): List<SubtitleAddonRequest> {
        val live = runCatching {
            liveAddonRequestsProvider(item.contentType, resolvedVideoId, extras)
        }.getOrDefault(emptyList())
        val stored = item.subtitleRequests
        val merged = linkedMapOf<String, SubtitleAddonRequest>()
        val ordered = if (preferEnriched) live + stored else stored + live
        for (request in ordered) {
            val key = request.addonId.ifBlank { request.url }
            if (key !in merged) {
                merged[key] = request
            }
        }
        val list = merged.values.toMutableList()
        if (list.isEmpty() && includeFallbackWhenNoAddons) {
            fallbackRequestIfEligible(item.contentType, resolvedVideoId, extras)?.let { list += it }
        }
        return list
    }

    private fun fallbackRequestIfEligible(
        contentType: String,
        resolvedVideoId: String,
        extras: SubtitleRequestExtras?,
    ): SubtitleAddonRequest? {
        if (!resolvedVideoId.startsWith("tt", ignoreCase = true)) return null
        val manifestUrl = openSubtitlesFallbackManifestUrl.trim().takeIf { it.isNotEmpty() } ?: return null
        return SubtitleAddonRequest(
            url = buildSubtitleRequestUrl(manifestUrl, contentType, resolvedVideoId, extras),
            addonId = OPENSUBTITLES_FALLBACK_ADDON_ID,
            addonName = OPENSUBTITLES_FALLBACK_ADDON_NAME,
        )
    }

    internal fun prioritizeAndCapSubtitles(
        sourceSubtitles: List<StreamSubtitle>,
        addonSubtitles: List<StreamSubtitle>,
        savedUrls: Set<String>,
        savedCount: Int,
        preferredLanguages: List<String>,
    ): List<StreamSubtitle> {
        val eligibleSources = sourceSubtitles
            .filter { it.url.isHttpUrl() && it.url !in savedUrls }
            .distinctBy { it.url }
        val sourceUrls = eligibleSources.map { it.url }.toSet()

        val eligibleAddons = addonSubtitles
            .filter { it.url.isHttpUrl() && it.url !in savedUrls && it.url !in sourceUrls }
            .distinctBy { it.url }

        val remainingBudget = (MAX_TOTAL_DOWNLOADED_SUBTITLES - savedCount - eligibleSources.size).coerceAtLeast(0)
        if (remainingBudget == 0 || eligibleAddons.isEmpty()) return eligibleSources

        val normalizedTargets = preferredLanguages.filter { it.isNotBlank() }.distinct()
        val preferredCounts = mutableMapOf<Int, Int>()
        val otherCounts = mutableMapOf<String, Int>()
        val preferredBuckets = Array(normalizedTargets.size) { mutableListOf<StreamSubtitle>() }
        val otherBucket = mutableListOf<StreamSubtitle>()

        for (subtitle in eligibleAddons) {
            val matchIndex = normalizedTargets.indexOfFirst { target ->
                SubtitleLanguageMatching.matchesLanguageCode(subtitle.language, target)
            }
            if (matchIndex >= 0) {
                val count = preferredCounts[matchIndex] ?: 0
                if (count < MAX_PREFERRED_PER_LANGUAGE) {
                    preferredBuckets[matchIndex] += subtitle
                    preferredCounts[matchIndex] = count + 1
                }
            } else {
                val langKey = (normalizeLanguageCode(subtitle.language) ?: subtitle.language).lowercase()
                val count = otherCounts[langKey] ?: 0
                if (count < MAX_OTHER_PER_LANGUAGE) {
                    otherBucket += subtitle
                    otherCounts[langKey] = count + 1
                }
            }
        }

        val orderedAddons = buildList {
            preferredBuckets.forEach(::addAll)
            addAll(otherBucket)
        }.take(remainingBudget)

        return eligibleSources + orderedAddons
    }

    private fun String.isHttpUrl(): Boolean =
        startsWith("https://", ignoreCase = true) || startsWith("http://", ignoreCase = true)

    private fun readManifest(storage: DownloadSubtitleStorage): SubtitleManifest =
        runCatching {
            storage.read("manifest.json")?.let { json.decodeFromString<SubtitleManifest>(it) }
        }.getOrNull() ?: SubtitleManifest()
}

private data class AddonRequestResult(
    val subtitles: List<StreamSubtitle>,
    val failed: Boolean,
)

private data class AddonFetchOutcome(
    val subtitles: List<StreamSubtitle>,
    val hadFailure: Boolean,
)

private fun JsonObject.stringValue(name: String): String? =
    this[name]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

@Serializable
private data class SubtitleManifest(
    val complete: Boolean = false,
    val searchedWithLocalHash: Boolean = false,
    val tracks: List<DownloadedSubtitle> = emptyList(),
)

@Serializable
private data class DownloadedSubtitle(
    val sourceUrl: String,
    val fileName: String,
    val language: String,
    val name: String? = null,
)

internal expect class DownloadSubtitleStorage(localVideoUri: String) {
    fun read(fileName: String): String?
    fun write(fileName: String, text: String)
    fun localFileUri(fileName: String): String?
    fun computeLocalVideoHash(): LocalVideoHash?
    fun remove()
}
