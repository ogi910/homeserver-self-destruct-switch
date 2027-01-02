package kittoku.osc.remote

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kittoku.osc.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith


@RunWith(AndroidJUnit4::class)
class RemoteActivityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val settings = RemoteSettings(context)
    private var activity: RemoteActivity? = null

    private fun shell(command: String): String {
        return instrumentation.uiAutomation.executeShellCommand(command).let {
            String(ParcelFileDescriptor.AutoCloseInputStream(it).readBytes())
        }
    }

    private fun shot(name: String) {
        Thread.sleep(800)
        shell("screencap -p /data/local/tmp/screen_$name.png")
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun <T : View> find(id: Int): T = activity!!.findViewById(id)
    private fun text(id: Int) = onMain { find<TextView>(id).text.toString() }
    private fun isReady() = onMain { find<View>(R.id.stop_button).isEnabled && find<View>(R.id.test_button).isEnabled }
    private fun type(id: Int, value: String?) = onMain { find<EditText>(id).setText(value) }

    private fun launch() {
        activity = instrumentation.startActivitySync(
            Intent(context, RemoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as RemoteActivity
    }

    private fun runTest(): String {
        assertTrue(isReady())
        onMain { find<View>(R.id.test_button).performClick() }
        Thread.sleep(500)

        val deadline = System.currentTimeMillis() + 150_000
        while (RemoteExecutor.isRunning && System.currentTimeMillis() < deadline) Thread.sleep(200)
        Thread.sleep(500)

        return text(R.id.result_title).also {
            android.util.Log.i("RemoteStop", "RECORD $it / ${text(R.id.result_steps)} / ${text(R.id.result_detail)}")
        }
    }

    @Before
    fun setUp() {
        settings.prefs.edit().clear().commit()
        settings.privateKeyFile.delete()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.POST_NOTIFICATIONS
            )
        }
    }

    @After
    fun tearDown() {
        activity?.also { onMain { it.finish() } }
        Thread.sleep(1_000)
    }

    @Test
    fun buttonsWorkOnlyAfterEveryRequiredSettingIsGiven() {
        launch()
        assertFalse(isReady())
        assertEquals(
            "1. このスマホをサーバに登録する：登録用公開鍵のコピー\n" +
                    "2. VPNの設定：接続先、ユーザー名、パスワード\n" +
                    "3. 停止するサーバの設定：IPアドレス、ユーザー名",
            text(R.id.missing)
        )
        shot("1_empty")

        val values = listOf(
            R.id.vpn_host to "example.vpnazure.net",
            R.id.vpn_user to "taro@HOME",
            R.id.vpn_password to "secret",
            R.id.host to "192.168.1.10",
            R.id.user to "sshstop",
        )
        values.forEach { (id, value) ->
            type(id, value)
            assertFalse(isReady())
        }

        onMain { find<View>(R.id.copy_button).performClick() }
        assertTrue(isReady())
        shot("2_ready")
        listOf(R.id.vpn_host, R.id.port, R.id.license_button).forEachIndexed { i, id ->
            onMain { find<View>(R.id.scroll).scrollTo(0, find<View>(id).let { view ->
                var y = 0
                var v = view
                while (v.id != R.id.scroll) { y += v.top; v = v.parent as View }
                y - 500
            }) }
            shot("3_scrolled$i")
        }

        type(R.id.port, "70000")
        assertFalse(isReady())
        assertEquals("3. 停止するサーバの設定：ポート番号（1～65535）", text(R.id.missing))
        type(R.id.port, "22")
        assertTrue(isReady())
    }

    @Test
    fun formerVpnSettingsAreDiscardedOnce() {
        settings.prefs.edit()
            .putString("HOME_HOSTNAME", "kept.example")
            .putString("SSL_PORT", "992")
            .putBoolean("LOG_DO_SAVE_LOG", true)
            .putString("PROFILE.old", "{}")
            .commit()
        launch()

        assertEquals("kept.example", text(R.id.vpn_host))
        listOf("SSL_PORT", "LOG_DO_SAVE_LOG", "PROFILE.old").forEach { assertFalse(it, settings.prefs.contains(it)) }
    }

    /** Another app can open the alias with any action, but it must be ignored. */
    @Test
    fun exportedAliasIgnoresCommands() {
        launch()
        val intent = Intent("kittoku.osc.remote.TEST")
            .setComponent(ComponentName(context, "kittoku.osc.activity.MainActivity"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        Thread.sleep(2_000)
        assertEquals(View.GONE, onMain { find<View>(R.id.result).visibility })

        context.startActivity(intent.setComponent(ComponentName(context, RemoteActivity::class.java)))
        Thread.sleep(2_000)
        assertEquals("設定がまだ終わっていません", text(R.id.result_title))
    }

    /** Uses the servers prepared by .github/e2e-servers.sh. */
    @Test
    fun resultsAreExplained() {
        val setup = shell("cat /data/local/tmp/e2e.txt").lines().filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        assumeTrue(setup.isNotEmpty())

        shell("appops set ${context.packageName} ACTIVATE_VPN allow")
        settings.privateKeyFile.writeBytes(java.util.Base64.getDecoder().decode(setup["key"]))
        launch() // discards the former settings first
        settings.prefs.edit().putString("SSL_PORT", "992").putBoolean("SSL_DO_VERIFY", false).commit()

        type(R.id.vpn_host, "10.0.2.2")
        type(R.id.vpn_user, setup["vpnUser"])
        type(R.id.vpn_password, "wrong-password")
        type(R.id.host, setup["host"])
        type(R.id.user, "root")
        assertEquals("失敗：VPNにログインできませんでした", runTest())
        shot("4_wrong_password")

        type(R.id.vpn_host, "no-such-host.invalid")
        assertEquals("失敗：VPNの接続先が見つかりません", runTest())

        type(R.id.vpn_host, "10.0.2.2")
        type(R.id.vpn_password, setup["vpnPassword"])
        type(R.id.port, "2")
        assertEquals("失敗：停止するサーバが見つかりません", runTest())
        shot("5_no_server")

        type(R.id.port, "22")
        type(R.id.user, "nobody")
        settings.prefs.edit().putString(PREF_PORT, "22").putString(PREF_HOST_KEY, setup["hostKey"]).commit()
        assertEquals("失敗：サーバにログインできませんでした", runTest())

        type(R.id.user, "root")
        assertEquals("接続テスト成功", runTest())
        shot("6_success")

        type(R.id.user, "sshstop") // made by ubuntu/setup.sh
        assertEquals("接続テスト成功", runTest())
    }
}
