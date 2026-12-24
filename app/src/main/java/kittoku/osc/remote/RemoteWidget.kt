package kittoku.osc.remote

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import kittoku.osc.R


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
                val rows = RemoteViews.RemoteCollectionItems.Builder()
                    .setHasStableIds(true)
                    .setViewTypeCount(ROW_COUNT)
                for (row in 0 until ROW_COUNT) rows.addItem(row.toLong(), createRow(context.packageName, row))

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
