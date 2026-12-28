package kittoku.osc.remote

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import kittoku.osc.BuildConfig
import kittoku.osc.R
import kittoku.osc.databinding.ActivityRemoteBinding
import kittoku.osc.preference.OscPrefKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume


private const val ACTION_REMOTE_TEST = "kittoku.osc.remote.TEST"
private const val ACTION_REMOTE_STOP = "kittoku.osc.remote.STOP"

private const val COLOR_WORKING = 0xFF37474F.toInt()
private const val COLOR_SUCCESS = 0xFF2E7D32.toInt()
private const val COLOR_FAILURE = 0xFFB71C1C.toInt()

private val STEPS = listOf(
    "VPNで自宅のネットワークに入る",
    "停止するサーバを見つける",
    "サーバにログインして指示を送る",
)

/**
 * The only screen. The launcher opens it through an exported alias; the class itself is not exported,
 * so that other apps cannot give it the actions of the shortcuts.
 */
class RemoteActivity : AppCompatActivity() {
    private lateinit var settings: RemoteSettings
    private lateinit var prefs: SharedPreferences
    private lateinit var binding: ActivityRemoteBinding
    private lateinit var fields: List<Pair<EditText, String>>

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var isRunning = false
    private var isEdited = false
    private var currentStep = 0
    private var pendingCommand: RemoteCommand? = null

    private val vpnPreparation = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val command = pendingCommand
        pendingCommand = null

        if (result.resultCode == RESULT_OK && command != null) {
            launchCommand(command)
        } else {
            showResult(COLOR_FAILURE, "VPNの使用が許可されていません", "もう一度押して、Androidの確認画面で「OK」を選んでください。")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        settings = RemoteSettings(this)
        settings.discardUnusedSettings()
        prefs = settings.prefs

        binding = ActivityRemoteBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setUpFields()
        setUpButtons()
        updateReadiness()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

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

        // The exported alias must not accept a command.
        if (intent.component?.className != RemoteActivity::class.java.name) return

        // Reopening from the recent apps must not repeat the last command.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return

        when (intent.action) {
            ACTION_REMOTE_TEST -> request(RemoteCommand.TEST)
            ACTION_REMOTE_STOP -> request(RemoteCommand.STOP)
        }
    }

    // ---- view ----

    private fun setUpFields() {
        fields = listOf(
            binding.vpnHost to OscPrefKey.HOME_HOSTNAME.name,
            binding.vpnUser to OscPrefKey.HOME_USERNAME.name,
            binding.vpnPassword to OscPrefKey.HOME_PASSWORD.name,
            binding.host to PREF_HOST,
            binding.user to PREF_USER,
            binding.port to PREF_PORT,
        )

        fields.forEach { (view, key) ->
            view.setText(prefs.getString(key, if (key == PREF_PORT) DEFAULT_PORT else ""))
            view.doAfterTextChanged {
                isEdited = true
                updateReadiness()
            }
        }
    }

    private fun setUpButtons() {
        binding.testButton.setOnClickListener { request(RemoteCommand.TEST) }
        binding.stopButton.setOnClickListener { request(RemoteCommand.STOP) }
        binding.copyButton.setOnClickListener { copyAuthorizedKeysLine() }
        binding.licenseButton.setOnClickListener { showLicenses() }

        binding.forgetButton.setOnClickListener {
            prefs.edit().remove(PREF_HOST_KEY).apply()
            Toast.makeText(this, "保存した指紋を削除しました。次の接続テストで、指紋をもう一度確認します", Toast.LENGTH_LONG).show()
        }

        binding.skipConfirmation.isChecked = prefs.getBoolean(PREF_SKIP_CONFIRMATION, false)
        binding.skipConfirmation.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(PREF_SKIP_CONFIRMATION, isChecked).apply()
        }

        binding.widgetTestMode.isChecked = settings.isWidgetTestMode
        binding.widgetTestMode.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(PREF_WIDGET_TEST_MODE, isChecked).apply()
            RemoteWidget.showStandby(this)
        }
    }

    private fun findMissing() = findMissingSettings(
        hasKey = settings.hasKey,
        vpnHost = binding.vpnHost.text.toString(),
        vpnUser = binding.vpnUser.text.toString(),
        vpnPassword = binding.vpnPassword.text.toString(),
        host = binding.host.text.toString(),
        user = binding.user.text.toString(),
        port = binding.port.text.toString(),
    )

    /** Uses the headings on the screen, so that the numbers always agree with them. */
    private fun describe(missing: Map<SetupStep, List<String>>): String {
        return missing.entries.joinToString("\n") { (step, names) ->
            val heading = when (step) {
                SetupStep.REGISTER -> R.string.step_register
                SetupStep.VPN -> R.string.step_vpn
                SetupStep.SERVER -> R.string.step_server
            }
            "${getString(heading)}：${names.joinToString("、")}"
        }
    }

    /** Nothing can be sent until every required setting is given. */
    private fun updateReadiness() {
        val missing = findMissing()
        val isReady = missing.isEmpty() && !isRunning

        binding.stopButton.isEnabled = isReady
        binding.testButton.isEnabled = isReady
        binding.missing.visibility = if (missing.isEmpty()) View.GONE else View.VISIBLE
        binding.missing.text = describe(missing)
        binding.copied.visibility = if (settings.hasKey) View.VISIBLE else View.GONE

        fields.forEach { (view, _) -> view.isEnabled = !isRunning }
        binding.copyButton.isEnabled = !isRunning
        binding.forgetButton.isEnabled = !isRunning
    }

    /** [step] is the step in progress. All the steps are finished if it is STEPS.size. */
    private fun showSteps(step: Int, mark: String) {
        currentStep = step
        binding.resultSteps.visibility = View.VISIBLE
        binding.resultSteps.text = STEPS.withIndex().joinToString("\n") { (i, name) ->
            when {
                i < step -> "✓ $name"
                i == step -> "$mark $name"
                else -> "・ $name"
            }
        }
    }

    private fun showResult(color: Int, title: String, advice: String, detail: String = "") {
        binding.result.visibility = View.VISIBLE
        binding.result.setCardBackgroundColor(color)
        binding.resultTitle.text = title
        binding.resultAdvice.text = advice
        binding.resultAdvice.visibility = if (advice.isEmpty()) View.GONE else View.VISIBLE
        binding.resultDetail.text = detail
        binding.resultDetail.visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showFailure(guide: RemoteGuide, detail: String) {
        showSteps(currentStep, "✗")
        showResult(COLOR_FAILURE, "失敗：${guide.title}", guide.advice, "詳しい情報：$detail")
    }

    private fun showLicenses() {
        val text = resources.openRawResource(R.raw.licenses).bufferedReader().use { it.readText() }

        AlertDialog.Builder(this)
            .setTitle("${getString(R.string.app_name)} ${BuildConfig.VERSION_NAME}")
            .setMessage(text)
            .setPositiveButton("閉じる", null)
            .show()
    }

    // ---- settings ----

    private fun saveSettings() {
        if (!isEdited) return
        isEdited = false

        prefs.edit().also { editor ->
            fields.forEach { (view, key) ->
                val text = view.text.toString()
                val value = if (view === binding.vpnPassword) text else text.trim()

                // The remembered host key belongs to the previous server.
                val former = prefs.getString(key, if (key == PREF_PORT) DEFAULT_PORT else "")
                if ((key == PREF_HOST || key == PREF_PORT) && value != former) {
                    editor.remove(PREF_HOST_KEY)
                }

                editor.putString(key, value)
            }
            editor.apply()
        }
    }

    private fun copyAuthorizedKeysLine() {
        val line = try {
            buildAuthorizedKeysLine(loadPublicKey(), RemoteCommand.entries)
        } catch (e: Exception) {
            showResult(COLOR_FAILURE, "登録用公開鍵を作れませんでした", "スマホの空き容量を確認してください。", "$e")
            return
        }

        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), line))
        Toast.makeText(this, "登録用公開鍵をコピーしました", Toast.LENGTH_SHORT).show()
        updateReadiness()
    }

    private fun loadPublicKey(): String {
        val saved = prefs.getString(PREF_PUBLIC_KEY, null)
        if (saved != null && settings.hasKey) return saved

        return generateSshKey("server-kill-switch").let {
            settings.privateKeyFile.writeBytes(it.privateKey)
            prefs.edit().putString(PREF_PUBLIC_KEY, it.publicKey).apply()
            it.publicKey
        }
    }

    // ---- flow ----

    private fun request(command: RemoteCommand) {
        if (isRunning) return

        val missing = findMissing()
        if (missing.isNotEmpty()) {
            showResult(COLOR_FAILURE, "設定がまだ終わっていません", describe(missing))
            return
        }
        currentFocus?.clearFocus()
        saveSettings()

        if (command == RemoteCommand.TEST || prefs.getBoolean(PREF_SKIP_CONFIRMATION, false)) {
            prepareVpn(command)
            return
        }

        AlertDialog.Builder(this)
            .setTitle("サーバを停止しますか？")
            .setMessage("約1分後に電源が切れます。\n保存していないデータは失われることがあります。")
            .setPositiveButton("停止する") { _, _ -> prepareVpn(command) }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun prepareVpn(command: RemoteCommand) {
        if (isRunning) return

        val consent = VpnService.prepare(this)
        if (consent == null) {
            launchCommand(command)
        } else {
            pendingCommand = command
            vpnPreparation.launch(consent)
        }
    }

    private fun setRunning(value: Boolean) {
        isRunning = value
        updateReadiness()

        if (value) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun launchCommand(command: RemoteCommand) {
        if (isRunning) return
        if (!RemoteExecutor.tryAcquire()) {
            showResult(COLOR_FAILURE, "ウィジェットが動作中です", "終わるまで待ってから、もう一度押してください。")
            return
        }
        setRunning(true)
        showSteps(0, "▶")
        showResult(COLOR_WORKING, if (command == RemoteCommand.STOP) "停止の指示を送っています…" else "接続を確認しています…", "")
        binding.scroll.smoothScrollTo(0, 0)

        val executor = RemoteExecutor(applicationContext, { showSteps(it.ordinal, "▶") }, ::confirmHostKey)
        scope.launch {
            try {
                executor.execute(command) { report(command, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RemoteException) {
                showFailure(e.guide, e.message.orEmpty())
            } catch (e: Exception) {
                showFailure(RemoteGuide("予期しないエラーが起きました", "もう一度試してください。"), "$e")
            } finally {
                RemoteExecutor.release()
                setRunning(false)
            }
        }
    }

    private fun report(command: RemoteCommand, result: SshResult) {
        if (result !is SshResult.Completed || result.exitStatus != 0) {
            showFailure(explainSshResult(result), when (result) {
                is SshResult.Completed -> "終了コード ${result.exitStatus} ${result.output}"
                is SshResult.HostKeyRejected -> result.fingerprint
                is SshResult.NotSent -> result.reason
                is SshResult.Unknown -> result.reason
            })
            return
        }

        showSteps(STEPS.size, "✓")
        if (command == RemoteCommand.STOP) {
            showResult(COLOR_SUCCESS, "成功：サーバが停止の指示を受け付けました", "約1分後にサーバの電源が切れます。")
        } else {
            showResult(COLOR_SUCCESS, "接続テスト成功", "「サーバを停止」ボタンとウィジェットが使えます。サーバは停止していません。")
        }
    }

    private suspend fun confirmHostKey(fingerprint: String): Boolean {
        return suspendCancellableCoroutine { continuation ->
            val dialog = AlertDialog.Builder(this)
                .setTitle("初めて接続するサーバです")
                .setMessage(
                    "下の「指紋」は本物のサーバかを見分けるための文字列です。" +
                            "サーバ側に表示されている指紋のどれかと同じか、見比べてください。\n\n$fingerprint"
                )
                .setPositiveButton("同じ") { _, _ -> if (continuation.isActive) continuation.resume(true) }
                .setNegativeButton("違う・分からない") { _, _ -> if (continuation.isActive) continuation.resume(false) }
                .setCancelable(false)
                .show()

            continuation.invokeOnCancellation { dialog.dismiss() }
        }
    }
}
