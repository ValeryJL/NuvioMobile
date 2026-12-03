package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.watching.domain.WatchingContentRef

internal fun buildOfflineDownloadedMetaDetails(
    content: WatchingContentRef,
    downloads: List<DownloadItem>,
): MetaDetails? {
    val normalizedContentId = content.id.trim()
    if (normalizedContentId.isEmpty()) return null

    val episodes = downloads
        .asSequence()
        .filter { item ->
            item.isPlayable &&
                item.isEpisode &&
                item.parentMetaId.trim().equals(normalizedContentId, ignoreCase = true)
        }
        .sortedWith(
            compareBy<DownloadItem>(
                { it.seasonNumber ?: Int.MAX_VALUE },
                { it.episodeNumber ?: Int.MAX_VALUE },
                { it.updatedAtEpochMs },
            ),
        )
        .distinctBy { item -> (item.seasonNumber ?: 0) to (item.episodeNumber ?: 0) }
        .toList()

    if (episodes.isEmpty()) return null

    val representative = episodes.firstOrNull { !it.poster.isNullOrBlank() || !it.background.isNullOrBlank() }
        ?: episodes.first()
    val resolvedTitle = episodes.firstNotNullOfOrNull { item ->
        item.title.trim().takeIf { it.isNotEmpty() }
    } ?: normalizedContentId

    return MetaDetails(
        id = representative.parentMetaId.trim().ifEmpty { normalizedContentId },
        type = representative.parentMetaType.trim().ifEmpty { content.type },
        name = resolvedTitle,
        poster = episodes.firstNotNullOfOrNull { it.poster?.takeIf(String::isNotBlank) },
        background = episodes.firstNotNullOfOrNull { it.background?.takeIf(String::isNotBlank) },
        logo = episodes.firstNotNullOfOrNull { it.logo?.takeIf(String::isNotBlank) },
        videos = episodes.map { item ->
            val season = item.seasonNumber
            val episode = item.episodeNumber
            MetaVideo(
                id = item.videoId.trim().ifEmpty {
                    buildPlaybackVideoId(
                        parentMetaId = normalizedContentId,
                        seasonNumber = season,
                        episodeNumber = episode,
                    )
                },
                title = item.episodeTitle?.trim()?.takeIf { it.isNotEmpty() }
                    ?: if (episode != null) "Episode $episode" else item.title,
                available = true,
                thumbnail = item.episodeThumbnail?.takeIf(String::isNotBlank),
                season = season,
                episode = episode,
            )
        },
    )
}
