package kittoku.osc.remote

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import kittoku.osc.preference.OscPrefKey
import kittoku.osc.preference.accessor.getBooleanPrefValue
import kittoku.osc.preference.checkPreferences
import kittoku.osc.service.ACTION_VPN_CONNECT
import kittoku.osc.service.ACTION_VPN_DISCONNECT
import kittoku.osc.service.SstpVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume


private const val ACTION_REMOTE_TEST = "kittoku.osc.remote.TEST"
private const val ACTION_REMOTE_STOP = "kittoku.osc.remote.STOP"

private const val PREF_HOST = "REMOTE_HOST"
private const val PREF_PORT = "REMOTE_PORT"
private const val PREF_USER = "REMOTE_USER"
private const val PREF_HOST_KEY = "REMOTE_HOST_KEY"
private const val PREF_PUBLIC_KEY = "REMOTE_PUBLIC_KEY"
private const val PREF_SKIP_CONFIRMATION = "REMOTE_SKIP_CONFIRMATION"

private const val REACH_TIMEOUT = 40_000L
private const val STOP_TIMEOUT = 8_000L
private const val CONNECT_TIMEOUT = 3_000
private const val POLLING_INTERVAL = 300L

private class RemoteException(message: String) : Exception(message)

/** Not exported: only this app and its launcher shortcuts can start it. */
class RemoteActivity : AppCompatActivity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var hostText: EditText
    private lateinit var portText: EditText
    private lateinit var userText: EditText
    private lateinit var statusText: TextView
    private val buttons = mutableListOf<View>()

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var isRunning = false
    private var pendingCommand: RemoteCommand? = null

    private val vpnPreparation = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val command = pendingCommand
        pendingCommand = null

        if (result.resultCode == RESULT_OK && command != null) {
            launchCommand(command)
        } else {
            show("VPNの使用が許可されませんでした")
        }
    }

    private val privateKeyFile: File
        get() = File(noBackupFilesDir, "remote_ssh_key") // never goes to cloud backups

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        title = "リモート停止"
        prefs = PreferenceManager.getDefaultSharedPreferences(this)
        setContentView(createView())

        if (savedInstanceState == null) handleShortcut(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShortcut(intent)
    }

    override fun onPause() {
        saveSettings()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun handleShortcut(intent: Intent?) {
        if (intent == null) return

        // Reopening from the recent apps must not repeat the last command.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return

        when (intent.action) {
            ACTION_REMOTE_TEST -> request(RemoteCommand.TEST)
            ACTION_REMOTE_STOP -> request(RemoteCommand.STOP)
        }
    }

    // ---- view ----

    private fun createView(): View {
        val padding = (16 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).also {
            it.orientation = LinearLayout.VERTICAL
            it.setPadding(padding, padding, padding, padding)
        }

        fun add(view: View) = column.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        fun addButton(label: String, onClick: () -> Unit) {
            val button = Button(this)
            button.text = label
            button.setAllCaps(false)
            button.setOnClickListener { onClick() }
            buttons.add(button)
            add(button)
        }

        fun addField(label: String, key: String, default: String, type: Int): EditText {
            add(TextView(this).also { it.text = label })

            return EditText(this).also {
                it.inputType = type
                it.setSingleLine(true)
                it.setText(prefs.getString(key, default))
                it.contentDescription = label
                buttons.add(it)
                add(it)
            }
        }

        addButton(RemoteCommand.TEST.label) { request(RemoteCommand.TEST) }
        addButton(RemoteCommand.STOP.label) { request(RemoteCommand.STOP) }

        statusText = TextView(this).also {
            it.text = "待機中"
            it.textSize = 16f
            it.setTextIsSelectable(true)
            it.setPadding(0, padding, 0, padding)
            add(it)
        }

        val textType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        hostText = addField("サーバのLAN内IPアドレス", PREF_HOST, "", textType)
        portText = addField("SSHポート", PREF_PORT, "22", InputType.TYPE_CLASS_NUMBER)
        userText = addField("SSHユーザー", PREF_USER, "root", textType)

        add(CheckBox(this).also {
            it.text = "停止前の確認を省略（1タップで停止）"
            it.isChecked = prefs.getBoolean(PREF_SKIP_CONFIRMATION, false)
            it.setOnCheckedChangeListener { _, isChecked ->
                prefs.edit().putBoolean(PREF_SKIP_CONFIRMATION, isChecked).apply()
            }
        })

        addButton("サーバ登録用の行をコピー（テストのみ許可）") {
            copyAuthorizedKeysLine(listOf(RemoteCommand.TEST))
        }
        addButton("サーバ登録用の行をコピー（テストと停止を許可）") {
            copyAuthorizedKeysLine(RemoteCommand.entries)
        }
        addButton("登録済みのホスト鍵を消去") {
            prefs.edit().remove(PREF_HOST_KEY).apply()
            show("ホスト鍵を消去しました。次回の接続時に再確認します")
        }

        return ScrollView(this).also {
            it.fitsSystemWindows = true
            it.addView(column)
        }
    }

    private fun show(message: String) {
        statusText.text = message
    }

    private fun setRunning(value: Boolean) {
        isRunning = value
        buttons.forEach { it.isEnabled = !value }

        if (value) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun saveSettings() {
        val host = hostText.text.toString().trim()
        val port = portText.text.toString().trim()

        prefs.edit().also {
            if (host != prefs.getString(PREF_HOST, "") || port != prefs.getString(PREF_PORT, "22")) {
                it.remove(PREF_HOST_KEY)
            }

            it.putString(PREF_HOST, host)
            it.putString(PREF_PORT, port)
            it.putString(PREF_USER, userText.text.toString().trim())
            it.apply()
        }
    }

    private fun copyAuthorizedKeysLine(permitted: List<RemoteCommand>) {
        val line = try {
            buildAuthorizedKeysLine(loadPublicKey(), permitted)
        } catch (e: Exception) {
            show("鍵を作成できませんでした: ${e.message}")
            return
        }

        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("authorized_keys", line))
        Toast.makeText(this, "コピーしました", Toast.LENGTH_SHORT).show()
        show("サーバの authorized_keys に追記する行:\n\n$line")
    }

    private fun loadPublicKey(): String {
        val saved = prefs.getString(PREF_PUBLIC_KEY, null)
        if (saved != null && privateKeyFile.exists()) return saved

        return generateSshKey("osc-remote").let {
            privateKeyFile.writeBytes(it.privateKey)
            prefs.edit().putString(PREF_PUBLIC_KEY, it.publicKey).apply()
            it.publicKey
        }
    }

    // ---- flow ----

    private fun request(command: RemoteCommand) {
        if (isRunning) return

        saveSettings()

        if (command == RemoteCommand.TEST || prefs.getBoolean(PREF_SKIP_CONFIRMATION, false)) {
            prepareVpn(command)
            return
        }

        AlertDialog.Builder(this)
            .setTitle("サーバを停止しますか？")
            .setMessage("受け付けから1分後に電源が切れます。")
            .setPositiveButton("停止する") { _, _ -> prepareVpn(command) }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun prepareVpn(command: RemoteCommand) {
        if (isRunning) return

        checkPreferences(prefs)?.also {
            show("先にメイン画面でVPNを設定してください: $it")
            return
        }

        val port = prefs.getString(PREF_PORT, "22")!!.toIntOrNull()
        val problem = when {
            prefs.getString(PREF_HOST, "").isNullOrEmpty() -> "サーバのIPアドレスを入力してください"
            port == null || port !in 1..65535 -> "SSHポートが正しくありません"
            prefs.getString(PREF_USER, "root").isNullOrEmpty() -> "SSHユーザーを入力してください"
            !privateKeyFile.exists() -> "先に「サーバ登録用の行をコピー」で鍵を作り、サーバに登録してください"
            else -> null
        }
        if (problem != null) {
            show(problem)
            return
        }

        val consent = VpnService.prepare(this)
        if (consent == null) {
            launchCommand(command)
        } else {
            pendingCommand = command
            vpnPreparation.launch(consent)
        }
    }

    private fun launchCommand(command: RemoteCommand) {
        if (isRunning) return
        setRunning(true)

        scope.launch {
            val message = try {
                execute(command)
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                "失敗: ${e.message}"
            } catch (e: Exception) {
                "失敗: $e"
            }

            show(message)
            setRunning(false)
        }
    }

    private suspend fun execute(command: RemoteCommand): String {
        val isVpnReused = isRootStateOn() && findVpn() != null

        try {
            if (!isVpnReused) {
                show("VPNに接続しています…")
                stopVpn() // also clears a half-open or stale state
                startService(ACTION_VPN_CONNECT)
            }

            return describe(command, send(command))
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
        if (first.isChanged) return first
        if (!confirmHostKey(first.fingerprint)) return SshResult.NotSent("ホスト鍵が承認されませんでした")
        prefs.edit().putString(PREF_HOST_KEY, first.hostKey).apply()

        return sendOnce(command)
    }

    private suspend fun sendOnce(command: RemoteCommand): SshResult {
        val socket = connectSocket()
        show("コマンドを送信しています…")

        return withContext(Dispatchers.IO) {
            runSshCommand(
                socket,
                prefs.getString(PREF_USER, "root")!!,
                privateKeyFile.readBytes(),
                prefs.getString(PREF_HOST_KEY, null),
                command.request,
            )
        }
    }

    /** Waits until the SSH port answers through the VPN. Never uses another network. */
    private suspend fun connectSocket(): Socket {
        val host = prefs.getString(PREF_HOST, "")!!
        val port = prefs.getString(PREF_PORT, "22")!!.toInt()
        val deadline = System.nanoTime() + REACH_TIMEOUT * 1_000_000
        var hasStarted = false
        var lastError = "VPNが確立しませんでした"

        while (System.nanoTime() < deadline) {
            if (isRootStateOn()) {
                hasStarted = true
            } else if (hasStarted) {
                throw RemoteException("VPNに接続できませんでした。通知のエラーを確認してください")
            }

            val network = findVpn()
            if (network != null) {
                show("サーバの応答を待っています…")

                val socket = withContext(Dispatchers.IO) {
                    try {
                        openSocket(network, host, port)
                    } catch (e: IOException) {
                        lastError = "サーバに届きません（${e.message}）"
                        null
                    }
                }
                if (socket != null) return socket
            }

            delay(POLLING_INTERVAL)
        }

        throw RemoteException(lastError)
    }

    private fun openSocket(network: Network, host: String, port: Int): Socket {
        val socket = network.socketFactory.createSocket()

        try {
            socket.connect(InetSocketAddress(network.getByName(host), port), CONNECT_TIMEOUT)
            return socket
        } catch (e: IOException) {
            socket.close()
            throw e
        }
    }

    private suspend fun confirmHostKey(fingerprint: String): Boolean {
        return suspendCancellableCoroutine { continuation ->
            val dialog = AlertDialog.Builder(this)
                .setTitle("初めて接続するサーバです")
                .setMessage("ホスト鍵の指紋がサーバと一致するか確認してください。\n\n$fingerprint")
                .setPositiveButton("一致する") { _, _ -> if (continuation.isActive) continuation.resume(true) }
                .setNegativeButton("中止") { _, _ -> if (continuation.isActive) continuation.resume(false) }
                .setCancelable(false)
                .show()

            continuation.invokeOnCancellation { dialog.dismiss() }
        }
    }

    private fun describe(command: RemoteCommand, result: SshResult): String {
        return when (result) {
            is SshResult.Completed -> {
                val detail = if (result.output.isEmpty()) "" else "\n${result.output}"

                when {
                    result.exitStatus != 0 -> "失敗: サーバが拒否したか、エラーになりました（終了コード ${result.exitStatus}）$detail"
                    command == RemoteCommand.STOP -> "停止を受け付けました。1分後に電源が切れます$detail"
                    else -> "成功: テストを送信しました$detail"
                }
            }

            is SshResult.HostKeyRejected ->
                "中止: ホスト鍵が登録時と異なります。別の機器に接続している可能性があります\n${result.fingerprint}"

            is SshResult.NotSent -> "失敗: 送信していません（${result.reason}）"

            is SshResult.Unknown -> "結果不明: 送信しましたが応答を確認できません。サーバの状態を確認してください（${result.reason}）"
        }
    }

    // ---- VPN ----

    private fun isRootStateOn() = getBooleanPrefValue(OscPrefKey.ROOT_STATE, prefs)

    @Suppress("DEPRECATION")
    private fun findVpn(): Network? {
        val manager = getSystemService(ConnectivityManager::class.java)

        return manager.allNetworks.firstOrNull {
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }

    private fun startService(action: String) {
        val intent = Intent(this, SstpVpnService::class.java).setAction(action)

        if (action == ACTION_VPN_CONNECT) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private suspend fun stopVpn() {
        if (!isRootStateOn()) return

        try {
            startService(ACTION_VPN_DISCONNECT)
        } catch (_: IllegalStateException) {
            return // the app went to the background; the notification can still disconnect
        }

        val deadline = System.nanoTime() + STOP_TIMEOUT * 1_000_000
        while (isRootStateOn() && System.nanoTime() < deadline) {
            delay(POLLING_INTERVAL)
        }
    }
}
