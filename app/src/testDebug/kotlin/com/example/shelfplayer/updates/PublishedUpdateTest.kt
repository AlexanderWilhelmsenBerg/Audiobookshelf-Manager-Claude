package com.example.shelfplayer.updates

import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PublishedUpdateTest {
    @Test
    fun highestVersionCodeWinsWithinTheInstalledChannel() {
        val releases = JSONArray()
            .put(release("bookwave-debug-2410", prerelease = true))
            .put(release("bookwave-release-2350"))
            .put(release("bookwave-release-2360"))
            .put(release("bookwave-release-2500", draft = true))
        assertEquals(2410L, selectUpdate(releases, UpdateChannel.Debug, 2332)?.versionCode)
        assertEquals(2360L, selectUpdate(releases, UpdateChannel.Release, 2332)?.versionCode)
        assertNull(selectUpdate(releases, UpdateChannel.Release, 2360))
        assertNull(selectUpdate(releases, UpdateChannel.Debug, 2411))
    }

    @Test
    fun wrongAssetUrlMissingHashAndWrongPrereleaseFlagAreIgnored() {
        val releases = JSONArray()
            .put(release("bookwave-release-2450", prerelease = true))
            .put(release("bookwave-release-2460", url = "https://example.org/bookwave-release-2460.apk"))
            .put(release("bookwave-release-2470", sha256 = ""))
            .put(release("bookwave-debug-2480", prerelease = false))
        assertNull(selectUpdate(releases, UpdateChannel.Release, 2332))
        assertNull(selectUpdate(releases, UpdateChannel.Debug, 2332))
    }

    @Test
    fun apkMustUpdateExactlyTheInstalledPackageAndSigner() {
        val installed = apk("org.homebord.bookwave.debug", 2332, "aa")
        assertTrue(matchesInstalledApp(installed, apk(installed.packageName, 2340, "aa"), 2340))
        assertFalse(matchesInstalledApp(installed, apk(installed.packageName, 2340, "bb"), 2340))
        assertFalse(matchesInstalledApp(installed, apk("org.homebord.bookwave", 2340, "aa"), 2340))
        assertFalse(matchesInstalledApp(installed, apk(installed.packageName, 2340, "aa"), 2341))
        assertFalse(matchesInstalledApp(installed, apk(installed.packageName, 2331, "aa"), 2331))
        assertFalse(matchesInstalledApp(installed, apk(installed.packageName, 2340, null), 2340))
    }

    private fun release(
        tag: String,
        prerelease: Boolean = false,
        draft: Boolean = false,
        url: String = "$DOWNLOAD_BASE/$tag/$tag.apk",
        sha256: String = "sha256:${"a".repeat(64)}",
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
                    .put("size", 1_000),
            ),
        )

    private fun apk(id: String, version: Long, signer: String?) = PackageInfo().apply {
        packageName = id
        setLongVersionCode(version)
        signingInfo = signer?.let {
            SigningInfo().also { info -> shadowOf(info).setSignatures(arrayOf(Signature(it))) }
        }
    }

    private companion object {
        const val DOWNLOAD_BASE =
            "https://github.com/AlexanderWilhelmsenBerg/Audiobookshelf-Manager-Claude/releases/download"
    }
}
