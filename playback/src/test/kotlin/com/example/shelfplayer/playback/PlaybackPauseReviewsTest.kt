package com.example.shelfplayer.playback

import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.core.testing.TestAppClock
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackPauseReviewsTest {
    private val clock = TestAppClock()
    private val owner = ProfileId("local-profile")
    private fun store() = PlaybackPauseReviews(RuntimeEnvironment.getApplication(), clock)

    @Test fun `fifteen second pair stays neutral until reviewed and survives reopening`() {
        val reviews = store()
        val at = clock.now()
        reviews.pause(owner, "a", "userRequest") { listOf("clock-before-pause") }
        clock.advanceBy(15.seconds)
        reviews.play(owner, "a", "remote")
        val row = reviews.rows.value.single()
        assertEquals(at, row.pausedAt)
        assertEquals(0, reviews.report(owner).length())
        reviews.answer(owner, row.id, PauseSymptom.Skip, true)
        val restored = store()
        val json = restored.report(owner).getJSONObject(0)
        assertEquals("Skip", json.getString("symptom"))
        assertTrue(json.getBoolean("wasntMe"))
        assertEquals("clock-before-pause", json.getJSONArray("evidence").getString(0))
        assertEquals(0, restored.report(ProfileId("other")).length())
        restored.answer(owner, row.id, PauseSymptom.NoProblem, false)
        assertEquals(0, restored.report(owner).length())
        restored.remove(owner, row.id)
        assertTrue(store().rows.value.isEmpty())
    }

    @Test fun `long pauses different books and retired captures cannot create markers`() {
        val reviews = store()
        reviews.pause(owner, "a", "userRequest") { emptyList() }
        clock.advanceBy(15.seconds + 1.milliseconds)
        reviews.play(owner, "a", "userRequest")
        reviews.pause(owner, "a", "outputFocusLoss") { emptyList() }
        reviews.play(owner, "b", "userRequest")
        reviews.pause(owner, "a", "userRequest") { emptyList() }
        reviews.resetPending()
        reviews.play(owner, "a", "userRequest")
        assertTrue(reviews.rows.value.isEmpty())
    }

    @Test fun `unexpected control alone can be reported and expired or cleared pairs stay out`() {
        val reviews = store()
        reviews.pause(owner, "a", "outputFocusLoss") { emptyList() }
        reviews.play(owner, "a", "userRequest")
        val id = reviews.rows.value.single().id
        reviews.answer(ProfileId("other"), id, PauseSymptom.Skip, false)
        assertEquals(0, reviews.report(owner).length())
        reviews.answer(owner, id, null, true)
        assertTrue(reviews.report(owner).getJSONObject(0).isNull("symptom"))
        clock.advanceBy(25.hours)
        assertEquals(0, reviews.report(owner).length())
        assertTrue(store().rows.value.isEmpty())
        reviews.pause(owner, "b", "remote") { emptyList() }
        reviews.clear()
        reviews.play(owner, "b", "remote")
        assertTrue(store().rows.value.isEmpty())
    }
}
