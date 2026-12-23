package com.example.shelfplayer.feature.tvpairing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private const val RELAY = "https://ntfy.sh/"
private const val OPEN_TIMEOUT = 9_000L
private const val MAX_EVENT = 8_192
private const val MESSAGE_BUFFER = 12

/** Separate client, no Audiobookshelf interceptors, cookies, redirects, retries or credential headers. */
@Singleton
internal class TvAwayRelay @Inject constructor() {
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(OPEN_TIMEOUT, TimeUnit.MILLISECONDS)
            .pingInterval(30, TimeUnit.SECONDS).build()
    }

    suspend fun send(link: TvLink, exchange: suspend (TvPipe) -> TvPacket?): TvPacket? =
        withTimeoutOrNull(TRANSACTION_TIMEOUT) { connected(link, receiver = false, exchange) }

    suspend fun listen(link: TvLink, handle: suspend (TvPipe, TvPacket) -> Unit) {
        connected(link, receiver = true) { pipe -> pipe.serveRelay(handle) }
    }

    private suspend fun <T> connected(link: TvLink, receiver: Boolean, block: suspend (TvPipe) -> T): T {
        require(link.away)
        val listener = RelayListener(link, receiver)
        val socket = client.newWebSocket(Request.Builder().url(RELAY + link.topic + "/ws").build(), listener)
        try {
            if (withTimeoutOrNull(OPEN_TIMEOUT) { listener.ready.await() } != true) throw IOException("Relay offline")
            return block(
                TvPipe(
                    send = { packet ->
                        currentCoroutineContext().ensureActive()
                        publish(relayPublication(link, packet, receiver))
                    },
                    receive = { listener.incoming.receiveCatching().getOrNull() ?: throw IOException("Relay closed") },
                ),
            )
        } finally {
            socket.cancel()
        }
    }

    private fun publish(request: Request) {
        client.newCall(request).execute().use {
            if (!it.isSuccessful) throw IOException("Relay delivery unavailable")
        }
    }

    internal class RelayListener(private val link: TvLink, private val receiver: Boolean) : WebSocketListener() {
        val ready = CompletableDeferred<Boolean>()
        val incoming = Channel<TvPacket>(MESSAGE_BUFFER)

        override fun onMessage(webSocket: WebSocket, text: String) = accept(text)

        fun accept(text: String) {
            if (text.length > MAX_EVENT) return
            try {
                val event = JSONObject(text)
                when (event.optString("event")) {
                    "open" -> ready.complete(true)
                    "message" -> link.open(event.optString("message"), fromTv = !receiver)?.let { incoming.trySend(it) }
                }
            } catch (_: JSONException) {
                // An invalid or unrelated relay event cannot affect playback.
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = close()
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = close()
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = close()

        private fun close() {
            ready.complete(false)
            incoming.close()
        }
    }
}

internal fun relayPublication(link: TvLink, packet: TvPacket, fromTv: Boolean): Request {
    require(link.away)
    return Request.Builder().url(RELAY + link.topic)
        .header("X-Cache", "no").header("X-Firebase", "no")
        .post(link.seal(packet, fromTv).toRequestBody()).build()
}

private class NewRequestException(val hello: TvPacket) : IOException()
private val TvPacket.opensRequest get() = op == TvOp.Check || op == TvOp.Begin

/** A phone can change networks or disconnect between the TV challenge and its answer.
 * Never consume the next independent request as an answer to an abandoned exchange. */
internal suspend fun TvPipe.serveRelay(handle: suspend (TvPipe, TvPacket) -> Unit) {
    val conversation = TvPipe(send) {
        val packet = receive()
        if (packet.opensRequest) throw NewRequestException(packet)
        packet
    }
    var pending: TvPacket? = null
    while (true) {
        val hello = pending ?: receive()
        pending = try {
            if (hello.opensRequest) withTimeoutOrNull(TRANSACTION_TIMEOUT) { handle(conversation, hello) }
            null
        } catch (restart: NewRequestException) {
            restart.hello
        }
    }
}
