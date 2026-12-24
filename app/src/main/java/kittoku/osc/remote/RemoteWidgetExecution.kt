package kittoku.osc.remote

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.net.VpnService
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationCompat
import kittoku.osc.R
import kittoku.osc.preference.checkPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Date


private const val TAG = "RemoteStop"
private const val CHANNEL = "REMOTE_STOP"
private const val NOTIFICATION_ID = 10
private const val WAKE_LOCK_TIMEOUT = 6 * 60_000L

/** Processes a press of the widget's button. */
internal class RemoteWidgetExecution : Service() {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var isWorking = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        beForegrounded() // required for every start, even when it is ignored below

        if (isWorking) return START_NOT_STICKY

        val problem = findProblem()
        if (problem != null) {
            finish(problem, "tap here to set up")
            return START_NOT_STICKY
        }

        if (!RemoteExecutor.tryAcquire()) {
            stopSelf()
            return START_NOT_STICKY
        }

        isWorking = true
        val command = if (RemoteSettings(this).isWidgetTestMode) RemoteCommand.TEST else RemoteCommand.STOP

        scope.launch {
            val wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "osc:remote_stop")
            wakeLock.acquire(WAKE_LOCK_TIMEOUT)

            var status = "error"
            try {
                status = execute(command)
            } catch (e: RemoteException) {
                Log.w(TAG, "Failed: ${e.message}")
                status = if (e.failure == RemoteFailure.VPN) "vpn failed" else "server no reply"
            } catch (e: Exception) {
                Log.w(TAG, "Failed", e) // the status remains "error"
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
                isWorking = false
                RemoteExecutor.release()
                finish(status, DateFormat.getTimeFormat(this@RemoteWidgetExecution).format(Date()))
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun findProblem(): String? {
        val settings = RemoteSettings(this)

        return when {
            checkPreferences(settings.prefs) != null -> "vpn not set"
            VpnService.prepare(this) != null -> "vpn not permitted"
            settings.host.isEmpty() || settings.port == null || settings.user.isEmpty() -> "server not set"
            !settings.privateKeyFile.exists() -> "no ssh key"
            settings.hostKey == null -> "unknown host key"
            else -> null
        }
    }

    private suspend fun execute(command: RemoteCommand): String {
        val executor = RemoteExecutor(
            this,
            onStage = {
                show(when (it) {
                    RemoteStage.CONNECTING_VPN -> "connecting to vpn"
                    RemoteStage.WAITING_SERVER -> "calling server"
                    RemoteStage.SENDING -> if (command == RemoteCommand.STOP) "sending shutdown" else "sending test"
                })
            },
            confirmHostKey = { false }, // must be confirmed on the screen in advance
        )

        return executor.execute(command) { result ->
            when (result) {
                is SshResult.Completed -> when {
                    result.exitStatus != 0 -> "server refused"
                    command == RemoteCommand.STOP -> watch(executor)
                    else -> "test complete!"
                }

                is SshResult.HostKeyRejected -> "host key changed!"
                is SshResult.NotSent -> "login failed".also { Log.w(TAG, "Not sent: ${result.reason}") }
                is SshResult.Unknown -> "result unknown".also { Log.w(TAG, "Unknown: ${result.reason}") }
            }
        }
    }

    private suspend fun watch(executor: RemoteExecutor): String {
        val outcome = ShutdownWatcher(
            isVpnUp = executor::isVpnUp,
            isPhoneOnline = executor::isPhoneOnline,
            isServerAnswering = executor::isServerAnswering,
            elapsedMillis = SystemClock::elapsedRealtime,
            onCountdown = { show("shutdown in ${it}s", "accepted") },
        ).watch()

        return when (outcome) {
            ShutdownOutcome.DOWN -> "shutdown complete!"
            ShutdownOutcome.STILL_UP -> "server still up!"
            ShutdownOutcome.CONNECTION_LOST -> "accepted, link lost"
        }
    }

    private fun show(status: String, detail: String = "please wait...") {
        RemoteWidget.show(this, status, detail, true)
    }

    private fun finish(status: String, detail: String) {
        RemoteWidget.show(this, status, detail, false)
        RemoteWidget.closeCover(this)
        stopSelf()
    }

    private fun beForegrounded() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "リモート停止", NotificationManager.IMPORTANCE_LOW)
        )

        startForeground(
            NOTIFICATION_ID,
            NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_baseline_vpn_lock_24)
                .setContentTitle("リモート停止を処理しています")
                .setOngoing(true)
                .build()
        )
    }
}
