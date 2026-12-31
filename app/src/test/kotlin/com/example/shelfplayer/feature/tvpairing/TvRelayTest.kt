package com.example.shelfplayer.feature.tvpairing

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Both ends receive the same ntfy event, including their own echo. No public messages leave this test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvRelayTest {
    private val link = TvLink.create("192.168.1.5", "Shield", true)
    private val phone = TvAwayRelay.RelayListener(link, receiver = false)
    private val tv = TvAwayRelay.RelayListener(link, receiver = true)

    @Test
    fun `a mobile stop reaches only the TV and reports the stopped session`() = runTest {
        val receiver = TvPipe({ publish(it, true) }, { tv.incoming.receive() })
        val sender = TvPipe({ publish(it, false) }, { phone.incoming.receive() })
        var stopped = false
        val job = async {
            receiver.respond(receiver.receive(), { challenge ->
                if (stopped) challenge else challenge.copy(op = TvOp.Playing, book = "private-book")
            }) { command, _ ->
                stopped = command.op == TvOp.Stop
                stopped
            }
        }
        val response = sender.request(TvOp.Stop, "private-book") { error("Stop does not pause this phone") }
        job.await()
        assertTrue(stopped)
        assertEquals(TvOp.Idle, response?.op)
        assertNull(tv.incoming.tryReceive().getOrNull())
        assertNull(phone.incoming.tryReceive().getOrNull())
    }

    @Test
    fun `relay never publishes local only links or accepts unrelated events`() {
        val local = TvLink.create("", "Shield", false)
        assertFailsWith<IllegalArgumentException> { relayPublication(local, TvPacket(TvOp.Check, randomTvId()), false) }
        tv.accept("""{"event":"keepalive"}""")
        tv.accept("""{"event":"message","message":"play"}""")
        tv.accept("not an event")
        assertNull(tv.incoming.tryReceive().getOrNull())
    }

    private fun publish(packet: TvPacket, fromTv: Boolean) {
        val request = relayPublication(link, packet, fromTv)
        assertEquals("https", request.url.scheme)
        assertEquals("ntfy.sh", request.url.host)
        assertEquals("no", request.header("X-Cache"))
        assertEquals("no", request.header("X-Firebase"))
        assertNull(request.header("Authorization"))
        val output = Buffer()
        requireNotNull(request.body).writeTo(output)
        val encrypted = output.readUtf8()
        assertFalse(encrypted.contains("private-book"))
        val event = JSONObject().put("event", "message").put("message", encrypted).toString()
        tv.accept(event)
        phone.accept(event)
    }
}
