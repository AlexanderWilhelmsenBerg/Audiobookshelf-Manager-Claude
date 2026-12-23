package com.example.shelfplayer.feature.tvpairing

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.example.shelfplayer.core.common.dispatcher.Dispatcher
import com.example.shelfplayer.core.common.dispatcher.ShelfDispatcher
import com.example.shelfplayer.core.common.time.AppClock
import com.example.shelfplayer.core.model.AppError
import com.example.shelfplayer.core.model.AppResult
import com.example.shelfplayer.core.model.asFailure
import com.example.shelfplayer.core.model.asSuccess
import com.example.shelfplayer.core.model.auth.AuthToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

private const val OFFER_LIFETIME_MILLIS = 180_000L
private const val EXCHANGE_TIMEOUT_MILLIS = 30_000L
private const val CONNECT_TIMEOUT_MILLIS = 5_000
private const val READ_TIMEOUT_MILLIS = 25_000
private const val LISTEN_BACKLOG = 2
private const val CHALLENGE_ACCEPTED = 1
private const val SIGN_IN_ACCEPTED = 2
private const val SIGN_IN_REJECTED = 3
private const val BOOK_READY = 4
private const val BOOK_REFERENCE_BYTES = 32
private const val APPROVAL_TIMEOUT = 60_000

internal typealias PairPhone = suspend (ByteArray, ByteArray, Boolean) -> TvLink?

private class TvExchange(
    val playback: Boolean,
    val pair: PairPhone? = null,
    val receive: suspend (DataInputStream, DataOutputStream, ByteArray) -> AppResult<Unit>,
)

/**
 * Authenticated local enrollment for AUTH-001–004. Spawns neither an Android service nor
 * background work. The TV's visible pairing screen owns the job and cancellation closes the listener.
 */
@Singleton
internal class TvPairingTransport @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:Dispatcher(ShelfDispatcher.Io) private val io: CoroutineDispatcher,
    private val clock: AppClock,
) {
    private val listener = Mutex()

    suspend fun listen(
        onReady: suspend (TvPairingOffer) -> Unit,
        onSession: suspend (serverUrl: String, refreshToken: AuthToken) -> AppResult<Unit>,
    ): AppResult<Unit> = accept(
        onReady,
        TvExchange(playback = false) { input, _, _ ->
            val session = input.readTvPairingSession()
            if (session == null) {
                AppError.Validation("The TV received an invalid server sign-in.").asFailure()
            } else {
                onSession(session.serverUrl, session.refreshToken)
            }
        },
    )

    suspend fun listenForBook(
        onReady: suspend (TvPairingOffer) -> Unit,
        pair: PairPhone,
        open: suspend (ByteArray, ByteArray, () -> Long) -> AppResult<Unit>,
    ): AppResult<Unit> = accept(
        onReady,
        TvExchange(playback = true, pair = pair) { input, output, nonce ->
            val reference = ByteArray(BOOK_REFERENCE_BYTES).also(input::readFully)
            open(nonce, reference) {
                output.writeByte(BOOK_READY)
                output.flush()
                input.readLong()
            }
        },
    )

    suspend fun rememberTv(
        target: TvPairingTarget,
        account: ByteArray,
        away: Boolean,
        save: suspend (TvLink) -> Boolean,
    ): AppResult<Unit> = withContext(io) {
        tvPairingConnectionErrors {
            val network = activeLocalNetwork()?.network ?: return@tvPairingConnectionErrors localNetworkRequired()
            withPeer(network, target, APPROVAL_TIMEOUT.toLong()) { peer ->
                peer.soTimeout = APPROVAL_TIMEOUT
                val input = DataInputStream(peer.inputStream)
                val output = DataOutputStream(peer.outputStream)
                output.writeByte(ENROLLMENT_VERSION)
                output.write(target.nonce)
                output.write(account)
                output.writeBoolean(away)
                output.flush()
                if (input.readUnsignedByte() != CHALLENGE_ACCEPTED || input.readUnsignedByte() != BOOK_READY) {
                    return@withPeer connectionFailed()
                }
                val link = TvLink.readEnrollment(input, target.address.hostAddress.orEmpty(), away)
                if (input.readUnsignedByte() == SIGN_IN_ACCEPTED && save(link)) Unit.asSuccess() else connectionFailed()
            } ?: AppError.Timeout("The TV did not approve the phone in time.").asFailure()
        }
    }

    private suspend fun accept(onReady: suspend (TvPairingOffer) -> Unit, exchange: TvExchange): AppResult<Unit> =
        withContext(io) {
            if (!listener.tryLock()) {
                return@withContext AppError.Conflict("TV sign-in is already waiting for a phone.").asFailure()
            }
            try {
                listenOnce(onReady, exchange)
            } finally {
                listener.unlock()
            }
        }

    suspend fun send(
        qrValue: String,
        serverUrl: String,
        refreshToken: AuthToken,
        onTransferStarted: () -> Unit = {},
    ): AppResult<Unit> = withContext(io) {
        val target = readTvPairingTarget(qrValue)
            ?: return@withContext AppError.Validation("Scan a valid BookWave TV pairing code.").asFailure()
        if (!isTvPairingSessionValid(serverUrl, refreshToken)) {
            return@withContext AppError.Validation("This server sign-in could not be sent to the TV.").asFailure()
        }
        tvPairingConnectionErrors {
            val network = activeLocalNetwork()?.network ?: return@tvPairingConnectionErrors localNetworkRequired()
            withPeer(network, target) { transferSession(it, target.nonce, serverUrl, refreshToken, onTransferStarted) }
                ?: AppError.Timeout("The TV did not finish pairing in time.").asFailure()
        }
    }

    suspend fun sendBook(
        target: TvPairingTarget,
        reference: ByteArray,
        release: suspend () -> Long?,
    ): AppResult<Unit> = withContext(io) {
        tvPairingConnectionErrors {
            val network = activeLocalNetwork()?.network ?: return@tvPairingConnectionErrors localNetworkRequired()
            withPeer(network, target) { peer ->
                transferBook(
                    DataInputStream(peer.inputStream),
                    DataOutputStream(peer.outputStream),
                    target.nonce,
                    reference,
                    release,
                )
            } ?: AppError.Timeout("The TV did not open the book in time.").asFailure()
        }
    }

    private suspend fun listenOnce(onReady: suspend (TvPairingOffer) -> Unit, exchange: TvExchange): AppResult<Unit> =
        tvPairingConnectionErrors {
            val lan = activeLocalNetwork() ?: return@tvPairingConnectionErrors localNetworkRequired()
            createTvPairingTlsIdentity(clock).use { identity ->
                val nonce = ByteArray(TV_PAIRING_CHALLENGE_BYTES).also(SecureRandom()::nextBytes)
                val server = identity.serverContext().serverSocketFactory.createServerSocket() as SSLServerSocket
                server.use {
                    server.enabledProtocols =
                        server.supportedProtocols.intersect(TV_PAIRING_TLS_VERSIONS).toTypedArray()
                    server.bind(InetSocketAddress(lan.address, 0), LISTEN_BACKLOG)
                    val target = TvPairingTarget(lan.address, server.localPort, identity.certificatePin, nonce)

                    server.withTvPairingDeadline(OFFER_LIFETIME_MILLIS) {
                        onReady(if (exchange.playback) target.playbackOffer() else target.publicOffer())
                        awaitSession(server, nonce, exchange)
                    } ?: AppError.Timeout("The TV pairing code expired.").asFailure()
                }
            }
        }

    private suspend fun awaitSession(
        server: SSLServerSocket,
        nonce: ByteArray,
        exchange: TvExchange,
    ): AppResult<Unit> {
        while (true) {
            currentCoroutineContext().ensureActive()
            val peer = server.accept() as SSLSocket
            val received = try {
                peer.use {
                    peer.withTvPairingDeadline(APPROVAL_TIMEOUT.toLong()) {
                        receiveSession(peer, server, nonce, exchange)
                    }
                }
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                if (server.isClosed) connectionFailed() else null
            }
            if (received != null) return received
            if (server.isClosed) return AppError.Timeout("The phone did not finish pairing in time.").asFailure()
        }
    }

    private suspend fun receiveSession(
        peer: SSLSocket,
        server: SSLServerSocket,
        nonce: ByteArray,
        exchange: TvExchange,
    ): AppResult<Unit>? {
        peer.soTimeout = CONNECT_TIMEOUT_MILLIS
        peer.startHandshake()
        val input = DataInputStream(peer.inputStream)
        val version = input.readUnsignedByte()
        val enroll = version == ENROLLMENT_VERSION && exchange.pair != null
        if (!input.hasTvPairingChallenge(nonce, exchange.playback, version, enroll)) return null

        // Consume the offer before acknowledging the nonce. A second connection can never enroll.
        server.close()
        peer.soTimeout = READ_TIMEOUT_MILLIS
        val output = DataOutputStream(peer.outputStream)
        output.writeByte(CHALLENGE_ACCEPTED)
        output.flush()
        currentCoroutineContext().ensureActive()
        val result = if (enroll) {
            val account = ByteArray(BOOK_REFERENCE_BYTES).also(input::readFully)
            val link = exchange.pair?.invoke(nonce, account, input.readBoolean())
            if (link == null) {
                connectionFailed()
            } else {
                output.writeByte(BOOK_READY)
                link.writeEnrollment(output)
                Unit.asSuccess()
            }
        } else {
            exchange.receive(input, output, nonce)
        }
        acknowledgeSession(output, result)
        return result
    }

    private suspend fun withPeer(
        network: Network,
        target: TvPairingTarget,
        deadline: Long = EXCHANGE_TIMEOUT_MILLIS,
        transfer: suspend (SSLSocket) -> AppResult<Unit>,
    ): AppResult<Unit>? = network.socketFactory.createSocket().use { socket ->
        socket.withTvPairingDeadline(deadline) {
            socket.connect(InetSocketAddress(target.address, target.port), CONNECT_TIMEOUT_MILLIS)
            val factory = pinnedTvPairingContext(target.certificatePin, clock).socketFactory
            val secure = factory.createSocket(socket, target.address.hostAddress, target.port, true) as SSLSocket
            secure.use {
                secure.enabledProtocols = secure.supportedProtocols.intersect(TV_PAIRING_TLS_VERSIONS).toTypedArray()
                secure.soTimeout = READ_TIMEOUT_MILLIS
                secure.startHandshake()
                transfer(secure)
            }
        }
    }

    private fun activeLocalNetwork(): TvPairingLan? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = manager.activeNetwork ?: return null
        val capabilities = manager.getNetworkCapabilities(network)
        if (capabilities?.isTvPairingLocalLink() != true) return null
        val address = manager.getLinkProperties(network)?.linkAddresses.orEmpty()
            .mapNotNull { it.address as? Inet4Address }
            .firstOrNull(Inet4Address::isTvPairingLanAddress)
        return address?.let { TvPairingLan(network, it) }
    }
}

private data class TvPairingLan(val network: Network, val address: Inet4Address)

private fun NetworkCapabilities.isTvPairingLocalLink(): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        (hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))

/** Pause only after the receiver has resolved the grant and opened its own playable session. */
internal suspend fun transferBook(
    input: DataInputStream,
    output: DataOutputStream,
    nonce: ByteArray,
    reference: ByteArray,
    release: suspend () -> Long?,
): AppResult<Unit> {
    output.writeTvPairingChallenge(nonce, playback = true)
    if (input.readUnsignedByte() != CHALLENGE_ACCEPTED) return connectionFailed()
    output.write(reference)
    output.flush()
    if (input.readUnsignedByte() != BOOK_READY) return connectionFailed()
    val position = release() ?: return connectionFailed()
    output.writeLong(position)
    output.flush()
    return if (input.readUnsignedByte() == SIGN_IN_ACCEPTED) Unit.asSuccess() else connectionFailed()
}

private suspend fun transferSession(
    secure: SSLSocket,
    nonce: ByteArray,
    serverUrl: String,
    refreshToken: AuthToken,
    onTransferStarted: () -> Unit,
): AppResult<Unit> {
    val input = DataInputStream(secure.inputStream)
    val output = DataOutputStream(secure.outputStream)
    output.writeTvPairingChallenge(nonce)
    if (input.readUnsignedByte() != CHALLENGE_ACCEPTED) {
        return AppError.Security("The TV did not confirm this pairing code.").asFailure()
    }
    val jobContext = currentCoroutineContext()
    output.writeTvPairingSession(serverUrl, refreshToken) {
        jobContext.ensureActive()
        onTransferStarted()
    }
    return if (input.readUnsignedByte() == SIGN_IN_ACCEPTED) {
        Unit.asSuccess()
    } else {
        AppError.Validation("The TV could not accept the sign-in.").asFailure()
    }
}

private suspend fun acknowledgeSession(output: DataOutputStream, result: AppResult<Unit>) {
    try {
        output.writeByte(if (result is AppResult.Success) SIGN_IN_ACCEPTED else SIGN_IN_REJECTED)
        output.flush()
    } catch (_: IOException) {
        // The TV can retain an imported session even when the phone misses its acknowledgement.
        currentCoroutineContext().ensureActive()
    }
}

private fun localNetworkRequired(): AppResult.Failure =
    AppResult.Failure(AppError.Network("Pair on the same private Wi-Fi or Ethernet network with the VPN disconnected."))

private fun connectionFailed(): AppResult.Failure =
    AppResult.Failure(AppError.Network("BookWave could not complete the local TV connection."))

private suspend fun tvPairingConnectionErrors(block: suspend () -> AppResult<Unit>): AppResult<Unit> = try {
    block()
} catch (_: SSLException) {
    currentCoroutineContext().ensureActive()
    AppError.Security("BookWave could not verify the TV pairing connection.").asFailure()
} catch (_: IOException) {
    currentCoroutineContext().ensureActive()
    connectionFailed()
} catch (_: GeneralSecurityException) {
    AppError.Security("BookWave could not prepare a secure pairing connection.").asFailure()
} catch (_: ProviderException) {
    AppError.Security("BookWave could not access its pairing keys.").asFailure()
} catch (_: SecurityException) {
    AppError.Security("BookWave could not access the local network for pairing.").asFailure()
}

/**
 * Closing from a sibling coroutine also interrupts blocked Java socket operations. A socket
 * read timeout alone cannot stop a peer that sends one byte at a time. The caller owns the IO dispatcher.
 */
internal suspend fun <T> Closeable.withTvPairingDeadline(timeoutMillis: Long, block: suspend () -> T): T? =
    withTimeoutOrNull(timeoutMillis) {
        coroutineScope {
            val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    try {
                        close()
                    } catch (_: IOException) {
                        // A concurrent close or failed peer connection needs no second error.
                    }
                }
            }
            try {
                block()
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                throw failure
            } finally {
                closer.cancel()
            }
        }
    }
