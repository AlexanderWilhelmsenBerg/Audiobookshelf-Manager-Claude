package com.example.shelfplayer.feature.tvpairing

import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.auth.AuthToken
import com.example.shelfplayer.core.testing.TestAppClock
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.URI
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvPairingTransportProtocolTest {
    private val nonce = ByteArray(32) { it.toByte() }
    private val pin = ByteArray(32) { (it + 1).toByte() }
    private val target = TvPairingTarget(
        address = assertNotNull(readTvPairingAddress("192.168.10.20")),
        port = 45678,
        certificatePin = pin,
        nonce = nonce,
    )

    @Test
    fun `a rejected TV session leaves the sender playing and gets no position`() = runTest {
        val sent = ByteArrayOutputStream()
        val reply = DataInputStream(byteArrayOf(1, 3).inputStream())
        val result = transferBook(reply, DataOutputStream(sent), nonce, pin) {
            error("Never release a book before the TV accepts its reference")
        }
        assertTrue(result is AppResult.Failure)
        assertEquals(1 + nonce.size + pin.size, sent.size())
    }

    @Test
    fun `TV receives the final position once and only acknowledges a successful open`() = runTest {
        var releases = 0
        val sent = ByteArrayOutputStream()
        val reply = DataInputStream(byteArrayOf(1, 4, 2).inputStream())
        val result = transferBook(reply, DataOutputStream(sent), nonce, pin) {
            releases++
            34002L
        }
        assertTrue(result is AppResult.Success)
        val packet = DataInputStream(sent.toByteArray().inputStream())
        assertTrue(packet.hasTvPairingChallenge(nonce, playback = true))
        assertTrue(pin.contentEquals(ByteArray(pin.size).also(packet::readFully)))
        assertEquals(34002L, packet.readLong())
        assertEquals(0, packet.available())
        assertEquals(1, releases)
    }

    @Test
    fun `only a playback QR can authorize the playback protocol and sign in stays separate`() {
        val play = target.playbackOffer()
        assertNull(readTvPairingTarget(play.qrValue))
        assertNull(readTvPlaybackTarget(target.publicOffer().qrValue))
        assertEquals(play.confirmationCode, readTvPlaybackTarget(play.qrValue)?.comparisonCode())
        val request = ByteArrayOutputStream()
        DataOutputStream(request).writeTvPairingChallenge(nonce, playback = true)
        assertFalse(DataInputStream(request.toByteArray().inputStream()).hasTvPairingChallenge(nonce))
        assertTrue(DataInputStream(request.toByteArray().inputStream()).hasTvPairingChallenge(nonce, playback = true))
    }

    @Test
    fun `permanent enrollment is available only for a fresh playback offer accepting a new phone`() {
        val request = byteArrayOf(ENROLLMENT_VERSION.toByte()) + nonce
        fun stream() = DataInputStream(request.inputStream())
        assertFalse(stream().hasTvPairingChallenge(nonce))
        assertFalse(stream().hasTvPairingChallenge(nonce, enrollment = true))
        assertFalse(stream().hasTvPairingChallenge(nonce, playback = true))
        assertFalse(stream().hasTvPairingChallenge(pin, playback = true, enrollment = true))
        assertTrue(stream().hasTvPairingChallenge(nonce, playback = true, enrollment = true))
    }

    @Test
    fun `phone learns an approved TV key over enrollment and recalls it with the paired address`() {
        val television = TvLink.create("", "Shield", true)
        val wire = ByteArrayOutputStream()
        DataOutputStream(wire).use(television::writeEnrollment)
        val reader = DataInputStream(wire.toByteArray().inputStream())
        val phone = TvLink.readEnrollment(reader, "192.168.1.5", true)
        assertEquals(0, reader.available())
        assertEquals("Shield", phone.name)
        assertEquals("192.168.1.5", phone.host)
        val check = TvPacket(TvOp.Check, randomTvId())
        assertEquals(check, television.open(phone.seal(check, fromTv = false), fromTv = false))
    }

    @Test
    fun `book references depend on the exact server listener item and fresh TV challenge`() {
        val original = tvBookReference(nonce, "https://example.org/a", "user", "one")
        assertFalse(original.contentEquals(tvBookReference(pin, "https://example.org/a", "user", "one")))
        assertFalse(original.contentEquals(tvBookReference(nonce, "https://example.org/b", "user", "one")))
        assertFalse(original.contentEquals(tvBookReference(nonce, "https://example.org/a", "other", "one")))
        assertFalse(original.contentEquals(tvBookReference(nonce, "https://example.org/a", "user", "two")))
        assertTrue(original.contentEquals(tvBookReference(nonce, "https://example.org/a/", "user", "one")))
    }

    @Test
    fun `QR round trips without a lookup and ties comparison code to this certificate`() {
        val offer = target.publicOffer()
        val parsed = assertNotNull(readTvPairingTarget(offer.qrValue))
        assertEquals(target.address, parsed.address)
        assertEquals(target.port, parsed.port)
        assertTrue(pin.contentEquals(parsed.certificatePin))
        assertTrue(nonce.contentEquals(parsed.nonce))
        assertEquals(offer.confirmationCode, readTvPairingCode(offer.qrValue))
        assertTrue(offer.confirmationCode.matches(Regex("[0-9]{6}")))
        val otherIdentity = TvPairingTarget(target.address, target.port, ByteArray(32), nonce)
        assertFalse(offer.confirmationCode == otherIdentity.comparisonCode())
        assertEquals("TvPairingOffer(<redacted>)", "$offer")
    }

    @Test
    fun `camera links carry the offer in the fragment and preserve the code across channels`() {
        val offer = target.publicOffer()
        listOf(false, true).forEach { debug ->
            val link = tvPairingAppLink(offer.qrValue, debug)
            val url = URI(link)
            assertEquals("https", url.scheme)
            assertNull(url.query)
            assertNull(readTvPairingCode(link.substringBefore('#')))
            assertEquals(offer.confirmationCode, readTvPairingCode(link))
            assertEquals(offer.qrValue, tvPairingLinkPayload(link))
            assertNull(readTvPairingCode(link.replace(url.host, "${url.host}.example.invalid")))
            assertNull(readTvPairingCode(link.replace("/pair-tv", "/unrelated")))
        }
    }

    @Test
    fun `a saved password identity belongs to one server path and username`() {
        val server = "https://books.example/library"
        val user = "Alex as Sam"
        val id = pairTvCredentialId(server, user)
        assertFalse(id == pairTvCredentialId("https://books.example", user))
        assertFalse(id == pairTvCredentialId(server, "Alex"))
        assertFalse(id == pairTvCredentialId("$server as Alex", "Sam"))
    }

    @Test
    fun `scanner rejects public addresses links version changes and ambiguous representations`() {
        val qr = target.publicOffer().qrValue
        val rejected = listOf(
            "https://example.invalid/",
            qr.replace("/v1/", "/v2/"),
            qr.replace("192.168.10.20", "8.8.8.8"),
            qr.replace("192.168.10.20", "127.0.0.1"),
            qr.replace("192.168.10.20", "169.254.10.20"),
            qr.replace("192.168.10.20", "172.32.10.20"),
            qr.replace("192.168.10.20", "192.168.010.20"),
            qr.replace("45678", "0"),
            qr.replace("45678", "65536"),
            "${qr.dropLast(1)}=",
            "$qr#extra",
        )
        rejected.forEach { assertNull(readTvPairingCode(it)) }
        assertNotNull(readTvPairingAddress("10.0.0.1"))
        assertNotNull(readTvPairingAddress("172.16.0.1"))
        assertNotNull(readTvPairingAddress("172.31.255.254"))
    }

    @Test
    fun `proof is bound to the current challenge`() {
        val encoded = ByteArrayOutputStream()
        DataOutputStream(encoded).writeTvPairingChallenge(nonce)

        assertTrue(DataInputStream(ByteArrayInputStream(encoded.toByteArray())).hasTvPairingChallenge(nonce))
        assertFalse(DataInputStream(ByteArrayInputStream(encoded.toByteArray())).hasTvPairingChallenge(pin))
    }

    @Test
    fun `TLS trust requires the exact scanned certificate and a valid date`() {
        val encoded = Base64.getMimeDecoder().decode(TEST_CERTIFICATE)
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(encoded.inputStream()) as X509Certificate
        val expectedPin = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        val clock = TestAppClock()
        val trust = TvPairingPinnedCertificate(expectedPin, clock)

        trust.checkServerTrusted(arrayOf(certificate), "EC")
        assertFailsWith<CertificateException> {
            TvPairingPinnedCertificate(pin, clock).checkServerTrusted(arrayOf(certificate), "EC")
        }
        clock.setWallClock(Instant.parse("2080-01-01T00:00:00Z"))
        assertFailsWith<CertificateException> { trust.checkServerTrusted(arrayOf(certificate), "EC") }
    }

    @Test
    fun `session credentials round trip only after the transfer callback`() {
        val encoded = ByteArrayOutputStream()
        val url = "https://audiobooks.example.invalid/path"
        val token = AuthToken("example-refresh-credential")
        var starting = false
        DataOutputStream(encoded).writeTvPairingSession(url, token) {
            assertFalse(String(encoded.toByteArray()).contains(token.value))
            starting = true
        }
        assertTrue(starting)

        val input = DataInputStream(ByteArrayInputStream(encoded.toByteArray()))
        val received = assertNotNull(input.readTvPairingSession())
        assertEquals(url, received.serverUrl)
        assertEquals(token, received.refreshToken)
        assertFalse("$received".contains(token.value))
        assertFalse("$received".contains(url))
    }

    @Test
    fun `session rejects out of bounds and malformed lengths and invalid UTF-8`() {
        val malformed = listOf(
            encodedFrame { writeInt(-1) },
            encodedFrame { writeInt(Int.MAX_VALUE) },
            encodedFrame {
                writeInt(1)
                writeByte(0xFF)
            },
            encodedFrame {
                writeInt(1)
                writeByte('x'.code)
                writeInt(0)
            },
        )

        malformed.forEach { assertNull(DataInputStream(ByteArrayInputStream(it)).readTvPairingSession()) }
    }

    private fun encodedFrame(write: DataOutputStream.() -> Unit): ByteArray {
        val encoded = ByteArrayOutputStream()
        DataOutputStream(encoded).write()
        return encoded.toByteArray()
    }
}

private const val TEST_CERTIFICATE = """
MIIBUjCB+aADAgECAghGlekHKDVk+zAKBggqhkjOPQQDAzAdMRswGQYDVQQDExJC
b29rV2F2ZSBUZXN0IE9ubHkwIBcNMTkxMjMxMjMwMDAwWhgPMjA2OTEyMzAyMzAw
MDBaMB0xGzAZBgNVBAMTEkJvb2tXYXZlIFRlc3QgT25seTBZMBMGByqGSM49AgEG
CCqGSM49AwEHA0IABEoMC4QpgFYNeDz/vY1Ho1b/YPrw+xHW9NHXIZCzmR+JSdsc
er0E5nDz4gPp82/FMNv3XZ0CLv+8jOeUGC9Y7jyjITAfMB0GA1UdDgQWBBS+PaNY
80sytcdl95dV6xyJkKS9xzAKBggqhkjOPQQDAwNIADBFAiAmwgW9hoITfoPTmH0J
Uq+QZdASncTKr8e9t/uUwuLCaQIhAJCayQ3+974bOxJtv5NIQ1AIQJSr8FL0Ig9R
sclh/1qI
"""
