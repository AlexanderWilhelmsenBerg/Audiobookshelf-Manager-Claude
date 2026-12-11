package com.example.shelfplayer.updates

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.example.shelfplayer.core.common.time.AppClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Duration
import java.util.zip.ZipFile

class UpdateApkProvider : FileProvider()

internal class UpdateApkInstaller(
    private val context: Context,
    private val client: OkHttpClient,
    private val clock: AppClock,
) {
    /** Only a complete, verified file can reach the installer. */
    suspend fun download(update: PublishedUpdate): File = stage(update.versionCode) { file ->
        if (downloadDigest(update, file) != update.sha256) throw InvalidUpdate()
    }

    suspend fun prepareLoopboundApk(uri: Uri): File = stage(expectedCode = null) { file ->
        val input = context.contentResolver.openInputStream(uri) ?: throw InvalidUpdate()
        input.buffered().use { source ->
            file.outputStream().buffered().use { output -> copyApk(source, output, MAX_APK_BYTES) }
        }
        if (!hasEmbeddedLoopbound(file)) throw InvalidUpdate()
    }

    private suspend fun stage(expectedCode: Long?, write: suspend (File) -> Unit): File {
        val directory = File(context.cacheDir, "bookwave-updates")
        directory.mkdirs()
        val cutoff = clock.now().minus(Duration.ofDays(1)).toEpochMilli()
        directory.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        val file = File.createTempFile("bookwave-", ".apk", directory)
        var verified = false
        try {
            write(file)
            verifyIdentity(file, expectedCode)
            currentCoroutineContext().ensureActive()
            verified = true
            return file
        } finally {
            if (!verified) file.delete()
        }
    }

    private suspend fun downloadDigest(update: PublishedUpdate, file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val request = Request.Builder().url(update.url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Update download unavailable")
            file.outputStream().buffered().use { output ->
                val bytes = copyApk(response.body.byteStream(), output, update.size, digest)
                if (bytes != update.size) throw InvalidUpdate()
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun verifyIdentity(file: File, expectedCode: Long?) {
        val installed = context.packageManager.getPackageInfo(context.packageName, SIGNING_FLAGS)
        val candidate = context.packageManager.getPackageArchiveInfo(file.path, SIGNING_FLAGS) ?: throw InvalidUpdate()
        if (!matchesInstalledApp(installed, candidate, expectedCode)) throw InvalidUpdate()
    }

    fun installIntent(file: File): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(
            FileProvider.getUriForFile(context, "${context.packageName}.updates", file),
            "application/vnd.android.package-archive",
        )
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    companion object {
        @Suppress("DEPRECATION")
        private val SIGNING_FLAGS = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
    }
}

internal fun hasEmbeddedLoopbound(file: File): Boolean = ZipFile(file).use { archive ->
    val entry = archive.getEntry("assets/loopbound/index.html")
    val version = archive.getEntry("assets/loopbound/BOOKWAVE_LOOPBOUND_VERSION")
    entry != null && !entry.isDirectory && version != null && !version.isDirectory
}

private suspend fun copyApk(
    input: InputStream,
    output: OutputStream,
    maxBytes: Long,
    digest: MessageDigest? = null,
): Long {
    val coroutine = currentCoroutineContext()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var size = 0L
    while (true) {
        coroutine.ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        size += count
        if (size > maxBytes) throw InvalidUpdate()
        digest?.update(buffer, 0, count)
        output.write(buffer, 0, count)
    }
    return size
}

internal fun matchesInstalledApp(installed: PackageInfo, candidate: PackageInfo, expectedCode: Long?): Boolean {
    val signers = installed.signers()
    val candidateCode = PackageInfoCompat.getLongVersionCode(candidate)
    return candidate.packageName == installed.packageName &&
        (expectedCode == null || candidateCode == expectedCode) &&
        PackageInfoCompat.getLongVersionCode(installed) < candidateCode &&
        signers.isNotEmpty() && signers == candidate.signers()
}

@Suppress("DEPRECATION")
private fun PackageInfo.signers() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
    signingInfo?.apkContentsSigners.orEmpty().toSet()
} else {
    signatures.orEmpty().toSet()
}

internal class InvalidUpdate : IOException()
