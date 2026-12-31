package com.example.shelfplayer.feature.tvpairing

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

private const val REMOTE_PORT = 45768
private const val DISCOVERY_TIMEOUT = 2_500L
private const val CONNECT_TIMEOUT = 1_500
private const val FIRST_FRAME_TIMEOUT = 3_000
internal const val TRANSACTION_TIMEOUT = 40_000L
private const val SERVICE = "_bookwave._tcp."
private const val LABEL_SIZE = 16

internal suspend fun <T> remoteAttempt(operation: suspend () -> T): T? = try {
    operation()
} catch (_: IOException) {
    currentCoroutineContext().ensureActive()
    null
} catch (_: SecurityException) {
    null
} catch (_: GeneralSecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

internal fun Socket.tvPipe(link: TvLink, receiver: Boolean): TvPipe {
    val input = DataInputStream(getInputStream())
    val output = DataOutputStream(getOutputStream())
    return TvPipe(
        send = { packet ->
            output.writeUTF(link.seal(packet, fromTv = receiver))
            output.flush()
        },
        receive = {
            link.open(input.readUTF(), fromTv = !receiver) ?: throw IOException("Unverified TV message")
        },
    )
}

private fun TvLink.serviceName(): String {
    val hash = MessageDigest.getInstance("SHA-256").digest(topic.toByteArray())
    return "BookWave-" + Base64.getUrlEncoder().withoutPadding().encodeToString(hash).take(LABEL_SIZE)
}

/** Discovery is only an address hint. Even a matching name must answer the authenticated challenge. */
@Singleton
internal class TvRemoteNetwork @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val connectivity get() = context.getSystemService(ConnectivityManager::class.java)
    private val nsd get() = context.getSystemService(NsdManager::class.java)
    private var lastAddress: Pair<String, Inet4Address>? = null

    private fun network(): Network? {
        val manager = connectivity ?: return null
        val active = manager.activeNetwork ?: return null
        val caps = manager.getNetworkCapabilities(active) ?: return null
        return active.takeIf {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }

    suspend fun serve(link: TvLink, handle: suspend (TvPipe, TvPacket) -> Unit) {
        val network = network() ?: throw IOException("Local network unavailable")
        val address = connectivity?.getLinkProperties(network)?.linkAddresses.orEmpty()
            .mapNotNull { it.address as? Inet4Address }.firstOrNull { it.isTvPairingLanAddress() }
            ?: throw IOException("No private network address")
        ServerSocket().use { server ->
            server.reuseAddress = true
            server.bind(InetSocketAddress(address, REMOTE_PORT))
            val registration = advertise(link)
            try {
                acceptConnections(server, network, link, handle)
            } finally {
                stopAdvertising(registration)
            }
        }
    }

    private fun stopAdvertising(registration: NsdManager.RegistrationListener?) {
        if (registration != null) unregister { nsd?.unregisterService(registration) }
    }

    private suspend fun acceptConnections(
        server: ServerSocket,
        network: Network,
        link: TvLink,
        handle: suspend (TvPipe, TvPacket) -> Unit,
    ) {
        while (true) {
            val socket = acceptWhileActive(server, network) ?: break
            socket.use { servePeer(it, link, handle) }
        }
    }

    private suspend fun servePeer(socket: Socket, link: TvLink, handle: suspend (TvPipe, TvPacket) -> Unit) {
        remoteAttempt {
            socket.withTvPairingDeadline(TRANSACTION_TIMEOUT) {
                socket.soTimeout = FIRST_FRAME_TIMEOUT
                val pipe = socket.tvPipe(link, receiver = true)
                val hello = pipe.receive()
                socket.soTimeout = TRANSACTION_TIMEOUT.toInt()
                handle(pipe, hello)
            }
        }
    }

    private suspend fun acceptWhileActive(server: ServerSocket, network: Network): Socket? {
        server.soTimeout = FIRST_FRAME_TIMEOUT
        while (network() == network) {
            currentCoroutineContext().ensureActive()
            try {
                return server.accept()
            } catch (_: java.net.SocketTimeoutException) {
                currentCoroutineContext().ensureActive()
            }
        }
        return null
    }

    suspend fun local(link: TvLink, route: TvCommandRoute, exchange: suspend (TvPipe) -> TvPacket?): TvPacket? {
        val network = network() ?: return null
        val remembered = lastAddress?.takeIf { it.first == link.topic }?.second ?: readTvPairingAddress(link.host)
        val direct = remembered?.let { route.attempt { connect(network, it, link, exchange) } }
        if (direct != null) return direct
        return route.attempt { discover(link)?.let { connect(network, it, link, exchange) } }
    }

    private suspend fun connect(
        network: Network,
        address: Inet4Address,
        link: TvLink,
        exchange: suspend (TvPipe) -> TvPacket?,
    ): TvPacket? = network.socketFactory.createSocket().use { socket ->
        if (remoteAttempt { socket.connect(InetSocketAddress(address, REMOTE_PORT), CONNECT_TIMEOUT) } == null) {
            return@use null
        }
        socket.soTimeout = FIRST_FRAME_TIMEOUT
        val reply = socket.withTvPairingDeadline(TRANSACTION_TIMEOUT) {
            val pipe = socket.tvPipe(link, receiver = false)
            exchange(TvPipe(pipe.send) { pipe.receive().also { socket.soTimeout = TRANSACTION_TIMEOUT.toInt() } })
        } ?: throw IOException("Unconfirmed TV action")
        lastAddress = link.topic to address
        reply
    }

    private fun advertise(link: TvLink): NsdManager.RegistrationListener? {
        val service = NsdServiceInfo().apply {
            serviceName = link.serviceName()
            serviceType = SERVICE
            port = REMOTE_PORT
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        }
        return try {
            nsd?.registerService(service, NsdManager.PROTOCOL_DNS_SD, listener)
            listener
        } catch (_: SecurityException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun discover(link: TvLink): Inet4Address? {
        val manager = nsd ?: return null
        val result = Channel<Inet4Address?>(1)
        val resolver = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                result.trySend(null)
            }
            override fun onServiceResolved(info: NsdServiceInfo) {
                result.trySend((info.host as? Inet4Address)?.takeIf { it.isTvPairingLanAddress() })
            }
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceName == link.serviceName()) {
                    try {
                        manager.resolveService(info, resolver)
                    } catch (_: IllegalArgumentException) {
                        result.trySend(null)
                    } catch (_: SecurityException) {
                        result.trySend(null)
                    }
                }
            }
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                result.trySend(null)
            }
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
        }
        manager.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
        return try {
            withTimeoutOrNull(DISCOVERY_TIMEOUT) { result.receive() }
        } finally {
            unregister { manager.stopServiceDiscovery(listener) }
        }
    }

    private fun unregister(block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            // Discovery failed before the listener registered.
        } catch (_: SecurityException) {
            // Local network permission was revoked.
        }
    }
}
