package com.example.shelfplayer.feature.tvpairing

import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val KEY_BYTES = 32
private const val ROUTE_BYTES = 16
private const val IV_BYTES = 12
private const val TAG_BITS = 128
private const val MAX_NAME = 60
private const val MAX_IDENTIFIER = 512
private const val PROBE_TIMEOUT = 8_000L
internal const val MAX_TV_FRAME = 3072
private val encoder = Base64.getUrlEncoder().withoutPadding()
private val random = SecureRandom()

internal fun randomTvId(): String = encoder.encodeToString(ByteArray(ROUTE_BYTES).also(random::nextBytes))

/** The relay sees a random routing label. Its bytes are independent of the secret key. */
internal class TvLink(val host: String, val name: String, val away: Boolean, private val material: ByteArray) {
    init {
        require(material.size == KEY_BYTES + ROUTE_BYTES && name.length in 1..MAX_NAME)
        require(host.isEmpty() || readTvPairingAddress(host) != null)
    }

    val topic = "bw_" + encoder.encodeToString(material.copyOfRange(KEY_BYTES, material.size))
    private val key = SecretKeySpec(material, 0, KEY_BYTES, "AES")

    fun encode(owner: String, receiver: Boolean): String = encoder.encodeToString(
        binary {
            writeUTF(owner)
            writeBoolean(receiver)
            writeUTF(host)
            writeUTF(name)
            writeBoolean(away)
            write(material)
        },
    )

    fun writeEnrollment(out: DataOutputStream) {
        out.writeUTF(name)
        out.write(material)
        out.flush()
    }

    fun seal(packet: TvPacket, fromTv: Boolean): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        require(cipher.iv.size == IV_BYTES)
        cipher.updateAAD(context(fromTv))
        return encoder.encodeToString(cipher.iv + cipher.doFinal(packet.bytes())).also {
            require(it.length <= MAX_TV_FRAME)
        }
    }

    fun open(text: String, fromTv: Boolean): TvPacket? = decode(text) { raw ->
        require(raw.size > IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES))
        cipher.updateAAD(context(fromTv))
        val plain = cipher.doFinal(raw, IV_BYTES, raw.size - IV_BYTES)
        DataInputStream(ByteArrayInputStream(plain)).use { input ->
            TvPacket(
                TvOp.valueOf(input.readUTF()),
                input.readUTF(),
                input.readUTF(),
                input.readUTF(),
                input.readLong(),
                input.readLong(),
            ).also { require(input.available() == 0) }
        }
    }

    private fun context(fromTv: Boolean) = "bookwave/1/$topic/$fromTv".toByteArray()

    override fun toString() = "TvLink(<redacted>)"

    companion object {
        fun create(host: String, name: String, away: Boolean) =
            TvLink(host, name.take(MAX_NAME), away, ByteArray(KEY_BYTES + ROUTE_BYTES).also(random::nextBytes))

        fun readEnrollment(input: DataInputStream, host: String, away: Boolean): TvLink {
            val name = input.readUTF()
            if (name.length !in 1..MAX_NAME || name.any(Char::isISOControl)) throw IOException("Invalid TV name")
            return TvLink(host, name, away, ByteArray(KEY_BYTES + ROUTE_BYTES).also(input::readFully))
        }
    }
}

internal fun readTvLink(text: String, owner: String, receiver: Boolean): TvLink? = decode(text) { bytes ->
    DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        require(input.readUTF() == owner && input.readBoolean() == receiver)
        TvLink(
            input.readUTF(),
            input.readUTF(),
            input.readBoolean(),
            ByteArray(KEY_BYTES + ROUTE_BYTES).also(input::readFully),
        ).also { require(input.available() == 0) }
    }
}

private fun <T> decode(text: String, parse: (ByteArray) -> T): T? = try {
    require(text.length in 1..MAX_TV_FRAME)
    val bytes = Base64.getUrlDecoder().decode(text)
    require(encoder.encodeToString(bytes) == text)
    parse(bytes)
} catch (_: IOException) {
    null
} catch (_: IllegalArgumentException) {
    null
} catch (_: GeneralSecurityException) {
    null
}

private fun binary(write: DataOutputStream.() -> Unit): ByteArray =
    ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use(write) }.toByteArray()

internal enum class TvOp {
    Check,
    Begin,
    Idle,
    Playing,
    Paused,
    Play,
    Pause,
    Back,
    Forward,
    Stop,
    Handoff,
    Ready,
    Position,
    Rejected,
}

internal data class TvPacket(
    val op: TvOp,
    val exchange: String,
    val proof: String = "",
    val book: String = "",
    val position: Long = 0,
    val length: Long = 0,
) {
    init {
        require(exchange.isNotEmpty() && book.toByteArray().size <= MAX_IDENTIFIER)
    }

    val status get() = op == TvOp.Idle || op == TvOp.Playing || op == TvOp.Paused

    fun matches(other: TvPacket) = exchange == other.exchange && proof.isNotEmpty() && proof == other.proof

    fun permits(command: TvPacket): Boolean = status && matches(command) && command.book.isNotBlank() &&
        (command.op == TvOp.Handoff || (command.book == book && command.op in controls))

    fun bytes() = binary {
        writeUTF(op.name)
        writeUTF(exchange)
        writeUTF(proof)
        writeUTF(book)
        writeLong(position)
        writeLong(length)
    }

    override fun toString() = "TvPacket($op)"

    private companion object {
        val controls = setOf(TvOp.Play, TvOp.Pause, TvOp.Stop, TvOp.Back, TvOp.Forward)
    }
}

/** One fresh, one-command conversation. Never retry a mutation after losing its acknowledgement. */
internal class TvPipe(val send: suspend (TvPacket) -> Unit, val receive: suspend () -> TvPacket) {
    suspend fun request(op: TvOp, book: String, release: suspend () -> Long?): TvPacket? {
        val hello = TvPacket(if (op == TvOp.Check) TvOp.Check else TvOp.Begin, randomTvId())
        send(hello)
        val status = withTimeoutOrNull(PROBE_TIMEOUT) { receive() }
            ?.takeIf { it.exchange == hello.exchange && it.status } ?: return null
        if (op == TvOp.Check) return status
        val command = status.copy(op = op, book = book)
        if (!status.permits(command)) return null
        send(command)
        return finish(command, release)
    }

    private suspend fun finish(command: TvPacket, release: suspend () -> Long?): TvPacket? {
        if (command.op == TvOp.Handoff) {
            val ready = receive()
            if (ready.op != TvOp.Ready || !command.matches(ready) || ready.book != command.book) return null
            send(command.copy(op = TvOp.Position, position = release() ?: return null))
        }
        return receive().takeIf { reply ->
            reply.status && command.matches(reply) && confirmsTarget(command, reply)
        }
    }

    // Stop may legitimately report Idle. Only a handoff needs proof of the transferred book.
    private fun confirmsTarget(command: TvPacket, reply: TvPacket): Boolean =
        command.op != TvOp.Handoff || (reply.book == command.book && reply.op != TvOp.Idle)
}
