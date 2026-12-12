package com.example.shelfplayer.companion

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import com.example.shelfplayer.R
import com.example.shelfplayer.core.database.entity.ProfileEntity
import com.example.shelfplayer.core.model.ProfileId
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Approval runs in the host and returns only which host the user approved. */
@AndroidEntryPoint
class CompanionApprovalActivity : ComponentActivity() {
    @Inject internal lateinit var host: CompanionLinkHost
    private val profiles = MutableStateFlow<List<ProfileEntity>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val caller = CompanionLinkProtocol.COMPANION
        val installation = CompanionLinkProtocol.installation(
            intent.getStringExtra(CompanionLinkProtocol.INSTALLATION),
        )
        val trusted = packageName in CompanionLinkProtocol.hosts && callingPackage == caller &&
            CompanionLinkProtocol.sameSigner(this, caller)
        if (installation == null || !trusted) {
            finish()
            return
        }

        lifecycleScope.launch { profiles.value = host.eligibleProfiles() }
        setContent {
            val eligible by profiles.collectAsState()
            MaterialTheme {
                CompanionPanel {
                    Text(
                        stringResource(R.string.companion_approve_title),
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Text(stringResource(R.string.companion_approve_summary))
                    when {
                        eligible == null -> CircularProgressIndicator()

                        eligible.isNullOrEmpty() -> Text(stringResource(R.string.companion_approve_empty))

                        else -> eligible.orEmpty().forEach { profile ->
                            Button(onClick = { approve(installation, profile) }) { Text(profile.displayName) }
                        }
                    }
                    TextButton(onClick = { finish() }) { Text(stringResource(R.string.companion_cancel)) }
                }
            }
        }
    }

    private fun approve(installation: String, profile: ProfileEntity) {
        profiles.value = null
        lifecycleScope.launch {
            if (host.approve(installation, ProfileId(profile.profileId))) {
                setResult(RESULT_OK, Intent().putExtra(CompanionLinkProtocol.HOST, packageName))
                finish()
            } else {
                profiles.value = host.eligibleProfiles()
            }
        }
    }
}
