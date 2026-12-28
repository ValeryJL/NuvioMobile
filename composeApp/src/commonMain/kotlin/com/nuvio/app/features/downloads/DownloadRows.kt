package com.nuvio.app.features.downloads

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.accentBrush
import com.nuvio.app.core.ui.gradientMask
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.core.ui.themePalette
import com.nuvio.app.features.p2p.P2pDownloadStreamStats
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_resume
import nuvio.composeapp.generated.resources.action_retry
import nuvio.composeapp.generated.resources.compose_action_pause
import nuvio.composeapp.generated.resources.details_actions_menu_label
import nuvio.composeapp.generated.resources.downloads_downloading_count
import nuvio.composeapp.generated.resources.downloads_episodes
import nuvio.composeapp.generated.resources.downloads_failed_count
import nuvio.composeapp.generated.resources.downloads_paused_count
import nuvio.composeapp.generated.resources.downloads_queued_count
import nuvio.composeapp.generated.resources.downloads_search_subtitles
import nuvio.composeapp.generated.resources.downloads_searching_subtitles
import nuvio.composeapp.generated.resources.downloads_speed
import nuvio.composeapp.generated.resources.downloads_status_downloading
import nuvio.composeapp.generated.resources.downloads_status_failed
import nuvio.composeapp.generated.resources.downloads_status_paused
import nuvio.composeapp.generated.resources.downloads_status_queued
import nuvio.composeapp.generated.resources.downloads_status_waiting_wifi
import nuvio.composeapp.generated.resources.downloads_subtitles_count
import nuvio.composeapp.generated.resources.downloads_subtitles_none
import nuvio.composeapp.generated.resources.downloads_torrent_waiting
import nuvio.composeapp.generated.resources.episodes_cd_watched
import nuvio.composeapp.generated.resources.home_continue_watching_watched
import nuvio.composeapp.generated.resources.media_movie
import nuvio.composeapp.generated.resources.media_series
import nuvio.composeapp.generated.resources.player_torrent_connecting_peers
import nuvio.composeapp.generated.resources.player_torrent_peer_info
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ActiveDownloadRow(
    item: DownloadItem,
    speedBytesPerSecond: Long?,
    inShowPage: Boolean,
    waitingForWifi: Boolean = false,
    onToggle: () -> Unit,
    onOpenActions: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val progress by animateFloatAsState(targetValue = item.progressFraction, label = "downloadProgress")
    val torrentStats by DownloadTorrentStatsStore.stats.collectAsState()
    val queuedTorrents by DownloadTorrentStatsStore.queued.collectAsState()
    DownloadRow(
        artwork = {
            DownloadThumbnail(imageUrl = item.landscapeArtwork())
        },
        title = if (inShowPage) item.episodeDisplayTitle() else item.title,
        subtitle = if (inShowPage) null else item.episodeLabel(),
        onClick = onOpenActions,
        onLongClick = onOpenActions,
        footer = {
            when (item.status) {
                DownloadStatus.Failed -> StatusText(
                    text = item.errorMessage ?: stringResource(Res.string.downloads_status_failed),
                    color = tokens.colors.danger,
                    maxLines = 3,
                )
                DownloadStatus.Paused -> {
                    StatusText(text = activeStatusText(item, speedBytesPerSecond))
                    StatusText(
                        text = formatPauseDiagnostic(item.pauseReason),
                        color = tokens.colors.danger,
                        maxLines = 3,
                    )
                }
                DownloadStatus.Queued -> StatusText(
                    text = stringResource(Res.string.downloads_status_queued),
                )
                else -> {
                    StatusText(text = activeStatusText(item, speedBytesPerSecond, waitingForWifi = waitingForWifi))
                    if (item.isTorrentDownload && item.status == DownloadStatus.Downloading) {
                        StatusText(
                            text = if (item.id in queuedTorrents) {
                                stringResource(Res.string.downloads_torrent_waiting)
                            } else {
                                torrentStatusText(torrentStats[item.id])
                            },
                        )
                    }
                }
            }
        },
        trailing = {
            TransferButton(item = item, progress = progress, onClick = onToggle)
        },
    )
}

@Composable
internal fun DownloadedMovieRow(
    item: DownloadItem,
    watchStatus: DownloadWatchStatus,
    subtitleCount: Int? = null,
    isSearchingSubtitles: Boolean = false,
    onSearchSubtitles: (() -> Unit)? = null,
    onPlay: () -> Unit,
    onOpenActions: () -> Unit,
) {
    DownloadRow(
        artwork = {
            DownloadPoster(item = item)
        },
        title = item.title,
        subtitle = listOfNotNull(
            stringResource(Res.string.media_movie),
            formatBytes(item.sizeOnDiskBytes),
            subtitleStatusText(subtitleCount = subtitleCount, isSearching = isSearchingSubtitles),
        ).joinToString(DownloadTextSeparator),
        onClick = onPlay,
        onLongClick = onOpenActions,
        footer = {
            watchStatusText(watchStatus)?.let { StatusText(text = it) }
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onSearchSubtitles != null) {
                    SearchSubtitlesButton(
                        isSearching = isSearchingSubtitles,
                        onClick = onSearchSubtitles,
                    )
                }
                MoreActionsButton(onClick = onOpenActions)
            }
        },
    )
}

@Composable
internal fun DownloadedShowRow(
    entry: DownloadsRootEntry.Show,
    sizeBytes: Long,
    speedBytesPerSecond: Long?,
    waitingForWifi: Boolean = false,
    onOpen: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    DownloadRow(
        artwork = {
            DownloadPoster(item = entry.cover)
        },
        title = entry.cover.title,
        subtitle = listOfNotNull(
            stringResource(Res.string.media_series),
            pluralStringResource(Res.plurals.downloads_episodes, entry.completedCount, entry.completedCount)
                .takeIf { entry.completedCount > 0 },
            formatBytes(sizeBytes).takeIf { sizeBytes > 0L },
        ).joinToString(DownloadTextSeparator),
        onClick = onOpen,
        onLongClick = null,
        footer = {
            val primaryParts = buildList {
                if (entry.downloadingCount > 0) {
                    if (waitingForWifi) {
                        add(stringResource(Res.string.downloads_status_waiting_wifi))
                    } else {
                        add(stringResource(Res.string.downloads_downloading_count, entry.downloadingCount))
                        entry.activeDownloadingProgress?.let { add("${(it * 100f).toInt()}%") }
                        speedBytesPerSecond?.takeIf { it > 0L }?.let {
                            add(stringResource(Res.string.downloads_speed, formatBytes(it)))
                        }
                    }
                }
                if (entry.queuedCount > 0) {
                    add(stringResource(Res.string.downloads_queued_count, entry.queuedCount))
                }
                if (entry.pausedCount > 0) {
                    add(stringResource(Res.string.downloads_paused_count, entry.pausedCount))
                }
            }
            if (primaryParts.isNotEmpty()) {
                StatusText(text = primaryParts.joinToString(DownloadTextSeparator))
            }
            if (entry.failedCount > 0) {
                StatusText(
                    text = stringResource(Res.string.downloads_failed_count, entry.failedCount),
                    color = tokens.colors.danger,
                )
            }
        },
        trailing = {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = tokens.colors.textMuted,
                modifier = Modifier.padding(horizontal = NuvioTokens.Space.s12),
            )
        },
    )
}

@Composable
internal fun DownloadedEpisodeRow(
    item: DownloadItem,
    watchStatus: DownloadWatchStatus,
    subtitleCount: Int? = null,
    isSearchingSubtitles: Boolean = false,
    onSearchSubtitles: (() -> Unit)? = null,
    onPlay: () -> Unit,
    onOpenActions: () -> Unit,
) {
    DownloadRow(
        artwork = {
            DownloadThumbnail(
                imageUrl = item.landscapeArtwork(),
                watchProgress = watchStatus.progress,
            )
        },
        title = item.episodeDisplayTitle(),
        subtitle = listOfNotNull(
            formatBytes(item.sizeOnDiskBytes),
            subtitleStatusText(subtitleCount = subtitleCount, isSearching = isSearchingSubtitles),
            watchStatusText(watchStatus),
        ).joinToString(DownloadTextSeparator),
        onClick = onPlay,
        onLongClick = onOpenActions,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onSearchSubtitles != null) {
                    SearchSubtitlesButton(
                        isSearching = isSearchingSubtitles,
                        onClick = onSearchSubtitles,
                    )
                }
                MoreActionsButton(onClick = onOpenActions)
            }
        },
    )
}

@Composable
private fun DownloadRow(
    artwork: @Composable () -> Unit,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    footer: @Composable ColumnScope.() -> Unit = {},
    trailing: @Composable () -> Unit = {},
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        artwork()
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s2),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.nuvioTypeScale.bodySm,
                    color = tokens.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            footer()
        }
        trailing()
    }
}

@Composable
private fun TransferButton(
    item: DownloadItem,
    progress: Float,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    IconButton(onClick = onClick) {
        if (item.status == DownloadStatus.Failed) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = stringResource(Res.string.action_retry),
                tint = tokens.colors.danger,
            )
        } else {
            val isDownloading = item.status == DownloadStatus.Downloading
            val trackColor = tokens.colors.borderStrong
            val strokeWidth = NuvioTokens.Space.s2
            val ringColor = if (isDownloading) Color.White else tokens.colors.textMuted
            val ringModifier = Modifier
                .size(NuvioTokens.Space.s32)
                .then(
                    if (isDownloading) {
                        Modifier.gradientMask(MaterialTheme.themePalette.accentBrush())
                    } else {
                        Modifier
                    },
                )
            Box(
                modifier = Modifier
                    .size(NuvioTokens.Space.s32)
                    .drawBehind {
                        val strokePx = strokeWidth.toPx()
                        drawCircle(
                            color = trackColor,
                            radius = (size.minDimension - strokePx) / 2f,
                            style = Stroke(width = strokePx),
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (isDownloading && !item.hasKnownSize) {
                    CircularProgressIndicator(
                        modifier = ringModifier,
                        color = ringColor,
                        strokeWidth = strokeWidth,
                        trackColor = Color.Transparent,
                    )
                } else {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = ringModifier,
                        color = ringColor,
                        strokeWidth = strokeWidth,
                        trackColor = Color.Transparent,
                        gapSize = NuvioTokens.Space.none,
                    )
                }
                Icon(
                    imageVector = if (isDownloading || item.status == DownloadStatus.Queued) {
                        Icons.Rounded.Pause
                    } else {
                        Icons.Rounded.Download
                    },
                    contentDescription = stringResource(
                        if (isDownloading || item.status == DownloadStatus.Queued) {
                            Res.string.compose_action_pause
                        } else {
                            Res.string.action_resume
                        },
                    ),
                    tint = if (item.status == DownloadStatus.Queued) {
                        tokens.colors.textMuted
                    } else {
                        tokens.colors.textPrimary
                    },
                    modifier = Modifier.size(NuvioTokens.Icon.sm),
                )
            }
        }
    }
}

@Composable
private fun SearchSubtitlesButton(
    isSearching: Boolean,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    IconButton(onClick = onClick, enabled = !isSearching) {
        if (isSearching) {
            CircularProgressIndicator(
                modifier = Modifier.size(NuvioTokens.Icon.sm),
                strokeWidth = NuvioTokens.Space.s2,
                color = tokens.colors.textSecondary,
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Subtitles,
                contentDescription = stringResource(Res.string.downloads_search_subtitles),
                tint = tokens.colors.textSecondary,
            )
        }
    }
}

@Composable
internal fun subtitleStatusText(
    subtitleCount: Int?,
    isSearching: Boolean,
): String? = when {
    isSearching -> stringResource(Res.string.downloads_searching_subtitles)
    subtitleCount == null -> null
    subtitleCount > 0 -> pluralStringResource(Res.plurals.downloads_subtitles_count, subtitleCount, subtitleCount)
    else -> stringResource(Res.string.downloads_subtitles_none)
}

@Composable
private fun MoreActionsButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = Icons.Rounded.MoreVert,
            contentDescription = stringResource(Res.string.details_actions_menu_label),
            tint = MaterialTheme.nuvio.colors.textSecondary,
        )
    }
}

@Composable
private fun StatusText(
    text: String,
    color: Color = MaterialTheme.nuvio.colors.textMuted,
    maxLines: Int = 1,
) {
    Text(
        text = text,
        style = MaterialTheme.nuvioTypeScale.bodySm,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun torrentStatusText(stats: P2pDownloadStreamStats?): String =
    if (stats == null || stats.connectedPeers <= 0) {
        stringResource(Res.string.player_torrent_connecting_peers)
    } else {
        stringResource(Res.string.player_torrent_peer_info, stats.connectedSeeds, stats.connectedPeers)
    }

@Composable
private fun activeStatusText(
    item: DownloadItem,
    speedBytesPerSecond: Long?,
    waitingForWifi: Boolean = false,
): String {
    val total = item.totalBytes?.takeIf { it > 0L }
    val transferred = if (total != null) {
        "${formatBytes(item.downloadedBytes)} / ${formatBytes(total)}"
    } else {
        formatBytes(item.downloadedBytes)
    }
    if (item.status == DownloadStatus.Paused) {
        return stringResource(Res.string.downloads_status_paused, transferred)
    }
    if (waitingForWifi && item.status == DownloadStatus.Downloading) {
        val base = stringResource(Res.string.downloads_status_waiting_wifi)
        return if (item.downloadedBytes > 0L || total != null) {
            "$base · $transferred"
        } else {
            base
        }
    }
    val percent = "${(item.progressFraction * 100f).toInt()}%"
    val speed = speedBytesPerSecond?.takeIf { it > 0L }
    if (speed == null) {
        return if (total != null) {
            listOf(percent, transferred).joinToString(DownloadTextSeparator)
        } else {
            stringResource(Res.string.downloads_status_downloading, transferred)
        }
    }
    val speedText = stringResource(Res.string.downloads_speed, formatBytes(speed))
    if (total == null) {
        return listOf(transferred, speedText).joinToString(DownloadTextSeparator)
    }
    val timeLeft = formatTimeLeft((total - item.downloadedBytes).coerceAtLeast(0L) * 1_000L / speed)
    return listOf(percent, speedText, timeLeft).joinToString(DownloadTextSeparator)
}

@Composable
private fun watchStatusText(status: DownloadWatchStatus): String? = when {
    status.isWatched -> stringResource(Res.string.episodes_cd_watched)
    status.remainingMs > 0L -> formatTimeLeft(status.remainingMs)
    status.progress > 0f -> stringResource(
        Res.string.home_continue_watching_watched,
        "${(status.progress * 100f).toInt()}%",
    )
    else -> null
}
