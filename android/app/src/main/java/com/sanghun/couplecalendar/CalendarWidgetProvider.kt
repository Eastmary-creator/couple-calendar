package com.sanghun.couplecalendar

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log

class CalendarWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) WidgetRenderer.updateWidget(context, id)
        // v1.3.3 — 월간 달력 위젯 갱신 주기에 D-Day 위젯도 함께 갱신
        DdayWidgetRenderer.updateAll(context)
        maybeAutoSync(context, force = false)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle
    ) {
        WidgetRenderer.updateWidget(context, appWidgetId)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) Prefs.removeWidget(context, id)
    }

    override fun onEnabled(context: Context) {
        WidgetRenderer.updateAll(context)
        maybeAutoSync(context, force = true)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        val widgetId = intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val hasWidget = widgetId != AppWidgetManager.INVALID_APPWIDGET_ID
        when (action) {
            ACTION_PREV -> if (hasWidget) {
                Prefs.setOffset(context, widgetId, (Prefs.offset(context, widgetId) - 1).coerceIn(-36, 36))
                WidgetRenderer.updateWidget(context, widgetId)
            }
            ACTION_NEXT -> if (hasWidget) {
                Prefs.setOffset(context, widgetId, (Prefs.offset(context, widgetId) + 1).coerceIn(-36, 36))
                WidgetRenderer.updateWidget(context, widgetId)
            }
            ACTION_TODAY -> if (hasWidget) {
                Prefs.setOffset(context, widgetId, 0)
                WidgetRenderer.updateWidget(context, widgetId)
            }
            ACTION_REFRESH -> {
                WidgetRenderer.updateAll(context)
                startReceiverSync(context)
            }
        }
    }

    private fun maybeAutoSync(context: Context, force: Boolean) {
        if (!Prefs.isConfigured(context)) return
        val age = System.currentTimeMillis() - Prefs.lastSync(context)
        if (force || age > AUTO_SYNC_INTERVAL_MS) startReceiverSync(context)
    }

    private fun startReceiverSync(context: Context) {
        if (!Prefs.isConfigured(context)) return
        val pending = goAsync()
        val appCtx = context.applicationContext
        Thread {
            try {
                WidgetSync.syncBlocking(appCtx)
                WidgetRenderer.updateAll(appCtx)
            } catch (t: Throwable) {
                Log.w(TAG, "widget sync failed", t)
            } finally {
                try {
                    pending.finish()
                } catch (_: Throwable) {
                }
            }
        }.start()
    }

    companion object {
        private const val TAG = "CalendarWidget"
        const val ACTION_PREV = "com.sanghun.couplecalendar.action.PREV_MONTH"
        const val ACTION_NEXT = "com.sanghun.couplecalendar.action.NEXT_MONTH"
        const val ACTION_TODAY = "com.sanghun.couplecalendar.action.TODAY"
        const val ACTION_REFRESH = "com.sanghun.couplecalendar.action.REFRESH"
        const val EXTRA_WIDGET_ID = "widget_id"
        private const val AUTO_SYNC_INTERVAL_MS = 20 * 60 * 1000L

        fun broadcastPendingIntent(context: Context, widgetId: Int, action: String, req: Int): PendingIntent {
            val intent = Intent(context, CalendarWidgetProvider::class.java).apply {
                this.action = action
                putExtra(EXTRA_WIDGET_ID, widgetId)
                data = Uri.parse("couplecal://widget/$widgetId/$action")
            }
            return PendingIntent.getBroadcast(
                context,
                widgetId * 16 + req,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        fun activityPendingIntent(context: Context, widgetId: Int, what: String, req: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = "couplecal://open/$what"
                data = Uri.parse("couplecal://open/$widgetId/$what")
                putExtra(MainActivity.EXTRA_OPEN_WHAT, what)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            return PendingIntent.getActivity(
                context,
                widgetId * 16 + req,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /** v1.3.0 — 상대방 변경을 감지했을 때 위젯을 즉시 새로 그립니다. */
        fun requestRefresh(context: Context) {
            val app = context.applicationContext
            try {
                WidgetRenderer.updateAll(app)
            } catch (_: Throwable) {
            }
            if (Prefs.isConfigured(app)) {
                try {
                    WidgetSync.syncAsyncAndUpdate(app)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
