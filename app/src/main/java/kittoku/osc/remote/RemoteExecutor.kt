package kittoku.osc.remote

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kittoku.osc.preference.OscPrefKey
import kittoku.osc.preference.accessor.getBooleanPrefValue
import kittoku.osc.service.ACTION_VPN_CONNECT
import kittoku.osc.service.ACTION_VPN_DISCONNECT
import kittoku.osc.service.SstpVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean


private const val REACH_TIMEOUT = 40_000L
private const val STOP_TIMEOUT = 8_000L
private const val CONNECT_TIMEOUT = 3_000
private const val POLLING_INTERVAL = 300L

internal enum class RemoteStage { CONNECTING_VPN, WAITING_SERVER, SENDING }

internal enum class RemoteFailure { VPN, SERVER }

internal class RemoteException(
    val failure: RemoteFailure,
    val guide: RemoteGuide,
    message: String,
) : Exception(message)

private fun vpnException(message: String): RemoteException {
    val error = SstpVpnService.lastError
    return RemoteException(RemoteFailure.VPN, explainVpnError(error), listOfNotNull(error ?: message, SstpVpnService.lastErrorDetail).joinToString("\n"))
}

/** Connects the VPN, sends one command and disconnects. Shared by the screen and the widget. */
internal class RemoteExecutor(
    private val context: Context,
    private val onStage: (RemoteStage) -> Unit,
    private val confirmHostKey: suspend (fingerprint: String) -> Boolean,
) {
    companion object {
        private val running = AtomicBoolean(false)

        val isRunning: Boolean
            get() = running.get()

        /** Only one command can be processed at a time in this app. */
        fun tryAcquire() = running.compareAndSet(false, true)

        fun release() = running.set(false)
    }

    private val settings = RemoteSettings(context)
    private var sessionsBefore = SstpVpnService.endedSessions.get()
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    /** [afterSending] runs before the VPN is disconnected. */
    suspend fun <T> execute(command: RemoteCommand, afterSending: suspend (SshResult) -> T): T {
        val isVpnReused = isRootStateOn() && findVpn() != null

        try {
            if (!isVpnReused) connectVpn()

            val result = try {
                send(command)
            } catch (e: RemoteException) {
                // Nothing has been sent if the VPN was not established, so trying again is safe.
                if (isVpnReused || e.failure != RemoteFailure.VPN) throw e
                Log.w("RemoteStop", "Trying the VPN again: ${e.message}")

                connectVpn()
                send(command)
            }

            return afterSending(result)
        } finally {
            if (!isVpnReused) {
                withContext(NonCancellable) { stopVpn() }
            }
        }
    }

    private suspend fun send(command: RemoteCommand): SshResult {
        val first = sendOnce(command)
        if (first !is SshResult.HostKeyRejected) return first

        // Nothing has been sent at this point, so sending again is safe.
        if (first.isChanged || !confirmHostKey(first.fingerprint)) return first
        settings.prefs.edit().putString(PREF_HOST_KEY, first.hostKey).apply()

        return sendOnce(command)
    }

    private suspend fun sendOnce(command: RemoteCommand): SshResult {
        val socket = connectSocket()
        onStage(RemoteStage.SENDING)

        return withContext(Dispatchers.IO) {
            runSshCommand(
                socket,
                settings.user,
                settings.privateKeyFile.readBytes(),
                settings.hostKey,
                command.request,
            )
        }
    }

    /** Waits until the SSH port answers through the VPN. Never uses another network. */
    private suspend fun connectSocket(): Socket {
        val deadline = System.nanoTime() + REACH_TIMEOUT * 1_000_000
        var isWaitingServer = false
        var failure: RemoteException? = null

        while (System.nanoTime() < deadline) {
            if (SstpVpnService.endedSessions.get() != sessionsBefore) {
                throw vpnException("ended")
            }

            val network = findVpn()
            if (network != null) {
                if (!isWaitingServer) {
                    isWaitingServer = true
                    onStage(RemoteStage.WAITING_SERVER)
                }

                try {
                    return openSocket(network)
                } catch (e: IOException) {
                    failure = RemoteException(RemoteFailure.SERVER, SERVER_NOT_FOUND, e.message ?: "$e")
                }
            }

            delay(POLLING_INTERVAL)
        }

        Log.w("RemoteStop", "Timed out: isRootStateOn=${isRootStateOn()} vpn=${findVpn()}")
        throw failure ?: vpnException("timed out")
    }

    private suspend fun openSocket(network: Network): Socket = withContext(Dispatchers.IO) {
        val socket = network.socketFactory.createSocket()

        try {
            socket.connect(InetSocketAddress(network.getByName(settings.host), settings.port!!), CONNECT_TIMEOUT)

            // For a moment after the VPN is established, a connection can still go out of another network.
            val addresses = manager.getLinkProperties(network)?.linkAddresses.orEmpty().map { it.address }
            if (socket.localAddress !in addresses) throw IOException("VPNの経路が準備できていません")

            socket
        } catch (e: IOException) {
            socket.close()
            throw e
        }
    }

    // ---- probes for watching the shutdown ----

    fun isVpnUp() = findVpn() != null

    suspend fun isServerAnswering(): Boolean {
        val network = findVpn() ?: return false

        return try {
            openSocket(network).close()
            true
        } catch (_: IOException) {
            false
        }
    }

    /** Whether the phone itself is online without the VPN. */
    @Suppress("DEPRECATION")
    fun isPhoneOnline(): Boolean {
        return manager.allNetworks.any { network ->
            manager.getNetworkCapabilities(network)?.let {
                !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                        && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } == true
        }
    }

    // ---- VPN ----

    private fun isRootStateOn() = getBooleanPrefValue(OscPrefKey.ROOT_STATE, settings.prefs)

    @Suppress("DEPRECATION")
    private fun findVpn(): Network? {
        return manager.allNetworks.firstOrNull {
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }

    private fun startVpnService(action: String) {
        val intent = Intent(context, SstpVpnService::class.java).setAction(action)

        if (action == ACTION_VPN_CONNECT) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    private suspend fun connectVpn() {
        onStage(RemoteStage.CONNECTING_VPN)
        stopVpn() // also clears a half-open or stale state
        sessionsBefore = SstpVpnService.endedSessions.get()
        startVpnService(ACTION_VPN_CONNECT)
    }

    private suspend fun stopVpn() {
        if (!isRootStateOn()) return

        try {
            startVpnService(ACTION_VPN_DISCONNECT)
        } catch (_: IllegalStateException) {
            return // the app went to the background; the notification can still disconnect
        }

        val deadline = System.nanoTime() + STOP_TIMEOUT * 1_000_000
        while (isRootStateOn() && System.nanoTime() < deadline) {
            delay(POLLING_INTERVAL)
        }
    }
}
