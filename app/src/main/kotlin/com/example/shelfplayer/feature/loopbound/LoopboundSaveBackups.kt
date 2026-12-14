package com.example.shelfplayer.feature.loopbound

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.Base64
import java.util.UUID

internal data class LoopboundSaveBackup(val id: String, val revision: String?, val timestampMillis: Long) {
    val exportName: String get() = "loopbound-backup-$id.txt"
}

internal class LoopboundSaveBackups(private val root: File) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "loopbound-save-backups"))

    fun save(raw: String, revision: String?, timestampMillis: Long) {
        val state = JSONObject(raw)
        if (state.optJSONObject("loop") == null || state.optJSONObject("persistent") == null) {
            throw IOException("Invalid Loopbound save.")
        }
        val source = revision?.takeIf(LOOPBOUND_REVISION::matches) ?: "unknown"
        val id = "$timestampMillis-$source-${UUID.randomUUID()}"
        Files.createDirectories(root.toPath())
        val pending = Files.createTempFile(root.toPath(), "backup-", ".tmp")
        try {
            FileOutputStream(pending.toFile()).use { output ->
                output.write(Base64.getEncoder().encode(raw.encodeToByteArray()))
                output.fd.sync()
            }
            Files.move(pending, File(root, "$id.txt").toPath(), ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(pending)
        }
        list().drop(RETENTION).forEach { File(root, "${it.id}.txt").delete() }
    }

    fun list(): List<LoopboundSaveBackup> = root.listFiles().orEmpty().mapNotNull(::backupEntry)
        .sortedByDescending { it.timestampMillis }

    fun export(id: String, output: OutputStream) {
        val entry = list().firstOrNull { it.id == id } ?: throw IOException("Save backup is unavailable.")
        File(root, "${entry.id}.txt").inputStream().use { it.copyTo(output) }
    }

    private fun backupEntry(file: File): LoopboundSaveBackup? {
        if (!file.isFile || file.extension != "txt") return null
        val id = file.nameWithoutExtension
        val match = BACKUP_ID.matchEntire(id) ?: return null
        val timestamp = match.groupValues[1].toLongOrNull() ?: return null
        val revision = match.groupValues[2].takeIf(LOOPBOUND_REVISION::matches)
        return LoopboundSaveBackup(id, revision, timestamp)
    }
}

internal class LoopboundCheckpointFailed(cause: Exception) : IOException(cause)

private val BACKUP_ID = Regex("([0-9]+)-([a-f0-9]{40}|unknown)-[a-f0-9-]+")
private const val RETENTION = 8
