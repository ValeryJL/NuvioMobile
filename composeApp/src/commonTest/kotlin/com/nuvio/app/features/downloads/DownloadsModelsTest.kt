package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.canonicalP2pInfoHash
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadsModelsTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val base32Hash = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private val hexHash = "0123456789abcdef0123456789abcdef01234567"

    @Test
    fun `download item torrent fields default safely for legacy json payloads`() {
        val legacy = DownloadItem(
            id = "dl_1",
            contentType = "movie",
            parentMetaId = "tt1234",
            parentMetaType = "movie",
            videoId = "tt1234",
            title = "Example",
            streamTitle = "1080p",
            providerName = "Addon",
            sourceUrl = "https://cdn.example.com/movie.mp4",
            fileName = "Example_dl_1.mp4",
            status = DownloadStatus.Completed,
            createdAtEpochMs = 1L,
            updatedAtEpochMs = 1L,
        )
        assertFalse(legacy.isTorrentDownload)

        val decoded = json.decodeFromString<DownloadItem>(
            """
            {
              "id": "dl_1",
              "contentType": "movie",
              "parentMetaId": "tt1234",
              "parentMetaType": "movie",
              "videoId": "tt1234",
              "title": "Example",
              "streamTitle": "1080p",
              "providerName": "Addon",
              "sourceUrl": "https://cdn.example.com/movie.mp4",
              "fileName": "Example_dl_1.mp4",
              "status": "Completed",
              "createdAtEpochMs": 1,
              "updatedAtEpochMs": 1
            }
            """.trimIndent(),
        )
        assertFalse(decoded.isTorrentDownload)
        assertNull(decoded.torrentInfoHash)
        assertNull(decoded.torrentFileIdx)
        assertTrue(decoded.torrentTrackers.isEmpty())
    }

    @Test
    fun `download item roundtrips torrent metadata cleanly`() {
        val item = DownloadItem(
            id = "dl_2",
            contentType = "series",
            parentMetaId = "tt9999",
            parentMetaType = "series",
            videoId = "tt9999:1:4",
            title = "Show",
            seasonNumber = 1,
            episodeNumber = 4,
            streamTitle = "Season Pack S01",
            providerName = "TorrentAddon",
            sourceUrl = "torrent://$hexHash?index=4",
            torrentInfoHash = hexHash,
            torrentFileIdx = 4,
            torrentFilename = "Show.S01E04.mkv",
            torrentTrackers = listOf("udp://tracker.example:6969/announce"),
            fileName = "Show S01E04_dl_2.mkv",
            status = DownloadStatus.Downloading,
            totalBytes = 2_000_000L,
            createdAtEpochMs = 10L,
            updatedAtEpochMs = 10L,
        )

        assertTrue(item.isTorrentDownload)
        val roundtripped = json.decodeFromString<DownloadItem>(json.encodeToString(item))
        assertEquals(item, roundtripped)
    }

    @Test
    fun `legacy flat torrent json migrates cleanly through resolvedTorrentSource`() {
        val decoded = json.decodeFromString<DownloadItem>(
            """
            {
              "id": "dl_legacy_torrent",
              "contentType": "series",
              "parentMetaId": "tt9999",
              "parentMetaType": "series",
              "videoId": "tt9999:1:4",
              "title": "Show",
              "seasonNumber": 1,
              "episodeNumber": 4,
              "streamTitle": "Season Pack S01",
              "providerName": "TorrentAddon",
              "sourceUrl": "torrent://$hexHash?index=4",
              "torrentInfoHash": "$hexHash",
              "torrentFileIdx": 4,
              "torrentFilename": "Show.S01E04.mkv",
              "torrentTrackers": ["udp://tracker.example:6969/announce"],
              "fileName": "Show S01E04_dl_legacy_torrent.mkv",
              "status": "Paused",
              "createdAtEpochMs": 10,
              "updatedAtEpochMs": 10
            }
            """.trimIndent(),
        )

        assertTrue(decoded.isTorrentDownload)
        assertEquals(
            DownloadTorrentSource(
                infoHash = hexHash,
                fileIdx = 4,
                filename = "Show.S01E04.mkv",
                trackers = listOf("udp://tracker.example:6969/announce"),
            ),
            decoded.resolvedTorrentSource,
        )
    }

    @Test
    fun `isSupportedDownloadUrl accepts http video urls and rejects streaming manifests or magnets`() {
        assertTrue("https://cdn.example.com/video.mkv?token=1".isSupportedDownloadUrl())
        assertTrue("http://cdn.example.com/stream".isSupportedDownloadUrl())
        assertFalse("magnet:?xt=urn:btih:$hexHash".isSupportedDownloadUrl())
        assertFalse("https://cdn.example.com/master.m3u8?token=1".isSupportedDownloadUrl())
        assertFalse("https://cdn.example.com/manifest.mpd".isSupportedDownloadUrl())
        assertFalse("https://cdn.example.com/file.torrent".isSupportedDownloadUrl())
        assertFalse("torrent://$hexHash".isSupportedDownloadUrl())
    }

    @Test
    fun `buildDownloadItemFromStream maps torrent base32 hash fileIdx filename subtitles and rejects disabled builds`() {
        val stream = StreamItem(
            name = "1080p Pack",
            url = "magnet:?xt=urn:btih:$base32Hash&tr=udp%3A%2F%2Ftracker.example%3A6969%2Fannounce",
            fileIdx = 3,
            sources = listOf("tracker:https://tracker.two/announce"),
            addonName = "P2P",
            addonId = "addon.p2p",
            behaviorHints = StreamBehaviorHints(
                filename = "Show.S01E03.1080p.mkv",
                videoSize = 987_654_321L,
            ),
            externalSubtitles = listOf(
                StreamSubtitle(url = "https://subs.example.com/en.srt", language = "eng", name = "English"),
            ),
        )

        val disabledPolicy = buildDownloadItemFromStream(
            downloadId = "d1",
            nowEpochMs = 100L,
            contentType = "series",
            videoId = "tt1:1:3",
            parentMetaId = "tt1",
            parentMetaType = "series",
            title = "Show",
            logo = null,
            poster = null,
            background = null,
            seasonNumber = 1,
            episodeNumber = 3,
            episodeTitle = "Episode Three",
            episodeThumbnail = null,
            stream = stream,
            p2pFeatureEnabled = false,
            platformSupportsTorrentDownloads = true,
        )
        assertEquals(DownloadEnqueueResult.UnsupportedFormat, assertIs<StreamDownloadBuildResult.Failure>(disabledPolicy).result)

        val disabledPlatform = buildDownloadItemFromStream(
            downloadId = "d1",
            nowEpochMs = 100L,
            contentType = "series",
            videoId = "tt1:1:3",
            parentMetaId = "tt1",
            parentMetaType = "series",
            title = "Show",
            logo = null,
            poster = null,
            background = null,
            seasonNumber = 1,
            episodeNumber = 3,
            episodeTitle = "Episode Three",
            episodeThumbnail = null,
            stream = stream,
            p2pFeatureEnabled = true,
            platformSupportsTorrentDownloads = false,
        )
        assertEquals(DownloadEnqueueResult.UnsupportedFormat, assertIs<StreamDownloadBuildResult.Failure>(disabledPlatform).result)

        val built = buildDownloadItemFromStream(
            downloadId = "d1",
            nowEpochMs = 100L,
            contentType = "series",
            videoId = "tt1:1:3",
            parentMetaId = "tt1",
            parentMetaType = "series",
            title = "Show",
            logo = null,
            poster = null,
            background = null,
            seasonNumber = 1,
            episodeNumber = 3,
            episodeTitle = "Episode Three",
            episodeThumbnail = null,
            stream = stream,
            p2pFeatureEnabled = true,
            platformSupportsTorrentDownloads = true,
        )
        val item = assertIs<StreamDownloadBuildResult.Success>(built).item
        val canonicalHex = canonicalP2pInfoHash(base32Hash)
        assertTrue(item.isTorrentDownload)
        assertEquals(canonicalHex, item.torrentInfoHash)
        assertEquals(3, item.torrentFileIdx)
        assertEquals("Show.S01E03.1080p.mkv", item.torrentFilename)
        assertEquals("torrent://$canonicalHex?index=3", item.sourceUrl)
        assertEquals(
            listOf("https://tracker.two/announce", "udp://tracker.example:6969/announce"),
            item.torrentTrackers,
        )
        assertTrue(item.fileName.endsWith("_d1.mkv"))
        assertEquals(987_654_321L, item.totalBytes)
        assertEquals(1, item.sourceSubtitles.size)
        assertEquals(DownloadStatus.Downloading, item.status)
    }

    @Test
    fun `buildDownloadItemFromStream falls back to mp4 for year-like torrent filename and rejects missing or invalid sources`() {
        val yearNamedTorrent = StreamItem(
            infoHash = hexHash,
            addonName = "P2P",
            addonId = "addon.p2p",
            behaviorHints = StreamBehaviorHints(filename = "Movie.2024"),
        )
        val built = assertIs<StreamDownloadBuildResult.Success>(
            buildDownloadItemFromStream(
                downloadId = "d2",
                nowEpochMs = 100L,
                contentType = "movie",
                videoId = "tt2",
                parentMetaId = "tt2",
                parentMetaType = "movie",
                title = "Movie",
                logo = null,
                poster = null,
                background = null,
                seasonNumber = null,
                episodeNumber = null,
                episodeTitle = null,
                episodeThumbnail = null,
                stream = yearNamedTorrent,
                p2pFeatureEnabled = true,
                platformSupportsTorrentDownloads = true,
            ),
        )
        assertTrue(built.item.fileName.endsWith("_d2.mp4"))

        val badTorrent = StreamItem(url = "torrent://null", addonName = "P2P", addonId = "addon.p2p")
        val badResult = assertIs<StreamDownloadBuildResult.Failure>(
            buildDownloadItemFromStream(
                downloadId = "d3",
                nowEpochMs = 100L,
                contentType = "movie",
                videoId = "tt3",
                parentMetaId = "tt3",
                parentMetaType = "movie",
                title = "Bad",
                logo = null,
                poster = null,
                background = null,
                seasonNumber = null,
                episodeNumber = null,
                episodeTitle = null,
                episodeThumbnail = null,
                stream = badTorrent,
                p2pFeatureEnabled = true,
                platformSupportsTorrentDownloads = true,
            ),
        )
        assertEquals(DownloadEnqueueResult.UnsupportedFormat, badResult.result)

        val emptyStream = StreamItem(addonName = "Empty", addonId = "addon.empty")
        val emptyResult = assertIs<StreamDownloadBuildResult.Failure>(
            buildDownloadItemFromStream(
                downloadId = "d4",
                nowEpochMs = 100L,
                contentType = "movie",
                videoId = "tt4",
                parentMetaId = "tt4",
                parentMetaType = "movie",
                title = "Empty",
                logo = null,
                poster = null,
                background = null,
                seasonNumber = null,
                episodeNumber = null,
                episodeTitle = null,
                episodeThumbnail = null,
                stream = emptyStream,
                p2pFeatureEnabled = true,
                platformSupportsTorrentDownloads = true,
            ),
        )
        assertEquals(DownloadEnqueueResult.MissingUrl, emptyResult.result)
    }

    @Test
    fun pauseReasonRoundTripsAndParsesStopDetails() {
        val encoded = DownloadPauseReasons.withDetail(
            DownloadPauseReasons.MISSING_JOB,
            DownloadPauseReasons.encodeStopDetail(
                DownloadPauseReasons.STOP_CATEGORY_TIMEOUT,
                "STOP_REASON_TIMEOUT",
            ),
        )
        assertEquals("missing_job|TIMEOUT:STOP_REASON_TIMEOUT", encoded)

        val parsed = DownloadPauseReasons.parse(encoded)
        assertEquals(DownloadPauseReasons.MISSING_JOB, parsed.code)
        assertEquals(
            DownloadPauseReasons.STOP_CATEGORY_TIMEOUT to "STOP_REASON_TIMEOUT",
            DownloadPauseReasons.parseStopDetail(parsed.detail!!),
        )

        val item = DownloadItem(
            id = "d-paused",
            contentType = "movie",
            videoId = "tt999",
            parentMetaId = "tt999",
            parentMetaType = "movie",
            title = "Paused Movie",
            streamTitle = "1080p",
            providerName = "TestAddon",
            sourceUrl = "https://example.com/video.mp4",
            fileName = "paused.mp4",
            status = DownloadStatus.Paused,
            pauseReason = encoded,
            createdAtEpochMs = 1L,
            updatedAtEpochMs = 2L,
        )
        val roundTripped = json.decodeFromString<DownloadItem>(json.encodeToString(item))
        assertEquals(encoded, roundTripped.pauseReason)

        val legacyWithoutPauseReason = json.encodeToString(item.copy(pauseReason = null))
            .replace(",\"pauseReason\":null", "")
            .replace("\"pauseReason\":null,", "")
        val decodedLegacy = json.decodeFromString<DownloadItem>(legacyWithoutPauseReason)
        assertNull(decodedLegacy.pauseReason)

        val queued = item.copy(id = "d-queued", status = DownloadStatus.Queued, pauseReason = null)
        val decodedQueued = json.decodeFromString<DownloadItem>(json.encodeToString(queued))
        assertEquals(DownloadStatus.Queued, decodedQueued.status)
    }

    @Test
    fun `toDownloadsRootPresentation hides active episodes from activeMovies and creates show entry immediately`() {
        val showDownloading = sampleEpisode(
            id = "ep-1",
            showId = "tt-show-1",
            title = "Series One",
            season = 1,
            episode = 1,
            status = DownloadStatus.Downloading,
            downloadedBytes = 250L,
            totalBytes = 1_000L,
            createdAtEpochMs = 100L,
        )
        val showQueued = sampleEpisode(
            id = "ep-2",
            showId = "tt-show-1",
            title = "Series One",
            season = 1,
            episode = 2,
            status = DownloadStatus.Queued,
            createdAtEpochMs = 200L,
        )
        val showPaused = sampleEpisode(
            id = "ep-3",
            showId = "tt-show-2",
            title = "Series Two",
            season = 1,
            episode = 1,
            status = DownloadStatus.Paused,
            createdAtEpochMs = 150L,
        )
        val showFailed = sampleEpisode(
            id = "ep-4",
            showId = "tt-show-2",
            title = "Series Two",
            season = 1,
            episode = 2,
            status = DownloadStatus.Failed,
            createdAtEpochMs = 175L,
        )

        val presentation = listOf(showDownloading, showQueued, showPaused, showFailed)
            .toDownloadsRootPresentation()

        assertTrue(presentation.activeMovies.isEmpty())
        assertEquals(4, presentation.allActiveCount)
        assertTrue(presentation.hasDownloadingOrQueued)
        assertTrue(presentation.hasPaused)

        assertEquals(2, presentation.entries.size)
        val firstShow = assertIs<DownloadsRootEntry.Show>(presentation.entries[0])
        assertEquals("tt-show-1", firstShow.showId)
        assertEquals(0, firstShow.completedCount)
        assertEquals(1, firstShow.downloadingCount)
        assertEquals(1, firstShow.queuedCount)
        assertEquals(0, firstShow.pausedCount)
        assertEquals(0, firstShow.failedCount)
        assertEquals(2, firstShow.activeCount)
        assertEquals(0.25f, firstShow.activeDownloadingProgress)

        val secondShow = assertIs<DownloadsRootEntry.Show>(presentation.entries[1])
        assertEquals("tt-show-2", secondShow.showId)
        assertEquals(0, secondShow.completedCount)
        assertEquals(1, secondShow.pausedCount)
        assertEquals(1, secondShow.failedCount)
        assertNull(secondShow.activeDownloadingProgress)
    }

    @Test
    fun `toDownloadsRootPresentation keeps active movies separate aggregates mixed shows and picks artwork cover`() {
        val activeMovie = sampleMovie(
            id = "mov-active",
            metaId = "tt-mov-1",
            title = "Active Movie",
            status = DownloadStatus.Downloading,
            createdAtEpochMs = 50L,
        )
        val completedMovie = sampleMovie(
            id = "mov-done",
            metaId = "tt-mov-2",
            title = "Done Movie",
            status = DownloadStatus.Completed,
            createdAtEpochMs = 300L,
        )
        val epWithoutArt = sampleEpisode(
            id = "ep-a",
            showId = "tt-show",
            title = "Mixed Show",
            season = 1,
            episode = 1,
            status = DownloadStatus.Completed,
            poster = null,
            createdAtEpochMs = 100L,
        )
        val epDownloadingWithArt = sampleEpisode(
            id = "ep-b",
            showId = "tt-show",
            title = "Mixed Show",
            season = 1,
            episode = 2,
            status = DownloadStatus.Downloading,
            poster = "https://img.example.com/poster.jpg",
            downloadedBytes = 300L,
            totalBytes = 600L,
            createdAtEpochMs = 400L,
        )
        val epDownloadingUnknownSize = sampleEpisode(
            id = "ep-c",
            showId = "tt-show",
            title = "Mixed Show",
            season = 1,
            episode = 3,
            status = DownloadStatus.Downloading,
            downloadedBytes = 100L,
            totalBytes = null,
            createdAtEpochMs = 200L,
        )

        val presentation = listOf(
            activeMovie,
            completedMovie,
            epWithoutArt,
            epDownloadingWithArt,
            epDownloadingUnknownSize,
        ).toDownloadsRootPresentation()

        assertEquals(listOf("mov-active"), presentation.activeMovies.map { it.id })
        assertEquals(3, presentation.allActiveCount)
        assertTrue(presentation.hasDownloadingOrQueued)
        assertFalse(presentation.hasPaused)

        assertEquals(2, presentation.entries.size)
        val showEntry = assertIs<DownloadsRootEntry.Show>(presentation.entries[0])
        assertEquals("tt-show", showEntry.showId)
        assertEquals(1, showEntry.completedCount)
        assertEquals(2, showEntry.downloadingCount)
        assertEquals("ep-b", showEntry.cover.id)
        assertNull(showEntry.activeDownloadingProgress)

        val movieEntry = assertIs<DownloadsRootEntry.Movie>(presentation.entries[1])
        assertEquals("mov-done", movieEntry.item.id)
    }

    private fun sampleMovie(
        id: String,
        metaId: String,
        title: String,
        status: DownloadStatus,
        createdAtEpochMs: Long,
    ) = DownloadItem(
        id = id,
        contentType = "movie",
        parentMetaId = metaId,
        parentMetaType = "movie",
        videoId = metaId,
        title = title,
        streamTitle = "1080p",
        providerName = "Addon",
        sourceUrl = "https://cdn.example.com/$id.mp4",
        fileName = "$id.mp4",
        status = status,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = createdAtEpochMs,
    )

    private fun sampleEpisode(
        id: String,
        showId: String,
        title: String,
        season: Int,
        episode: Int,
        status: DownloadStatus,
        poster: String? = null,
        downloadedBytes: Long = 0L,
        totalBytes: Long? = null,
        createdAtEpochMs: Long,
    ) = DownloadItem(
        id = id,
        contentType = "series",
        parentMetaId = showId,
        parentMetaType = "series",
        videoId = "$showId:$season:$episode",
        title = title,
        poster = poster,
        seasonNumber = season,
        episodeNumber = episode,
        episodeTitle = "Episode $episode",
        streamTitle = "1080p",
        providerName = "Addon",
        sourceUrl = "https://cdn.example.com/$id.mp4",
        fileName = "$id.mp4",
        status = status,
        downloadedBytes = downloadedBytes,
        totalBytes = totalBytes,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = createdAtEpochMs,
    )
}
