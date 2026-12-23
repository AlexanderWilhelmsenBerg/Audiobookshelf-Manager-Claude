package com.example.shelfplayer.feature.tvpairing

import com.example.shelfplayer.core.model.auth.AuthToken
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.util.Base64

internal const val TV_PAIRING_SCHEME = "bookwave-tv://pair/"
private const val OFFER_PREFIX = TV_PAIRING_SCHEME + "v1/"
private const val OFFER_FIELDS = 4
private const val CERTIFICATE_FIELD = 2
private const val CHALLENGE_FIELD = 3
private const val MAX_OFFER_LENGTH = 144
private const val MAX_PORT = 65535
private const val MAX_OCTET = 255
private const val PAIRING_VERSION = 1
private const val PLAYBACK_VERSION = 2
private const val PLAYBACK_PREFIX = "bookwave-tv://play/v1/"
private const val MAX_SERVER_URL_BYTES = 2048
private const val MAX_TOKEN_BYTES = 8192
private const val COMPARISON_CODE_UPPER_BOUND = 1_000_000
private const val COMPARISON_CODE_DIGITS = 6
internal const val TV_PAIRING_CHALLENGE_BYTES = 32

private val base64Encoder = Base64.getUrlEncoder().withoutPadding()
private val base64Decoder = Base64.getUrlDecoder()
private val offerChunk = Regex("[A-Za-z0-9_-]{43}")
private val addressShape = Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")

internal data class TvPairingOffer(val qrValue: String, val confirmationCode: String) {
    override fun toString(): String = "TvPairingOffer(<redacted>)"
}

internal class TvPairingTarget(
    val address: Inet4Address,
    val port: Int,
    val certificatePin: ByteArray,
    val nonce: ByteArray,
) {
    fun publicOffer(): TvPairingOffer = TvPairingOffer(
        qrValue = OFFER_PREFIX + listOf(
            address.hostAddress,
            port,
            base64Encoder.encodeToString(certificatePin),
            base64Encoder.encodeToString(nonce),
        ).joinToString("/"),
        confirmationCode = comparisonCode(),
    )

    fun comparisonCode(): String {
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(certificatePin + nonce)
        val verificationNumber = ByteBuffer.wrap(fingerprint).getInt().toUInt() % COMPARISON_CODE_UPPER_BOUND.toUInt()
        return verificationNumber.toString().padStart(COMPARISON_CODE_DIGITS, '0')
    }

    override fun toString(): String = "TvPairingTarget(<redacted>)"
}

internal class TvPairingSession(val serverUrl: String, val refreshToken: AuthToken)

internal fun readTvPairingCode(raw: String): String? = readTvPairingTarget(raw)?.comparisonCode()

internal fun TvPairingTarget.playbackOffer(): TvPairingOffer {
    val pairing = publicOffer()
    return pairing.copy(qrValue = PLAYBACK_PREFIX + pairing.qrValue.removePrefix(OFFER_PREFIX))
}

internal fun readTvPlaybackTarget(raw: String): TvPairingTarget? =
    if (raw.startsWith(PLAYBACK_PREFIX)) readTvPairingTarget(OFFER_PREFIX + raw.removePrefix(PLAYBACK_PREFIX)) else null

/** A fresh opaque reference for one account and book. No server address, title or credential crosses the link. */
internal fun tvBookReference(nonce: ByteArray, server: String, username: String, item: String): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(nonce)
    for (field in listOf(server.trimEnd('/'), username, item)) {
        val bytes = field.toByteArray()
        digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
        digest.update(bytes)
    }
    return digest.digest()
}

internal fun readTvPairingTarget(raw: String): TvPairingTarget? {
    val payload = tvPairingLinkPayload(raw)
    if (payload.length > MAX_OFFER_LENGTH || !payload.startsWith(OFFER_PREFIX)) return null
    val fields = payload.removePrefix(OFFER_PREFIX).split('/')
    if (fields.size != OFFER_FIELDS) return null
    return readTvPairingTarget(fields)
}

private fun readTvPairingTarget(fields: List<String>): TvPairingTarget? {
    val (host, rawPort) = fields
    val port = rawPort.toIntOrNull()?.takeIf { it in 1..MAX_PORT && it.toString() == rawPort }
    val address = readTvPairingAddress(host)
    if (port == null || address == null) return null

    val pin = decodeOfferChunk(fields[CERTIFICATE_FIELD])
    val nonce = decodeOfferChunk(fields[CHALLENGE_FIELD])
    return if (pin == null || nonce == null) null else TvPairingTarget(address, port, pin, nonce)
}

private fun decodeOfferChunk(raw: String): ByteArray? = raw
    .takeIf(offerChunk::matches)
    ?.let(base64Decoder::decode)
    ?.takeIf { base64Encoder.encodeToString(it) == raw }

internal fun readTvPairingAddress(raw: String): Inet4Address? {
    if (!addressShape.matches(raw)) return null
    val octets = raw.split('.').map { part ->
        val value = part.toInt()
        if (value !in 0..MAX_OCTET || value.toString() != part) return null
        value.toByte()
    }.toByteArray()
    return (InetAddress.getByAddress(octets) as Inet4Address).takeIf(Inet4Address::isTvPairingLanAddress)
}

@Suppress("MagicNumber")
internal fun Inet4Address.isTvPairingLanAddress(): Boolean {
    val (first, second) = address
    // RFC 1918: 10/8, 172.16/12, 192.168/16. This also rejects loopback and link-local.
    return when (first.toUByte().toInt()) {
        10 -> true
        172 -> second.toUByte().toInt() in 16..31
        192 -> second.toUByte().toInt() == 168
        else -> false
    }
}

internal fun DataOutputStream.writeTvPairingChallenge(nonce: ByteArray, playback: Boolean = false) {
    writeByte(if (playback) PLAYBACK_VERSION else PAIRING_VERSION)
    write(nonce)
    flush()
}

internal fun DataInputStream.hasTvPairingChallenge(
    expected: ByteArray,
    playback: Boolean = false,
    version: Int = readUnsignedByte(),
    enrollment: Boolean = false,
): Boolean = (
    (enrollment && playback && version == ENROLLMENT_VERSION) ||
        version == (if (playback) PLAYBACK_VERSION else PAIRING_VERSION)
    ) &&
    MessageDigest.isEqual(expected, ByteArray(TV_PAIRING_CHALLENGE_BYTES).also(::readFully))

internal const val ENROLLMENT_VERSION = 3

internal fun isTvPairingSessionValid(serverUrl: String, refreshToken: AuthToken): Boolean =
    serverUrl.isPairingUrl() && refreshToken.value.isPairingToken()

private fun String.isPairingUrl(): Boolean = length in 1..MAX_SERVER_URL_BYTES && !isBlank() &&
    none(Char::isISOControl) && toByteArray().size <= MAX_SERVER_URL_BYTES

private fun String.isPairingToken(): Boolean = length in 1..MAX_TOKEN_BYTES && all { it in '!'..'~' }

internal fun DataOutputStream.writeTvPairingSession(
    serverUrl: String,
    refreshToken: AuthToken,
    onTransferStarted: () -> Unit,
) {
    val urlBytes = serverUrl.toByteArray()
    val tokenBytes = refreshToken.value.toByteArray()
    try {
        writeInt(urlBytes.size)
        write(urlBytes)
        writeInt(tokenBytes.size)
        onTransferStarted()
        write(tokenBytes)
        flush()
    } finally {
        tokenBytes.fill(0)
    }
}

internal fun DataInputStream.readTvPairingSession(): TvPairingSession? {
    val url = readTvPairingField(MAX_SERVER_URL_BYTES)?.takeIf(String::isPairingUrl) ?: return null
    val token = readTvPairingField(MAX_TOKEN_BYTES)?.takeIf(String::isPairingToken) ?: return null
    return TvPairingSession(url, AuthToken(token))
}

private fun DataInputStream.readTvPairingField(limit: Int): String? {
    val length = readInt()
    if (length !in 1..limit) return null
    val bytes = ByteArray(length)
    return try {
        readFully(bytes)
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    } finally {
        bytes.fill(0)
    }
}
