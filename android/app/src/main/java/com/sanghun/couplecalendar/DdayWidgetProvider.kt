package com.sanghun.couplecalendar

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import java.util.Calendar

/**
 * v1.3.3 — 홈 화면 '커플 달력 · D-Day' 위젯.
 * appWidgetId 별로 D-Day 항목·테마·날짜 표시·숫자 표시 방식을 따로 저장하고,
 * 탭하면 앱의 D-Day 탭을 열고, 작은 톱니바퀴를 누르면 이 위젯만 다시 설정한다.
 */
class DdayWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) DdayWidgetRenderer.updateWidget(context, id)
        scheduleMidnight(context)
        maybeAutoSync(context, force = false)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle
    ) {
        DdayWidgetRenderer.updateWidget(context, appWidgetId)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) Prefs.removeDdayWidget(context, id)
    }

    override fun onEnabled(context: Context) {
        DdayWidgetRenderer.updateAll(context)
        scheduleMidnight(context)
        maybeAutoSync(context, force = true)
    }

    override fun onDisabled(context: Context) {
        cancelMidnight(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_MIDNIGHT, Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // 자정·날짜/시간 변경 — 월간 달력 위젯 + 모든 D-Day 위젯 갱신
                WidgetRenderer.updateAll(context)
                scheduleMidnight(context)
                maybeAutoSync(context, force = false)
            }
            ACTION_REFRESH -> {
                WidgetRenderer.updateAll(context)
                scheduleMidnight(context)
                maybeAutoSync(context, force = true)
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
                Log.w(TAG, "dday widget sync failed", t)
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
        private const val AUTO_SYNC_INTERVAL_MS = 20 * 60 * 1000L
        const val ACTION_MIDNIGHT = "com.sanghun.couplecalendar.action.DDAY_MIDNIGHT"
        const val ACTION_REFRESH = "com.sanghun.couplecalendar.action.DDAY_REFRESH"

        /** 다음 자정 직후에 D-Day 위젯을 다시 그리도록 알람 예약 (정확한 알람 권한 불필요). */
        fun scheduleMidnight(context: Context) {
            try {
                val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val now = System.currentTimeMillis()
                val cal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 5)
                    set(Calendar.MILLISECOND, 0)
                    if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
                }
                am.setAndAllowWhileIdle(AlarmManager.RTC, cal.timeInMillis, midnightPendingIntent(context))
            } catch (_: Throwable) {
            }
        }

        fun cancelMidnight(context: Context) {
            try {
                val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                am.cancel(midnightPendingIntent(context))
            } catch (_: Throwable) {
            }
        }

        private fun midnightPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, DdayWidgetProvider::class.java).apply {
                action = ACTION_MIDNIGHT
                data = Uri.parse("couplecal://widget/dday/midnight")
            }
            return PendingIntent.getBroadcast(
                context, 0x71, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /** 설정 저장 직후 등에서 모든 D-Day 위젯을 갱신. */
        fun requestRefresh(context: Context) {
            try {
                DdayWidgetRenderer.updateAll(context)
            } catch (_: Throwable) {
            }
        }
    }
}
