package kittoku.osc.remote

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.ParcelFileDescriptor
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kittoku.osc.R
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File


/** Not a test. Draws the whole screen with sample values, for manuals. Runs only when asked. */
@RunWith(AndroidJUnit4::class)
class BookletPictures {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun shell(command: String): String {
        return instrumentation.uiAutomation.executeShellCommand(command).let {
            String(ParcelFileDescriptor.AutoCloseInputStream(it).readBytes())
        }
    }

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("booklet") == "true")
        shell("cmd locale set-app-locales ${context.packageName} --user 0 --locales ja-JP")
        RemoteSettings(context).also {
            it.prefs.edit().clear().commit()
            it.privateKeyFile.delete()
        }
    }

    private fun draw(activity: RemoteActivity, name: String) {
        val scroll = activity.findViewById<ViewGroup>(R.id.scroll)
        val content = scroll.getChildAt(0)
        val bar = activity.findViewById<View>(androidx.appcompat.R.id.action_bar_container)
        val decor = activity.window.decorView
        val barTop = IntArray(2).also { bar.getLocationInWindow(it) }[1]

        val bitmap = Bitmap.createBitmap(
            content.width * SCALE, (bar.height + content.height) * SCALE, Bitmap.Config.ARGB_8888
        )
        val background = TypedValue().also {
            activity.theme.resolveAttribute(android.R.attr.colorBackground, it, true)
        }.data
        Canvas(bitmap).also { canvas ->
            canvas.drawColor(background)
            canvas.scale(SCALE.toFloat(), SCALE.toFloat())
            canvas.save()
            canvas.clipRect(0, 0, content.width, bar.height)
            canvas.translate(0f, -barTop.toFloat())
            decor.draw(canvas)
            canvas.restore()
            canvas.translate(0f, bar.height.toFloat())
            content.draw(canvas)
        }

        val file = File(context.getExternalFilesDir(null), "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shell("cp ${file.path} /data/local/tmp/booklet_$name.png")
    }

    private fun drawAll(suffix: String) {
        val activity = instrumentation.startActivitySync(
            Intent(context, RemoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as RemoteActivity
        Thread.sleep(2_000)

        fun onMain(block: () -> Unit) {
            instrumentation.runOnMainSync(block)
            Thread.sleep(1_500)
        }

        onMain {
            listOf(
                R.id.vpn_host to "example.vpnazure.net",
                R.id.vpn_user to "taro@SHUTDOWNHUB",
                R.id.vpn_password to "sample-password",
                R.id.host to "192.168.1.10",
                R.id.user to "sshstop",
                R.id.port to "22",
            ).forEach { (id, value) -> activity.findViewById<EditText>(id).setText(value) }
            activity.findViewById<View>(R.id.copy_button).performClick()
            activity.findViewById<View>(R.id.scroll).also {
                it.isFocusableInTouchMode = true
                it.requestFocus()
            }
        }
        instrumentation.runOnMainSync { draw(activity, "settings_$suffix") }

        // The same calls as after a successful test
        onMain {
            RemoteActivity::class.java.getDeclaredMethod("showSteps", Int::class.java, String::class.java)
                .also { it.isAccessible = true }.invoke(activity, 3, "✓")
            RemoteActivity::class.java.getDeclaredMethod(
                "showResult", Int::class.java, String::class.java, String::class.java, String::class.java
            ).also { it.isAccessible = true }.invoke(
                activity, 0xFF2E7D32.toInt(), "接続テスト成功",
                "「サーバを停止」ボタンとウィジェットが使えます。サーバは停止していません。", ""
            )
        }
        instrumentation.runOnMainSync { draw(activity, "success_$suffix") }

        onMain { activity.finish() }
    }

    @Test
    fun drawBothThemes() {
        shell("cmd uimode night no")
        Thread.sleep(2_000)
        drawAll("light")
        shell("cmd uimode night yes")
        Thread.sleep(2_000)
        drawAll("dark")
        shell("cmd uimode night no")
    }
}

private const val SCALE = 2
