package com.example.shelfplayer.feature.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.core.graphics.createBitmap
import java.io.File
import kotlin.test.assertTrue

/** Robolectric native rendering uses the Compose root directly since there is no display compositor. */
@OptIn(InternalComposeUiApi::class)
internal fun ComposeTestRule.recordTvScreen(name: String) {
    val view = (onRoot().fetchSemanticsNode().root as ViewRootForTest).view
    val bitmap = runOnIdle {
        createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }
    val output = File("build/reports/output-presentation/$name.png")
    requireNotNull(output.parentFile).mkdirs()
    output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
}
