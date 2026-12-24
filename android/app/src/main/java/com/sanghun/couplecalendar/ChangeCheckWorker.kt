package com.sanghun.couplecalendar

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/**
 * v1.3.0 — 상대방 일정 변경 확인 워커 (15분 주기, 네트워크 연결 시).
 * coupleCalendars/{room}/activity 에서 lastSeenTs 이후 새 로그만 읽어
 * 내 변경(내 기기 ID · 내 이름)을 거른 뒤 상대방 변경만 알림으로 띄웁니다.
 */
class ChangeCheckWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {

    override fun doWork(): Result {
        val ctx = applicationContext
        if (!Prefs.isConfigured(ctx) || !Prefs.notifyEnabled(ctx)) return Result.success()

        // v1.3.3 — 워커가 돌 때마다 날짜 경계(자정)가 바뀐 D-Day 위젯도 함께 새로 그린다
        try {
            DdayWidgetRenderer.updateAll(ctx)
        } catch (_: Throwable) {
        }

        val last = Prefs.lastSeenTs(ctx)
        // 첫 실행(또는 설정 직후) — 지금 시각으로 기준만 잡고 알림은 띄우지 않습니다(알림 폭탄 방지).
        if (last <= 0L) {
            Prefs.setLastSeenTs(ctx, System.currentTimeMillis())
            return Result.success()
        }

        val res = FirestoreClient.fetchActivity(
            Prefs.projectId(ctx), Prefs.apiKey(ctx), Prefs.roomCode(ctx), last
        )
        val logs = res.getOrNull() ?: return Result.success()

        var maxTs = last
        val relevant = ArrayList<ActivityLog>()
        for (log in logs) {
            if (log.ts <= last) continue
            if (log.ts > maxTs) maxTs = log.ts
            if (isMyOwnChange(ctx, log)) continue
            relevant.add(log)
        }
        if (maxTs > last) Prefs.setLastSeenTs(ctx, maxTs)
        if (relevant.isEmpty()) return Result.success()

        relevant.sortBy { it.ts }
        val shown = if (relevant.size > 30) relevant.takeLast(30) else relevant
        NotificationHelper.ensureChannel(ctx)
        NotificationHelper.showChanges(ctx, shown)
        // 새 변경이 있으면 홈 화면 위젯도 함께 즉시 갱신
        CalendarWidgetProvider.requestRefresh(ctx)
        return Result.success()
    }

    private fun isMyOwnChange(ctx: Context, log: ActivityLog): Boolean {
        if (log.actorDeviceId.isNotBlank()) {
            val myDevice = Prefs.webDeviceId(ctx)
            return myDevice.isNotBlank() && log.actorDeviceId == myDevice
        }
        // actorDeviceId가 없는 로그(AI가 REST로 직접 기록한 경우 등)는 이름으로 거릅니다.
        val myName = Prefs.myAuthorLabel(ctx)
        return myName.isNotBlank() && log.actorName.trim() == myName
    }
}
