package kittoku.osc.remote

import android.Manifest
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kittoku.osc.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith


/** Hosts the real widget and operates it with real touches. Nothing is ever sent because no server is set. */
@RunWith(AndroidJUnit4::class)
class RemoteWidgetTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var activity: RemoteActivity
    private lateinit var host: AppWidgetHost
    private lateinit var view: AppWidgetHostView

    private fun shell(command: String): String {
        return instrumentation.uiAutomation.executeShellCommand(command).let {
            String(ParcelFileDescriptor.AutoCloseInputStream(it).readBytes())
        }
    }

    private fun shot(name: String) = shell("screencap -p /data/local/tmp/widget_$name.png")

    @Before
    fun setUp() {
        RemoteSettings(context).prefs.edit().clear().commit()
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.POST_NOTIFICATIONS
            )
        }
        shell("settings put global hide_error_dialogs 1")
        shell("appwidget grantbind --package ${context.packageName} --user 0")

        activity = instrumentation.startActivitySync(
            Intent(context, RemoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as RemoteActivity

        val manager = AppWidgetManager.getInstance(context)
        val provider = ComponentName(context, RemoteWidget::class.java)
        host = AppWidgetHost(context, 1)
        host.deleteHost()
        val id = host.allocateAppWidgetId()
        assertTrue(manager.bindAppWidgetIdIfAllowed(id, provider))

        instrumentation.runOnMainSync {
            // Not the activity, whose AppCompat inflater replaces views unlike a launcher
            view = host.createView(context.applicationContext, id, manager.getAppWidgetInfo(id))
            val density = activity.resources.displayMetrics.density
            val frame = FrameLayout(activity)
            frame.setBackgroundColor(0xFF4A5A6A.toInt())
            frame.addView(view, FrameLayout.LayoutParams(
                (WIDTH * density).toInt(), (HEIGHT * density).toInt(), Gravity.CENTER
            ))
            activity.setContentView(frame)
            host.startListening()
            resize(WIDTH, HEIGHT)
        }
        Thread.sleep(2_000)
        waitFor("the cover to be loaded") { isClosed() }
        Thread.sleep(1_000)
    }

    @After
    fun tearDown() {
        instrumentation.runOnMainSync {
            host.stopListening()
            activity.finish()
        }
        host.deleteHost()
    }

    private fun resize(width: Int, height: Int) {
        val density = activity.resources.displayMetrics.density
        view.layoutParams = view.layoutParams.also {
            it.width = (width * density).toInt()
            it.height = (height * density).toInt()
        }
        @Suppress("DEPRECATION")
        view.updateAppWidgetSize(null, width, height, width, height)
    }

    /** The content must use most of the given size without being cut off. */
    private fun assertFits() = onMain {
        val panel = view.findViewById<View>(R.id.remote_widget_panel)
        val lcd = view.findViewById<View>(R.id.remote_widget_lcd)
        val message = "widget=${view.width}x${view.height} panel=${panel.width}x${panel.height} " +
                "lcd=${lcd.width}x${lcd.height} bottom=${lcd.bottom}, ${describeList()}"

        assertTrue(message, panel.width <= view.width && panel.top >= 0 && lcd.bottom <= view.height)
        assertEquals(message, panel.height, list()!!.getChildAt(0).height)
        if (Build.VERSION.SDK_INT >= 31) {
            assertTrue(message, panel.width > view.width * 0.85 || lcd.bottom - panel.top > view.height * 0.85)
        }
    }

    private fun list(): ListView? = view.findViewById(R.id.remote_widget_cover)

    private fun status() = view.findViewById<TextView>(R.id.remote_widget_status)?.text?.toString()

    private fun describeList() = list()?.let {
        "list=${it.width}x${it.height} count=${it.adapter?.count} children=${it.childCount} " +
                "first=${it.firstVisiblePosition} top=${it.getChildAt(0)?.top} height=${it.getChildAt(0)?.height}"
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            if (onMain(condition)) return
            Thread.sleep(100)
        }
        shot("0_timeout")
        throw AssertionError("Timed out: waiting for $what, status=${onMain { status() }}, ${onMain { describeList() }}")
    }

    /** Position in the button panel, where (0, 0) is its center and 1 is its half height. */
    private fun point(y: Float): Pair<Int, Int> = onMain {
        val location = IntArray(2)
        val target = list()!!
        target.getLocationOnScreen(location)
        Pair(location[0] + target.width / 2, (location[1] + target.height / 2 * (1 + y)).toInt())
    }

    private fun tap(y: Float) = point(y).let { shell("input tap ${it.first} ${it.second}") }

    private fun swipe(from: Float, to: Float, duration: Int) {
        val start = point(from)
        val end = point(to)
        shell("input swipe ${start.first} ${start.second} ${end.first} ${end.second} $duration")
    }

    /** A weak swipe may stop halfway, and then another one continues from there. */
    private fun openCover() {
        repeat(8) {
            if (!onMain { isOpen() }) swipe(0.7f, -0.9f, 250)
            Thread.sleep(1_000)
        }
        assertTrue(onMain { describeList() }, onMain { isOpen() })
    }

    private fun isOpen() = list()!!.let { it.lastVisiblePosition == 1 && it.getChildAt(it.childCount - 1).top == 0 }

    private fun isClosed() = list()?.let { it.firstVisiblePosition == 0 && it.getChildAt(0)?.top == 0 } == true

    @Test
    fun tapOnClosedCoverDoesNothing() {
        shot("1_closed")
        tap(0f)
        Thread.sleep(2_000)

        assertTrue(onMain { isClosed() })
        assertEquals("standby", onMain { status() })
    }

    @Test
    fun contentFollowsTheSize() {
        assertFits()
        if (Build.VERSION.SDK_INT < 31) return

        onMain { resize(180, 200) }
        Thread.sleep(3_000)
        shot("8_small")
        assertFits()
        openCover()

        onMain { resize(390, 300) }
        Thread.sleep(3_000)
        shot("9_wide")
        assertFits()
    }

    @Test
    fun swipeOpensAndTapExecutesAndCoverCloses() {
        openCover()
        Thread.sleep(500)
        shot("2_open")
        assertEquals("standby", onMain { status() })

        tap(0f)
        waitFor("the press to be processed") { status() == "vpn not set" }
        waitFor("the cover to close") { isClosed() }
        Thread.sleep(500)
        shot("3_result")
    }

    @Test
    fun slowShortSwipeDoesNotArm() {
        swipe(0.6f, 0.2f, 1_500)
        Thread.sleep(500)
        shot("4_half")
        tap(0f)
        Thread.sleep(2_000)

        assertEquals("standby", onMain { status() })
    }

    /** Uses the servers prepared by .github/widget-test.sh. Its "shutdown" only stops the SSH server. */
    @Test
    fun wholeProcessWithRealVpnAndSsh() {
        val setup = shell("cat /data/local/tmp/e2e.txt").lines().filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        assumeTrue(setup.isNotEmpty())

        shell("appops set ${context.packageName} ACTIVATE_VPN allow")
        val settings = RemoteSettings(context)
        settings.privateKeyFile.writeBytes(java.util.Base64.getDecoder().decode(setup["key"]))
        settings.prefs.edit()
            .putString("HOME_HOSTNAME", "10.0.2.2")
            .putString("HOME_USERNAME", setup["vpnUser"])
            .putString("HOME_PASSWORD", setup["vpnPassword"])
            .putString("SSL_PORT", "992") // 443 is sometimes used by the CI machine itself
            .putBoolean("SSL_DO_VERIFY", false)
            .putString(PREF_HOST, setup["host"])
            .putString(PREF_USER, "root")
            .putString(PREF_HOST_KEY, setup["hostKey"])
            .putBoolean(PREF_WIDGET_TEST_MODE, true)
            .commit()

        repeat(3) {
            val test = pressAndRecord()
            assertEquals(test.toString(), "test complete!", test.last())
            Thread.sleep(2_000)
        }

        settings.prefs.edit().putBoolean(PREF_WIDGET_TEST_MODE, false).commit()
        Thread.sleep(2_000)
        val stop = pressAndRecord()
        shot("7_complete")
        assertEquals(stop.toString(), "shutdown complete!", stop.last())
        assertTrue(stop.toString(), stop.contains("shutdown in 60s"))
        waitFor("the cover to close") { isClosed() }
    }

    private fun pressAndRecord(): List<String> {
        openCover()
        tap(0f)
        waitFor("the start") { RemoteExecutor.isRunning }

        val statuses = mutableListOf<String>()
        val deadline = System.currentTimeMillis() + 300_000
        while (System.currentTimeMillis() < deadline) {
            val isRunning = RemoteExecutor.isRunning
            if (!isRunning) Thread.sleep(1_000)

            val status = onMain { status() }.toString()
            if (statuses.lastOrNull() != status) statuses.add(status)
            if (status.startsWith("shutdown in 5")) shot("7_countdown")
            if (!isRunning) break
            Thread.sleep(50)
        }
        android.util.Log.i("RemoteWidgetTest", "RECORD $statuses")
        return statuses
    }

    @Test
    fun swipeDownClosesTheCover() {
        openCover()
        repeat(3) {
            if (!onMain { isClosed() }) swipe(-0.7f, 0.9f, 150)
            Thread.sleep(1_000)
        }
        assertTrue(onMain { isClosed() })
    }

    @Test
    fun statusIsShownWhileWorking() {
        RemoteWidget.show(context, "connecting to vpn", "please wait...", true)
        waitFor("the status") { status() == "connecting to vpn" }
        Thread.sleep(500)
        shot("5_working")
        RemoteWidget.show(context, "accepted, link lost", "22:37", false)
        waitFor("the longest status") { status() == "accepted, link lost" }
        Thread.sleep(500)
        shot("6_long")
    }
}

// About 4x4 cells of a usual phone
private const val WIDTH = 340
private const val HEIGHT = 400
