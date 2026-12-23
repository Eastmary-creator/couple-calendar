package com.sanghun.couplecalendar

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/** v1.3.0 — 상대방 변경 확인 워커 예약(15분 주기 · 네트워크 연결 시). */
object ChangeCheckScheduler {
    private const val PERIODIC_NAME = "couple_calendar_change_check_periodic"
    private const val ONCE_NAME = "couple_calendar_change_check_now"

    private fun constraints(): Constraints =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** 설정 상태에 맞춰 주기 워커를 예약하거나 취소합니다. */
    fun syncSchedule(context: Context) {
        val app = context.applicationContext
        val wm = WorkManager.getInstance(app)
        if (!Prefs.isConfigured(app) || !Prefs.notifyEnabled(app)) {
            wm.cancelUniqueWork(PERIODIC_NAME)
            return
        }
        val req = PeriodicWorkRequestBuilder<ChangeCheckWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints())
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** '지금 확인하기' — 한 번 즉시 실행 */
    fun runNow(context: Context) {
        val req = OneTimeWorkRequestBuilder<ChangeCheckWorker>()
            .setConstraints(constraints())
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(ONCE_NAME, ExistingWorkPolicy.REPLACE, req)
    }
}
