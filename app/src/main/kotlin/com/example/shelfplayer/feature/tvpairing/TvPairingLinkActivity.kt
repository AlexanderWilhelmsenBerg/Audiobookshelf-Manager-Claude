package com.example.shelfplayer.feature.tvpairing

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.example.shelfplayer.BuildConfig

private const val PAIRING_PATH = "/pair-tv"
private const val DEBUG_PAIRING_PATH = "/pair-tv/debug"
private const val PAIRING_ORIGIN = "https://${BuildConfig.BOOKWAVE_TV_PAIRING_HOST}"

internal fun tvPairingAppLink(offer: String, debug: Boolean = BuildConfig.DEBUG): String {
    val path = if (debug) DEBUG_PAIRING_PATH else PAIRING_PATH
    // Fragments are passed to the app by Android and stay out of HTTP requests to the link host.
    return "$PAIRING_ORIGIN$path#${offer.removePrefix(TV_PAIRING_SCHEME)}"
}

internal fun tvPairingLinkPayload(raw: String): String {
    if (raw.startsWith("$PAIRING_ORIGIN$PAIRING_PATH#") || raw.startsWith("$PAIRING_ORIGIN$DEBUG_PAIRING_PATH#")) {
        return TV_PAIRING_SCHEME + raw.substringAfter('#')
    }
    return raw
}

/** The public entry point can open the comparison screen with a valid offer. It cannot authorize pairing. */
class TvPairingLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (supportsTvPairingFrom(resources.configuration.uiMode) && intent.action == Intent.ACTION_VIEW) {
            val payload = tvPairingLinkPayload(intent.dataString.orEmpty())
            if (readTvPairingTarget(payload) != null) {
                startActivity(Intent(this, PairTvActivity::class.java).putExtra(TV_PAIRING_LINK_EXTRA, payload))
            }
        }
        finish()
    }
}

internal const val TV_PAIRING_LINK_EXTRA = "com.example.shelfplayer.extra.TV_PAIRING_LINK"
