package com.example.shelfplayer.feature.tvpairing

import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TvRelayQueueTest {
    @Test
    fun `a fresh status check survives a dropped phone after the TV issued a challenge`() = runTest {
        val interrupted = TvPacket(TvOp.Begin, randomTvId())
        val reconnect = TvPacket(TvOp.Check, randomTvId())
        val queue = ArrayDeque(listOf(interrupted, reconnect))
        val replies = mutableListOf<TvPacket>()
        val pipe = TvPipe({ replies.add(it) }, { queue.removeFirstOrNull() ?: throw IOException("End of stream") })
        assertFailsWith<IOException> {
            pipe.serveRelay { channel, hello ->
                channel.respond(hello, { it }) { _, _ -> error("No command was approved") }
            }
        }
        assertEquals(listOf(interrupted.exchange, reconnect.exchange), replies.map { it.exchange })
    }
}
