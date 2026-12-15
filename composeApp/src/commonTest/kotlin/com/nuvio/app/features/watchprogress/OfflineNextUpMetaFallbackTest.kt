package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.details.seriesPrimaryAction
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.home.HomeNextUpCandidateMetadataOutcome
import com.nuvio.app.features.home.classifyHomeNextUpCandidateMetadata
import com.nuvio.app.features.home.isHomeNextUpSeedSourceLoaded
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.trakt.TraktSyncRepository
import com.nuvio.app.features.trakt.TraktTrackingProgressProvider
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watching.domain.WatchingContentRef
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfflineNextUpMetaFallbackTest {

    @AfterTest
    fun tearDown() {
        WatchProgressRepository.clearLocalState()
        TraktSyncRepository.clearLocalState()
        TraktTrackingProgressProvider.clearLocalState()
    }

    @Test
    fun `buildOfflineDownloadedMetaDetails resolves next downloaded episode after previous is marked watched`() {
        val downloads = listOf(
            downloadedEpisode(
                episodeNumber = 3,
                updatedAtEpochMs = 2_000L,
                status = DownloadStatus.Completed,
                localFileUri = "file:///downloads/ep3.mkv",
            ),
            downloadedEpisode(
                episodeNumber = 4,
                updatedAtEpochMs = 2_500L,
                status = DownloadStatus.Completed,
                localFileUri = "file:///downloads/ep4.mkv",
            ),
            downloadedEpisode(
                episodeNumber = 5,
                updatedAtEpochMs = 3_000L,
                status = DownloadStatus.Failed,
                localFileUri = null,
            ),
        )
        val content = WatchingContentRef(type = "series", id = "tt1234567")

        val meta = buildOfflineDownloadedMetaDetails(content = content, downloads = downloads)
        assertNotNull(meta)
        assertEquals("Offline Series", meta.name)
        assertEquals(listOf(3, 4), meta.videos.map { it.episode })

        val watchedEp3 = WatchedItem(
            id = "tt1234567",
            type = "series",
            name = "Offline Series",
            season = 1,
            episode = 3,
            videoId = "tt1234567:1:3",
            markedAtEpochMs = 3_000L,
        )
        val nextAction = meta.seriesPrimaryAction(
            content = content,
            entries = emptyList(),
            watchedItems = listOf(watchedEp3),
            todayIsoDate = "2026-12-03",
        )
        assertNotNull(nextAction)
        assertEquals(1, nextAction.seasonNumber)
        assertEquals(4, nextAction.episodeNumber)
        assertEquals("tt1234567:1:4", nextAction.videoId)

        val watchedEp4 = watchedEp3.copy(episode = 4, videoId = "tt1234567:1:4", markedAtEpochMs = 4_000L)
        val exhaustedAction = meta.seriesPrimaryAction(
            content = content,
            entries = emptyList(),
            watchedItems = listOf(watchedEp3, watchedEp4),
            todayIsoDate = "2026-12-03",
        )
        assertNull(exhaustedAction)
    }

    @Test
    fun `home offline next up helpers allow local seeds and title-only downloaded metadata`() {
        assertFalse(
            isHomeNextUpSeedSourceLoaded(
                providerOwnsCompletedHistory = false,
                hasLoadedRemoteProgress = false,
                hasLoadedWatchedItems = true,
                hasLoadedRemoteWatchedItems = false,
                isOfflineWithLocalSeeds = false,
            ),
        )
        assertTrue(
            isHomeNextUpSeedSourceLoaded(
                providerOwnsCompletedHistory = false,
                hasLoadedRemoteProgress = false,
                hasLoadedWatchedItems = true,
                hasLoadedRemoteWatchedItems = false,
                isOfflineWithLocalSeeds = true,
            ),
        )

        val itemWithoutArtwork = ContinueWatchingItem(
            parentMetaId = "tt1234567",
            parentMetaType = "series",
            videoId = "tt1234567:1:4",
            title = "Offline Series",
            subtitle = "S1 E4 • Episode 4",
            imageUrl = null,
            seasonNumber = 1,
            episodeNumber = 4,
            isNextUp = true,
            nextUpSeedSeasonNumber = 1,
            nextUpSeedEpisodeNumber = 3,
            resumePositionMs = 0L,
            durationMs = 0L,
            progressFraction = 0f,
        )

        assertEquals(
            HomeNextUpCandidateMetadataOutcome.Transient,
            classifyHomeNextUpCandidateMetadata(
                freshItem = itemWithoutArtwork,
                cachedFallbackItem = null,
                dismissedNextUpKeys = emptySet(),
                allowMissingArtwork = false,
            ).outcome,
        )
        assertEquals(
            HomeNextUpCandidateMetadataOutcome.Ready,
            classifyHomeNextUpCandidateMetadata(
                freshItem = itemWithoutArtwork,
                cachedFallbackItem = null,
                dismissedNextUpKeys = emptySet(),
                allowMissingArtwork = true,
            ).outcome,
        )
    }

    @Test
    fun `WatchProgressCodec round-trips offlineProviderEntries`() {
        val completedSeed = WatchProgressEntry(
            contentType = "series",
            parentMetaId = "tt1234567",
            parentMetaType = "series",
            videoId = "tt1234567:1:3",
            title = "Offline Series",
            seasonNumber = 1,
            episodeNumber = 3,
            lastPositionMs = 1_000L,
            durationMs = 1_000L,
            lastUpdatedEpochMs = 5_000L,
            progressPercent = 100f,
            isCompleted = true,
        ).normalizedCompletion().withResolvedProgressKey()

        val encoded = WatchProgressCodec.encodePayload(
            entries = emptyList(),
            lastSuccessfulPushEpochMs = 0L,
            deltaCursorEventId = 0L,
            deltaInitialized = false,
            dirtyProgressKeys = emptySet(),
            offlineProviderEntries = listOf(completedSeed),
        )
        val decoded = WatchProgressCodec.decodePayload(encoded)

        assertEquals(1, decoded.offlineProviderEntries.size)
        val restored = decoded.offlineProviderEntries.single()
        assertEquals("tt1234567:1:3", restored.videoId)
        assertEquals(1, restored.seasonNumber)
        assertEquals(3, restored.episodeNumber)
        assertTrue(restored.isCompleted)
    }

    @Test
    fun `trakt offline optimistic playback seed survives ttl while remote progress is unloaded`() {
        val seed = WatchProgressEntry(
            contentType = "series",
            parentMetaId = "tt1234567",
            parentMetaType = "series",
            videoId = "tt1234567:1:3",
            title = "Offline Series",
            seasonNumber = 1,
            episodeNumber = 3,
            lastPositionMs = 950L,
            durationMs = 1_000L,
            lastUpdatedEpochMs = 10_000L,
            progressPercent = 95f,
            source = WatchProgressSourceTraktPlayback,
        )
        val untrackedOldEntry = seed.copy(
            videoId = "tt9999999:1:1",
            parentMetaId = "tt9999999",
            episodeNumber = 1,
        )

        TraktTrackingProgressProvider.seedOfflineOptimisticProgress(seed)

        assertTrue(TraktTrackingProgressProvider.hasOptimisticProgressFor(seed))
        assertTrue(
            TraktTrackingProgressProvider.shouldUseAsNextUpSeed(
                entry = seed,
                nowEpochMs = seed.lastUpdatedEpochMs + 10L * 60L * 1_000L,
            ),
        )
        assertFalse(
            TraktTrackingProgressProvider.shouldUseAsNextUpSeed(
                entry = untrackedOldEntry,
                nowEpochMs = untrackedOldEntry.lastUpdatedEpochMs + 10L * 60L * 1_000L,
            ),
        )
    }

    @Test
    fun `flushPlaybackProgress updates repository state synchronously`() {
        val previousPayload = WatchProgressStorage.loadPayload(1)
        try {
            val session = WatchProgressPlaybackSession(
                profileId = 1,
                contentType = "series",
                parentMetaId = "tt1234567",
                parentMetaType = "series",
                videoId = "tt1234567:1:3",
                title = "Offline Series",
                seasonNumber = 1,
                episodeNumber = 3,
            )
            val snapshot = PlayerPlaybackSnapshot(
                isLoading = false,
                isPlaying = false,
                durationMs = 3_600_000L,
                positionMs = 1_200_000L,
            )

            val flushed = WatchProgressRepository.flushPlaybackProgress(
                session = session,
                snapshot = snapshot,
                syncRemote = false,
            )

            val matchingEntry = WatchProgressRepository.uiState.value.entries.firstOrNull { entry ->
                entry.videoId == "tt1234567:1:3"
            }
            assertNotNull(matchingEntry)
            assertEquals(1_200_000L, matchingEntry.lastPositionMs)

            if (flushed) {
                val payload = WatchProgressStorage.loadPayload(1)
                assertNotNull(payload)
                val decoded = WatchProgressCodec.decodePayload(payload)
                assertTrue(decoded.entries.any { it.videoId == "tt1234567:1:3" && it.lastPositionMs == 1_200_000L })
            }
        } finally {
            WatchProgressRepository.clearLocalState()
            if (previousPayload != null) {
                WatchProgressStorage.savePayload(1, previousPayload)
                WatchProgressStorage.flushPendingWrites()
            }
        }
    }

    private fun downloadedEpisode(
        episodeNumber: Int,
        updatedAtEpochMs: Long,
        status: DownloadStatus,
        localFileUri: String?,
    ): DownloadItem = DownloadItem(
        id = "dl-$episodeNumber",
        contentType = "series",
        parentMetaId = "tt1234567",
        parentMetaType = "series",
        videoId = "tt1234567:1:$episodeNumber",
        title = "Offline Series",
        streamTitle = "1080p",
        providerName = "Torrentio",
        sourceUrl = "https://example.com/ep$episodeNumber.mkv",
        fileName = "ep$episodeNumber.mkv",
        status = status,
        seasonNumber = 1,
        episodeNumber = episodeNumber,
        episodeTitle = "Episode $episodeNumber",
        localFileUri = localFileUri,
        createdAtEpochMs = 1_000L,
        updatedAtEpochMs = updatedAtEpochMs,
    )
}
