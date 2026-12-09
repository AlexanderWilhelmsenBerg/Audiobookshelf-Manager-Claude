package com.example.shelfplayer.systemactions

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.example.shelfplayer.MainActivity
import com.example.shelfplayer.R
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Kept in process so exported launcher aliases cannot forge navigation to a private item ID. */
@Singleton
internal class SystemNavigation @Inject constructor() {
    val pending = MutableStateFlow<SystemActionResult.Navigate?>(null)

    fun consume(request: SystemActionResult.Navigate): Boolean = pending.compareAndSet(request, null)
}

internal abstract class BookWaveActionActivity : ComponentActivity() {
    protected abstract val external: Boolean
    private var handled = false

    @Inject lateinit var actions: SystemActionDispatcher

    @Inject lateinit var navigation: SystemNavigation

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handled = savedInstanceState?.getBoolean(HANDLED) == true
        if (handled) finish()
    }

    override fun onPostResume() {
        super.onPostResume()
        if (handled) return
        handled = true
        lifecycleScope.launch {
            val action = runCatching { SystemActionIntents.decode(intent, packageName) }.getOrNull()
            if (action != null) {
                val expected = if (external) null else SystemActionIntents.expectedProfile(intent)
                deliver(actions.run(action, external, expected))
            }
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(HANDLED, handled)
        super.onSaveInstanceState(outState)
    }

    private fun deliver(result: SystemActionResult) {
        if (result is SystemActionResult.Navigate) {
            navigation.pending.value = result
            startActivity(
                Intent(
                    this,
                    MainActivity::class.java,
                ).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
            return
        }
        result.showActionMessage(this)
    }

    private companion object {
        const val HANDLED = "handled"
    }
}

@AndroidEntryPoint
internal class ExternalBookWaveActionActivity : BookWaveActionActivity() {
    override val external = true
}

@AndroidEntryPoint
internal class TrustedBookWaveActionActivity : BookWaveActionActivity() {
    override val external = false
}

internal fun SystemActionResult.showActionMessage(context: Context) {
    val message = when (this) {
        SystemActionResult.Locked -> R.string.system_actions_unlock
        SystemActionResult.Disabled -> R.string.system_actions_disabled
        SystemActionResult.Unavailable -> R.string.system_actions_unavailable
        SystemActionResult.Failed -> R.string.system_actions_failed
        SystemActionResult.Completed, is SystemActionResult.Navigate -> null
    }
    if (message != null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
