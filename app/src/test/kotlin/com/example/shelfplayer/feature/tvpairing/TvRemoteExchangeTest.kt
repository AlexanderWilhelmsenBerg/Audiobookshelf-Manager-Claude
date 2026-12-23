package com.example.shelfplayer.feature.tvpairing

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class TvRemoteExchangeTest {
    private val sockets = Executors.newFixedThreadPool(2).asCoroutineDispatcher()

    @After
    fun closeSockets() = sockets.close()

    @Test
    fun `a lost reply never retries the same stop through the relay`() = runTest {
        val route = TvCommandRoute { true }
        val pipe = TvPipe({ throw IOException("Lost reply") }, { error("Unused") })
        val command = TvPacket(TvOp.Stop, randomTvId(), randomTvId(), "active")
        val result = route.attempt {
            route.guarded(pipe).send(command)
            command
        }
        assertNull(result)
        assertNull(route.attempt { error("Must not repeat an ambiguous command") })
    }

    @Test
    fun `local probe failure allows fallback but revocation prevents submission`() = runTest {
        var authorized = true
        val route = TvCommandRoute { authorized }
        val pipe = TvPipe({ throw IOException("Disconnected") }, { error("Unused") })
        val hello = TvPacket(TvOp.Begin, randomTvId())
        assertNull(
            route.attempt {
                route.guarded(pipe).send(hello)
                hello
            },
        )
        assertEquals(hello, route.attempt { hello })
        authorized = false
        assertNull(route.attempt { error("Peer no longer approved") })
    }

    @Test
    fun `loopback TV and phone transfer a settled position and continue controlling after reconnect`() = runBlocking {
        val address = InetAddress.getLoopbackAddress()
        val tv = TvLink.create("", "Living room", false)
        val phone = requireNotNull(readTvLink(tv.encode("user", false), "user", false))
        var current = TvOp.Idle
        var position = 0L
        ServerSocket(0, 2, address).use { server ->
            server.soTimeout = 5000
            suspend fun exchange(op: TvOp): TvOp? {
                val receiver = async(sockets) {
                    server.accept().use { client ->
                        client.soTimeout = 5000
                        val pipe = client.tvPipe(tv, receiver = true)
                        pipe.respond(
                            pipe.receive(),
                            {
                                it.copy(
                                    op = current,
                                    book = if (current ==
                                        TvOp.Idle
                                    ) {
                                        ""
                                    } else {
                                        "b"
                                    },
                                    position = position,
                                )
                            },
                        ) { command, checkpoint ->
                            current = when (command.op) {
                                TvOp.Handoff -> {
                                    position = checkpoint().inWholeMilliseconds
                                    TvOp.Playing
                                }

                                TvOp.Pause -> TvOp.Paused

                                TvOp.Play -> TvOp.Playing

                                TvOp.Stop -> TvOp.Idle

                                TvOp.Check, TvOp.Begin, TvOp.Idle, TvOp.Playing, TvOp.Paused,
                                TvOp.Back, TvOp.Forward, TvOp.Ready, TvOp.Position, TvOp.Rejected,
                                ->
                                    error("Unexpected mutation")
                            }
                            true
                        }
                    }
                }
                val result = withContext(sockets) {
                    Socket(address, server.localPort).use { socket ->
                        socket.soTimeout = 5000
                        socket.tvPipe(phone, receiver = false).request(op, "b") { 12_345L }
                    }
                }
                receiver.await()
                return result?.op
            }
            assertEquals(TvOp.Idle, exchange(TvOp.Check))
            assertEquals(TvOp.Playing, exchange(TvOp.Handoff))
            assertEquals(12_345.milliseconds, position.milliseconds)
            assertEquals(TvOp.Paused, exchange(TvOp.Pause))
            assertEquals(TvOp.Playing, exchange(TvOp.Play))
            assertEquals(TvOp.Idle, exchange(TvOp.Stop))
        }
    }

    @Test
    fun `a replayed stop cannot mutate the next conversation even with the same exchange ID`() = runTest {
        val original = TvPacket(TvOp.Begin, randomTvId())
        val earlier = original.copy(op = TvOp.Stop, proof = randomTvId(), book = "b")
        var changed = false
        val pipe = TvPipe({}, { earlier })
        pipe.respond(original, { it.copy(op = TvOp.Playing, book = "b") }) { _, _ ->
            changed = true
            true
        }
        assertFalse(changed)
    }

    @Test
    fun `a rejected TV open returns failure without requesting a phone checkpoint`() = runTest {
        val toTv = Channel<TvPacket>(Channel.UNLIMITED)
        val toPhone = Channel<TvPacket>(Channel.UNLIMITED)
        val tv = TvPipe({ toPhone.send(it) }, { toTv.receive() })
        val phone = TvPipe({ toTv.send(it) }, { toPhone.receive() })
        val reply = async { tv.respond(tv.receive(), { it }) { _, _ -> false } }
        val result = phone.request(TvOp.Handoff, "b") { error("Phone must remain playing") }
        reply.await()
        assertNull(result)
        assertTrue(reply.isCompleted)
    }
}
