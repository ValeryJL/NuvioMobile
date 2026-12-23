package com.nuvio.app

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.details.MetaDetailsScreen
import com.nuvio.app.features.details.MetaPerson
import com.nuvio.app.features.details.PersonDetailScreen
import com.nuvio.app.features.details.TmdbEntityBrowseScreen
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.tmdb.TmdbEntityKind
import com.nuvio.app.features.tmdb.TmdbMetadataService
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.navigation.DetailRoute
import com.nuvio.app.navigation.EntityBrowseRoute
import com.nuvio.app.navigation.NuvioNavigator
import com.nuvio.app.navigation.PersonDetailRoute
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.person_load_failed
import nuvio.composeapp.generated.resources.person_role_creator
import nuvio.composeapp.generated.resources.person_role_director
import nuvio.composeapp.generated.resources.person_role_writer
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

internal typealias ContentPlayAction = (
    type: String,
    videoId: String,
    parentMetaId: String,
    parentMetaType: String,
    title: String,
    logo: String?,
    poster: String?,
    background: String?,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    episodeThumbnail: String?,
    pauseDescription: String?,
    resumePositionMs: Long?,
) -> Unit

@Composable
internal fun rememberOpenMeta(navController: NuvioNavigator): (MetaPreview) -> Unit {
    val scope = rememberCoroutineScope()
    return { preview ->
        scope.launch { navController.openMeta(preview) }
    }
}

internal suspend fun NuvioNavigator.openMeta(
    preview: MetaPreview,
    tmdbToImdb: suspend (tmdbId: Int, mediaType: String) -> String? = { tmdbId, mediaType ->
        TmdbService.tmdbToImdb(tmdbId = tmdbId, mediaType = mediaType)
    },
) {
    if (isShowingDetailFor(preview)) return
    val resolvedId = if (preview.id.startsWith("tmdb:")) {
        preview.id.removePrefix("tmdb:").toIntOrNull()
            ?.let { tmdbToImdb(it, preview.type) }
            ?: preview.id
    } else {
        preview.id
    }
    openPreview(preview.copy(id = resolvedId))
}

internal fun shouldPreferCrewForPerson(
    person: MetaPerson,
    directorRole: String,
    writerRole: String,
    creatorRole: String,
): Boolean {
    if (TmdbMetadataService.shouldPreferCrewCredits(person.knownForDepartment)) return true
    val role = person.role ?: return false
    return role.equals("Director", ignoreCase = true) ||
        role.equals(directorRole, ignoreCase = true) ||
        role.equals("Writer", ignoreCase = true) ||
        role.equals(writerRole, ignoreCase = true) ||
        role.equals("Creator", ignoreCase = true) ||
        role.equals(creatorRole, ignoreCase = true)
}

@Composable
internal fun rememberOpenPerson(navController: NuvioNavigator): (MetaPerson, String?) -> Unit {
    val scope = rememberCoroutineScope()
    var lookupJob by remember { mutableStateOf<Job?>(null) }
    val directorRole = stringResource(Res.string.person_role_director)
    val writerRole = stringResource(Res.string.person_role_writer)
    val creatorRole = stringResource(Res.string.person_role_creator)
    return { person, avatarTransitionKey ->
        val tmdbId = person.tmdbId
        if (tmdbId != null && tmdbId > 0) {
            lookupJob?.cancel()
            navController.navigate(
                PersonDetailRoute(
                    personId = tmdbId,
                    personName = person.name,
                    personPhoto = person.photo,
                    castAvatarTransitionKey = avatarTransitionKey,
                    preferCrew = shouldPreferCrewForPerson(
                        person = person,
                        directorRole = directorRole,
                        writerRole = writerRole,
                        creatorRole = creatorRole,
                    ),
                ),
            )
        } else if (person.name.isNotBlank() && TmdbMetadataService.isPersonLookupAvailable()) {
            lookupJob?.cancel()
            lookupJob = scope.launch {
                val resolved = TmdbMetadataService.resolvePersonByName(person.name)
                val resolvedId = resolved?.tmdbId
                if (resolved != null && resolvedId != null && resolvedId > 0) {
                    navController.navigate(
                        PersonDetailRoute(
                            personId = resolvedId,
                            personName = resolved.name,
                            personPhoto = person.photo ?: resolved.photo,
                            castAvatarTransitionKey = null,
                            preferCrew = shouldPreferCrewForPerson(
                                person = person,
                                directorRole = directorRole,
                                writerRole = writerRole,
                                creatorRole = creatorRole,
                            ) || shouldPreferCrewForPerson(
                                person = resolved,
                                directorRole = directorRole,
                                writerRole = writerRole,
                                creatorRole = creatorRole,
                            ),
                        ),
                    )
                } else {
                    NuvioToastController.show(getString(Res.string.person_load_failed, person.name))
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun DetailsDestination(
    route: DetailRoute,
    navController: NuvioNavigator,
    onPlay: ContentPlayAction,
    onPlayManually: ContentPlayAction,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    val onBack = rememberGuardedPopBackStack(navController, route)
    val onOpenMeta = rememberOpenMeta(navController)
    val onOpenPerson = rememberOpenPerson(navController)
    MetaDetailsScreen(
        type = route.type,
        id = route.id,
        episodeFocus = route.episodeFocus,
        onBack = onBack,
        onPlay = onPlay,
        onPlayManually = onPlayManually,
        onOpenMeta = onOpenMeta,
        onCastClick = onOpenPerson,
        onCompanyClick = { company, entityKind ->
            val tmdbId = company.tmdbId
            if (tmdbId != null && tmdbId > 0) {
                navController.navigate(
                    EntityBrowseRoute(
                        entityKind = entityKind,
                        entityId = tmdbId,
                        entityName = company.name,
                        sourceType = route.type,
                    ),
                )
            }
        },
        sharedTransitionScope = sharedTransitionScope,
        animatedVisibilityScope = animatedVisibilityScope,
        modifier = Modifier.fillMaxSize(),
    )
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun PersonDestination(
    route: PersonDetailRoute,
    navController: NuvioNavigator,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    val onBack = rememberGuardedPopBackStack(navController, route)
    PersonDetailScreen(
        personId = route.personId,
        personName = route.personName,
        initialProfilePhoto = route.personPhoto,
        avatarTransitionKey = route.castAvatarTransitionKey,
        preferCrew = route.preferCrew,
        onBack = onBack,
        onOpenMeta = rememberOpenMeta(navController),
        sharedTransitionScope = sharedTransitionScope,
        animatedVisibilityScope = animatedVisibilityScope,
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
internal fun EntityDestination(
    route: EntityBrowseRoute,
    navController: NuvioNavigator,
) {
    val onBack = rememberGuardedPopBackStack(navController, route)
    TmdbEntityBrowseScreen(
        entityKind = TmdbEntityKind.fromRouteValue(route.entityKind),
        entityId = route.entityId,
        entityName = route.entityName,
        sourceType = route.sourceType,
        onBack = onBack,
        onOpenMeta = rememberOpenMeta(navController),
        modifier = Modifier.fillMaxSize(),
    )
}
