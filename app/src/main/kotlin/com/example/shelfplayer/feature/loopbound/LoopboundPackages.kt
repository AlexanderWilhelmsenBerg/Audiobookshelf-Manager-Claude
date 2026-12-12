package com.example.shelfplayer.feature.loopbound

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

internal const val LOOPBOUND_VERSION_FILE = "BOOKWAVE_LOOPBOUND_VERSION"
internal const val MAX_LOOPBOUND_ARCHIVE_BYTES = 48L * 1024L * 1024L
private const val MAX_EXPANDED_BYTES = 160L * 1024L * 1024L
private const val MAX_ASSET_FILES = 1200
private val SLOTS = Regex("(main|pr)-[a-f0-9]{40}-[0-9]+")
private const val MIN_REVISION_MARKER_BYTES = 40L
private const val MAX_REVISION_MARKER_BYTES = 42L

internal fun File.downloadedLoopboundRevision(): String = name.substringAfter('-').substringBefore('-')
internal fun File.isDownloadedPrBuild(): Boolean = name.startsWith("pr-")

internal class LoopboundPackages(private val root: File) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "loopbound-packages"))

    private val pointer = File(root, "active")

    fun active(): File? = synchronized(selectionLock) { readActive() }

    private fun readActive(): File? = runCatching {
        val slot = pointer.readText()
        if (!SLOTS.matches(slot)) return null
        File(root, slot).takeIf { it.isDirectory && it.hasRevision(it.downloadedLoopboundRevision()) }
    }.getOrNull()

    suspend fun install(
        build: LoopboundBuild,
        checkpoint: suspend (File?) -> Unit,
        receive: ((InputStream) -> Unit) -> Unit,
    ): String {
        val source = if (build.isPr) "pr" else "main"
        val slot = "$source-${build.revision}-${build.artifactId}"
        require(SLOTS.matches(slot))
        Files.createDirectories(root.toPath())
        val staging = Files.createTempDirectory(root.toPath(), "package-").toFile()
        try {
            val archive = File(staging, "game.zip")
            receive { input -> verifyAndCopy(input, archive, build.digest) }
            val content = Files.createDirectory(staging.toPath().resolve("game")).toFile()
            extractLoopbound(archive, content)
            if (!content.hasRevision(build.revision)) throw IOException()
            val sourcePackage = active()
            checkpoint(sourcePackage)
            val coroutine = currentCoroutineContext()
            synchronized(selectionLock) {
                coroutine.ensureActive()
                if (sourcePackage != readActive()) throw IOException("Loopbound changed during the save checkpoint.")
                activate(content, slot, build.revision)
            }
            return build.revision
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun activate(content: File, slot: String, revision: String) {
        val previous = readActive()
        val target = File(root, slot)
        if (!target.exists() && !content.renameTo(target)) throw IOException()
        if (!target.hasRevision(revision)) throw IOException()
        select(slot)
        root.listFiles()?.filter { it != previous && it != target && SLOTS.matches(it.name) }
            ?.forEach { it.deleteRecursively() }
    }

    private fun select(slot: String) {
        val pending = Files.createTempFile(root.toPath(), "active-", ".tmp")
        try {
            FileOutputStream(pending.toFile()).use { output ->
                output.write(slot.encodeToByteArray())
                output.fd.sync()
            }
            Files.move(pending, pointer.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(pending)
        }
    }

    private companion object {
        val selectionLock = Any()
    }
}

internal fun File.hasRevision(revision: String): Boolean =
    File(this, "index.html").isFile && File(this, LOOPBOUND_VERSION_FILE).let {
        it.isFile && it.length() in MIN_REVISION_MARKER_BYTES..MAX_REVISION_MARKER_BYTES &&
            it.readText().trim() == revision
    }

internal fun extractLoopbound(archive: File, destination: File) {
    var files = 0
    var total = 0L
    ZipInputStream(archive.inputStream().buffered()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (++files > MAX_ASSET_FILES) throw IOException()
            total += extractEntry(zip, entry, destination, MAX_EXPANDED_BYTES - total)
        }
    }
}

private fun extractEntry(zip: ZipInputStream, entry: ZipEntry, destination: File, remaining: Long): Long {
    val name = entry.name.removeSuffix("/")
    if (!safeLoopboundPath(name)) throw IOException()
    if (entry.isDirectory) {
        if (zip.read() != -1) throw IOException()
        return 0
    }
    val output = File(destination, name).toPath()
    Files.createDirectories(output.parent)
    return Files.newOutputStream(output, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        .buffered().use { copyBounded(zip, it, remaining) }
}

internal fun safeLoopboundPath(path: String): Boolean =
    path.isNotEmpty() && !path.contains('\\') && !path.contains(':') && !path.contains('\u0000') &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }

private fun verifyAndCopy(input: InputStream, archive: File, expected: String) {
    val digest = MessageDigest.getInstance("SHA-256")
    archive.outputStream().buffered().use { copyBounded(input, it, MAX_LOOPBOUND_ARCHIVE_BYTES, digest) }
    if (digest.digest().joinToString("") { "%02x".format(it) } != expected) throw IOException()
}

private fun copyBounded(input: InputStream, output: OutputStream, max: Long, digest: MessageDigest? = null): Long {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var size = 0L
    while (true) {
        val read = input.read(buffer)
        if (read == -1) return size
        size += read
        if (size > max || Thread.currentThread().isInterrupted) throw IOException()
        digest?.update(buffer, 0, read)
        output.write(buffer, 0, read)
    }
}
