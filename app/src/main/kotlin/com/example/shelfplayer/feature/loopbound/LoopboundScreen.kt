package com.example.shelfplayer.feature.loopbound

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import com.example.shelfplayer.BuildConfig
import com.example.shelfplayer.R
import com.example.shelfplayer.ShelfPlayerApplication
import com.example.shelfplayer.core.common.log.LogCategory
import com.example.shelfplayer.core.common.log.LogField
import com.example.shelfplayer.core.common.log.Logger
import com.example.shelfplayer.core.common.log.error
import com.example.shelfplayer.core.common.log.info
import com.example.shelfplayer.core.designsystem.component.ShelfEmptyState
import com.example.shelfplayer.ui.glass.LocalPlayerChromeBottomInset
import java.io.ByteArrayInputStream
import java.io.File

private const val LOOPBOUND_ASSET_DIRECTORY = "loopbound"
private const val LOOPBOUND_ENTRY_FILE = "index.html"
private const val LOOPBOUND_ENTRY_PATH = "$LOOPBOUND_ASSET_DIRECTORY/$LOOPBOUND_ENTRY_FILE"
private const val LOOPBOUND_VERSION_PATH = "$LOOPBOUND_ASSET_DIRECTORY/$LOOPBOUND_VERSION_FILE"
private const val APP_ASSET_HOST = "appassets.androidplatform.net"
internal const val LOOPBOUND_ORIGIN = "https://$APP_ASSET_HOST"
private const val LOOPBOUND_URL = "$LOOPBOUND_ORIGIN/assets/$LOOPBOUND_ENTRY_PATH"
private const val LOOPBOUND_URL_PATH_PREFIX = "/assets/$LOOPBOUND_ASSET_DIRECTORY/"
private const val HTTP_STATUS_OK = 200
private const val HTTP_STATUS_FORBIDDEN = 403
private const val LOCAL_GAME_POLICY = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; " +
    "img-src 'self' data:; font-src 'self' data:; media-src 'self'; connect-src 'none'; worker-src 'none'; " +
    "base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
private const val HTTP_STATUS_NOT_FOUND = 404
private val LOOPBOUND_TOP_BAR_HEIGHT = 48.dp

/**
 * Hosts the web build of Loopbound as an ordinary BookWave destination.
 *
 * Playback deliberately does not cross this boundary: BookWave's Media3 service and mini player remain
 * the only audiobook playback owners while this screen is visible. Loopbound gets a private, local-only
 * HTTPS-like origin backed by APK assets, which lets its existing IndexedDB save adapter work without a
 * Capacitor shell and without giving the game permission to navigate to arbitrary remote content.
 */
@Composable
fun LoopboundRoute(onNavigateUp: () -> Unit, modifier: Modifier = Modifier) {
    LoopboundScreen(onNavigateUp = onNavigateUp, modifier = modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LoopboundScreen(onNavigateUp: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val hasBundle = remember(context) { context.hasLoopboundBundle() }
    val playerInset = LocalPlayerChromeBottomInset.current.coerceAtLeast(0.dp)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.loopbound_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateUp) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.navigate_back),
                        )
                    }
                },
                // This is a utility shell around a game rather than a content-heavy BookWave screen. Keep
                // the full 48dp navigation target while giving the embedded viewport more vertical room.
                expandedHeight = LOOPBOUND_TOP_BAR_HEIGHT,
            )
        },
    ) { innerPadding ->
        // The reported mini-player height excludes the navigation bar. The WebView has its own
        // fixed viewport, so it needs both clearances before the game lays out its controls.
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .padding(bottom = playerInset)
        if (hasBundle) {
            LoopboundWebView(modifier = contentModifier)
        } else {
            ShelfEmptyState(
                title = stringResource(R.string.loopbound_not_bundled_title),
                body = stringResource(R.string.loopbound_not_bundled_body),
                modifier = contentModifier,
            )
        }
    }
}

@Composable
private fun LoopboundWebView(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val logger = remember(context) { context.bookWaveLoggerOrNull() }
    val webView = remember(context, logger) { createLoopboundWebView(context, logger) }

    DisposableEffect(webView) {
        onDispose {
            // Loopbound saves and stops its game clock when the page becomes hidden. Pausing the WebView
            // before destruction gives that lifecycle transition a chance to run without loading any
            // replacement document that could escape the local-only navigation policy below.
            webView.onPause()
            webView.stopLoading()
            webView.destroy()
        }
    }

    AndroidView(
        factory = { webView },
        modifier = modifier,
        update = { view ->
            if (view.url == null) {
                view.loadUrl(LOOPBOUND_URL)
            }
        },
    )
}

@SuppressLint("SetJavaScriptEnabled") // Required by the bundled game; all non-game requests are blocked below.
internal fun createLoopboundWebView(context: Context, logger: Logger? = null): WebView = WebView(context).apply {
    // AndroidView measures the platform view from Compose, but the WebView also uses its own Android layout
    // bounds when establishing the CSS viewport and hit-test area. Make the host contract explicit instead
    // of leaving the newly-created view at its default params: Loopbound's 100%-height root must receive the
    // whole Compose slot, otherwise only the short rendered strip accepts vertical gestures while the rest
    // of the destination looks like a dark overlay.
    layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    )
    setBackgroundColor(android.graphics.Color.TRANSPARENT)
    WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)

    val downloaded = LoopboundPackages(context).active()
    val provider = WebView.getCurrentWebViewPackage()
    logger?.info(
        LogCategory.App,
        "Loopbound WebView host created",
        LogField.Public("provider", provider?.packageName ?: "unavailable"),
        LogField.Public("providerVersion", provider?.versionName ?: "unavailable"),
        LogField.Public("loopboundVersion", context.loopboundBundleVersion(downloaded)),
        LogField.Public("layerType", layerType),
    )

    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.cacheMode = WebSettings.LOAD_NO_CACHE
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.setSupportMultipleWindows(false)
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

    webViewClient = object : WebViewClient() {
        var pageStarts = 0
        var pageFinishes = 0
        var pageCommits = 0

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            pageStarts += 1
            logger?.info(
                LogCategory.App,
                "Loopbound WebView page started",
                LogField.Count("count", pageStarts),
                LogField.Public("location", url.loopboundDiagnosticLocation()),
                LogField.Public("hardwareAccelerated", view?.isHardwareAccelerated ?: false),
                LogField.Public("layerType", view?.layerType ?: -1),
            )
        }

        override fun onPageCommitVisible(view: WebView?, url: String?) {
            pageCommits += 1
            logger?.info(
                LogCategory.App,
                "Loopbound WebView page became visible",
                LogField.Count("count", pageCommits),
                LogField.Public("location", url.loopboundDiagnosticLocation()),
                LogField.Public("hardwareAccelerated", view?.isHardwareAccelerated ?: false),
                LogField.Public("layerType", view?.layerType ?: -1),
            )
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            pageFinishes += 1
            logger?.info(
                LogCategory.App,
                "Loopbound WebView page finished",
                LogField.Count("count", pageFinishes),
                LogField.Public("location", url.loopboundDiagnosticLocation()),
                LogField.Count("starts", pageStarts),
                LogField.Count("commits", pageCommits),
            )
        }

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest): WebResourceResponse =
            context.loadLoopboundAsset(request.url, downloaded)

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean =
            !request.url.isLoopboundAssetUrl()

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            logger?.error(
                LogCategory.App,
                "Loopbound WebView render process exited",
                LogField.Public("didCrash", detail?.didCrash() ?: false),
                LogField.Public("priorityAtExit", detail?.rendererPriorityAtExit() ?: -1),
                LogField.Count("starts", pageStarts),
                LogField.Count("commits", pageCommits),
                LogField.Count("finishes", pageFinishes),
            )
            view?.destroy()
            return true
        }
    }
}

internal fun Context.loadLoopboundAsset(uri: Uri, downloaded: File?): WebResourceResponse {
    val assetPath = uri.toLoopboundAssetPath() ?: return blockedResponse()
    return runCatching {
        val extension = assetPath.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        val input = if (downloaded == null) {
            assets.open(assetPath)
        } else {
            File(downloaded, assetPath.removePrefix("$LOOPBOUND_ASSET_DIRECTORY/")).inputStream()
        }
        WebResourceResponse(
            mimeType,
            mimeType.responseEncoding(),
            HTTP_STATUS_OK,
            "OK",
            mapOf("Content-Security-Policy" to LOCAL_GAME_POLICY, "Cache-Control" to "no-store"),
            input,
        )
    }.getOrElse {
        notFoundResponse()
    }
}

private fun Uri.toLoopboundAssetPath(): String? {
    if (!isLoopboundAssetUrl()) return null
    val assetPath = path.orEmpty().removePrefix("/assets/")
    return assetPath.takeIf(::safeLoopboundPath)
}

private fun Uri.isLoopboundAssetUrl(): Boolean =
    scheme == "https" && authority == APP_ASSET_HOST && path.orEmpty().startsWith(LOOPBOUND_URL_PATH_PREFIX)

private fun Context.bookWaveLoggerOrNull(): Logger? = (applicationContext as? ShelfPlayerApplication)?.logger

internal fun Context.loopboundBundleVersion(downloaded: File? = LoopboundPackages(this).active()): String {
    if (downloaded != null) return downloaded.downloadedLoopboundRevision()
    return runCatching {
        assets.open(LOOPBOUND_VERSION_PATH).bufferedReader().use { reader ->
            reader.readLine().orEmpty().trim().ifEmpty { "empty" }
        }
    }.getOrElse { "unavailable" }
}

private fun String?.loopboundDiagnosticLocation(): String {
    if (this == null) return "null"
    val uri = toUri()
    return if (uri.isLoopboundAssetUrl()) uri.path.orEmpty() else "non-loopbound"
}

private fun Context.hasLoopboundBundle(): Boolean = LoopboundPackages(this).active() != null || runCatching {
    assets.open(LOOPBOUND_ENTRY_PATH).use { Unit }
}.isSuccess

private fun String.responseEncoding(): String? = when (this) {
    "application/javascript",
    "application/json",
    "image/svg+xml",
    -> Charsets.UTF_8.name()

    else -> if (startsWith("text/")) Charsets.UTF_8.name() else null
}

private fun blockedResponse(): WebResourceResponse = errorResponse(HTTP_STATUS_FORBIDDEN, "Blocked by BookWave")

private fun notFoundResponse(): WebResourceResponse = errorResponse(HTTP_STATUS_NOT_FOUND, "Not Found")

private fun errorResponse(statusCode: Int, reasonPhrase: String): WebResourceResponse = WebResourceResponse(
    "text/plain",
    Charsets.UTF_8.name(),
    statusCode,
    reasonPhrase,
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)
