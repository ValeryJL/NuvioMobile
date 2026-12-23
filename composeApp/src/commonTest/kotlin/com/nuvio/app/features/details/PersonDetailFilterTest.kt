package com.nuvio.app.features.details

import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.shouldPreferCrewForPerson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PersonDetailFilterTest {
    @Test
    fun `filterPersonCredits filters by category without collapsing colliding movie and tv ids`() {
        val movie = MetaPreview(id = "tmdb:100", type = "movie", name = "Same Id Movie")
        val duplicateMovie = MetaPreview(id = "tmdb:100", type = "movie", name = "Same Id Movie Dup")
        val series = MetaPreview(id = "tmdb:100", type = "series", name = "Same Id Series")
        val anotherSeries = MetaPreview(id = "tmdb:200", type = "series", name = "Other Series")

        val all = filterPersonCredits(
            movieCredits = listOf(movie, duplicateMovie),
            tvCredits = listOf(series, anotherSeries),
            filter = PersonCreditsFilter.ALL,
        )
        val movies = filterPersonCredits(
            movieCredits = listOf(movie, duplicateMovie),
            tvCredits = listOf(series, anotherSeries),
            filter = PersonCreditsFilter.MOVIES,
        )
        val tv = filterPersonCredits(
            movieCredits = listOf(movie, duplicateMovie),
            tvCredits = listOf(series, anotherSeries),
            filter = PersonCreditsFilter.SERIES,
        )

        assertEquals(listOf(movie, series, anotherSeries), all)
        assertEquals(listOf(movie), movies)
        assertEquals(listOf(series, anotherSeries), tv)
    }

    @Test
    fun `shouldPreferCrewForPerson detects directing writing creating departments and roles`() {
        assertFalse(
            shouldPreferCrewForPerson(
                person = MetaPerson(name = "Actor", role = "Lead", knownForDepartment = "Acting"),
                directorRole = "Director",
                writerRole = "Guionista",
                creatorRole = "Creador",
            ),
        )
        assertTrue(
            shouldPreferCrewForPerson(
                person = MetaPerson(name = "Director", role = "Forrest Gump", knownForDepartment = "Directing"),
                directorRole = "Director",
                writerRole = "Guionista",
                creatorRole = "Creador",
            ),
        )
        assertTrue(
            shouldPreferCrewForPerson(
                person = MetaPerson(name = "Writer", role = "Guionista"),
                directorRole = "Director",
                writerRole = "Guionista",
                creatorRole = "Creador",
            ),
        )
        assertTrue(
            shouldPreferCrewForPerson(
                person = MetaPerson(name = "Creator", role = "Creator"),
                directorRole = "Director",
                writerRole = "Guionista",
                creatorRole = "Creador",
            ),
        )
    }
}
