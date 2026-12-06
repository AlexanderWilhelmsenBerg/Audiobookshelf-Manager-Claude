package com.example.shelfplayer.feature.settings

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException

internal enum class DiagnosticExportEdge { First, Last }

internal sealed interface DiagnosticExportScope {
    data object All : DiagnosticExportScope

    data class Timed(val edge: DiagnosticExportEdge, val minutes: Int) : DiagnosticExportScope {
        init {
            require(minutes > 0)
        }
    }
}

/** Apply the selection in memory before the save or share path receives the JSON. */
internal fun DiagnosticExportScope.applyTo(report: String): String = when (this) {
    DiagnosticExportScope.All -> report
    is DiagnosticExportScope.Timed -> timedReport(JSONObject(report), this)
}

private fun timedReport(source: JSONObject, scope: DiagnosticExportScope.Timed): String {
    val events = eventRows(source).sortedBy { it.at }
    val first = events.firstOrNull()?.at
    val last = events.lastOrNull()?.at
    val duration = Duration.ofMinutes(scope.minutes.toLong())
    val from = if (first != null && last != null && scope.edge == DiagnosticExportEdge.Last) {
        maxOf(first, last.minus(duration))
    } else {
        first
    }
    val to = if (first != null && last != null && scope.edge == DiagnosticExportEdge.First) {
        minOf(last, first.plus(duration))
    } else {
        last
    }
    val selected = if (from == null || to == null) {
        emptyList()
    } else {
        events.filter { it.at in from..to }.map(TimedEvent::row)
    }
    return JSONObject()
        .put("schema", "bookwave-event-window-v1")
        .put("build", source.opt("build") ?: JSONObject.NULL)
        .put(
            "window",
            JSONObject().put("mode", scope.edge.name.lowercase()).put("minutes", scope.minutes)
                .put("fromUtc", from?.toString() ?: JSONObject.NULL)
                .put("toUtc", to?.toString() ?: JSONObject.NULL),
        )
        .put("events", JSONArray(selected))
        .toString(2)
}

private data class TimedEvent(val at: Instant, val row: JSONObject)

private fun eventRows(source: JSONObject): List<TimedEvent> = buildList {
    fun collect(rows: Sequence<JSONObject>, section: String, timeKey: String = "atUtc") {
        rows.forEach { row ->
            val at = try {
                Instant.parse(row.optString(timeKey))
            } catch (_: DateTimeParseException) {
                return@forEach
            }
            add(TimedEvent(at, row.put("section", section)))
        }
    }

    for (section in listOf("timeline", "firstIncident", "problems")) {
        collect(source.rows(section), section)
    }
    for (review in source.rows("pauseReviews")) {
        val evidence = review.remove("evidence") as? JSONArray
        collect(sequenceOf(review), "pauseReviews", timeKey = "pausedAtUtc")
        if (evidence != null) {
            val entries = (0 until evidence.length()).asSequence().map { index ->
                val line = evidence.optString(index)
                val body = line.substringAfter(' ', "")
                JSONObject().put("atUtc", line.substringBefore(' '))
                    .put("event", body.substringBefore(' ')).put("details", body.substringAfter(' ', ""))
                    .put("pausedAtUtc", review.opt("pausedAtUtc"))
            }
            collect(entries, "pauseEvidence")
        }
    }
    for (drive in source.rows("attempts")) {
        collect(drive.rows("events").onEach { it.put("attempt", drive.opt("attempt")) }, "driveEvents")
    }
    source.optJSONObject("playbackTestSuite")?.let { suite ->
        collect(suite.rows("headsetOutputHistory"), "headsetOutputHistory")
        for (run in suite.rows("runs")) {
            fun runRows(key: String) =
                run.rows(key).onEach { it.put("runId", run.opt("runId")).put("caseId", run.opt("caseId")) }
            collect(runRows("events"), "testRunEvents")
            collect(runRows("observations"), "testRunObservations")
        }
    }
}

private fun JSONObject.rows(key: String): Sequence<JSONObject> {
    val rows = optJSONArray(key) ?: return emptySequence()
    return (0 until rows.length()).asSequence().mapNotNull(rows::optJSONObject)
}
