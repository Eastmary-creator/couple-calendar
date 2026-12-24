package com.sanghun.couplecalendar

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/** 위젯 데이터 동기화(Firestore 읽기 → 로컬 캐시 → 위젯 다시 그리기). */
object WidgetSync {
    private val running = AtomicBoolean(false)

    fun syncBlocking(context: Context): Result<Int> {
        if (!Prefs.isConfigured(context)) {
            return Result.failure(IllegalStateException("위젯 설정에 Firebase 정보가 없어요"))
        }
        if (!running.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException("이미 동기화 중이에요"))
        }
        try {
            val res = FirestoreClient.fetchItems(
                Prefs.projectId(context), Prefs.apiKey(context), Prefs.roomCode(context)
            )
            res.onSuccess { items ->
                Prefs.setEventsCache(context, Models.toCacheJson(items.events))
                // v1.3.3 — D-Day 목록도 같은 읽기 응답에서 캐시해 D-Day 위젯이 바로 사용
                Prefs.setDdaysCache(context, Models.toDdayCacheJson(items.ddays))
                Prefs.setLastSync(context, System.currentTimeMillis())
                Prefs.setLastError(context, "")
            }
            res.onFailure { err ->
                Prefs.setLastError(context, err.message ?: "동기화 실패")
            }
            return res.map { it.events.size }
        } finally {
            running.set(false)
        }
    }

    fun syncAsyncAndUpdate(context: Context, onDone: ((Result<Int>) -> Unit)? = null) {
        val appCtx = context.applicationContext
        Thread {
            val res = syncBlocking(appCtx)
            WidgetRenderer.updateAll(appCtx)
            if (onDone != null) Handler(Looper.getMainLooper()).post { onDone(res) }
        }.start()
    }
}
