package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamSubtitle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadSubtitlesPriorityTest {
    @Test
    fun keepsSourceSubtitlesFirstAndOrdersPreferredLanguagesAheadOfOthers() {
        val sources = listOf(
            StreamSubtitle("https://source.example/1.srt", "fr", "Source FR"),
            StreamSubtitle("file:///local/ignored.srt", "en", "Local"),
            StreamSubtitle("https://source.example/1.srt", "fr", "Duplicate source"),
        )
        val addonSubtitles = listOf(
            StreamSubtitle("https://addon.example/de-1.srt", "de", "German 1"),
            StreamSubtitle("https://addon.example/en-1.srt", "en", "English 1"),
            StreamSubtitle("https://addon.example/es-1.srt", "es", "Spanish 1"),
            StreamSubtitle("https://addon.example/saved.srt", "es", "Already saved"),
            StreamSubtitle("https://source.example/1.srt", "fr", "Same as source"),
            StreamSubtitle("ftp://addon.example/bad.srt", "es", "Non-HTTP"),
        )

        val result = DownloadSubtitles.prioritizeAndCapSubtitles(
            sourceSubtitles = sources,
            addonSubtitles = addonSubtitles,
            savedUrls = setOf("https://addon.example/saved.srt"),
            savedCount = 1,
            preferredLanguages = listOf("es", "en"),
        )

        assertEquals(
            listOf(
                "https://source.example/1.srt",
                "https://addon.example/es-1.srt",
                "https://addon.example/en-1.srt",
                "https://addon.example/de-1.srt",
            ),
            result.map { it.url },
        )
    }

    @Test
    fun appliesPerLanguageAndTotalCapsWithoutStarvingPreferredLanguages() {
        val other = (1..25).flatMap { index ->
            listOf("ar", "bg", "cs", "de").map { lang ->
                StreamSubtitle("https://addon.example/$lang-$index.srt", lang, "$lang $index")
            }
        }
        val preferredSpanish = (1..15).map { index ->
            StreamSubtitle("https://addon.example/es-$index.srt", "es", "Spanish $index")
        }
        val preferredEnglish = (1..15).map { index ->
            StreamSubtitle("https://addon.example/en-$index.srt", "en", "English $index")
        }

        val result = DownloadSubtitles.prioritizeAndCapSubtitles(
            sourceSubtitles = emptyList(),
            addonSubtitles = other + preferredEnglish + preferredSpanish,
            savedUrls = emptySet(),
            savedCount = 0,
            preferredLanguages = listOf("es", "en"),
        )

        assertEquals(32, result.size)
        assertEquals(10, result.count { it.language == "es" })
        assertEquals(10, result.count { it.language == "en" })
        assertEquals(3, result.count { it.language == "ar" })
        assertEquals(3, result.count { it.language == "bg" })
        assertEquals(3, result.count { it.language == "cs" })
        assertEquals(3, result.count { it.language == "de" })
        assertTrue(result.take(10).all { it.language == "es" })
        assertTrue(result.drop(10).take(10).all { it.language == "en" })
        assertFalse(result.any { it.url.endsWith("es-11.srt") })
    }

    @Test
    fun respectsTotalCapOfFortyIncludingAlreadySavedTracks() {
        val candidates = (1..30).map { index ->
            StreamSubtitle("https://addon.example/en-$index.srt", "en", "English $index")
        } + (1..20).map { index ->
            StreamSubtitle("https://addon.example/fr-$index.srt", "fr", "French $index")
        }

        val result = DownloadSubtitles.prioritizeAndCapSubtitles(
            sourceSubtitles = emptyList(),
            addonSubtitles = candidates,
            savedUrls = emptySet(),
            savedCount = 35,
            preferredLanguages = listOf("en"),
        )

        assertEquals(5, result.size)
        assertTrue(result.all { it.language == "en" })
    }
}
