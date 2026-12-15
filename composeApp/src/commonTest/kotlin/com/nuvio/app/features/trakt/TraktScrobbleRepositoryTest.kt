package com.nuvio.app.features.trakt

import com.nuvio.app.features.tracking.buildTrackingMediaReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TraktScrobbleRepositoryTest {
    @Test
    fun episodeMappingInput_preservesAddonCatalogIdentity() {
        val media = buildTrackingMediaReference(
            contentType = "anime",
            parentMetaId = "anime-addon:the-crow-girl",
            videoId = "tt33307200:1:3",
            title = "The Crow Girl",
            seasonNumber = 1,
            episodeNumber = 3,
            episodeTitle = "Episode 3",
        )

        val input = media.toTraktEpisodeMappingInput()

        assertEquals("anime-addon:the-crow-girl", input?.contentId)
        assertEquals("anime", input?.contentType)
        assertEquals("tt33307200:1:3", input?.videoId)
        assertEquals(1, input?.season)
        assertEquals(3, input?.episode)
    }

    @Test
    fun evaluateTraktScrobbleResponse_classifiesAcceptAuthRetryAndFail() {
        assertEquals(
            TraktScrobbleRetryDecision.Accept,
            evaluateTraktScrobbleResponse(status = 200, attempt = 1, maxAttempts = 3, canRefreshUnauthorized = true, retryAfterHeader = null),
        )
        assertEquals(
            TraktScrobbleRetryDecision.Accept,
            evaluateTraktScrobbleResponse(status = 409, attempt = 1, maxAttempts = 3, canRefreshUnauthorized = true, retryAfterHeader = null),
        )
        assertEquals(
            TraktScrobbleRetryDecision.RefreshUnauthorized,
            evaluateTraktScrobbleResponse(status = 401, attempt = 1, maxAttempts = 3, canRefreshUnauthorized = true, retryAfterHeader = null),
        )
        assertEquals(
            TraktScrobbleRetryDecision.Fail,
            evaluateTraktScrobbleResponse(status = 401, attempt = 1, maxAttempts = 3, canRefreshUnauthorized = false, retryAfterHeader = null),
        )
        assertEquals(
            TraktScrobbleRetryDecision.Retry(3_000L),
            evaluateTraktScrobbleResponse(status = 429, attempt = 1, maxAttempts = 3, canRefreshUnauthorized = true, retryAfterHeader = "3"),
        )
        assertEquals(
            TraktScrobbleRetryDecision.Retry(5_000L),
            evaluateTraktScrobbleResponse(status = 503, attempt = 1, maxAttempts = 3, canRefreshUnauthorized = true, retryAfterHeader = null),
        )
        assertEquals(
            TraktScrobbleRetryDecision.Fail,
            evaluateTraktScrobbleResponse(status = 503, attempt = 3, maxAttempts = 3, canRefreshUnauthorized = true, retryAfterHeader = null),
        )
    }

    @Test
    fun shouldSkipScrobble_neverSuppressesStopCrossingCompletionThreshold() {
        assertFalse(
            shouldSkipScrobble(
                lastProfileId = 1,
                lastAction = "stop",
                lastItemKey = "ep:1:3",
                lastProgress = 79.0f,
                lastTimestampMs = 1_000L,
                profileId = 1,
                action = "stop",
                itemKey = "ep:1:3",
                progress = 80.2f,
                nowMs = 3_000L,
            ),
        )
        assertTrue(
            shouldSkipScrobble(
                lastProfileId = 1,
                lastAction = "stop",
                lastItemKey = "ep:1:3",
                lastProgress = 50.0f,
                lastTimestampMs = 1_000L,
                profileId = 1,
                action = "stop",
                itemKey = "ep:1:3",
                progress = 51.0f,
                nowMs = 3_000L,
            ),
        )
        assertTrue(
            shouldSkipScrobble(
                lastProfileId = 1,
                lastAction = "pause",
                lastItemKey = "ep:1:3",
                lastProgress = 79.0f,
                lastTimestampMs = 1_000L,
                profileId = 1,
                action = "pause",
                itemKey = "ep:1:3",
                progress = 80.2f,
                nowMs = 3_000L,
            ),
        )
    }
}
