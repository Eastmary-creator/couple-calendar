package com.sanghun.couplecalendar

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * v1.3.0 — 상대방 일정 변경 알림.
 * 채널 couple_calendar_changes (IMPORTANCE_DEFAULT · 소리·진동 ON) 하나만 사용합니다.
 */
object NotificationHelper {
    const val CHANNEL_ID = "couple_calendar_changes"
    const val CHANNEL_NAME = "상대방 일정 변경 알림"
    private const val NOTIFY_ID_CHANGE = 31001
    private const val NOTIFY_ID_TEST = 31002

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val ch = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "상대방이 일정이나 D-Day를 추가·수정·삭제하면 알려줘요 (약 15분 주기)"
                enableVibration(true)
                enableLights(true)
                setShowBadge(true)
            }
            nm.createNotificationChannel(ch)
        }
    }

    fun hasPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    /** 새 변경 로그 1건 이상 → 상대방 알림 표시. 권한이 없으면 조용히 넘어갑니다. */
    fun showChanges(context: Context, logs: List<ActivityLog>) {
        if (logs.isEmpty()) return
        if (!hasPermission(context)) return
        ensureChannel(context)
        val sorted = logs.sortedBy { it.ts }
        val title: String
        val body: String
        if (sorted.size == 1) {
            val log = sorted[0]
            title = "상대방 일정 변경"
            val msg = singleMessage(log)
            val line = if (log.action == "bulk_import") "" else eventLine(log)
            body = if (line.isNotBlank()) msg + "\n" + line else msg
        } else {
            title = "일정 ${totalCount(sorted)}건이 변경됐어요"
            body = summaryBody(sorted)
        }
        post(context, NOTIFY_ID_CHANGE, title, body)
    }

    fun showTest(context: Context) {
        if (!hasPermission(context)) return
        ensureChannel(context)
        post(
            context, NOTIFY_ID_TEST, "상대방 일정 변경",
            "테스트 알림이에요 · 재희님이 일정을 추가했어요\n12/25 · 크리스마스 데이트"
        )
    }

    private fun post(context: Context, id: Int, title: String, body: String) {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = "couplecal://open/changes"
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        val pi = PendingIntent.getActivity(
            context, id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notify_calendar)
            .setContentTitle(title)
            .setContentText(body.replace('\n', ' '))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    private fun actorOf(log: ActivityLog): String = log.actorName.trim().ifBlank { "상대방" }

    private fun verbOf(action: String): String = when (action) {
        "add" -> "추가했어요"
        "update" -> "수정했어요"
        "delete" -> "삭제했어요"
        "bulk_import" -> "가져왔어요"
        else -> "변경했어요"
    }

    private fun singleMessage(log: ActivityLog): String {
        val actor = actorOf(log)
        return when (log.action) {
            "bulk_import" -> {
                val t = log.title.trim()
                if (t.isEmpty()) actor + "님이 일정을 가져왔어요"
                else if (t.endsWith("가져오기")) actor + "님이 " + t.removeSuffix("가져오기").trim() + " 가져왔어요"
                else actor + "님이 " + t
            }
            else -> {
                val what = if (log.kind == "dday") "D-Day를 " else "일정을 "
                actor + "님이 " + what + verbOf(log.action)
            }
        }
    }

    private fun dateLabel(log: ActivityLog): String {
        val d = isoToMd(log.date)
        if (d.isEmpty()) return ""
        val e = isoToMd(log.endDate)
        return if (e.isNotEmpty() && e != d) "$d~$e" else d
    }

    private fun isoToMd(iso: String): String {
        if (!Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(iso)) return ""
        return try {
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA)
            sdf.isLenient = false
            val date = sdf.parse(iso) ?: return ""
            SimpleDateFormat("M/d", Locale.KOREA).format(date)
        } catch (_: Exception) {
            ""
        }
    }

    /** 1건 알림 본문 둘째 줄: "12/25 · 크리스마스 데이트" */
    private fun eventLine(log: ActivityLog): String {
        val d = dateLabel(log)
        val t = log.title.trim()
        return when {
            d.isNotEmpty() && t.isNotEmpty() -> "$d · $t"
            d.isNotEmpty() -> d
            else -> t
        }
    }

    private fun counts(logs: List<ActivityLog>): Triple<Int, Int, Int> {
        var adds = 0
        var updates = 0
        var deletes = 0
        val nRe = Regex("(\\d+)\\s*건")
        for (l in logs) {
            when (l.action) {
                "add" -> adds += 1
                "bulk_import" -> adds += nRe.find(l.title)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                "update" -> updates += 1
                "delete" -> deletes += 1
                else -> updates += 1
            }
        }
        return Triple(adds, updates, deletes)
    }

    private fun totalCount(logs: List<ActivityLog>): Int {
        val (a, u, d) = counts(logs)
        return (a + u + d).coerceAtLeast(logs.size)
    }

    /** 2건 이상 요약: "추가 1 · 수정 2 — 최근: 12/25 크리스마스 데이트" */
    private fun summaryBody(logs: List<ActivityLog>): String {
        val (adds, updates, deletes) = counts(logs)
        val parts = ArrayList<String>()
        if (adds > 0) parts.add("추가 $adds")
        if (updates > 0) parts.add("수정 $updates")
        if (deletes > 0) parts.add("삭제 $deletes")
        var body = parts.joinToString(" · ")
        val recent = logs.maxByOrNull { it.ts }
        if (recent != null) {
            val d = dateLabel(recent)
            val t = if (recent.action == "bulk_import") "" else recent.title.trim()
            val tail = listOf(d, t).filter { it.isNotBlank() }.joinToString(" ")
            if (tail.isNotBlank()) {
                if (body.isNotBlank()) body += " — "
                body += "최근: $tail"
            }
        }
        return body
    }
}
