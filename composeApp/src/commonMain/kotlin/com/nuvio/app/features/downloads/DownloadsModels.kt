package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.SubtitleAddonRequest
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.serialization.Serializable
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_enqueue_insufficient_storage
import nuvio.composeapp.generated.resources.downloads_enqueue_missing_url
import nuvio.composeapp.generated.resources.downloads_enqueue_p2p_disabled
import nuvio.composeapp.generated.resources.downloads_enqueue_queued
import nuvio.composeapp.generated.resources.downloads_enqueue_replaced
import nuvio.composeapp.generated.resources.downloads_enqueue_started
import nuvio.composeapp.generated.resources.downloads_enqueue_unsupported_format
import org.jetbrains.compose.resources.getString

@Serializable
enum class DownloadStatus {
    Queued,
    Downloading,
    Paused,
    Completed,
    Failed,
}

@Serializable
data class DownloadItem(
    val id: String,
    val contentType: String,
    val parentMetaId: String,
    val parentMetaType: String,
    val videoId: String,
    val title: String,
    val logo: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
    val streamTitle: String,
    val streamSubtitle: String? = null,
    val providerName: String,
    val providerAddonId: String? = null,
    val sourceUrl: String,
    val sourceHeaders: Map<String, String> = emptyMap(),
    val sourceResponseHeaders: Map<String, String> = emptyMap(),
    val torrentSource: DownloadTorrentSource? = null,
    val subtitleRequests: List<SubtitleAddonRequest> = emptyList(),
    val sourceSubtitles: List<StreamSubtitle> = emptyList(),
    val torrentInfoHash: String? = null,
    val torrentFileIdx: Int? = null,
    val torrentFilename: String? = null,
    val torrentTrackers: List<String> = emptyList(),
    val localFileUri: String? = null,
    val fileName: String,
    val status: DownloadStatus,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val errorMessage: String? = null,
    val pauseReason: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    val resolvedTorrentSource: DownloadTorrentSource?
        get() = torrentSource ?: torrentInfoHash?.takeIf { it.isNotBlank() }?.let { hash ->
            DownloadTorrentSource(
                infoHash = hash,
                fileIdx = torrentFileIdx,
                filename = torrentFilename,
                trackers = torrentTrackers,
            )
        }

    val isEpisode: Boolean
        get() = seasonNumber != null && episodeNumber != null

    val isTorrentDownload: Boolean
        get() = resolvedTorrentSource != null

    val isPlayable: Boolean
        get() = status == DownloadStatus.Completed && !localFileUri.isNullOrBlank()

    val displaySubtitle: String
        get() = episodeTitle.orEmpty()

    val progressFraction: Float
        get() {
            val total = totalBytes?.takeIf { it > 0L } ?: return 0f
            return (downloadedBytes.toDouble() / total.toDouble())
                .toFloat()
                .coerceIn(0f, 1f)
        }

    val logicalContentKey: String
        get() = if (isEpisode) {
            "${parentMetaId.trim()}|${seasonNumber ?: -1}|${episodeNumber ?: -1}"
        } else {
            "${parentMetaId.trim()}|movie"
        }
}

data class DownloadsUiState(
    val items: List<DownloadItem> = emptyList(),
) {
    val activeItems: List<DownloadItem>
        get() = items.filter { it.status != DownloadStatus.Completed }

    val completedItems: List<DownloadItem>
        get() = items.filter { it.status == DownloadStatus.Completed }
}

@Serializable
data class DownloadTorrentSource(
    val infoHash: String,
    val fileIdx: Int? = null,
    val filename: String? = null,
    val trackers: List<String> = emptyList(),
)

enum class DownloadEnqueueResult {
    Started,
    Queued,
    Replaced,
    MissingUrl,
    UnsupportedFormat,
    InsufficientStorage,
    P2pDisabled;

    fun toastMessage(): String = runBlocking {
        when (this@DownloadEnqueueResult) {
            Started -> getString(Res.string.downloads_enqueue_started)
            Queued -> getString(Res.string.downloads_enqueue_queued)
            Replaced -> getString(Res.string.downloads_enqueue_replaced)
            MissingUrl -> getString(Res.string.downloads_enqueue_missing_url)
            UnsupportedFormat -> getString(Res.string.downloads_enqueue_unsupported_format)
            InsufficientStorage -> getString(Res.string.downloads_enqueue_insufficient_storage)
            P2pDisabled -> getString(Res.string.downloads_enqueue_p2p_disabled)
        }
    }
}

internal fun List<DownloadItem>.sortedForSeriesDownloads(): List<DownloadItem> =
    sortedWith(downloadSeriesEpisodeComparator)

internal val downloadSeriesEpisodeComparator: Comparator<DownloadItem> =
    compareBy<DownloadItem> { it.seasonNumber ?: Int.MAX_VALUE }
        .thenBy { it.episodeNumber ?: Int.MAX_VALUE }
        .thenBy { it.episodeTitle?.trim().orEmpty().lowercase() }
        .thenBy { it.title.trim().lowercase() }
        .thenBy { it.id }

internal sealed interface DownloadsRootEntry {
    val key: String
    val addedAtEpochMs: Long

    data class Movie(val item: DownloadItem) : DownloadsRootEntry {
        override val key: String get() = item.id
        override val addedAtEpochMs: Long get() = item.createdAtEpochMs
    }

    data class Show(
        val showId: String,
        val episodes: List<DownloadItem>,
        val completedCount: Int,
        val downloadingCount: Int,
        val queuedCount: Int,
        val pausedCount: Int,
        val failedCount: Int,
    ) : DownloadsRootEntry {
        override val key: String get() = "show:$showId"
        override val addedAtEpochMs: Long get() = episodes.maxOf { it.createdAtEpochMs }
        val cover: DownloadItem
            get() = episodes.firstOrNull { !it.poster.isNullOrBlank() || !it.background.isNullOrBlank() }
                ?: episodes.first()
        val activeCount: Int
            get() = downloadingCount + queuedCount + pausedCount + failedCount
        val activeDownloadingProgress: Float?
            get() {
                val downloading = episodes.filter { it.status == DownloadStatus.Downloading }
                if (downloading.isEmpty()) return null
                if (downloading.any { (it.totalBytes ?: 0L) <= 0L }) return null
                val total = downloading.sumOf { it.totalBytes ?: 0L }
                if (total <= 0L) return null
                val downloaded = downloading.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
                return (downloaded.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
            }
    }
}

internal data class DownloadsRootPresentation(
    val activeMovies: List<DownloadItem>,
    val entries: List<DownloadsRootEntry>,
    val allActiveCount: Int,
    val hasDownloadingOrQueued: Boolean,
    val hasPaused: Boolean,
)

internal fun List<DownloadItem>.toDownloadsRootPresentation(): DownloadsRootPresentation {
    val activeAll = filter { it.status != DownloadStatus.Completed }
    val activeMovies = activeAll.filterNot { it.isEpisode }
    val completedMovies = filter { !it.isEpisode && it.status == DownloadStatus.Completed }
        .map { DownloadsRootEntry.Movie(it) }
    val shows = filter { it.isEpisode }
        .groupBy { it.parentMetaId }
        .map { (showId, rawEpisodes) ->
            val sortedEpisodes = rawEpisodes.sortedForSeriesDownloads()
            DownloadsRootEntry.Show(
                showId = showId,
                episodes = sortedEpisodes,
                completedCount = sortedEpisodes.count { it.status == DownloadStatus.Completed },
                downloadingCount = sortedEpisodes.count { it.status == DownloadStatus.Downloading },
                queuedCount = sortedEpisodes.count { it.status == DownloadStatus.Queued },
                pausedCount = sortedEpisodes.count { it.status == DownloadStatus.Paused },
                failedCount = sortedEpisodes.count { it.status == DownloadStatus.Failed },
            )
        }
    return DownloadsRootPresentation(
        activeMovies = activeMovies,
        entries = (completedMovies + shows).sortedByDescending { it.addedAtEpochMs },
        allActiveCount = activeAll.size,
        hasDownloadingOrQueued = activeAll.any {
            it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued
        },
        hasPaused = activeAll.any { it.status == DownloadStatus.Paused },
    )
}
