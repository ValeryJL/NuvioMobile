package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pDownloadStream
import com.nuvio.app.features.p2p.P2pDownloadStreamStats
import com.nuvio.app.features.p2p.P2pStreamRequest
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.canonicalP2pInfoHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface TorrentDownloadStreamClient {
    suspend fun openDownloadStream(request: P2pStreamRequest): P2pDownloadStream
    suspend fun downloadStreamStats(streamId: String): P2pDownloadStreamStats?
    suspend fun closeDownloadStream(streamId: String)
}

internal object DefaultTorrentDownloadStreamClient : TorrentDownloadStreamClient {
    override suspend fun openDownloadStream(request: P2pStreamRequest): P2pDownloadStream =
        P2pStreamingEngine.openDownloadStream(request)

    override suspend fun downloadStreamStats(streamId: String): P2pDownloadStreamStats? =
        P2pStreamingEngine.downloadStreamStats(streamId)

    override suspend fun closeDownloadStream(streamId: String) =
        P2pStreamingEngine.closeDownloadStream(streamId)
}

private val torrentLocksGuard = Mutex()
private val torrentLocks = mutableMapOf<String, Mutex>()

private suspend fun torrentLock(infoHash: String): Mutex = torrentLocksGuard.withLock {
    torrentLocks.getOrPut(canonicalP2pInfoHash(infoHash)) { Mutex() }
}

internal suspend fun <T> transferFromTorrentStream(
    item: DownloadItem,
    source: DownloadTorrentSource,
    partialBytes: () -> Long,
    transfer: suspend (streamUrl: String) -> T,
): T = transferFromTorrentStreamWithClient(
    item = item,
    source = source,
    partialBytes = partialBytes,
    streamClient = DefaultTorrentDownloadStreamClient,
) { stream ->
    transfer(stream.url)
}

internal suspend fun <T> transferFromTorrentStreamWithClient(
    item: DownloadItem,
    source: DownloadTorrentSource,
    partialBytes: () -> Long,
    streamClient: TorrentDownloadStreamClient = DefaultTorrentDownloadStreamClient,
    transfer: suspend (stream: P2pDownloadStream) -> T,
): T {
    val request = P2pStreamRequest(
        infoHash = source.infoHash,
        fileIdx = source.fileIdx,
        filename = source.filename,
        trackers = source.trackers,
    )
    val lock = torrentLock(source.infoHash)
    if (!lock.tryLock()) {
        DownloadTorrentStatsStore.setQueued(item.id, true)
        try {
            lock.lock()
        } finally {
            DownloadTorrentStatsStore.setQueued(item.id, false)
        }
    }
    try {
        while (true) {
            val startingBytes = partialBytes()
            val stream = streamClient.openDownloadStream(request)
            try {
                return coroutineScope {
                    val sampler = launch {
                        while (true) {
                            streamClient.downloadStreamStats(stream.id)?.let { stats ->
                                DownloadTorrentStatsStore.update(item.id, stats)
                            }
                            delay(1_000L)
                        }
                    }
                    try {
                        transfer(stream)
                    } finally {
                        sampler.cancel()
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                if (partialBytes() <= startingBytes) throw error
            } finally {
                streamClient.closeDownloadStream(stream.id)
            }
        }
    } finally {
        DownloadTorrentStatsStore.remove(item.id)
        lock.unlock()
    }
}
