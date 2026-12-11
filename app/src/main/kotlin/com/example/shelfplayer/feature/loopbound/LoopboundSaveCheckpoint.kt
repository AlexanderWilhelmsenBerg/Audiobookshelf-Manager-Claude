package com.example.shelfplayer.feature.loopbound

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import java.io.IOException
import kotlin.coroutines.resume

/**
 * A native-owned page reads the same origin's save without handing a JavaScript interface to a game build.
 * The page can run offline and never loads assets from the active game package.
 */
internal class LoopboundSaveCheckpoint(private val context: Context, private val main: CoroutineDispatcher) {
    @SuppressLint("SetJavaScriptEnabled") // Only the fixed app-owned document runs in this WebView.
    suspend fun read(): String? {
        val document = context.assets.open(CHECKPOINT_ASSET).bufferedReader().use { it.readText() }
        val snapshot = withContext(main) {
            withTimeoutOrNull(CHECKPOINT_TIMEOUT_MS) {
                val browser = WebView(context)
                try {
                    browser.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                        blockNetworkLoads = true
                    }
                    browser.loadDataWithBaseURL(CHECKPOINT_URL, document, "text/html", "UTF-8", CHECKPOINT_URL)
                    when (browser.awaitCheckpoint()) {
                        "empty" -> CheckpointResult(null)
                        else -> CheckpointResult(browser.readSnapshot())
                    }
                } finally {
                    browser.stopLoading()
                    browser.destroy()
                }
            }
        } ?: throw IOException("Loopbound save checkpoint timed out.")
        return snapshot.raw
    }

    private suspend fun WebView.awaitCheckpoint(): String {
        while (true) {
            when (val state = readJavascript("window.bookWaveCheckpoint?.state ?? 'pending'") as? String) {
                "empty", "ready" -> return state
                "failed" -> throw IOException("Loopbound save could not be read.")
                else -> delay(CHECKPOINT_POLL_MS)
            }
        }
    }

    private suspend fun WebView.readSnapshot(): String {
        val size = (readJavascript("window.bookWaveCheckpoint.raw.length") as? Number)?.toLong()
            ?.takeIf { it in 1L..MAX_SAVE_CHARS }?.toInt() ?: throw IOException("Invalid Loopbound save length.")
        val result = StringBuilder(size)
        for (start in 0 until size step CHECKPOINT_CHUNK_CHARS) {
            val end = minOf(start + CHECKPOINT_CHUNK_CHARS, size)
            val part = readJavascript("window.bookWaveCheckpoint.raw.slice($start, $end)") as? String
            if (part?.length != end - start) throw IOException("Incomplete Loopbound save.")
            result.append(part)
        }
        return result.toString()
    }

    private suspend fun WebView.readJavascript(expression: String): Any? {
        val response = suspendCancellableCoroutine { continuation ->
            evaluateJavascript(expression) {
                if (continuation.isActive) continuation.resume(it)
            }
        }
        return response?.let { JSONTokener(it).nextValue() }
    }

    private data class CheckpointResult(val raw: String?)
}

private const val CHECKPOINT_ASSET = "bookwave/loopbound-save-checkpoint.html"
private const val CHECKPOINT_URL = "$LOOPBOUND_ORIGIN/bookwave-checkpoint/index.html"
private const val CHECKPOINT_TIMEOUT_MS = 8_000L
private const val CHECKPOINT_POLL_MS = 40L
private const val CHECKPOINT_CHUNK_CHARS = 32_768
private const val MAX_SAVE_CHARS = 8L * 1024 * 1024
