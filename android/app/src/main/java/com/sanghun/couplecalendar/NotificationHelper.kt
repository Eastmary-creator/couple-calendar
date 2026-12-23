package com.sanghun.couplecalendar

import android.Manifest
import android.app.Notification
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
 * v1.3.2 — 알림 상세화.
 *  · 1건: 제목 "재희님이 일정을 수정했어요", 본문 "[수정] 1/12 · 근로복지관" + 변경 요약(detail) 둘째 줄 (BigTextStyle)
 *  · 2건 이상: 제목 "재희님이 일정 3건을 변경했어요"(작성자 여럿이면 "일정 3건이 변경됐어요"),
 *              접힌 줄 "추가 1 · 삭제 2 (펼쳐서 모두 보기)",
 *              펼친 본문 InboxStyle — 변경 항목을 최신순 한 줄씩(최대 7줄, 초과 시 마지막 줄 "...외 N건 더 변경됨")
 * 채널 couple_calendar_changes (IMPORTANCE_DEFAULT · 소리·진동 ON) 하나만 사용합니다.
 */
object NotificationHelper {
    const val CHANNEL_ID = "couple_calendar_changes"
    const val CHANNEL_NAME = "상대방 일정 변경 알림"
    private const val NOTIFY_ID_CHANGE = 31001
    private const val NOTIFY_ID_TEST = 31002

    /** InboxStyle 최대 줄 수 7 = 항목 6줄 + (초과 시) 마지막 "...외 N건 더 변경됨" 1줄 */
    private const val INBOX_MAX_LINES = 7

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
        if (sorted.size == 1) {
            val log = sorted[0]
            val title = singleMessage(log)
            val top = singleTopLine(log)
            val detail = log.detail.trim()
            val body = if (detail.isNotEmpty() && log.action != "bulk_import") "$top\n$detail" else top
            postBigText(context, NOTIFY_ID_CHANGE, title, body)
        } else {
            val total = totalCount(sorted)
            val title = multiTitle(sorted, total)
            val summary = summaryCounts(sorted)
            val collapsed = if (summary.isNotBlank()) "$summary (펼쳐서 모두 보기)" else "펼쳐서 모두 보기"
            postInbox(context, NOTIFY_ID_CHANGE, title, collapsed, summary, inboxLines(sorted))
        }
    }

    /** 테스트 알림 — 실제 다건 알림과 같은 InboxStyle로 예시 3건을 보여 줍니다(테스트 문구 유지). */
    fun showTest(context: Context) {
        if (!hasPermission(context)) return
        ensureChannel(context)
        val now = System.currentTimeMillis()
        val sample = listOf(
            ActivityLog(
                id = "test_1", ts = now - 3000, kind = "event", action = "delete",
                title = "치과 예약", date = "2026-12-24", endDate = "",
                author = "jaehee", actorName = "재희", actorDeviceId = "test"
            ),
            ActivityLog(
                id = "test_2", ts = now - 2000, kind = "event", action = "update",
                title = "연말 회식", date = "2026-12-26", endDate = "",
                author = "jaehee", actorName = "재희", actorDeviceId = "test",
                detail = "시간 18:00→19:00"
            ),
            ActivityLog(
                id = "test_3", ts = now - 1000, kind = "event", action = "add",
                title = "크리스마스 데이트", date = "2026-12-25", endDate = "",
                author = "jaehee", actorName = "재희", actorDeviceId = "test"
            )
        )
        val total = totalCount(sample)
        val title = "테스트 · " + multiTitle(sample, total)
        val summary = "테스트 · " + summaryCounts(sample)
        val collapsed = "$summary (펼쳐서 모두 보기)"
        postInbox(context, NOTIFY_ID_TEST, title, collapsed, summary, inboxLines(sample))
    }

    private fun baseBuilder(context: Context, id: Int, title: String): NotificationCompat.Builder {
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
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notify_calendar)
            .setContentTitle(title)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
    }

    private fun postBigText(context: Context, id: Int, title: String, body: String) {
        val n = baseBuilder(context, id, title)
            .setContentText(body.replace('\n', ' '))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .build()
        notify(context, id, n)
    }

    private fun postInbox(
        context: Context, id: Int, title: String, collapsed: String, summary: String, lines: List<String>
    ) {
        val style = NotificationCompat.InboxStyle()
            .setBigContentTitle(title)
        if (summary.isNotBlank()) style.setSummaryText(summary)
        for (line in lines) style.addLine(line)
        val n = baseBuilder(context, id, title)
            .setContentText(collapsed)
            .setStyle(style)
            .build()
        notify(context, id, n)
    }

    private fun notify(context: Context, id: Int, n: Notification) {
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

    /** 1건 제목: "재희님이 일정을 수정했어요" (D-Day면 "D-Day를 ...") */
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

    /** 1건 본문 첫 줄: "[수정] 1/12 · 근로복지관" / "[가져오기] 일정 3건 가져오기" */
    private fun singleTopLine(log: ActivityLog): String {
        val tag = when (log.action) {
            "add" -> "[추가]"
            "update" -> "[수정]"
            "delete" -> "[삭제]"
            "bulk_import" -> "[가져오기]"
            else -> "[변경]"
        }
        val t = log.title.trim()
        if (log.action == "bulk_import") {
            return if (t.isEmpty()) tag else "$tag $t"
        }
        val d = dateLabel(log)
        val item = when {
            d.isNotEmpty() && t.isNotEmpty() -> "$d · $t"
            d.isNotEmpty() -> d
            else -> t
        }
        return if (item.isEmpty()) tag else "$tag $item"
    }

    /** 2건 이상 제목: 단일 작성자면 "재희님이 일정 3건을 변경했어요", 여러 작성자면 "일정 3건이 변경됐어요" */
    private fun multiTitle(sorted: List<ActivityLog>, total: Int): String {
        val actors = sorted.map { actorOf(it) }.distinct()
        return if (actors.size == 1) {
            "${actors[0]}님이 일정 ${total}건을 변경했어요"
        } else {
            "일정 ${total}건이 변경됐어요"
        }
    }

    /** 접힌 1줄·요약 문구: "추가 1 · 삭제 2" (실제 건수가 있는 항목만) */
    private fun summaryCounts(logs: List<ActivityLog>): String {
        val (adds, updates, deletes) = counts(logs)
        val parts = ArrayList<String>()
        if (adds > 0) parts.add("추가 $adds")
        if (updates > 0) parts.add("수정 $updates")
        if (deletes > 0) parts.add("삭제 $deletes")
        return parts.joinToString(" · ")
    }

    /** 펼친 InboxStyle 줄들 — 최신순, 최대 7줄(7건 초과 시 6건 + "...외 N건 더 변경됨") */
    private fun inboxLines(logsAsc: List<ActivityLog>): List<String> {
        val desc = logsAsc.sortedByDescending { it.ts }
        val multiActor = desc.map { actorOf(it) }.distinct().size > 1
        val overflow = desc.size > INBOX_MAX_LINES
        val shown = if (overflow) desc.take(INBOX_MAX_LINES - 1) else desc
        val out = ArrayList<String>()
        for (log in shown) out.add(inboxLine(log, multiActor))
        if (overflow) out.add("...외 ${desc.size - (INBOX_MAX_LINES - 1)}건 더 변경됨")
        return out
    }

    private fun inboxLine(log: ActivityLog, showActor: Boolean): String {
        val prefix = if (showActor) "(${actorOf(log)}) " else ""
        return when (log.action) {
            "bulk_import" -> {
                val t = log.title.trim()
                if (t.isEmpty()) prefix + "📥 [가져오기]"
                else prefix + "📥 [가져오기] $t"
            }
            "add" -> prefix + "➕ [추가] " + itemText(log)
            "update" -> {
                val d = log.detail.trim()
                prefix + "✏️ [수정] " + itemText(log) + if (d.isNotEmpty()) " · $d" else ""
            }
            "delete" -> prefix + "🗑️ [삭제] " + itemText(log)
            else -> {
                val d = log.detail.trim()
                prefix + "✏️ [변경] " + itemText(log) + if (d.isNotEmpty()) " · $d" else ""
            }
        }
    }

    /** InboxStyle 줄의 항목 부분: "1/12 근로복지관" */
    private fun itemText(log: ActivityLog): String {
        val d = dateLabel(log)
        val t = log.title.trim()
        return when {
            d.isNotEmpty() && t.isNotEmpty() -> "$d $t"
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
}
