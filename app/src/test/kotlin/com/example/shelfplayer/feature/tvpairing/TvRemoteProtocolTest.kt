package com.example.shelfplayer.feature.tvpairing

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvRemoteProtocolTest {
    private val link = TvLink.create("192.168.0.42", "Shield", true)

    @Test
    fun `only the paired peer can read a command and reflections are ignored`() {
        val command = TvPacket(TvOp.Stop, randomTvId(), randomTvId(), "book")
        val encoded = link.seal(command, fromTv = false)
        assertEquals(command, link.open(encoded, fromTv = false))
        assertFalse(encoded.contains("book"))
        assertNotEquals(encoded, link.seal(command, fromTv = false))
        assertNull(link.open(encoded, fromTv = true))
        assertNull(TvLink.create("", "Other", false).open(encoded, fromTv = false))
        assertNull(link.open(encoded.dropLast(5) + "12345", fromTv = false))
        assertNull(link.open("invalid", fromTv = false))
        assertFalse("$link".contains(link.topic))
    }

    @Test
    fun `a saved pair survives restart only for its original owner and role`() {
        val stored = link.encode("alice", receiver = false)
        val restored = requireNotNull(readTvLink(stored, "alice", receiver = false))
        val probe = TvPacket(TvOp.Check, randomTvId())
        assertEquals(probe, restored.open(link.seal(probe, false), false))
        assertEquals("Shield", restored.name)
        assertTrue(restored.away)
        assertNull(readTvLink(stored, "bob", receiver = false))
        assertNull(readTvLink(stored, "alice", receiver = true))
        assertNull(readTvLink("corrupt", "alice", receiver = false))
    }

    @Test
    fun `old approval cannot be replayed for another exchange or book`() {
        val challenge = TvPacket(TvOp.Playing, randomTvId(), randomTvId(), "a")
        val command = challenge.copy(op = TvOp.Stop)
        assertTrue(challenge.permits(command))
        assertFalse(challenge.copy(proof = randomTvId()).permits(command))
        assertFalse(challenge.copy(exchange = randomTvId()).permits(command))
        assertFalse(challenge.copy(book = "b").permits(command))
        assertFalse(challenge.permits(command.copy(op = TvOp.Position)))
        assertTrue(challenge.permits(command.copy(op = TvOp.Handoff, book = "b")))
    }

    @Test
    fun `handoff asks for the final checkpoint only after TV ready and awaits acknowledgement`() = runTest {
        val outbound = Channel<TvPacket>(Channel.UNLIMITED)
        val inbound = Channel<TvPacket>(Channel.UNLIMITED)
        var paused = false
        val pipe = TvPipe({ outbound.send(it) }, { inbound.receive() })
        val result = async {
            pipe.request(TvOp.Handoff, "b") {
                paused = true
                741L
            }
        }
        val hello = outbound.receive()
        val challenge = hello.copy(op = TvOp.Idle, proof = randomTvId())
        inbound.send(challenge)
        val start = outbound.receive()
        assertTrue(challenge.permits(start))
        assertFalse(paused)
        inbound.send(start.copy(op = TvOp.Ready))
        assertEquals(741L, outbound.receive().position)
        assertTrue(paused)
        assertFalse(result.isCompleted)
        inbound.send(start.copy(op = TvOp.Playing))
        assertEquals(TvOp.Playing, result.await()?.op)
    }

    @Test
    fun `rejection before ready and wrong book leave local playback alone`() = runTest {
        val sent = mutableListOf<TvPacket>()
        val pipe = TvPipe({ sent.add(it) }, {
            val op = if (sent.size == 1) TvOp.Idle else TvOp.Rejected
            sent.last().copy(op = op, proof = randomTvId())
        })
        assertNull(pipe.request(TvOp.Handoff, "a") { error("Unexpected pause") })
        sent.clear()
        assertNull(pipe.request(TvOp.Stop, "a") { error("Unexpected pause") })
        assertEquals(1, sent.size)
    }
}
