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
import kittoku.osc.activity.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith


/** Hosts the real widget and operates it with real touches. Nothing is ever sent because no server is set. */
@RunWith(AndroidJUnit4::class)
class RemoteWidgetTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var activity: MainActivity
    private lateinit var host: AppWidgetHost
    private lateinit var view: AppWidgetHostView

    private fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).also {
            ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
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
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity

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
                (230 * density).toInt(), (230 * density).toInt(), Gravity.CENTER
            ))
            activity.setContentView(frame)
            host.startListening()
        }
        waitFor("the cover to be loaded") { list()?.findViewWithText("▲ OPEN") == true }
    }

    @After
    fun tearDown() {
        instrumentation.runOnMainSync {
            host.stopListening()
            activity.finish()
        }
        host.deleteHost()
    }

    private fun View.findViewWithText(text: String): Boolean {
        val found = ArrayList<View>()
        findViewsWithText(found, text, View.FIND_VIEWS_WITH_TEXT)
        return found.isNotEmpty()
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

    private fun isOpen() = list()!!.let { it.lastVisiblePosition == 1 && it.getChildAt(it.childCount - 1).top == 0 }

    private fun isClosed() = list()!!.let { it.firstVisiblePosition == 0 && it.getChildAt(0).top == 0 }

    @Test
    fun tapOnClosedCoverDoesNothing() {
        shot("1_closed")
        tap(0f)
        Thread.sleep(2_000)

        assertTrue(onMain { isClosed() })
        assertEquals("standby", onMain { status() })
    }

    @Test
    fun swipeOpensAndTapExecutesAndCoverCloses() {
        swipe(0.7f, -0.9f, 150)
        waitFor("the cover to open") { isOpen() }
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

    @Test
    fun swipeDownClosesTheCover() {
        swipe(0.7f, -0.9f, 150)
        waitFor("the cover to open") { isOpen() }
        swipe(-0.7f, 0.9f, 150)
        waitFor("the cover to close") { isClosed() }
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
