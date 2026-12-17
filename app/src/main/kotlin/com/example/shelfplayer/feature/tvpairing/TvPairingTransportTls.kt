package com.example.shelfplayer.feature.tvpairing

import android.annotation.SuppressLint
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.example.shelfplayer.core.common.time.AppClock
import java.io.Closeable
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val KEY_ALIAS = "bookwave-tv-pairing"
private const val CERTIFICATE_TIME_MARGIN_SECONDS = 900L

internal val TV_PAIRING_TLS_VERSIONS = setOf("TLSv1.3", "TLSv1.2")

/**
 * One transient key in Android Keystore. The listener mutex ensures that a new offer can
 * replace a key left by a killed process without invalidating another running listener.
 */
internal class TvPairingTlsIdentity(
    private val store: KeyStore,
    private val certificate: X509Certificate,
    private val key: PrivateKey,
) : Closeable {
    val certificatePin: ByteArray
        get() = certificate.fingerprint()

    fun serverContext(): SSLContext = SSLContext.getInstance("TLS").apply {
        init(arrayOf(TvPairingServerKey(certificate, key)), null, null)
    }

    override fun close() = store.deleteEntry(KEY_ALIAS)
}

internal fun createTvPairingTlsIdentity(clock: AppClock): TvPairingTlsIdentity {
    val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    store.deleteEntry(KEY_ALIAS)
    val privateKey = generateTvPairingKey(clock)
    val certificate = store.getCertificate(KEY_ALIAS) as? X509Certificate
        ?: throw KeyStoreException("The pairing certificate could not be created.")
    return TvPairingTlsIdentity(store, certificate, privateKey)
}

private fun generateTvPairingKey(clock: AppClock): PrivateKey {
    val now = clock.now()
    val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
        // Conscrypt supplies a prehashed handshake to Android Keystore for ECDSA signing.
        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
        .setCertificateSubject(X500Principal("CN=BookWave TV Pairing"))
        .setCertificateNotBefore(Date.from(now.minusSeconds(CERTIFICATE_TIME_MARGIN_SECONDS)))
        .setCertificateNotAfter(Date.from(now.plusSeconds(CERTIFICATE_TIME_MARGIN_SECONDS)))
        .build()
    val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
    generator.initialize(spec)
    return generator.generateKeyPair().private
}

internal fun pinnedTvPairingContext(certificatePin: ByteArray, clock: AppClock): SSLContext =
    SSLContext.getInstance("TLS").apply {
        init(null, arrayOf(TvPairingPinnedCertificate(certificatePin, clock)), null)
    }

private class TvPairingServerKey(
    private val certificate: X509Certificate,
    private val key: PrivateKey,
) : X509KeyManager {
    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? =
        KEY_ALIAS.takeIf { keyType == certificate.publicKey.algorithm }

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
        chooseServerAlias(keyType, issuers, null)?.let { arrayOf(it) }

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        arrayOf(certificate).takeIf { alias == KEY_ALIAS }

    override fun getPrivateKey(alias: String?): PrivateKey? = key.takeIf { alias == KEY_ALIAS }

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = null
}

/** This trust manager is created solely for one QR offer. The scanned pin identifies the TV's TLS leaf. */
// Pairing uses an ephemeral self-signed leaf. Only the exact scanned certificate is trusted, within its validity dates.
@SuppressLint("CustomX509TrustManager")
internal class TvPairingPinnedCertificate(private val pin: ByteArray, private val clock: AppClock) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val certificate = chain?.singleOrNull() ?: throw CertificateException("Expected one pairing certificate.")
        if (!MessageDigest.isEqual(pin, certificate.fingerprint())) {
            throw CertificateException("The pairing certificate did not match.")
        }
        certificate.checkValidity(Date.from(clock.now()))
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Client certificates are not used for pairing.")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

private fun X509Certificate.fingerprint(): ByteArray = MessageDigest.getInstance("SHA-256").digest(encoded)
