package com.example.shelfplayer.feature.loopbound

import android.content.Context
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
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
    fun gameUsesTheSameLocalAddressAcrossVerifiedUpdates() {
        val packages = LoopboundPackages(folder.newFolder())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entryUrl = "https://appassets.androidplatform.net/assets/loopbound/index.html".toUri()
        val first = packageBytes(FIRST, "first")
        val next = packageBytes(SECOND, "second")
        packages.install(build(FIRST, 1, first)) { it(first.inputStream()) }
        val initial = packages.active()
        packages.install(build(SECOND, 2, next)) { it(next.inputStream()) }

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
    fun invalidArchiveOrDigestLeavesTheCurrentBundleSelected() {
        val root = folder.newFolder()
        val packages = LoopboundPackages(root)
        val first = packageBytes(FIRST, "first")
        packages.install(build(FIRST, 1, first)) { it(first.inputStream()) }
        val before = packages.active()
        val other = packageBytes(SECOND, "other")
        assertFailsWith<IOException> {
            packages.install(build(SECOND, 2, first)) { it(other.inputStream()) }
        }

        val traversal = packageBytes(SECOND, "other", "../../outside")
        assertFailsWith<IOException> {
            packages.install(build(SECOND, 3, traversal)) { it(traversal.inputStream()) }
        }
        val directoryPayload = packageBytes(SECOND, "other", "assets/")
        assertFailsWith<IOException> {
            packages.install(build(SECOND, 4, directoryPayload)) { it(directoryPayload.inputStream()) }
        }
        assertEquals(before, packages.active())
        assertFalse(root.resolve("outside").exists())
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
