package com.example.shelfplayer.feature.settings

import com.example.shelfplayer.BuildConfig
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal enum class DiagnosticApp(val id: String) {
    BookWave("bookwave"),
    BookWaveCompanion("bookwave-companion"),
    ;

    companion object {
        val installed = if (BuildConfig.BOOKWAVE_COMPANION) BookWaveCompanion else BookWave
    }
}

/**
 * The SAF file picker provides a user-approved destination. Do not truncate or
 * rebuild the privacy-scrubbed report: this writes precisely the copyable JSON.
 */
internal object UnifiedDiagnosticsFileExport {
    private val dateFormat = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss")
        .withZone(ZoneOffset.UTC)

    fun filename(at: Instant, app: DiagnosticApp = DiagnosticApp.BookWave): String =
        "${app.id}-diagnostics-${dateFormat.format(at)}.json"

    fun androidAutoFilename(at: Instant): String = "bookwave-android-auto-${dateFormat.format(at)}.json"

    fun write(output: OutputStream, report: String) {
        output.use { it.write(report.toByteArray(Charsets.UTF_8)) }
    }
}
