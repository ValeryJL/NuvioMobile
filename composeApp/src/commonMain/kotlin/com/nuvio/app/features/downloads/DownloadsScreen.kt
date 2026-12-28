package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_delete
import nuvio.composeapp.generated.resources.action_delete_confirm_message
import nuvio.composeapp.generated.resources.compose_settings_root_downloads_title
import nuvio.composeapp.generated.resources.downloads_battery_banner_action
import nuvio.composeapp.generated.resources.downloads_battery_banner_message
import nuvio.composeapp.generated.resources.downloads_battery_banner_title
import nuvio.composeapp.generated.resources.downloads_delete_message
import nuvio.composeapp.generated.resources.downloads_delete_title
import nuvio.composeapp.generated.resources.downloads_empty_message
import nuvio.composeapp.generated.resources.downloads_empty_title
import nuvio.composeapp.generated.resources.downloads_episodes
import nuvio.composeapp.generated.resources.downloads_open_directory
import nuvio.composeapp.generated.resources.downloads_open_directory_failed
import nuvio.composeapp.generated.resources.downloads_pause_all
import nuvio.composeapp.generated.resources.downloads_resume_all
import nuvio.composeapp.generated.resources.downloads_search_show_subtitles
import nuvio.composeapp.generated.resources.downloads_section_active
import nuvio.composeapp.generated.resources.downloads_section_downloaded
import nuvio.composeapp.generated.resources.downloads_show_downloads
import nuvio.composeapp.generated.resources.downloads_subtitles_search_added
import nuvio.composeapp.generated.resources.downloads_subtitles_search_already_saved
import nuvio.composeapp.generated.resources.downloads_subtitles_search_empty
import nuvio.composeapp.generated.resources.downloads_subtitles_search_failed
import nuvio.composeapp.generated.resources.downloads_subtitles_show_search_added
import nuvio.composeapp.generated.resources.downloads_subtitles_show_search_none
import nuvio.composeapp.generated.resources.downloads_titles
import nuvio.composeapp.generated.resources.downloads_watched_count
import nuvio.composeapp.generated.resources.episodes_season
import nuvio.composeapp.generated.resources.episodes_specials
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    onOpenDownload: (DownloadItem) -> Unit,
    onOpenDetails: (DownloadItem) -> Unit,
    initialShowId: String? = null,
    onNavigateToShow: ((showId: String, title: String) -> Unit)? = null,
    onBackFromShow: (() -> Unit)? = null,
) {
    val uiState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val wifiOnly by remember {
        DownloadsSettingsRepository.ensureLoaded()
        DownloadsSettingsRepository.wifiOnly
    }.collectAsStateWithLifecycle()
    val watchProgressState by remember {
        WatchProgressRepository.ensureLoaded()
        WatchProgressRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchedState by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    LaunchedEffect(uiState.completedItems.size) {
        DownloadsRepository.markCompletedSeen()
    }
    LaunchedEffect(Unit) {
        DownloadsRepository.requestActiveReconciliation()
    }
    var needsBatteryExemption by remember {
        mutableStateOf(DownloadPowerPlatform.needsBatteryOptimizationExemption())
    }
    var isUnmeteredNetwork by remember {
        mutableStateOf(DownloadPowerPlatform.isUnmeteredNetworkAvailable())
    }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    LaunchedEffect(lifecycleState) {
        if (lifecycleState == Lifecycle.State.RESUMED) {
            needsBatteryExemption = DownloadPowerPlatform.needsBatteryOptimizationExemption()
            isUnmeteredNetwork = DownloadPowerPlatform.isUnmeteredNetworkAvailable()
        }
    }
    val hasPendingTransfers = uiState.items.any {
        it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued
    }
    LaunchedEffect(wifiOnly, hasPendingTransfers) {
        isUnmeteredNetwork = DownloadPowerPlatform.isUnmeteredNetworkAvailable()
        if (!wifiOnly || !hasPendingTransfers) return@LaunchedEffect
        while (true) {
            delay(3_000L)
            isUnmeteredNetwork = DownloadPowerPlatform.isUnmeteredNetworkAvailable()
        }
    }
    val waitingForWifi = wifiOnly && !isUnmeteredNetwork

    val subtitleRevision by DownloadSubtitles.revision.collectAsStateWithLifecycle()
    val subtitleSearchingIds by DownloadsRepository.subtitleSearchingIds.collectAsStateWithLifecycle()
    val subtitleScope = rememberCoroutineScope()
    val subtitleCountById = remember(uiState.items, subtitleRevision) {
        uiState.items
            .asSequence()
            .filter { it.status == DownloadStatus.Completed }
            .associate { item -> item.id to DownloadSubtitles.summary(item.localFileUri).trackCount }
    }
    var selectedShowId by rememberSaveable(initialShowId) { mutableStateOf(initialShowId) }
    var actionsItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteItemId by rememberSaveable { mutableStateOf<String?>(null) }
    val speeds = rememberDownloadSpeeds(uiState.items)
    val watchStatusOf = remember(watchProgressState, watchedState) {
        { item: DownloadItem -> item.watchStatus(watchProgressState) }
    }
    val openDownloadsDirectoryFailedText = stringResource(Res.string.downloads_open_directory_failed)
    val selectedShowTitle = remember(selectedShowId, uiState.items) {
        selectedShowId?.let { showId ->
            uiState.items.firstOrNull { it.isEpisode && it.parentMetaId == showId }?.title
        }
    }
    val onOpenActions: (DownloadItem) -> Unit = { actionsItemId = it.id }
    val onSearchSubtitlesForItem: (DownloadItem) -> Unit = { target ->
        if (target.id !in subtitleSearchingIds) {
            subtitleScope.launch {
                val result = DownloadsRepository.fetchSubtitlesForDownload(target.id) ?: return@launch
                val message = when {
                    result.addedCount > 0 -> getString(Res.string.downloads_subtitles_search_added, result.addedCount, result.totalCount)
                    result.hadErrors && result.totalCount == 0 -> getString(Res.string.downloads_subtitles_search_failed)
                    result.totalCount > 0 -> getString(Res.string.downloads_subtitles_search_already_saved, result.totalCount)
                    else -> getString(Res.string.downloads_subtitles_search_empty)
                }
                NuvioToastController.show(message)
            }
        }
    }
    val selectedShowCompletedEpisodes = remember(selectedShowId, uiState.items) {
        selectedShowId?.let { showId ->
            uiState.items.filter { it.isEpisode && it.parentMetaId == showId && it.status == DownloadStatus.Completed }
        }.orEmpty()
    }
    val isSearchingShowSubtitles = selectedShowCompletedEpisodes.any { it.id in subtitleSearchingIds }

    PlatformBackHandler(enabled = selectedShowId != null && onBackFromShow == null) {
        selectedShowId = null
    }

    NuvioScreen {
        stickyHeader {
            NuvioScreenHeader(
                title = if (selectedShowId == null) {
                    stringResource(Res.string.compose_settings_root_downloads_title)
                } else {
                    selectedShowTitle ?: stringResource(Res.string.downloads_show_downloads)
                },
                onBack = {
                    if (selectedShowId != null) {
                        onBackFromShow?.invoke() ?: run { selectedShowId = null }
                    } else {
                        onBack()
                    }
                },
                actions = {
                    val activeShowId = selectedShowId
                    if (activeShowId != null && selectedShowCompletedEpisodes.isNotEmpty()) {
                        IconButton(
                            enabled = !isSearchingShowSubtitles,
                            onClick = {
                                subtitleScope.launch {
                                    val result = DownloadsRepository.fetchSubtitlesForShow(activeShowId)
                                    val message = when {
                                        result.addedSubtitles > 0 -> getString(
                                            Res.string.downloads_subtitles_show_search_added,
                                            result.addedSubtitles,
                                            result.updatedEpisodes,
                                        )
                                        result.hadErrors -> getString(Res.string.downloads_subtitles_search_failed)
                                        else -> getString(Res.string.downloads_subtitles_show_search_none)
                                    }
                                    NuvioToastController.show(message)
                                }
                            },
                        ) {
                            if (isSearchingShowSubtitles) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(NuvioTokens.Icon.sm),
                                    strokeWidth = NuvioTokens.Space.s2,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Subtitles,
                                    contentDescription = stringResource(Res.string.downloads_search_show_subtitles),
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            if (!DownloadsPlatformDownloader.openDownloadsDirectory()) {
                                NuvioToastController.show(openDownloadsDirectoryFailedText)
                            }
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = stringResource(Res.string.downloads_open_directory),
                        )
                    }
                },
            )
        }

        val showId = selectedShowId
        if (showId == null) {
            downloadsRootContent(
                items = uiState.items,
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                waitingForWifi = waitingForWifi,
                needsBatteryExemption = needsBatteryExemption,
                onRequestBatteryExemption = {
                    if (DownloadPowerPlatform.requestBatteryExemption()) {
                        needsBatteryExemption = DownloadPowerPlatform.needsBatteryOptimizationExemption()
                    }
                },
                onPlay = onOpenDownload,
                onOpenShow = { item ->
                    onNavigateToShow?.invoke(item.parentMetaId, item.title) ?: run { selectedShowId = item.parentMetaId }
                },
                onOpenActions = onOpenActions,
                subtitleCountById = subtitleCountById,
                subtitleSearchingIds = subtitleSearchingIds,
                onSearchSubtitles = onSearchSubtitlesForItem,
            )
        } else {
            downloadsShowContent(
                episodes = uiState.items
                    .filter { it.isEpisode && it.parentMetaId == showId }
                    .sortedForSeriesDownloads(),
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                waitingForWifi = waitingForWifi,
                onPlay = onOpenDownload,
                onOpenActions = onOpenActions,
                subtitleCountById = subtitleCountById,
                subtitleSearchingIds = subtitleSearchingIds,
                onSearchSubtitles = onSearchSubtitlesForItem,
            )
        }
    }

    val actionsItem = actionsItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    DownloadActionSheet(
        item = actionsItem,
        watchStatus = actionsItem?.let(watchStatusOf) ?: DownloadWatchStatus(),
        subtitleCount = actionsItem?.takeIf { it.status == DownloadStatus.Completed }?.let { subtitleCountById[it.id] },
        isSearchingSubtitles = actionsItem?.id in subtitleSearchingIds,
        onSearchSubtitles = actionsItem?.takeIf { it.status == DownloadStatus.Completed }?.let { completed ->
            { onSearchSubtitlesForItem(completed) }
        },
        onDismiss = { actionsItemId = null },
        onPlay = { actionsItem?.let(onOpenDownload) },
        onToggleTransfer = { actionsItem?.toggleTransfer() },
        onRestartBackground = actionsItem?.takeIf { it.status == DownloadStatus.Downloading }?.let { activeItem ->
            { DownloadsRepository.restartDownload(activeItem.id) }
        },
        onStartNow = actionsItem?.takeIf { it.status == DownloadStatus.Queued }?.let { queuedItem ->
            { DownloadsRepository.startQueuedDownloadNow(queuedItem.id) }
        },
        onOpenDetails = { actionsItem?.let(onOpenDetails) },
        onDelete = { deleteItemId = actionsItem?.id },
    )

    val deleteItem = deleteItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    if (deleteItem != null) {
        DeleteDownloadDialog(
            item = deleteItem,
            onConfirm = {
                DownloadsRepository.cancelDownload(deleteItem.id)
                deleteItemId = null
            },
            onDismiss = { deleteItemId = null },
        )
    }
}

@Composable
private fun DownloadsBatteryExemptionCard(
    onRequestBatteryExemption: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    NuvioSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
        ) {
            Text(
                text = stringResource(Res.string.downloads_battery_banner_title),
                style = MaterialTheme.typography.titleMedium,
                color = tokens.colors.textPrimary,
            )
            Text(
                text = stringResource(Res.string.downloads_battery_banner_message),
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textMuted,
            )
            NuvioPrimaryButton(
                text = stringResource(Res.string.downloads_battery_banner_action),
                onClick = onRequestBatteryExemption,
            )
        }
    }
}

private fun LazyListScope.downloadsRootContent(
    items: List<DownloadItem>,
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    waitingForWifi: Boolean,
    needsBatteryExemption: Boolean,
    onRequestBatteryExemption: () -> Unit,
    onPlay: (DownloadItem) -> Unit,
    onOpenShow: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
    subtitleCountById: Map<String, Int>,
    subtitleSearchingIds: Set<String>,
    onSearchSubtitles: (DownloadItem) -> Unit,
) {
    if (needsBatteryExemption) {
        item(key = "battery-optimization-banner") {
            DownloadsBatteryExemptionCard(onRequestBatteryExemption = onRequestBatteryExemption)
        }
    }
    if (items.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(
                title = stringResource(Res.string.downloads_empty_title),
                message = stringResource(Res.string.downloads_empty_message),
            )
        }
        return
    }

    val presentation = items.toDownloadsRootPresentation()

    item(key = "summary") {
        val titleCount = items.distinctBy { it.parentMetaId }.size
        SummaryText(
            listOf(
                pluralStringResource(Res.plurals.downloads_titles, titleCount, titleCount),
                formatBytes(items.sumOf { it.sizeOnDiskBytes }),
            ),
        )
    }

    val onBulkAction: () -> Unit = {
        if (presentation.hasDownloadingOrQueued) {
            DownloadsRepository.pauseActiveDownloads()
        } else {
            DownloadsRepository.resumePausedDownloads()
        }
    }

    if (presentation.activeMovies.isNotEmpty()) {
        item(key = "active_header") {
            SectionHeader(
                title = stringResource(Res.string.downloads_section_active),
                actionText = presentation.bulkActionLabel(),
                onAction = onBulkAction,
            )
        }
        items(items = presentation.activeMovies, key = { it.id }) { item ->
            ActiveDownloadRow(
                item = item,
                speedBytesPerSecond = speeds[item.id],
                inShowPage = false,
                waitingForWifi = waitingForWifi,
                onToggle = item::toggleTransfer,
                onOpenActions = { onOpenActions(item) },
            )
        }
    }

    if (presentation.entries.isNotEmpty()) {
        val hasCompletedEntries = presentation.entries.any {
            it is DownloadsRootEntry.Movie || (it is DownloadsRootEntry.Show && it.completedCount > 0)
        }
        item(key = "downloaded_header") {
            SectionHeader(
                title = stringResource(
                    if (hasCompletedEntries) {
                        Res.string.downloads_section_downloaded
                    } else {
                        Res.string.downloads_section_active
                    },
                ),
                actionText = if (presentation.activeMovies.isEmpty()) presentation.bulkActionLabel() else null,
                onAction = onBulkAction,
            )
        }
        items(items = presentation.entries, key = { it.key }) { entry ->
            when (entry) {
                is DownloadsRootEntry.Movie -> DownloadedMovieRow(
                    item = entry.item,
                    watchStatus = watchStatusOf(entry.item),
                    subtitleCount = subtitleCountById[entry.item.id],
                    isSearchingSubtitles = entry.item.id in subtitleSearchingIds,
                    onSearchSubtitles = { onSearchSubtitles(entry.item) },
                    onPlay = { onPlay(entry.item) },
                    onOpenActions = { onOpenActions(entry.item) },
                )
                is DownloadsRootEntry.Show -> {
                    val showSpeedBytesPerSecond = entry.episodes
                        .asSequence()
                        .filter { it.status == DownloadStatus.Downloading }
                        .mapNotNull { speeds[it.id]?.takeIf { speed -> speed > 0L } }
                        .sum()
                        .takeIf { it > 0L }
                    DownloadedShowRow(
                        entry = entry,
                        sizeBytes = entry.episodes.sumOf { it.sizeOnDiskBytes },
                        speedBytesPerSecond = showSpeedBytesPerSecond,
                        waitingForWifi = waitingForWifi,
                        onOpen = { onOpenShow(entry.cover) },
                    )
                }
            }
        }
    }
}

private fun LazyListScope.downloadsShowContent(
    episodes: List<DownloadItem>,
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    waitingForWifi: Boolean,
    onPlay: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
    subtitleCountById: Map<String, Int>,
    subtitleSearchingIds: Set<String>,
    onSearchSubtitles: (DownloadItem) -> Unit,
) {
    if (episodes.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(title = stringResource(Res.string.downloads_empty_title))
        }
        return
    }

    item(key = "summary") {
        val watchedCount = episodes.count { watchStatusOf(it).isWatched }
        SummaryText(
            listOfNotNull(
                pluralStringResource(Res.plurals.downloads_episodes, episodes.size, episodes.size),
                formatBytes(episodes.sumOf { it.sizeOnDiskBytes }),
                stringResource(Res.string.downloads_watched_count, watchedCount).takeIf { watchedCount > 0 },
            ),
        )
    }

    episodes
        .groupBy { it.seasonNumber ?: 0 }
        .toList()
        .sortedBy { (season, _) -> season }
        .forEach { (season, seasonEpisodes) ->
            item(key = "season_$season") {
                SectionHeader(
                    title = if (season == 0) {
                        stringResource(Res.string.episodes_specials)
                    } else {
                        stringResource(Res.string.episodes_season, season)
                    },
                    detail = listOf(
                        pluralStringResource(Res.plurals.downloads_episodes, seasonEpisodes.size, seasonEpisodes.size),
                        formatBytes(seasonEpisodes.sumOf { it.sizeOnDiskBytes }),
                    ).joinToString(DownloadTextSeparator),
                )
            }
            items(items = seasonEpisodes, key = { it.id }) { item ->
                if (item.status == DownloadStatus.Completed) {
                    DownloadedEpisodeRow(
                        item = item,
                        watchStatus = watchStatusOf(item),
                        subtitleCount = subtitleCountById[item.id],
                        isSearchingSubtitles = item.id in subtitleSearchingIds,
                        onSearchSubtitles = { onSearchSubtitles(item) },
                        onPlay = { onPlay(item) },
                        onOpenActions = { onOpenActions(item) },
                    )
                } else {
                    ActiveDownloadRow(
                        item = item,
                        speedBytesPerSecond = speeds[item.id],
                        inShowPage = true,
                        waitingForWifi = waitingForWifi,
                        onToggle = item::toggleTransfer,
                        onOpenActions = { onOpenActions(item) },
                    )
                }
            }
        }
}

@Composable
private fun SummaryText(parts: List<String>) {
    Text(
        text = parts.joinToString(DownloadTextSeparator),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.nuvio.colors.textSecondary,
    )
}

@Composable
private fun SectionHeader(
    title: String,
    detail: String? = null,
    actionText: String? = null,
    onAction: () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTokens.Space.s8),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NuvioSectionLabel(text = title)
        when {
            actionText != null -> NuvioActionLabel(text = actionText, onClick = onAction)
            detail != null -> Text(
                text = detail,
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = MaterialTheme.nuvio.colors.textMuted,
            )
        }
    }
}

@Composable
private fun DownloadsEmptyState(
    title: String,
    message: String? = null,
) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTokens.Space.s24, vertical = NuvioTokens.Space.s64),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
    ) {
        Box(
            modifier = Modifier
                .padding(bottom = NuvioTokens.Space.s8)
                .size(NuvioTokens.Space.s64)
                .clip(tokens.shapes.avatar)
                .background(tokens.colors.surfaceCard),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null,
                tint = tokens.colors.textMuted,
                modifier = Modifier.size(NuvioTokens.Icon.xl),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = tokens.colors.textPrimary,
            textAlign = TextAlign.Center,
        )
        if (message != null) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DeleteDownloadDialog(
    item: DownloadItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val name = listOfNotNull(item.title, item.episodeCode()).joinToString(" ")
    val sizeBytes = item.sizeOnDiskBytes
    NuvioStatusModal(
        title = stringResource(Res.string.downloads_delete_title, name),
        message = if (sizeBytes > 0L) {
            stringResource(Res.string.downloads_delete_message, formatBytes(sizeBytes))
        } else {
            stringResource(Res.string.action_delete_confirm_message)
        },
        isVisible = true,
        destructive = true,
        confirmText = stringResource(Res.string.action_delete),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
private fun DownloadsRootPresentation.bulkActionLabel(): String? = when {
    allActiveCount < 2 -> null
    hasDownloadingOrQueued -> stringResource(Res.string.downloads_pause_all)
    hasPaused -> stringResource(Res.string.downloads_resume_all)
    else -> null
}

private fun DownloadItem.toggleTransfer() {
    when (status) {
        DownloadStatus.Downloading, DownloadStatus.Queued -> DownloadsRepository.pauseDownload(id)
        DownloadStatus.Paused -> DownloadsRepository.resumeDownload(id)
        DownloadStatus.Failed -> DownloadsRepository.retryDownload(id)
        DownloadStatus.Completed -> Unit
    }
}
