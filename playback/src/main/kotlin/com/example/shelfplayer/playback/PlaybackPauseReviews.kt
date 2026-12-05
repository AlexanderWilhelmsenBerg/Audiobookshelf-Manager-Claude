package com.example.shelfplayer.playback

import android.content.Context
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.core.model.ProfileId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

enum class PauseSymptom {
    NoProblem,
    Skip,
    Pause,
    FocusLoss,
    RepeatedAudio,
    SpeedChange,
    Silence,
    WrongOutput,
    DidNotResume,
    NewProblem,
}

data class PlaybackPauseReview(
    val id: String,
    val owner: ProfileId,
    val pausedAt: Instant,
    val resumedAt: Instant,
    val durationMs: Long,
    internal val pauseReason: String,
    internal val playReason: String,
    val symptom: PauseSymptom? = null,
    val wasntMe: Boolean = false,
    internal val evidence: List<String>,
) {
    internal fun json() = JSONObject()
        .put("pausedAtUtc", pausedAt.toString())
        .put("resumedAtUtc", resumedAt.toString())
        .put("pausedMs", durationMs)
        .put("pauseReason", pauseReason)
        .put("playReason", playReason)
        .put("symptom", symptom?.name ?: JSONObject.NULL)
        .put("wasntMe", wasntMe)
        .put("evidence", JSONArray(evidence))
}

/** A private, bounded diagnostic journal. A transport reason does not identify who pressed a button. */
class PlaybackPauseReviews internal constructor(context: Context, private val clock: AppClock) {
    private val prefs = context.getSharedPreferences("playback-pause-reviews", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(emptyList<PlaybackPauseReview>())
    val rows = state.asStateFlow()
    fun forProfile(owner: ProfileId) = rows.map { entries -> entries.filter { it.owner == owner && fresh(it) } }
    private data class Pending(
        val owner: ProfileId,
        val book: String,
        val at: Instant,
        val elapsed: Duration,
        val reason: String,
        val evidence: List<String>,
    )
    private var pending: Pending? = null

    init {
        val stored = prefs.all
        val rows = stored.mapNotNull { (id, raw) ->
            runCatching {
                val json = JSONObject(raw as String)
                val evidence = json.getJSONArray("evidence")
                PlaybackPauseReview(
                    id, ProfileId(json.getString("owner")), Instant.parse(json.getString("pausedAtUtc")),
                    Instant.parse(json.getString("resumedAtUtc")), json.getLong("pausedMs"),
                    json.getString("pauseReason"), json.getString("playReason"),
                    PauseSymptom.entries.find { it.name == json.optString("symptom") },
                    json.getBoolean("wasntMe"), List(evidence.length(), evidence::getString),
                )
            }.getOrNull()
        }.filter(::fresh).sortedByDescending { it.pausedAt }.take(MAX_ROWS)
        val dropped = stored.keys - rows.map { it.id }.toSet()
        if (dropped.isNotEmpty()) prefs.edit { dropped.forEach(::remove) }
        state.value = rows
    }

    @Synchronized internal fun resetPending() {
        pending = null
    }

    @Synchronized
    internal fun pause(owner: ProfileId, book: String, reason: String, evidence: (Instant) -> List<String>) {
        val at = clock.now()
        pending = Pending(owner, book, at, clock.elapsed(), reason, evidence(at))
    }

    @Synchronized internal fun play(owner: ProfileId, book: String, reason: String) {
        val pause = pending ?: return
        pending = null
        val duration = clock.elapsed() - pause.elapsed
        if (pause.owner != owner || pause.book != book || duration !in Duration.ZERO..PAIR_WINDOW) return
        save(
            PlaybackPauseReview(
                UUID.randomUUID().toString(),
                owner,
                pause.at,
                clock.now(),
                duration.inWholeMilliseconds,
                pause.reason,
                reason,
                evidence = pause.evidence,
            ),
        )
    }

    @Synchronized fun answer(owner: ProfileId, id: String, symptom: PauseSymptom?, wasntMe: Boolean) {
        val row = state.value.find { it.id == id && it.owner == owner && fresh(it) } ?: return
        save(row.copy(symptom = symptom, wasntMe = wasntMe))
    }

    @Synchronized fun remove(owner: ProfileId, id: String) {
        if (state.value.none { it.id == id && it.owner == owner }) return
        prefs.edit { remove(id) }
        state.value = state.value.filterNot { it.id == id }
    }

    @Synchronized internal fun clear() {
        pending = null
        state.value = emptyList()
        prefs.edit(commit = true) { clear() }
    }

    fun report(owner: ProfileId?): JSONArray = JSONArray(
        state.value.filter {
            it.owner == owner && fresh(it) &&
                (it.wasntMe || (it.symptom != null && it.symptom != PauseSymptom.NoProblem))
        }.map { it.json() },
    )

    private fun fresh(row: PlaybackPauseReview): Boolean =
        row.pausedAt >= clock.now().minusSeconds(RETENTION.inWholeSeconds)

    private fun save(row: PlaybackPauseReview) {
        val previous = state.value
        val retained = (previous.filterNot { it.id == row.id } + row)
            .filter(::fresh).sortedByDescending { it.pausedAt }.take(MAX_ROWS)
        val dropped = previous.map { it.id }.toSet() - retained.map { it.id }.toSet()
        prefs.edit {
            dropped.forEach(::remove)
            if (row in retained) putString(row.id, row.json().put("owner", row.owner.value).toString())
        }
        state.value = retained
    }

    private companion object {
        val PAIR_WINDOW = 15.seconds
        val RETENTION = 24.hours
        const val MAX_ROWS = 24
    }
}

internal fun AudioRouteLab.reviewTransport(
    input: PlaybackTransportInput.Interpretation,
    currentItem: () -> MediaItem?,
) {
    if (!state.value.recording) return
    val item = currentItem()
    val owner = item?.let(MediaItems::ownerOf)
    if (item == null || owner == null) {
        pauseReviews.resetPending()
    } else if (input.isPlay) {
        pauseReviews.play(owner, item.mediaId, input.reasonName)
    } else {
        pauseReviews.pause(owner, item.mediaId, input.reasonName) { at -> recentPauseEvidence(at) }
    }
}

private fun AudioRouteLab.recentPauseEvidence(at: Instant): List<String> {
    val start = at.minusSeconds(PAUSE_CONTEXT_SECONDS)
    val events = (state.value.entries.takeLast(PAUSE_CONTEXT_ROWS) + systemIncidentContext(at))
        .filter { row ->
            val time = runCatching { Instant.parse(row.substringBefore(' ')) }.getOrNull()
            time != null && time in start..at
        }
    return (events + outputWrites.pauseEvidence()).distinct().sorted()
}

private const val PAUSE_CONTEXT_SECONDS = 30L
private const val PAUSE_CONTEXT_ROWS = 60
