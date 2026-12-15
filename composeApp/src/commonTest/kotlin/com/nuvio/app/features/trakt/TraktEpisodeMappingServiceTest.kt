package com.nuvio.app.features.trakt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TraktEpisodeMappingServiceTest {

    @Test
    fun `same structure compares per-season episode counts`() {
        val addon = listOf(
            episode(1, 1),
            episode(1, 2),
            episode(2, 1),
        )
        val sameSeasonsDifferentCounts = listOf(
            episode(1, 1),
            episode(2, 1),
            episode(2, 2),
        )
        val sameCounts = listOf(
            episode(1, 1),
            episode(1, 2),
            episode(2, 1),
        )

        assertFalse(TraktEpisodeMappingService.hasSameSeasonStructure(addon, sameSeasonsDifferentCounts))
        assertTrue(TraktEpisodeMappingService.hasSameSeasonStructure(addon, sameCounts))
    }

    @Test
    fun `forward mapping is unavailable when the addon cannot list the episodes`() = kotlinx.coroutines.runBlocking {
        val defaultSource = TraktEpisodeMappingService.addonEpisodesSource
        TraktEpisodeMappingService.clearCache()
        TraktEpisodeMappingService.addonEpisodesSource = { _, _ -> emptyList() }
        try {
            val resolution = TraktEpisodeMappingService.resolveTraktEpisode(
                contentId = "tt0388629",
                contentType = "series",
                videoId = "kitsu:12:1",
                season = 2,
                episode = 1,
            )

            assertEquals(TraktEpisodeResolution.Unavailable, resolution)
            assertNull(
                TraktEpisodeMappingService.resolveEpisodeMapping("tt0388629", "series", "kitsu:12:1", 2, 1),
            )
        } finally {
            TraktEpisodeMappingService.addonEpisodesSource = defaultSource
            TraktEpisodeMappingService.clearCache()
        }
    }

    @Test
    fun `forward mapping uses global sorted index for anime numbering`() = kotlinx.coroutines.runBlocking {
        val addon = listOf(
            episode(1, 1, videoId = "show:1:1"),
            episode(1, 2, videoId = "show:1:2"),
            episode(2, 1, videoId = "show:2:1"),
            episode(2, 2, videoId = "show:2:2"),
        )
        val trakt = listOf(
            episode(1, 1),
            episode(1, 2),
            episode(1, 3),
            episode(1, 4),
        )

        val mapped = TraktEpisodeMappingService.remapEpisodeByTitleOrIndex(
            requestedSeason = 2,
            requestedEpisode = 1,
            requestedVideoId = null,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt,
        )

        assertEquals(1, mapped?.season)
        assertEquals(3, mapped?.episode)
    }

    @Test
    fun `reverse mapping uses global sorted index for Trakt absolute numbering`() = kotlinx.coroutines.runBlocking {
        val addon = listOf(
            episode(1, 1),
            episode(1, 2),
            episode(2, 1),
            episode(2, 2),
        )
        val trakt = listOf(
            episode(1, 1),
            episode(1, 2),
            episode(1, 3),
            episode(1, 4),
        )

        val mapped = TraktEpisodeMappingService.reverseRemapEpisodeByTitleOrIndex(
            requestedSeason = 1,
            requestedEpisode = 3,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt,
        )

        assertEquals(2, mapped?.season)
        assertEquals(1, mapped?.episode)
    }

    @Test
    fun `unique normalized title wins over index`() = kotlinx.coroutines.runBlocking {
        val addon = listOf(
            episode(1, 1, title = "The Storm"),
            episode(1, 2, title = "Aftermath"),
        )
        val trakt = listOf(
            episode(1, 1, title = "Aftermath"),
            episode(1, 2, title = "The Storm!"),
        )

        val mapped = TraktEpisodeMappingService.remapEpisodeByTitleOrIndex(
            requestedSeason = 1,
            requestedEpisode = 1,
            requestedVideoId = null,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt,
        )

        assertEquals(1, mapped?.season)
        assertEquals(2, mapped?.episode)
    }

    @Test
    fun `generic title falls back to index`() = kotlinx.coroutines.runBlocking {
        val addon = listOf(
            episode(1, 1, title = "Episode 1"),
            episode(2, 1, title = "Actual Title"),
        )
        val trakt = listOf(
            episode(1, 1, title = "Actual Title"),
            episode(1, 2, title = "Episode 1"),
        )

        val mapped = TraktEpisodeMappingService.remapEpisodeByTitleOrIndex(
            requestedSeason = 1,
            requestedEpisode = 1,
            requestedVideoId = null,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt,
        )

        assertEquals(1, mapped?.season)
        assertEquals(1, mapped?.episode)
    }

    @Test
    fun `duplicate title falls back to index`() = kotlinx.coroutines.runBlocking {
        val addon = listOf(
            episode(1, 1, title = "Pilot"),
            episode(2, 1, title = "Other"),
        )
        val trakt = listOf(
            episode(1, 1, title = "Pilot"),
            episode(1, 2, title = "Pilot"),
        )

        val mapped = TraktEpisodeMappingService.remapEpisodeByTitleOrIndex(
            requestedSeason = 1,
            requestedEpisode = 1,
            requestedVideoId = null,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt,
        )

        assertEquals(1, mapped?.season)
        assertEquals(1, mapped?.episode)
    }

    @Test
    fun `video id selects source episode before season episode`() = kotlinx.coroutines.runBlocking {
        val addon = listOf(
            episode(1, 1, videoId = "show:1:1"),
            episode(2, 1, videoId = "show:2:1"),
        )
        val trakt = listOf(
            episode(1, 1),
            episode(1, 2),
        )

        val mapped = TraktEpisodeMappingService.remapEpisodeByTitleOrIndex(
            requestedSeason = 1,
            requestedEpisode = 1,
            requestedVideoId = "show:2:1",
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt,
        )

        assertEquals(1, mapped?.season)
        assertEquals(2, mapped?.episode)
    }

    @Test
    fun `index outside target range returns null`() = kotlinx.coroutines.runBlocking {
        val addon = listOf(
            episode(1, 1),
            episode(1, 2),
        )
        val trakt = listOf(episode(1, 1))

        val mapped = TraktEpisodeMappingService.remapEpisodeByTitleOrIndex(
            requestedSeason = 1,
            requestedEpisode = 2,
            requestedVideoId = null,
            requestedTitle = null,
            addonEpisodes = addon,
            traktEpisodes = trakt,
        )

        assertNull(mapped)
    }

    @Test
    fun `InFlightEpisodeListStore does not deadlock second caller when first caller is cancelled`() = kotlinx.coroutines.runBlocking {
        val store = InFlightEpisodeListStore()
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        var attempts = 0

        val firstJob = launch {
            store.getOrFetch(key = "show", timeoutMs = 5_000L) {
                attempts += 1
                fetchStarted.complete(Unit)
                releaseFetch.await()
                listOf(episode(1, 3))
            }
        }

        fetchStarted.await()
        val secondCaller = async {
            store.getOrFetch(key = "show", timeoutMs = 5_000L) {
                error("Second caller should join the active flight")
            }
        }
        delay(20L)
        firstJob.cancel()
        releaseFetch.complete(Unit)

        assertEquals(listOf(episode(1, 3)), secondCaller.await())
        assertEquals(1, attempts)
        val cachedCaller = store.getOrFetch(key = "show", timeoutMs = 5_000L) {
            error("Cached episodes should be reused")
        }
        assertEquals(listOf(episode(1, 3)), cachedCaller)
    }

    @Test
    fun `InFlightEpisodeListStore does not cache empty results and retries next caller`() = kotlinx.coroutines.runBlocking {
        val store = InFlightEpisodeListStore()
        var attempts = 0

        val firstResult = store.getOrFetch(key = "show", timeoutMs = 5_000L) {
            attempts += 1
            emptyList()
        }
        val secondResult = store.getOrFetch(key = "show", timeoutMs = 5_000L) {
            attempts += 1
            listOf(episode(1, 1))
        }
        val thirdResult = store.getOrFetch(key = "show", timeoutMs = 5_000L) {
            error("Non-empty result should be cached")
        }

        assertTrue(firstResult.isEmpty())
        assertEquals(listOf(episode(1, 1)), secondResult)
        assertEquals(listOf(episode(1, 1)), thirdResult)
        assertEquals(2, attempts)
    }

    @Test
    fun `InFlightEpisodeListStore times out hung fetch without deadlocking subsequent calls`() = kotlinx.coroutines.runBlocking {
        val store = InFlightEpisodeListStore()
        var attempts = 0

        val timedOut = store.getOrFetch(key = "show", timeoutMs = 50L) {
            attempts += 1
            CompletableDeferred<Unit>().await()
            listOf(episode(1, 1))
        }
        val recovered = store.getOrFetch(key = "show", timeoutMs = 1_000L) {
            attempts += 1
            listOf(episode(2, 4))
        }

        assertTrue(timedOut.isEmpty())
        assertEquals(listOf(episode(2, 4)), recovered)
        assertEquals(2, attempts)
    }

    private fun episode(
        season: Int,
        episode: Int,
        title: String? = null,
        videoId: String? = null,
    ) = EpisodeMappingEntry(
        season = season,
        episode = episode,
        title = title,
        videoId = videoId,
    )
}
