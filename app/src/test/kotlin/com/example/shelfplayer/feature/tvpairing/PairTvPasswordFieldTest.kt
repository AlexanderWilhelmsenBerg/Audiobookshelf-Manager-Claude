package com.example.shelfplayer.feature.tvpairing

import android.content.Context
import android.view.View
import android.view.autofill.AutofillValue
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PairTvPasswordFieldTest {
    @Test
    fun `Android Autofill fills the password field without saving it in the view hierarchy`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var enteredPassword = ""
        val field = createPairTvPasswordInput(context, "Password") { enteredPassword = it }

        field.autofill(AutofillValue.forText("example-password"))

        assertEquals("example-password", enteredPassword)
        assertTrue(View.AUTOFILL_HINT_PASSWORD in field.autofillHints.orEmpty())
        assertFalse(field.isSaveEnabled)
    }
}
