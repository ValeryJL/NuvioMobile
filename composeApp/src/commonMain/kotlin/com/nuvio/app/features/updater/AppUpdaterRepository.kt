package com.nuvio.app.features.updater

import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.updates_github_api_error
import org.jetbrains.compose.resources.getString

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String? = null,
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val htmlUrl: String? = null,
    val assets: List<GitHubAssetDto> = emptyList(),
)

@Serializable
internal data class GitHubAssetDto(
    val name: String,
    @SerialName("browser_download_url") val browserDownloadUrl: String,
    val size: Long? = null,
    @SerialName("content_type") val contentType: String? = null,
)

internal class NoChannelReleaseException : IllegalStateException()

internal object AppUpdaterRepository {
    private const val REPO_OWNER = "ValeryJL"
    private const val REPO_NAME = "NuvioMobile"
    private const val USER_AGENT = "NuvioMobile"
    private const val MAX_WEB_CANDIDATES_TO_INSPECT = 5

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun getLatestChannelUpdate(channel: UpdateChannel): Result<AppUpdate> = runCatching {
        val supportedAbis = AppUpdaterPlatform.getSupportedAbis()
        val webUpdate = try {
            fetchLatestFromGitHubWeb(channel = channel, supportedAbis = supportedAbis)
        } catch (error: CancellationException) {
            throw error
        } catch (error: NoChannelReleaseException) {
            throw error
        } catch (_: Throwable) {
            null
        }
        webUpdate ?: fetchLatestFromGitHubApi(channel = channel, supportedAbis = supportedAbis)
    }

    private suspend fun fetchLatestFromGitHubWeb(
        channel: UpdateChannel,
        supportedAbis: List<String>,
    ): AppUpdate {
        return when (channel) {
            UpdateChannel.STABLE -> fetchStableFromGitHubWeb(supportedAbis)
            UpdateChannel.BETA -> fetchFeedFromGitHubWeb(channel = channel, supportedAbis = supportedAbis)
        }
    }

    private suspend fun fetchStableFromGitHubWeb(supportedAbis: List<String>): AppUpdate {
        val redirectResponse = httpRequestRaw(
            method = "GET",
            url = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest",
            headers = mapOf("User-Agent" to USER_AGENT),
            body = "",
            followRedirects = false,
        )
        currentCoroutineContext().ensureActive()
        if (redirectResponse.status == 404) throw NoChannelReleaseException()
        if (redirectResponse.status !in 300..399) {
            error("GitHub web latest redirect HTTP ${redirectResponse.status}")
        }
        val location = redirectResponse.headers.entries
            .firstOrNull { (name, _) -> name.equals("location", ignoreCase = true) }
            ?.value
        val tag = extractTagFromLatestRedirectLocation(location) ?: throw NoChannelReleaseException()
        val encodedTag = percentEncodePathSegment(tag)

        val assetsResponse = httpRequestRaw(
            method = "GET",
            url = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/expanded_assets/$encodedTag",
            headers = mapOf("User-Agent" to USER_AGENT),
            body = "",
        )
        currentCoroutineContext().ensureActive()
        if (assetsResponse.status == 404) throw NoChannelReleaseException()
        if (assetsResponse.status !in 200..299) {
            error("GitHub web expanded assets HTTP ${assetsResponse.status}")
        }
        val assets = parseGitHubExpandedAssetsHtml(assetsResponse.body)
        val asset = chooseBestApkAsset(assets, supportedAbis) ?: throw NoChannelReleaseException()

        val atomEntry = runCatching { fetchGitHubAtomReleases() }
            .getOrNull()
            ?.firstOrNull { entry -> entry.tagName.equals(tag, ignoreCase = true) }
        val candidateDto = GitHubReleaseDto(
            tagName = tag,
            name = atomEntry?.name ?: tag,
            body = atomEntry?.body.orEmpty(),
            draft = false,
            prerelease = false,
            htmlUrl = atomEntry?.htmlUrl ?: "https://github.com/$REPO_OWNER/$REPO_NAME/releases/tag/$encodedTag",
            assets = assets,
        )
        val eligible = ReleaseSelector.eligibleReleases(listOf(candidateDto), UpdateChannel.STABLE)
            .firstOrNull()
            ?: throw NoChannelReleaseException()

        return buildAppUpdate(release = eligible, asset = asset)
    }

    private suspend fun fetchFeedFromGitHubWeb(
        channel: UpdateChannel,
        supportedAbis: List<String>,
    ): AppUpdate {
        val atomReleases = fetchGitHubAtomReleases()
        val candidates = ReleaseSelector.eligibleReleases(atomReleases, channel)
        if (candidates.isEmpty()) throw NoChannelReleaseException()

        var assetFetchFailureStatus: Int? = null
        for (release in candidates.take(MAX_WEB_CANDIDATES_TO_INSPECT)) {
            val tag = release.tagName?.takeIf(String::isNotBlank) ?: continue
            val encodedTag = percentEncodePathSegment(tag)
            val assetsResponse = httpRequestRaw(
                method = "GET",
                url = "https://github.com/$REPO_OWNER/$REPO_NAME/releases/expanded_assets/$encodedTag",
                headers = mapOf("User-Agent" to USER_AGENT),
                body = "",
            )
            currentCoroutineContext().ensureActive()
            if (assetsResponse.status !in 200..299) {
                assetFetchFailureStatus = assetsResponse.status
                continue
            }
            val assets = parseGitHubExpandedAssetsHtml(assetsResponse.body)
            val asset = chooseBestApkAsset(assets, supportedAbis) ?: continue
            return buildAppUpdate(
                release = release.copy(
                    htmlUrl = release.htmlUrl ?: "https://github.com/$REPO_OWNER/$REPO_NAME/releases/tag/$encodedTag",
                    assets = assets,
                ),
                asset = asset,
            )
        }

        if (assetFetchFailureStatus != null) {
            error("GitHub web expanded assets HTTP $assetFetchFailureStatus")
        }
        throw NoChannelReleaseException()
    }

    private suspend fun fetchGitHubAtomReleases(): List<GitHubReleaseDto> {
        val atomResponse = httpRequestRaw(
            method = "GET",
            url = "https://github.com/$REPO_OWNER/$REPO_NAME/releases.atom",
            headers = mapOf(
                "Accept" to "application/atom+xml, application/xml, text/xml",
                "User-Agent" to USER_AGENT,
            ),
            body = "",
        )
        currentCoroutineContext().ensureActive()
        if (atomResponse.status == 404) throw NoChannelReleaseException()
        if (atomResponse.status !in 200..299) {
            error("GitHub web releases feed HTTP ${atomResponse.status}")
        }
        if ("<feed" !in atomResponse.body.lowercase()) {
            error("Unexpected GitHub releases feed response")
        }
        return parseGitHubReleasesAtom(atomResponse.body)
    }

    private suspend fun fetchLatestFromGitHubApi(
        channel: UpdateChannel,
        supportedAbis: List<String>,
    ): AppUpdate {
        val response = httpRequestRaw(
            method = "GET",
            url = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/${releasePath(channel)}",
            headers = mapOf(
                "Accept" to "application/vnd.github+json",
                "User-Agent" to USER_AGENT,
            ),
            body = "",
        )
        currentCoroutineContext().ensureActive()
        if (response.status == 404) throw NoChannelReleaseException()
        if (response.status !in 200..299) {
            error(getString(Res.string.updates_github_api_error, response.status))
        }
        return selectUpdate(response.body, channel, supportedAbis)
            ?: throw NoChannelReleaseException()
    }

    private fun buildAppUpdate(
        release: GitHubReleaseDto,
        asset: GitHubAssetDto,
    ): AppUpdate {
        val tag = release.tagName?.takeIf { VersionUtils.parse(it) != null }
            ?: release.name.orEmpty()
        return AppUpdate(
            tag = tag,
            title = release.name?.takeIf { it.isNotBlank() } ?: tag,
            notes = release.body.orEmpty(),
            releaseUrl = release.htmlUrl,
            assetName = asset.name,
            assetUrl = asset.browserDownloadUrl,
            assetSizeBytes = asset.size,
        )
    }

    internal fun releasePath(channel: UpdateChannel): String = when (channel) {
        UpdateChannel.STABLE -> "releases/latest"
        UpdateChannel.BETA -> "releases?per_page=100"
    }

    internal fun selectUpdate(
        responseBody: String,
        channel: UpdateChannel,
        supportedAbis: List<String>,
    ): AppUpdate? {
        val releases = when (channel) {
            UpdateChannel.STABLE -> listOf(json.decodeFromString<GitHubReleaseDto>(responseBody))
            UpdateChannel.BETA -> json.decodeFromString<List<GitHubReleaseDto>>(responseBody)
        }
        return ReleaseSelector.eligibleReleases(releases, channel).firstNotNullOfOrNull { release ->
            val asset = chooseBestApkAsset(release.assets, supportedAbis) ?: return@firstNotNullOfOrNull null
            val tag = release.tagName?.takeIf { VersionUtils.parse(it) != null }
                ?: release.name.orEmpty()
            AppUpdate(
                tag = tag,
                title = release.name?.takeIf { it.isNotBlank() } ?: tag,
                notes = release.body.orEmpty(),
                releaseUrl = release.htmlUrl,
                assetName = asset.name,
                assetUrl = asset.browserDownloadUrl,
                assetSizeBytes = asset.size,
            )
        }
    }

    private fun chooseBestApkAsset(
        assets: List<GitHubAssetDto>,
        supportedAbis: List<String>,
    ): GitHubAssetDto? {
        val apkAssets = assets.filter { asset ->
            asset.name.endsWith(".apk", ignoreCase = true) ||
                asset.contentType == "application/vnd.android.package-archive"
        }
        for (abi in supportedAbis) {
            apkAssets.firstOrNull { it.name.contains(abi, ignoreCase = true) }?.let { return it }
        }
        return apkAssets.firstOrNull { asset ->
            val name = asset.name.lowercase()
            name.contains("universal") || name.contains("all")
        } ?: apkAssets.firstOrNull()
    }
}
