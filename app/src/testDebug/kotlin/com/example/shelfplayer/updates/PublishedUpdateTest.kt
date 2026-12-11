package com.example.shelfplayer.updates

import android.annotation.SuppressLint
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PublishedUpdateTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun onlyAnInPlaceUpdateWithTheEmbeddedGameCanBeSelected() {
        val installed = apk("org.homebord.bookwave.debug", INSTALLED, "aa")
        assertTrue(matchesInstalledApp(installed, apk(installed.packageName, LATEST_DEBUG, "aa"), null))
        assertFalse(matchesInstalledApp(installed, apk(installed.packageName, INSTALLED, "aa"), null))
        assertFalse(matchesInstalledApp(installed, apk(installed.packageName, LATEST_DEBUG, "bb"), null))
        assertFalse(matchesInstalledApp(installed, apk("org.homebord.bookwave", LATEST_DEBUG, "aa"), null))

        val testApk = archive("test.apk", "assets/loopbound/index.html", "assets/loopbound/BOOKWAVE_LOOPBOUND_VERSION")
        val normalApk = archive("normal.apk", "AndroidManifest.xml")
        val incompleteApk = archive("incomplete.apk", "assets/loopbound/index.html")
        assertTrue(hasEmbeddedLoopbound(testApk))
        assertFalse(hasEmbeddedLoopbound(normalApk))
        assertFalse(hasEmbeddedLoopbound(incompleteApk))
    }

    private fun archive(name: String, vararg entries: String) = temporaryFolder.newFile(name).also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { entry ->
                zip.putNextEntry(ZipEntry(entry))
                zip.write("test".toByteArray())
                zip.closeEntry()
            }
        }
    }

    @Test
    fun highestVersionCodeWinsWithinTheInstalledChannel() {
        val releases = JSONArray()
            .put(release("bookwave-debug-$LATEST_DEBUG", prerelease = true))
            .put(release("bookwave-release-2350"))
            .put(release("bookwave-release-$LATEST_RELEASE"))
            .put(release("bookwave-release-2500", draft = true))
        assertEquals(LATEST_DEBUG, selectUpdate(releases, UpdateChannel.Debug, INSTALLED)?.versionCode)
        assertEquals(LATEST_RELEASE, selectUpdate(releases, UpdateChannel.Release, INSTALLED)?.versionCode)
        assertNull(selectUpdate(releases, UpdateChannel.Release, LATEST_RELEASE))
        assertNull(selectUpdate(releases, UpdateChannel.Debug, LATEST_DEBUG + 1))
    }

    @Test
    fun wrongAssetUrlMissingHashAndWrongPrereleaseFlagAreIgnored() {
        val releases = JSONArray()
            .put(release("bookwave-release-2450", prerelease = true))
            .put(release("bookwave-release-2460", url = "https://example.org/bookwave-release-2460.apk"))
            .put(release("bookwave-release-2470", sha256 = ""))
            .put(release("bookwave-debug-2480", prerelease = false))
        assertNull(selectUpdate(releases, UpdateChannel.Release, INSTALLED))
        assertNull(selectUpdate(releases, UpdateChannel.Debug, INSTALLED))
    }

    @Test
    fun apkMustUpdateExactlyTheInstalledPackageAndSigner() {
        val installed = apk("org.homebord.bookwave.debug", INSTALLED, "aa")
        val candidate = apk(installed.packageName, LATEST_DEBUG, "aa")
        assertTrue(matchesInstalledApp(installed, candidate, LATEST_DEBUG))
        assertFalse(matchesInstalledApp(installed, apk(installed.packageName, LATEST_DEBUG, "bb"), LATEST_DEBUG))
        assertFalse(matchesInstalledApp(installed, apk("org.homebord.bookwave", LATEST_DEBUG, "aa"), LATEST_DEBUG))
        assertFalse(matchesInstalledApp(installed, candidate, LATEST_DEBUG + 1))
        assertFalse(matchesInstalledApp(installed, apk(installed.packageName, INSTALLED - 1, "aa"), INSTALLED - 1))
        assertFalse(matchesInstalledApp(installed, apk(installed.packageName, LATEST_DEBUG, null), LATEST_DEBUG))
    }

    private fun release(
        tag: String,
        prerelease: Boolean = false,
        draft: Boolean = false,
        url: String = "$DOWNLOAD_BASE/$tag/$tag.apk",
        sha256: String = "sha256:${"a".repeat(SHA256_HEX_LENGTH)}",
    ) = JSONObject()
        .put("tag_name", tag)
        .put("draft", draft)
        .put("prerelease", prerelease)
        .put(
            "assets",
            JSONArray().put(
                JSONObject()
                    .put("name", "$tag.apk")
                    .put("browser_download_url", url)
                    .put("digest", sha256)
                    .put("size", ASSET_BYTES),
            ),
        )

    // Robolectric runs this fixture at API 34, as specified above.
    @SuppressLint("NewApi")
    private fun apk(id: String, version: Long, signer: String?) = PackageInfo().apply {
        packageName = id
        setLongVersionCode(version)
        signingInfo = signer?.let {
            SigningInfo().also { info -> shadowOf(info).setSignatures(arrayOf(Signature(it))) }
        }
    }

    private companion object {
        const val INSTALLED = 2332L
        const val LATEST_RELEASE = 2360L
        const val LATEST_DEBUG = 2410L
        const val SHA256_HEX_LENGTH = 64
        const val ASSET_BYTES = 1_000
        const val DOWNLOAD_BASE =
            "https://github.com/AlexanderWilhelmsenBerg/Audiobookshelf-Manager-Claude/releases/download"
    }
}
