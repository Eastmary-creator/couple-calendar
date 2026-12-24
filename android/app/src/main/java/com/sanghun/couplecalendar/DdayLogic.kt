package com.sanghun.couplecalendar

import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

/**
 * v1.3.3 — D-Day 위젯의 순수 계산·설정 로직 (Android 프레임워크 의존 없음 → kotlinc 단위 테스트 가능).
 *
 * 계산 규칙은 웹 index.html 의 ddayInfo(d, today) 와 똑같이 맞춘다:
 *  - yearly(매년 반복)이면 오늘 연도의 같은 월·일을 대상으로 잡고, 이미 지났으면 내년으로 넘긴다.
 *    years = 대상 연도 - 원래 날짜의 연도 (기념일 "N주년" 표시용).
 *  - diff = ChronoUnit.DAYS.between(today, target) — 웹 diffDays(today, target) 와 동일.
 *  - diff == 0 → D-DAY / 오늘이에요
 *  - diff > 0  → D-{diff} / {diff}일 남음
 *  - diff < 0  → D+{-diff} / {-diff}일 지났어요
 *  ※ "1일부터 시작"(당일을 D+1로 세는 방식)은 쓰지 않는다. 웹도 다음 날 D+1 이다.
 */
data class DdayInfo(
    val diff: Int,
    val target: LocalDate,
    val targetIso: String,
    val years: Int,
    val past: Boolean
)

/** 위젯 1개(appWidgetId)별 설정. SharedPreferences 에 JSON 문자열로 저장한다. */
data class DdayWidgetConfig(
    val ddayId: String = "",
    val theme: String = DdayCalc.THEME_DEFAULT,
    val showDate: Boolean = true,
    val countMode: String = DdayCalc.MODE_DDAY
) {
    fun normalized(): DdayWidgetConfig = copy(
        theme = if (theme in DdayCalc.THEME_KEYS) theme else DdayCalc.THEME_DEFAULT,
        countMode = if (countMode == DdayCalc.MODE_DAYS) DdayCalc.MODE_DAYS else DdayCalc.MODE_DDAY
    )

    fun toJson(): String = JSONObject().apply {
        put("ddayId", ddayId)
        put("theme", normalized().theme)
        put("showDate", showDate)
        put("countMode", normalized().countMode)
    }.toString()

    companion object {
        fun fromJson(raw: String?): DdayWidgetConfig? {
            if (raw.isNullOrBlank()) return null
            return try {
                val o = JSONObject(raw)
                DdayWidgetConfig(
                    ddayId = o.optString("ddayId", ""),
                    theme = o.optString("theme", DdayCalc.THEME_DEFAULT),
                    showDate = o.optBoolean("showDate", true),
                    countMode = o.optString("countMode", DdayCalc.MODE_DDAY)
                ).normalized()
            } catch (_: Exception) {
                null
            }
        }
    }
}

object DdayCalc {
    const val MODE_DDAY = "dday"
    const val MODE_DAYS = "days"

    const val THEME_ROSE = "rose"
    const val THEME_SKY = "sky"
    const val THEME_LAVENDER = "lavender"
    const val THEME_CREAM = "cream"
    const val THEME_DARK = "dark"
    const val THEME_DEFAULT = THEME_ROSE

    val THEME_KEYS = listOf(THEME_ROSE, THEME_SKY, THEME_LAVENDER, THEME_CREAM, THEME_DARK)

    private val WD = arrayOf("월", "화", "수", "목", "금", "토", "일")

    fun parseDate(iso: String): LocalDate? = try {
        LocalDate.parse(iso)
    } catch (_: DateTimeParseException) {
        null
    }

    fun diffDays(a: LocalDate, b: LocalDate): Int = ChronoUnit.DAYS.between(a, b).toInt()

    /**
     * 웹 ddayInfo(d, today) 를 그대로 옮긴 계산.
     * 매년 반복에서 2월 29일처럼 그 해에 없는 날짜는 그 달의 마지막 날로 맞춰 계산한다(웹의 비정상 NaN 방지).
     */
    fun info(d: DdayItem, today: LocalDate): DdayInfo {
        var targetIso = d.date
        var years = 0
        if (d.yearly) {
            val md = d.date.substring(5) // MM-dd
            var ty = today.year
            targetIso = "$ty-$md"
            // 웹은 문자열 비교: target < today 이면 내년으로
            if (targetIso < today.toString()) {
                ty += 1
                targetIso = "$ty-$md"
            }
            years = ty - d.date.substring(0, 4).toInt()
        }
        val target = parseDate(targetIso) ?: clampDate(targetIso, today)
        val diff = diffDays(today, target)
        return DdayInfo(diff = diff, target = target, targetIso = targetIso, years = years, past = diff < 0)
    }

    private fun clampDate(iso: String, fallback: LocalDate): LocalDate {
        try {
            val y = iso.substring(0, 4).toInt()
            val m = iso.substring(5, 7).toInt()
            val day = iso.substring(8, 10).toInt().coerceAtLeast(1)
            val last = YearMonth.of(y, m).lengthOfMonth()
            return LocalDate.of(y, m, day.coerceAtMost(last))
        } catch (_: Exception) {
            return fallback
        }
    }

    /**
     * 위젯에 크게 보여줄 숫자 문자열.
     *  - MODE_DDAY: D-DAY / D-5 / D+146  (웹 라벨과 동일)
     *  - MODE_DAYS: 오늘 / 5일 남음 / 146일
     */
    fun countText(info: DdayInfo, mode: String): String {
        val d = info.diff
        return if (mode == MODE_DAYS) {
            when {
                d == 0 -> "오늘"
                d > 0 -> "${d}일 남음"
                else -> "${-d}일"
            }
        } else {
            when {
                d == 0 -> "D-DAY"
                d > 0 -> "D-$d"
                else -> "D+${-d}"
            }
        }
    }

    /** 웹 htmlDdayCard 의 작은 보조 문구 ("오늘이에요" / "5일 남음" / "3일 지났어요"). */
    fun subText(info: DdayInfo): String = when {
        info.diff == 0 -> "오늘이에요"
        info.diff > 0 -> "${info.diff}일 남음"
        else -> "${-info.diff}일 지났어요"
    }

    /** 설정 목록 미리보기용 한 줄: "사귄날 · D+146". */
    fun previewLine(d: DdayItem, info: DdayInfo, mode: String): String =
        "${d.title} · ${countText(info, mode)}"

    /** 위젯 작은 날짜: "2026.8.1 (토)" + 매년 · N주년. */
    fun metaText(d: DdayItem, info: DdayInfo): String {
        val t = info.target
        val wd = WD[t.dayOfWeek.value - 1]
        val sb = StringBuilder()
        sb.append(t.year).append('.').append(t.monthValue).append('.').append(t.dayOfMonth)
            .append(" (").append(wd).append(')')
        if (d.yearly) {
            sb.append(" · 매년")
            if (info.years > 0) sb.append(" · ").append(info.years).append("주년")
        }
        return sb.toString()
    }

    /** 웹 htmlDdayView 와 같은 정렬: 다가오는 것(diff 오름차순) 먼저, 지난 것은 가까운 순. */
    fun sortForList(ddays: List<DdayItem>, today: LocalDate): List<Pair<DdayItem, DdayInfo>> {
        val rows = ArrayList<Pair<DdayItem, DdayInfo>>(ddays.size)
        for (d in ddays) rows.add(Pair(d, info(d, today)))
        rows.sortWith(Comparator { a, b ->
            val pa = if (a.second.past) 1 else 0
            val pb = if (b.second.past) 1 else 0
            if (pa != pb) return@Comparator pa - pb
            if (pa == 1) return@Comparator b.second.diff - a.second.diff
            a.second.diff - b.second.diff
        })
        return rows
    }

    /** 설정된 ddayId 를 찾고, 없으면(삭제 등) 목록 첫 항목으로 대체한다. */
    fun selectedRow(ddays: List<DdayItem>, ddayId: String, today: LocalDate): Pair<DdayItem, DdayInfo>? {
        val sorted = sortForList(ddays, today)
        return sorted.firstOrNull { it.first.id == ddayId } ?: sorted.firstOrNull()
    }
}
