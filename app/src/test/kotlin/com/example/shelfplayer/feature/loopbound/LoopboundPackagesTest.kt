package com.example.shelfplayer.feature.loopbound

import android.content.Context
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoopboundPackagesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun gameUsesTheSameLocalAddressAcrossVerifiedUpdates() = runBlocking {
        val packages = LoopboundPackages(folder.newFolder())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entryUrl = "https://appassets.androidplatform.net/assets/loopbound/index.html".toUri()
        val first = packageBytes(FIRST, "first")
        val next = packageBytes(SECOND, "second")
        packages.install(build(FIRST, 1, first), checkpoint = {}) { it(first.inputStream()) }
        val initial = packages.active()
        packages.install(build(SECOND, 2, next), checkpoint = {}) { it(next.inputStream()) }

        val oldWebView = context.loadLoopboundAsset(entryUrl, initial)
        val newWebView = context.loadLoopboundAsset(entryUrl, packages.active())
        assertEquals("first", oldWebView.data.bufferedReader().use { it.readText() })
        assertEquals("second", newWebView.data.bufferedReader().use { it.readText() })
        assertEquals("no-store", newWebView.responseHeaders["Cache-Control"])
        assertTrue(newWebView.responseHeaders.getValue("Content-Security-Policy").contains("connect-src 'none'"))
        assertEquals(
            403,
            context.loadLoopboundAsset("https://example.org/index.html".toUri(), packages.active()).statusCode,
        )
        assertEquals(
            404,
            context.loadLoopboundAsset(
                entryUrl.buildUpon().appendPath("missing.js").build(),
                packages.active(),
            ).statusCode,
        )
    }

    @Test
    fun invalidArchiveOrDigestLeavesTheCurrentBundleSelected() = runBlocking {
        val root = folder.newFolder()
        val packages = LoopboundPackages(root)
        val first = packageBytes(FIRST, "first")
        packages.install(build(FIRST, 1, first), checkpoint = {}) { it(first.inputStream()) }
        val before = packages.active()
        val other = packageBytes(SECOND, "other")
        assertFailsWith<IOException> {
            packages.install(build(SECOND, 2, first), checkpoint = {}) { it(other.inputStream()) }
        }

        val traversal = packageBytes(SECOND, "other", "../../outside")
        assertFailsWith<IOException> {
            packages.install(build(SECOND, 3, traversal), checkpoint = {}) { it(traversal.inputStream()) }
        }
        val directoryPayload = packageBytes(SECOND, "other", "assets/")
        assertFailsWith<IOException> {
            packages.install(build(SECOND, 4, directoryPayload), checkpoint = {}) { it(directoryPayload.inputStream()) }
        }
        assertEquals(before, packages.active())
        assertFalse(root.resolve("outside").exists())
    }

    @Test
    fun checkpointsAreExportableAndFailedCheckpointLeavesThePreviousPackageActive() = runBlocking {
        val packages = LoopboundPackages(folder.newFolder())
        val backups = LoopboundSaveBackups(folder.newFolder())
        val rawBeforePr = """{"persistent":{"marker":"Bærglød🌿"},"loop":{"loopNumber":2}}"""
        val rawBeforeMain = """{"persistent":{"marker":"Serah🌿"},"loop":{"loopNumber":2}}"""
        val main = packageBytes(FIRST, "main")
        val pr = packageBytes(SECOND, "pr")
        val preview = build(SECOND, 2, pr).copy(pr = 93)
        packages.install(build(FIRST, 1, main), checkpoint = { assertEquals(null, it) }) { it(main.inputStream()) }
        val activeMain = packages.active()

        assertFailsWith<IOException> {
            packages.install(preview, checkpoint = { throw IOException() }) { it(pr.inputStream()) }
        }
        assertEquals(activeMain, packages.active())

        packages.install(preview, checkpoint = { source ->
            assertEquals(activeMain, source)
            backups.save(rawBeforePr, source?.downloadedLoopboundRevision(), 100L)
        }) { it(pr.inputStream()) }
        val activePr = packages.active()
        assertEquals("pr-$SECOND-2", activePr?.name)
        packages.install(build(FIRST, 1, main), checkpoint = { source ->
            assertEquals(activePr, source)
            backups.save(rawBeforeMain, source?.downloadedLoopboundRevision(), 200L)
        }) { it(main.inputStream()) }

        assertEquals(activeMain, packages.active())
        val saved = backups.list()
        assertEquals(listOf(SECOND, FIRST), saved.map { it.revision })
        val exported = ByteArrayOutputStream()
        backups.export(saved.last().id, exported)
        assertEquals(rawBeforePr, Base64.getDecoder().decode(exported.toByteArray()).decodeToString())
    }

    private fun packageBytes(revision: String, page: String, extra: String? = null): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            mapOf("index.html" to page, LOOPBOUND_VERSION_FILE to revision).forEach { (path, data) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(data.encodeToByteArray())
                zip.closeEntry()
            }
            extra?.let {
                zip.putNextEntry(ZipEntry(it))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
        }
        return buffer.toByteArray()
    }

    private fun build(revision: String, id: Long, bytes: ByteArray): LoopboundBuild = LoopboundBuild(
        revision,
        id,
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(it)
        },
    )

    private companion object {
        val FIRST = "a".repeat(40)
        val SECOND = "b".repeat(40)
    }
}
