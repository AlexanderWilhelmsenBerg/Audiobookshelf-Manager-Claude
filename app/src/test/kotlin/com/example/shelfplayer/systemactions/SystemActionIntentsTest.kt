package com.example.shelfplayer.systemactions

import android.content.Intent
import androidx.core.net.toUri
import com.example.shelfplayer.core.model.ProfileId
import com.example.shelfplayer.systemactions.BookWaveAction.Command
import com.example.shelfplayer.widget.WidgetSleepTimerActivity
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemActionIntentsTest {
    @Test
    fun `every fixed command round trips to one allowlisted action`() {
        Command.entries.forEach { action ->
            assertEquals(
                action,
                SystemActionIntents.decode(
                    Intent(Intent.ACTION_VIEW, SystemActionIntents.uri(PACKAGE, action)),
                    PACKAGE,
                ),
            )
        }
    }

    @Test
    fun `intent rejects unrecognized parameters and alternate packages`() {
        listOf(
            "$PACKAGE://action/v1/play/book-7",
            "$PACKAGE://action/v1/play?bookId=book-7",
            "$PACKAGE://action/v1/play#play",
            "$PACKAGE://action/v1/%70lay",
            "$PACKAGE://action:5/v1/play",
            "$PACKAGE://action/v2/play",
            "org.homebord.bookwave://action/v1/play",
            "https://action/v1/play",
            "$PACKAGE://action/v1/unknown",
        ).forEach { assertNull(decode(it), it) }
    }

    @Test
    fun `only whole minutes in range are accepted for timer commands`() {
        assertEquals(BookWaveAction.StartSleepTimer(30.minutes), decode("$PACKAGE://action/v1/start-sleep-timer/30"))
        listOf("0", "01", "-1", "121", "2.5", "NaN", "30/40").forEach {
            assertNull(decode("$PACKAGE://action/v1/start-sleep-timer/$it"))
        }
    }

    @Test
    fun `widget timer opens a private popup with the rendered profile scope`() {
        val context = RuntimeEnvironment.getApplication()
        val profile = ProfileId("widget-profile")
        val intent = WidgetSleepTimerActivity.intent(context, profile)
        val component = assertNotNull(intent.component)
        val activity = context.packageManager.getActivityInfo(component, 0)

        assertEquals(WidgetSleepTimerActivity::class.java.name, component.className)
        assertFalse(activity.exported)
        assertEquals(profile, SystemActionIntents.expectedProfile(intent))
        assertEquals(Command.OpenSleepTimer, SystemActionIntents.decode(intent, context.packageName))
    }

    @Test
    fun `assistant feature parameters can only open supported screens`() {
        val intent = Intent(Intent.ACTION_VIEW)
        assertEquals(Command.OpenSearch, SystemActionIntents.decode(intent.putExtra("feature", "open-search"), PACKAGE))
        assertNull(SystemActionIntents.decode(intent.putExtra("feature", "play"), PACKAGE))
        assertNull(SystemActionIntents.decode(intent.putExtra("feature", "open-current-book"), PACKAGE))
    }

    private fun decode(value: String) = SystemActionIntents.decode(Intent(Intent.ACTION_VIEW, value.toUri()), PACKAGE)

    private companion object {
        const val PACKAGE = "org.homebord.bookwave.debug"
    }
}
