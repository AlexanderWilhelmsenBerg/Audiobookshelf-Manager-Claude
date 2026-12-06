package com.example.shelfplayer.feature.settings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class DiagnosticExportScopeTest {
    @Test fun `first window uses the earliest event and includes the exact cutoff`() {
        val result = render(DiagnosticExportEdge.First)
        val rows = result.getJSONArray("events")

        assertEquals("bookwave-event-window-v1", result.getString("schema"))
        assertEquals("2026-12-06T12:00:00Z", result.getJSONObject("window").getString("fromUtc"))
        assertEquals("2026-12-06T12:01:00Z", result.getJSONObject("window").getString("toUtc"))
        assertEquals(2, rows.length())
        assertEquals("start", rows.getJSONObject(0).getString("event"))
        assertEquals("first-cutoff", rows.getJSONObject(1).getString("event"))
        assertFalse(result.has("previousCrash"))
    }

    @Test fun `last window includes scoped drive and pause evidence in UTC order`() {
        val result = render(DiagnosticExportEdge.Last)
        val rows = result.getJSONArray("events")

        assertEquals("2026-12-06T12:04:00Z", result.getJSONObject("window").getString("fromUtc"))
        assertEquals("2026-12-06T12:05:00Z", result.getJSONObject("window").getString("toUtc"))
        assertEquals(5, rows.length())
        assertEquals(8L, rows.getJSONObject(0).getLong("attempt"))
        assertEquals(3, rows.getJSONObject(1).getInt("runId"))
        assertEquals("pauseEvidence", rows.getJSONObject(2).getString("section"))
        assertEquals("gapUs=250000", rows.getJSONObject(2).getString("details"))
        assertEquals("Skip", rows.getJSONObject(3).getString("symptom"))
        assertFalse(rows.getJSONObject(3).has("evidence"))
        assertEquals("end", rows.getJSONObject(4).getString("event"))
    }

    @Test fun `all preserves the full report and a timed empty report stays empty`() {
        assertEquals(report, DiagnosticExportScope.All.applyTo(report))

        val result = JSONObject(DiagnosticExportScope.Timed(DiagnosticExportEdge.Last, 5).applyTo("{}"))

        assertEquals(0, result.getJSONArray("events").length())
        assertTrue(result.getJSONObject("window").isNull("fromUtc"))
    }

    private fun render(edge: DiagnosticExportEdge) = JSONObject(DiagnosticExportScope.Timed(edge, 1).applyTo(report))

    private val report = """
        {
          "build": "test",
          "generatedAtUtc": "2026-12-06T18:00:00Z",
          "previousCrash": "redacted crash",
          "timeline": [
            {"atUtc": "2026-12-06T13:05:00+01:00", "event": "end"},
            {"atUtc": "2026-12-06T12:01:00.000000001Z", "event": "after-cutoff"},
            {"atUtc": "2026-12-06T12:00:00Z", "event": "start"},
            {"atUtc": "2026-12-06T12:01:00Z", "event": "first-cutoff"},
            {"event": "no-time"}
          ],
          "pauseReviews": [
            {"pausedAtUtc": "2026-12-06T12:04:55Z", "symptom": "Skip", "evidence": [
              "2026-12-06T12:03:59Z audio-write gapUs=999999",
              "2026-12-06T12:04:54Z audio-write gapUs=250000"
            ]}
          ],
          "playbackTestSuite": {"runs": [{"runId": 3, "caseId": "HeadsetRoute", "observations": [
            {"atUtc": "2026-12-06T12:04:10Z", "heard": "Skip"}
          ]}]},
          "attempts": [{"attempt": 8, "events": [{"atUtc": "2026-12-06T12:04:00Z", "event": "drive"}]}]
        }
    """.trimIndent()
}
