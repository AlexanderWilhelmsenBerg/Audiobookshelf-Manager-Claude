package com.example.shelfplayer.feature.settings

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.common.log.EventLog
import com.example.shelfplayer.diagnostics.CrashReportStore
import com.example.shelfplayer.domain.repository.ProfileRepository
import com.example.shelfplayer.playback.AudioRouteLab
import com.example.shelfplayer.playback.CarConnections
import com.example.shelfplayer.playback.OutputClassifier
import com.example.shelfplayer.playback.UnifiedDiagnosticsCapture
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** UI adapter. Diagnostic sources keep their own state; this owns the clear operation's lifetime. */
@HiltViewModel
class UnifiedDiagnosticsViewModel @Inject constructor(
    private val capture: UnifiedDiagnosticsCapture,
    private val lab: AudioRouteLab,
    private val classifier: OutputClassifier,
    private val logs: EventLog,
    private val crashes: CrashReportStore,
    profiles: ProfileRepository,
    carConnections: CarConnections,
    @param:ApplicationContext private val context: Context,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
) : ViewModel() {
    val reviewOwner = profiles.observeActiveProfile().map { it?.id }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val pauseReviews = lab.pauseReviews
    val clearing: StateFlow<Boolean> = capture.clearing

    val active: StateFlow<Boolean> = capture.active
    val labState = lab.state
    val carConnection = carConnections.status
    fun start() {
        capture.start()
    }

    fun stop() {
        endCarLab(context, clear = false)
        capture.stop()
    }

    fun mark(action: String) = lab.mark(action)

    fun heardAt(destination: String) = lab.heardAt(destination)

    fun clear() {
        if (!capture.beginClear()) return
        endCarLab(context, clear = true)
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) {
                    clearAllDiagnosticSources(capture::clearAndAwait) {
                        withContext(io) { crashes.clear() }
                    }
                }
            } finally {
                capture.finishClear()
            }
        }
    }

    /** Write only into the user-approved document selected in Android's system picker. */
    suspend fun saveJson(uri: Uri, report: String): Boolean = withContext(io) {
        runCatching {
            val output = context.contentResolver.openOutputStream(uri, "wt")
                ?: error("Document provider returned no writable stream")
            UnifiedDiagnosticsFileExport.write(output, report)
        }.isSuccess
    }

    internal suspend fun jsonReport(build: String, range: DiagnosticExportScope): String {
        val report = carLabReport(
            context,
            UnifiedDiagnosticsJson.build(
                build = build,
                environment = UnifiedDiagnosticsJson.Environment(
                    Build.VERSION.SDK_INT,
                    context.applicationInfo.targetSdkVersion,
                ),
                snapshot = UnifiedDiagnosticsJson.Snapshot(
                    recording = capture.active.value,
                    lab = lab.exportSnapshot(),
                    classifier = classifier.state.value,
                    events = logs.events.value,
                    previousCrash = crashes.report.value,
                    pauseReviews = pauseReviews.report(reviewOwner.value),
                    app = DiagnosticApp.installed,
                    carConnection = carConnection.value,
                ),
            ),
        )
        return withContext(io) { range.applyTo(report) }
    }
}

/** Keep the unified destructive action complete while leaving each recorder as owner of its own state. */
internal suspend fun clearAllDiagnosticSources(
    clearCaptures: suspend () -> Unit,
    clearCrashReport: suspend () -> Unit,
) {
    try {
        clearCaptures()
    } finally {
        clearCrashReport()
    }
}
