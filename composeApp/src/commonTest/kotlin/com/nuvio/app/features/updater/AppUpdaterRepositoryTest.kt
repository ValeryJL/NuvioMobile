package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AppUpdaterRepositoryTest {
    @Test
    fun channelsUseTheSameReleaseEndpointsAsTv() {
        assertEquals("releases/latest", AppUpdaterRepository.releasePath(UpdateChannel.STABLE))
        assertEquals("releases?per_page=100", AppUpdaterRepository.releasePath(UpdateChannel.BETA))
    }

    @Test
    fun stableAcceptsReleasesFromAnyBranch() {
        listOf("main", "master", "cmp-rewrite", "1234567").forEach { branch ->
            val response = """{
                "tag_name": "v1.1.0", "target_commitish": "$branch",
                "assets": [{"name": "app.apk", "browser_download_url": "https://example.com/app.apk"}]
            }"""
            assertEquals("v1.1.0", select(response, UpdateChannel.STABLE)?.tag)
        }
    }

    @Test
    fun stableRejectsLegacyBetaNamesEvenIfGithubMarksThemStable() {
        val response = """{
            "tag_name": "1.1.0", "name": "Beta 1.1.0 Hotfix",
            "assets": [{"name": "app.apk", "browser_download_url": "https://example.com/app.apk"}]
        }"""
        assertNull(select(response, UpdateChannel.STABLE))
    }

    @Test
    fun betaSkipsReleasesWithoutAnApkAndSortsByVersion() {
        val response = """[
            {"tag_name": "1.1.0-beta.9", "assets": [
                {"name": "app.apk", "browser_download_url": "https://example.com/beta9.apk"}]},
            {"tag_name": "1.2.0", "assets": [
                {"name": "app.ipa", "browser_download_url": "https://example.com/app.ipa"}]},
            {"tag_name": "1.1.0-beta.10", "assets": [
                {"name": "app.apk", "browser_download_url": "https://example.com/beta10.apk"}]}
        ]"""
        assertEquals("1.1.0-beta.10", select(response, UpdateChannel.BETA)?.tag)
    }

    @Test
    fun betaReceivesFinalPromotion() {
        val response = """[
            {"tag_name": "1.1.0-beta.10", "prerelease": true, "assets": [
                {"name": "app.apk", "browser_download_url": "https://example.com/beta.apk"}]},
            {"tag_name": "1.1.0", "assets": [
                {"name": "app.apk", "browser_download_url": "https://example.com/stable.apk"}]}
        ]"""
        assertEquals("1.1.0", select(response, UpdateChannel.BETA)?.tag)
    }

    @Test
    fun apkSelectionPreservesDeviceAbiPreference() {
        val response = """{
            "tag_name": "1.1.0", "assets": [
                {"name": "app-universal.apk", "browser_download_url": "https://example.com/universal.apk"},
                {"name": "app-arm64-v8a.apk", "browser_download_url": "https://example.com/arm64.apk"},
                {"name": "app-x86_64.apk", "browser_download_url": "https://example.com/x86.apk"}
            ]
        }"""
        assertEquals("app-arm64-v8a.apk", select(response, UpdateChannel.STABLE)?.assetName)
        assertEquals(
            "app-universal.apk",
            AppUpdaterRepository.selectUpdate(response, UpdateChannel.STABLE, listOf("armeabi-v7a"))?.assetName,
        )
    }

    @Test
    fun parseGitHubReleasesAtomExtractsTagsTitlesNotesAndUrls() {
        val atomXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>tag:github.com,2008:Repository/1460756116/1.1.0-beta.27</id>
                <link rel="alternate" type="text/html" href="https://github.com/ValeryJL/NuvioMobile/releases/tag/1.1.0-beta.27"/>
                <title>Nuvio Fork 1.1.0-beta.27 (06bdae1b)</title>
                <content type="html">&lt;h3&gt;Changelog&lt;/h3&gt;&lt;ul&gt;&lt;li&gt;Fix offline &amp;amp; P2P&lt;/li&gt;&lt;/ul&gt;</content>
              </entry>
            </feed>
        """.trimIndent()

        val parsed = parseGitHubReleasesAtom(atomXml)
        assertEquals(1, parsed.size)
        val release = parsed.single()
        assertEquals("1.1.0-beta.27", release.tagName)
        assertEquals("Nuvio Fork 1.1.0-beta.27 (06bdae1b)", release.name)
        assertEquals(
            "https://github.com/ValeryJL/NuvioMobile/releases/tag/1.1.0-beta.27",
            release.htmlUrl,
        )
        assertEquals("Changelog\n- Fix offline & P2P", release.body)
        assertEquals(listOf("1.1.0-beta.27"), ReleaseSelector.eligibleReleases(parsed, UpdateChannel.BETA).map { it.tagName })
    }

    @Test
    fun parseGitHubExpandedAssetsHtmlExtractsBinariesAndIgnoresSourceArchives() {
        val html = """
            <ul>
              <li>
                <a href="/ValeryJL/NuvioMobile/releases/download/1.1.0-beta.27/androidApp-full-arm64-v8a-release.apk">
                  <span>androidApp-full-arm64-v8a-release.apk</span>
                </a>
                <span>68.5 MB</span>
              </li>
              <li>
                <a href="/ValeryJL/NuvioMobile/archive/refs/tags/1.1.0-beta.27.zip">Source code (zip)</a>
              </li>
            </ul>
        """.trimIndent()

        val assets = parseGitHubExpandedAssetsHtml(html)
        assertEquals(1, assets.size)
        val apk = assets.single()
        assertEquals("androidApp-full-arm64-v8a-release.apk", apk.name)
        assertEquals(
            "https://github.com/ValeryJL/NuvioMobile/releases/download/1.1.0-beta.27/androidApp-full-arm64-v8a-release.apk",
            apk.browserDownloadUrl,
        )
        assertNotNull(apk.size)
        assertEquals((68.5 * 1024.0 * 1024.0).toLong(), apk.size)
    }

    @Test
    fun extractTagFromLatestRedirectLocationHandlesTagsAndBaseReleasesPage() {
        assertEquals(
            "v1.2.0-beta+build",
            extractTagFromLatestRedirectLocation("https://github.com/ValeryJL/NuvioMobile/releases/tag/v1.2.0-beta%2Bbuild?foo=1"),
        )
        assertNull(extractTagFromLatestRedirectLocation("https://github.com/ValeryJL/NuvioMobile/releases"))
        assertEquals("v0.1.41-alpha", percentEncodePathSegment("v0.1.41-alpha"))
    }

    private fun select(response: String, channel: UpdateChannel): AppUpdate? =
        AppUpdaterRepository.selectUpdate(response, channel, listOf("arm64-v8a"))
}
