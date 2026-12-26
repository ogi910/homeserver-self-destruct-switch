package kittoku.osc.remote

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.annotation.RequiresApi
import kittoku.osc.R
import kotlin.math.roundToInt


/**
 * The cover is the first row of a list laid over the button, so that swiping up lifts it.
 * The second row is transparent and has the only place which reacts to a tap.
 */
internal class RemoteWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { manager.updateAppWidget(it, createViews(context, it)) }

        // Called periodically too, so that a cover left open is closed again.
        if (!RemoteExecutor.isRunning) closeCover(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        manager.updateAppWidget(id, createViews(context, id))
    }

    companion object {
        private const val PREF_STATUS = "REMOTE_WIDGET_STATUS"
        private const val PREF_DETAIL = "REMOTE_WIDGET_DETAIL"
        private const val PREF_IS_BUSY = "REMOTE_WIDGET_IS_BUSY"

        private fun createViews(context: Context, id: Int): RemoteViews {
            val prefs = RemoteSettings(context).prefs

            // The process may have been killed in the middle of the last operation.
            if (prefs.getBoolean(PREF_IS_BUSY, false) && !RemoteExecutor.isRunning) {
                save(context, "result unknown", "check the server", false)
            }

            val views = RemoteViews(context.packageName, R.layout.remote_widget)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val unit = getUnit(context, id)
                fitFrame(views, unit)

                val rows = RemoteViews.RemoteCollectionItems.Builder()
                    .setHasStableIds(true)
                    .setViewTypeCount(ROW_COUNT)
                for (row in 0 until ROW_COUNT) {
                    rows.addItem(row.toLong(), createRow(context.packageName, row).also { fitRow(it, row, unit) })
                }

                views.setRemoteAdapter(R.id.remote_widget_cover, rows.build())
            } else {
                @Suppress("DEPRECATION")
                views.setRemoteAdapter(
                    R.id.remote_widget_cover,
                    Intent(context, RemoteWidgetService::class.java).setData(Uri.parse("widget://$id"))
                )
            }

            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            views.setPendingIntentTemplate(
                R.id.remote_widget_cover,
                PendingIntent.getForegroundService(
                    context,
                    0,
                    Intent(context, RemoteWidgetExecution::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or mutable
                )
            )

            views.setOnClickPendingIntent(
                R.id.remote_widget_lcd,
                PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, RemoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

            setStatus(context, views)

            return views
        }

        /**
         * The pictures are designed on a panel of 168 x 120 units, with the display of 44 units below it.
         * Returns pixels per unit, so that everything fits in the size on the home screen.
         * Before Android 12 the sizes in the layouts are used, because they cannot be changed.
         */
        private fun getUnit(context: Context, id: Int): Float {
            val options = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
            val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) // in portrait
            val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) // in portrait
            val unit = if (width > 0 && height > 0) minOf(width / 174f, height / 175f) else 240f / 168f

            return unit * context.resources.displayMetrics.density
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun RemoteViews.setSize(id: Int, width: Float?, height: Float) {
            if (width != null) setViewLayoutWidth(id, width.roundToInt().toFloat(), TypedValue.COMPLEX_UNIT_PX)
            setViewLayoutHeight(id, height.roundToInt().toFloat(), TypedValue.COMPLEX_UNIT_PX)
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun fitFrame(views: RemoteViews, unit: Float) {
            views.setSize(R.id.remote_widget_panel, 168 * unit, 120 * unit)
            views.setTextViewTextSize(R.id.remote_widget_stop, TypedValue.COMPLEX_UNIT_PX, 19 * unit)

            views.setSize(R.id.remote_widget_lcd, 168 * unit, 44 * unit)
            views.setViewLayoutMargin(
                R.id.remote_widget_lcd, RemoteViews.MARGIN_TOP, 5 * unit, TypedValue.COMPLEX_UNIT_PX
            )
            views.setViewPadding(R.id.remote_widget_lcd, (10 * unit).toInt(), 0, (8 * unit).toInt(), 0)
            views.setTextViewTextSize(R.id.remote_widget_status, TypedValue.COMPLEX_UNIT_PX, 13 * unit)
            views.setTextViewTextSize(R.id.remote_widget_detail, TypedValue.COMPLEX_UNIT_PX, 11 * unit)
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun fitRow(views: RemoteViews, row: Int, unit: Float) {
            // Must be the same as the panel, or the cover would not open or close completely
            views.setSize(R.id.remote_widget_row, null, 120 * unit)

            if (row == 0) {
                views.setSize(R.id.remote_widget_open, null, 15 * unit)
                views.setViewLayoutMargin(
                    R.id.remote_widget_open, RemoteViews.MARGIN_BOTTOM, 12 * unit, TypedValue.COMPLEX_UNIT_PX
                )
                views.setTextViewTextSize(R.id.remote_widget_open, TypedValue.COMPLEX_UNIT_PX, 10 * unit)
            } else {
                views.setSize(R.id.remote_widget_lid, null, 16 * unit)
                views.setSize(R.id.remote_widget_press, 72 * unit, 72 * unit)
                views.setViewLayoutMargin(
                    R.id.remote_widget_press, RemoteViews.MARGIN_TOP, 26 * unit, TypedValue.COMPLEX_UNIT_PX
                )
            }
        }

        internal const val ROW_COUNT = 2

        internal fun createRow(packageName: String, row: Int): RemoteViews {
            if (row == 0) return RemoteViews(packageName, R.layout.remote_widget_cover)

            return RemoteViews(packageName, R.layout.remote_widget_opened).also {
                it.setOnClickFillInIntent(R.id.remote_widget_press, Intent())
            }
        }

        private fun setStatus(context: Context, views: RemoteViews) {
            val prefs = RemoteSettings(context).prefs
            val isBusy = prefs.getBoolean(PREF_IS_BUSY, false)

            views.setTextViewText(R.id.remote_widget_status, prefs.getString(PREF_STATUS, "standby"))
            views.setTextViewText(R.id.remote_widget_detail, prefs.getString(PREF_DETAIL, standbyDetail(context)))
            views.setImageViewResource(
                R.id.remote_widget_button,
                if (isBusy) R.drawable.remote_widget_button_lit else R.drawable.remote_widget_button
            )
        }

        private fun standbyDetail(context: Context): String {
            return if (RemoteSettings(context).isWidgetTestMode) "[TEST] swipe up" else "swipe up to open"
        }

        private fun save(context: Context, status: String, detail: String, isBusy: Boolean) {
            RemoteSettings(context).prefs.edit()
                .putString(PREF_STATUS, status)
                .putString(PREF_DETAIL, detail)
                .putBoolean(PREF_IS_BUSY, isBusy)
                .apply()
        }

        private fun updatePartially(context: Context, setUp: (RemoteViews) -> Unit) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, RemoteWidget::class.java))
            if (ids.isEmpty()) return

            manager.partiallyUpdateAppWidget(
                ids,
                RemoteViews(context.packageName, R.layout.remote_widget).also(setUp)
            )
        }

        fun show(context: Context, status: String, detail: String, isBusy: Boolean) {
            save(context, status, detail, isBusy)
            updatePartially(context) { setStatus(context, it) }
        }

        fun showStandby(context: Context) {
            if (!RemoteExecutor.isRunning) show(context, "standby", standbyDetail(context), false)
        }

        fun closeCover(context: Context) {
            updatePartially(context) { it.setScrollPosition(R.id.remote_widget_cover, 0) }
        }
    }
}

/** Supplies the rows before Android 12. */
internal class RemoteWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(packageName)

    private class Factory(private val packageName: String) : RemoteViewsFactory {
        override fun onCreate() { }
        override fun onDataSetChanged() { }
        override fun onDestroy() { }
        override fun getCount() = RemoteWidget.ROW_COUNT
        override fun getViewTypeCount() = RemoteWidget.ROW_COUNT
        override fun getItemId(position: Int) = position.toLong()
        override fun hasStableIds() = true

        override fun getLoadingView() = RemoteViews(packageName, R.layout.remote_widget_cover)

        override fun getViewAt(position: Int) = RemoteWidget.createRow(packageName, position)
    }
}
