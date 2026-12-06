package com.example.shelfplayer.playback

import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EarlyHeadsetJournalTest {
    @Test
    fun choicesSurviveRestartWithoutAManualRunAndRejectedCasesStayDistinct() {
        val context = RuntimeEnvironment.getApplication()
        val journal = CarLabJournal(context)
        val first = HeadsetOutputCase.EarlyTakeBack500
        val second = HeadsetOutputCase.EarlyTakeBack1000
        val now = Instant.parse("2026-11-30T06:35:00Z")
        journal.outputChoice(first, HeadsetOutputCase.Normal, null, now)
        journal.outputChoice(first, first, HeadsetTestResult.Applied, now.plusSeconds(1))
        journal.outputChoice(second, first, HeadsetTestResult.PauseFirst, now.plusSeconds(2))
        val restarted = CarLabJournal(context)
        val suite = JSONObject(restarted.attach("{}")).getJSONObject("playbackTestSuite")
        assertEquals(0, suite.getJSONArray("runs").length())
        val rows = suite.getJSONArray("headsetOutputHistory")
        assertEquals("selected", rows.getJSONObject(0).getString("action"))
        assertEquals("Applied", rows.getJSONObject(1).getString("result"))
        val rejected = rows.getJSONObject(2)
        assertEquals(second.name, rejected.getString("requestedCase"))
        assertEquals(first.name, rejected.getString("activeCase"))
        assertEquals("PauseFirst", rejected.getString("result"))
        assertEquals(now.plusSeconds(2).toString(), rejected.getString("atUtc"))
        restarted.clear()
        assertEquals("{}", CarLabJournal(context).attach("{}"))
    }

    @Test
    fun theActiveRunPreservesEarlyMilestonesAtTheirSourceTimeWithFixedNames() {
        val journal = CarLabJournal(RuntimeEnvironment.getApplication())
        val start = Instant.parse("2026-11-28T10:00:00Z")
        journal.begin(start, "case=EarlyTakeBack1000")
        val kinds = listOf("NotPlayingAtCarLink", "Transferable", "Requested", "TrackReturned", "StreamReturned")
        kinds.forEachIndexed { i, kind ->
            journal.playbackMarker("headset-take-back stage=Early outcome=$kind", start.plusMillis(i.toLong()))
        }
        journal.playbackMarker("headset-take-back stage=Early outcome=PrivateRoute", start)
        val report = journal.attach("{}")
        val runs = JSONObject(report).getJSONObject("playbackTestSuite").getJSONArray("runs")
        val run = runs.getJSONObject(runs.length() - 1)
        val events = run.getJSONArray("events")
        assertEquals("case=EarlyTakeBack1000", run.getString("headsetOutputAtStart"))
        val names = (0 until events.length()).map { events.getJSONObject(it).getString("event") }
        assertEquals(kinds.map { "early-take-back-$it" }, names)
        val last = kinds.lastIndex
        assertEquals(start.plusMillis(last.toLong()).toString(), events.getJSONObject(last).getString("atUtc"))
        assertFalse(report.contains("PrivateRoute"))
    }
}
