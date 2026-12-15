package com.nuvio.app.features.downloads

import android.content.Context
import com.nuvio.app.features.p2p.P2pSettingsStorage
import com.nuvio.app.features.p2p.P2pStreamingEngine
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

internal const val TORRENT_LOOPBACK_STALL_TIMEOUT_MS = 75_000L

internal val torrentLoopbackHttpClient: OkHttpClient = downloadHttpClient.newBuilder()
    .readTimeout(120, TimeUnit.SECONDS)
    .build()

internal suspend fun transferTorrentDownload(
    context: Context,
    item: DownloadItem,
    source: DownloadTorrentSource,
    directory: File,
    streamClient: TorrentDownloadStreamClient = DefaultTorrentDownloadStreamClient,
    client: OkHttpClient = torrentLoopbackHttpClient,
    initializeEngine: Boolean = (streamClient === DefaultTorrentDownloadStreamClient),
    onHeaders: (totalBytes: Long?, validator: String?) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): File {
    if (initializeEngine) {
        P2pSettingsStorage.initialize(context)
        P2pStreamingEngine.initialize(context)
    }
    val partial = File(directory, "${item.fileName}.part")
    return transferFromTorrentStreamWithClient(
        item = item,
        source = source,
        partialBytes = partial::length,
        streamClient = streamClient,
    ) { stream ->
        val knownSize = stream.fileSize?.takeIf { it > 0L } ?: item.totalBytes?.takeIf { it > 0L }
        if (knownSize != null) {
            if (partial.isFile && partial.length() > knownSize) {
                partial.delete()
            } else if (partial.isFile && partial.length() == knownSize) {
                onHeaders(knownSize, null)
                onProgress(knownSize, knownSize)
                return@transferFromTorrentStreamWithClient partial
            }
            onHeaders(knownSize, null)
        }
        transferAndroidDownload(
            item = item.copy(sourceUrl = stream.url, sourceHeaders = emptyMap()),
            directory = directory,
            validator = null,
            client = client,
            stallTimeoutMs = TORRENT_LOOPBACK_STALL_TIMEOUT_MS,
            onHeaders = { totalBytes, _ ->
                onHeaders(totalBytes ?: knownSize, null)
            },
            onProgress = { downloaded, totalBytes ->
                onProgress(downloaded, totalBytes ?: knownSize)
            },
        )
    }
}
