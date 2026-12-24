package com.sanghun.couplecalendar

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.widget.RemoteViews
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

private data class Palette(
    val bg: Int,
    val text: Int,
    val subText: Int,
    val grid: Int,
    val outMonthBg: Int,
    val todayBg: Int,
    val todayText: Int,
    val sunday: Int,
    val saturday: Int,
    val headerText: Int,
    val headerBtn: Int,
    val titleAccent: Int
)

private data class WeekBar(
    val ev: CalEvent,
    val c1: Int,
    val c2: Int,
    val lane: Int,
    val contL: Boolean,
    val contR: Boolean
)

private data class WeekLayout(
    val bars: List<WeekBar>,
    val totalLanes: Int,
    val hidden: IntArray
)

private data class Placed(
    val ev: CalEvent,
    val c1: Int,
    val c2: Int,
    val lane: Int
)

/**
 * 홈 화면 위젯 렌더러.
 * 달력 본체는 Canvas로 고해상도 Bitmap을 그려 ImageView에 넣고,
 * 상단 헤더(월 이동/새로고침/추가/설정)는 RemoteViews 네이티브 뷰로 클릭을 받는다.
 */
object WidgetRenderer {
    private const val TAG = "CalendarWidget"
    private const val HEADER_DP = 32f
    private const val PAD_X_DP = 6f
    private const val PAD_Y_DP = 4f

    // 픽셀 상한: RGB_565(2바이트/px)로 약 1,180×1,180(≈2.8MB)까지 — 폴드 큰 위젯에서도 1:1 네이티브 해상도.
    // Binder/RemoteViews 한도 초과·OOM이 나면 아래 배율로 단계적으로 폴백한다.
    private const val MAX_BITMAP_AREA = 1_400_000f
    private val FALLBACK_BITMAP_AREAS = floatArrayOf(MAX_BITMAP_AREA, 900_000f, 450_000f)

    // 글자 가독성(dp)
    private const val WEEKDAY_TEXT_DP = 11f
    private const val WEEKDAY_HEIGHT_DP = 17f
    private const val MIN_LANE_DP = 10f
    private const val MAX_LANE_DP = 16f
    private const val BAR_TEXT_MAX_DP = 10.8f
    private const val BAR_TEXT_MIN_DP = 6.2f
    private const val DAY_TEXT_MAX_DP = 13f

    private val LIGHT = Palette(
        bg = Color.parseColor("#FFFFFF"),
        text = Color.parseColor("#23252E"),
        subText = Color.parseColor("#8B8F9B"),
        grid = Color.parseColor("#ECEAF1"),
        outMonthBg = Color.parseColor("#F7F6FA"),
        todayBg = Color.parseColor("#F45B84"),
        todayText = Color.parseColor("#FFFFFF"),
        sunday = Color.parseColor("#E5484D"),
        saturday = Color.parseColor("#3B82F6"),
        headerText = Color.parseColor("#23252E"),
        headerBtn = Color.parseColor("#5B5F6C"),
        titleAccent = Color.parseColor("#F45B84")
    )

    private val DARK = Palette(
        bg = Color.parseColor("#17171D"),
        text = Color.parseColor("#F2F2F6"),
        subText = Color.parseColor("#9A9AA8"),
        grid = Color.parseColor("#2A2A34"),
        outMonthBg = Color.parseColor("#1F1F27"),
        todayBg = Color.parseColor("#F45B84"),
        todayText = Color.parseColor("#FFFFFF"),
        sunday = Color.parseColor("#FF6B70"),
        saturday = Color.parseColor("#6FA8FF"),
        headerText = Color.parseColor("#F2F2F6"),
        headerBtn = Color.parseColor("#C7C7D2"),
        titleAccent = Color.parseColor("#FF7BA0")
    )

    /** 4색 규칙: work 딥스카이블루 / personal 소프트바이올렛 / love 프렌치로즈 / friend 에메랄드그린 */
    private val CAT_COLORS = mapOf(
        "work" to Color.parseColor("#18A0FB"),
        "personal" to Color.parseColor("#9B7DF7"),
        "love" to Color.parseColor("#F45B84"),
        "friend" to Color.parseColor("#1BC47D")
    )
    private val DEFAULT_CAT_COLOR = Color.parseColor("#9B7DF7")

    fun updateAll(context: Context) {
        try {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, CalendarWidgetProvider::class.java))
            for (id in ids) updateWidget(context, id)
        } catch (t: Throwable) {
            Log.w(TAG, "updateAll failed", t)
        }
        // v1.3.3 — 월간 달력 위젯이 갱신될 때 홈 화면의 모든 D-Day 위젯도 함께 갱신
        DdayWidgetRenderer.updateAll(context)
    }

    fun updateWidget(context: Context, appWidgetId: Int) {
        var lastError: Throwable? = null
        for (areaCap in FALLBACK_BITMAP_AREAS) {
            try {
                val mgr = AppWidgetManager.getInstance(context)
                val views = buildViews(context, appWidgetId, mgr, areaCap)
                mgr.updateAppWidget(appWidgetId, views)
                return
            } catch (t: Throwable) {
                lastError = t
                Log.w(TAG, "updateWidget($appWidgetId) failed (cap=$areaCap px)", t)
            }
        }
        Log.w(TAG, "updateWidget($appWidgetId) gave up after ${FALLBACK_BITMAP_AREAS.size} attempts", lastError)
    }

    private fun resolveDark(context: Context): Boolean {
        return when (Prefs.theme(context)) {
            "dark" -> true
            "light" -> false
            else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
    }

    private fun buildViews(
        context: Context, appWidgetId: Int, mgr: AppWidgetManager, maxAreaPx: Float
    ): RemoteViews {
        val dark = resolveDark(context)
        val pal = if (dark) DARK else LIGHT
        val density = context.resources.displayMetrics.density

        val options = mgr.getAppWidgetOptions(appWidgetId)
        val wMin = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        val wMax = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
        val hMin = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        val hMax = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        var widthDp = if (landscape) (if (wMax > 0) wMax else wMin) else (if (wMin > 0) wMin else wMax)
        var heightDp = if (landscape) (if (hMin > 0) hMin else hMax) else (if (hMax > 0) hMax else hMin)
        if (widthDp <= 0) widthDp = 250
        if (heightDp <= 0) heightDp = 230
        widthDp = widthDp.coerceIn(120, 1200)
        heightDp = heightDp.coerceIn(90, 1200)

        val offset = Prefs.offset(context, appWidgetId)
        val ym = YearMonth.now().plusMonths(offset.toLong())
        val today = LocalDate.now()
        val events = Prefs.events(context)
        val maxLanes = Prefs.maxLanes(context)
        val configured = Prefs.isConfigured(context)

        val imgWdp = (widthDp - PAD_X_DP * 2).coerceAtLeast(100f)
        val imgHdp = (heightDp - PAD_Y_DP * 2 - HEADER_DP).coerceAtLeast(60f)
        var scale = density
        val areaPx = imgWdp * imgHdp * scale * scale
        if (areaPx > maxAreaPx) scale *= sqrt(maxAreaPx / areaPx)
        val wPx = (imgWdp * scale).toInt().coerceAtLeast(140)
        val hPx = (imgHdp * scale).toInt().coerceAtLeast(90)

        val hint = if (!configured && events.isEmpty()) "⋮ 를 눌러 위젯 설정" else null
        val bitmap = renderBitmap(ym, today, events, maxLanes, wPx, hPx, scale, pal, hint)

        val views = RemoteViews(context.packageName, R.layout.widget_calendar)
        views.setInt(
            R.id.widget_root, "setBackgroundResource",
            if (dark) R.drawable.widget_bg_dark else R.drawable.widget_bg_light
        )
        views.setTextColor(R.id.btn_prev, pal.headerBtn)
        views.setTextColor(R.id.btn_next, pal.headerBtn)
        views.setTextColor(R.id.btn_refresh, pal.headerBtn)
        views.setTextColor(R.id.btn_settings, pal.headerBtn)
        views.setTextViewText(R.id.widget_title, "${ym.year}년 ${ym.monthValue}월")
        views.setTextColor(R.id.widget_title, if (offset == 0) pal.headerText else pal.titleAccent)
        views.setImageViewBitmap(R.id.widget_body, bitmap)

        views.setOnClickPendingIntent(
            R.id.btn_prev,
            CalendarWidgetProvider.broadcastPendingIntent(context, appWidgetId, CalendarWidgetProvider.ACTION_PREV, 1)
        )
        views.setOnClickPendingIntent(
            R.id.btn_next,
            CalendarWidgetProvider.broadcastPendingIntent(context, appWidgetId, CalendarWidgetProvider.ACTION_NEXT, 2)
        )
        views.setOnClickPendingIntent(
            R.id.widget_title,
            CalendarWidgetProvider.broadcastPendingIntent(context, appWidgetId, CalendarWidgetProvider.ACTION_TODAY, 3)
        )
        views.setOnClickPendingIntent(
            R.id.btn_refresh,
            CalendarWidgetProvider.broadcastPendingIntent(context, appWidgetId, CalendarWidgetProvider.ACTION_REFRESH, 4)
        )
        views.setOnClickPendingIntent(
            R.id.btn_add,
            CalendarWidgetProvider.activityPendingIntent(context, appWidgetId, "add", 5)
        )
        views.setOnClickPendingIntent(
            R.id.btn_settings,
            CalendarWidgetProvider.activityPendingIntent(context, appWidgetId, "settings", 6)
        )
        views.setOnClickPendingIntent(
            R.id.widget_body,
            CalendarWidgetProvider.activityPendingIntent(context, appWidgetId, "open", 7)
        )
        return views
    }

    private fun renderBitmap(
        ym: YearMonth,
        today: LocalDate,
        events: List<CalEvent>,
        maxLanesSetting: Int,
        w: Int,
        h: Int,
        scale: Float,
        pal: Palette,
        hint: String?
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val c = Canvas(bmp)
        c.drawColor(pal.bg)
        val wf = w.toFloat()
        val hf = h.toFloat()

        // 요일 헤더
        val weekdays = arrayOf("일", "월", "화", "수", "목", "금", "토")
        val wdPaint = textPaint().apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = WEEKDAY_TEXT_DP * scale
        }
        val wdH = min(WEEKDAY_HEIGHT_DP * scale, h * 0.11f)
        val colW = wf / 7f
        val wdBaseline = wdH * 0.5f - (wdPaint.ascent() + wdPaint.descent()) / 2f
        for (i in 0 until 7) {
            wdPaint.color = when (i) {
                0 -> pal.sunday
                6 -> pal.saturday
                else -> pal.subText
            }
            c.drawText(weekdays[i], colW * i + colW / 2f, wdBaseline, wdPaint)
        }

        val weeks = monthWeeks(ym)
        val rows = weeks.size
        val rowH = (hf - wdH) / rows.toFloat()

        val gridPaint = Paint().apply {
            color = pal.grid
            strokeWidth = maxOf(1f, 0.6f * scale)
        }
        val cellFill = Paint().apply { color = pal.outMonthBg }
        val todayCircle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.todayBg
            isFilterBitmap = false
        }
        val dayPaint = textPaint().apply { textAlign = Paint.Align.CENTER }
        val dayBold = Typeface.DEFAULT_BOLD
        val dayMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isFilterBitmap = false
        }
        val barTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            isSubpixelText = true
            isLinearText = true
            isFilterBitmap = false
            hinting = Paint.HINTING_ON
        }
        val hiddenPaint = textPaint().apply {
            color = pal.subText
            textAlign = Paint.Align.RIGHT
            typeface = dayMedium
        }

        // 이번 달이 아닌 칸 배경
        for (r in 0 until rows) {
            val rowTop = wdH + r * rowH
            for (col in 0 until 7) {
                val d = weeks[r][col]
                if (d.year != ym.year || d.monthValue != ym.monthValue) {
                    c.drawRect(col * colW, rowTop, (col + 1) * colW, rowTop + rowH, cellFill)
                }
            }
        }

        // 격자선
        for (col in 1..6) {
            val x = col * colW
            c.drawLine(x, wdH, x, hf, gridPaint)
        }
        for (r in 0..rows) {
            val y = wdH + r * rowH
            c.drawLine(0f, y, wf, y, gridPaint)
        }

        val minLaneH = MIN_LANE_DP * scale
        val maxLaneH = MAX_LANE_DP * scale
        val gapX = 1.6f * scale

        for (r in 0 until rows) {
            val week = weeks[r]
            val rowTop = wdH + r * rowH
            val ws = week[0]
            val we = week[6]

            val dayNumH = (rowH * 0.27f).coerceIn(13f * scale, 17f * scale).coerceAtMost(rowH * 0.42f)

            // 레인 높이·개수 계산: 그 주에 실제로 쓰는 레인 수에 맞춰 바를 크게·균형 있게
            val prelim = layoutWeek(ws, we, week, events, 99)
            val availFull = (rowH - dayNumH).coerceAtLeast(0f)
            val fitNoExtra = floor(availFull / minLaneH).toInt()
            val capNoExtra = min(fitNoExtra, maxLanesSetting)
            val willHide = prelim.totalLanes > capNoExtra
            val extraH = if (willHide) minLaneH * 0.95f else 0f
            val avail = (availFull - extraH).coerceAtLeast(0f)
            val laneCap = min(floor(avail / minLaneH).toInt(), maxLanesSetting).coerceAtLeast(0)
            val visibleLanes = min(prelim.totalLanes, laneCap)
            val laneH = if (visibleLanes > 0) min(avail / visibleLanes, maxLaneH) else 0f
            val layout = layoutWeek(ws, we, week, events, laneCap)

            // 날짜 숫자
            for (col in 0 until 7) {
                val d = week[col]
                val inMonth = d.year == ym.year && d.monthValue == ym.monthValue
                val isToday = d == today
                val cx = col * colW + colW / 2f
                val cy = rowTop + dayNumH / 2f
                val radius = min(dayNumH * 0.46f, colW * 0.26f)
                if (isToday) c.drawCircle(cx, cy, radius, todayCircle)
                dayPaint.textSize = min(min(dayNumH * 0.70f, DAY_TEXT_MAX_DP * scale), colW * 0.44f)
                dayPaint.typeface = when {
                    isToday -> dayBold
                    inMonth -> dayMedium
                    else -> Typeface.DEFAULT
                }
                dayPaint.color = when {
                    isToday -> pal.todayText
                    !inMonth -> withAlpha(
                        when (col) {
                            0 -> pal.sunday
                            6 -> pal.saturday
                            else -> pal.text
                        }, 0.40f
                    )
                    col == 0 -> pal.sunday
                    col == 6 -> pal.saturday
                    else -> pal.text
                }
                val baseY = cy - (dayPaint.ascent() + dayPaint.descent()) / 2f
                c.drawText(d.dayOfMonth.toString(), cx, baseY, dayPaint)
            }

            // 일정 바
            val laneGap = if (laneH > 0f) maxOf(0.8f * scale, laneH * 0.11f) else 0f
            val barH = if (laneH > 0f) laneH - laneGap * 2f else 0f
            if (barH > 2f) {
                val barsTop = rowTop + dayNumH
                barTextPaint.textSize = min(barH * 0.84f, BAR_TEXT_MAX_DP * scale)
                    .coerceAtLeast(BAR_TEXT_MIN_DP * scale)
                barTextPaint.setShadowLayer(0.9f * scale, 0f, 0.45f * scale, 0x70000000)
                for (bar in layout.bars) {
                    if (bar.lane >= laneCap) continue
                    val x1 = if (bar.contL) bar.c1 * colW else bar.c1 * colW + gapX
                    val x2 = if (bar.contR) (bar.c2 + 1) * colW else (bar.c2 + 1) * colW - gapX
                    if (x2 - x1 < 2f) continue
                    val y1 = barsTop + bar.lane * laneH + laneGap
                    val y2 = y1 + barH
                    val color = CAT_COLORS[bar.ev.category] ?: DEFAULT_CAT_COLOR
                    val spanInMonth = (bar.c1..bar.c2).any { ci ->
                        val d = week[ci]
                        d.year == ym.year && d.monthValue == ym.monthValue
                    }
                    barPaint.color = withAlpha(color, if (spanInMonth) 1f else 0.58f)
                    val rad = barH * 0.34f
                    c.drawRoundRect(RectF(x1, y1, x2, y2), rad, rad, barPaint)
                    if (bar.contL) c.drawRect(x1, y1, x1 + rad, y2, barPaint)
                    if (bar.contR) c.drawRect(x2 - rad, y1, x2, y2, barPaint)

                    val pad = 3.4f * scale
                    val maxTextW = (x2 - x1) - pad * 2f
                    if (maxTextW > 7f * scale) {
                        val showTime = !bar.ev.allDay && bar.ev.startTime.isNotBlank() &&
                            bar.ev.start == bar.ev.end && bar.c2 > bar.c1
                        val label = if (showTime) "${bar.ev.startTime} ${bar.ev.title}" else bar.ev.title
                        val ell = TextUtils.ellipsize(label, barTextPaint, maxTextW, TextUtils.TruncateAt.END).toString()
                        val ty = y1 + barH * 0.5f - (barTextPaint.ascent() + barTextPaint.descent()) / 2f
                        c.save()
                        c.clipRect(x1, y1, x2, y2)
                        c.drawText(ell, x1 + pad, ty, barTextPaint)
                        c.restore()
                    }
                }
            }

            // 넘친 일정 "+N"
            if (willHide && extraH > 0f) {
                hiddenPaint.textSize = min(extraH * 0.74f, 9.5f * scale).coerceAtLeast(5.5f * scale)
                for (col in 0 until 7) {
                    val n = layout.hidden[col]
                    if (n > 0) {
                        val tx = (col + 1) * colW - 2.5f * scale
                        val ty = rowTop + rowH - extraH + hiddenPaint.textSize + 0.5f * scale
                        c.drawText("+$n", tx, ty, hiddenPaint)
                    }
                }
            }
        }

        if (hint != null) {
            val hp = textPaint().apply {
                color = pal.subText
                textAlign = Paint.Align.CENTER
                textSize = min(11f * scale, wf / 16f)
            }
            val tw = hp.measureText(hint)
            val baseY = hf - 8f * scale
            val bgp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(pal.bg, 0.93f) }
            c.drawRoundRect(
                RectF(wf / 2f - tw / 2f - 7f * scale, baseY - hp.textSize - 4f * scale,
                    wf / 2f + tw / 2f + 7f * scale, baseY + 5f * scale),
                7f * scale, 7f * scale, bgp
            )
            c.drawText(hint, wf / 2f, baseY, hp)
        }
        return bmp
    }

    /** 선명한 글자용 기본 페인트: 안티앨리어스·서브픽셀·힌팅 켜고 비트맵 필터링은 끈다. */
    private fun textPaint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isSubpixelText = true
        isLinearText = true
        isFilterBitmap = false
        hinting = Paint.HINTING_ON
    }

    private fun parseDate(iso: String): LocalDate? = try {
        LocalDate.parse(iso)
    } catch (_: DateTimeParseException) {
        null
    }

    private fun diffDays(a: LocalDate, b: LocalDate): Int = ChronoUnit.DAYS.between(a, b).toInt()

    /** 일요일 시작 월간 주 배열(4~6주). */
    private fun monthWeeks(ym: YearMonth): List<List<LocalDate>> {
        val first = ym.atDay(1)
        val sundayIdx = first.dayOfWeek.value % 7 // 월=1 ... 토=6, 일=7→0
        val start = first.minusDays(sundayIdx.toLong())
        val dim = ym.lengthOfMonth()
        val cells = ((sundayIdx + dim + 6) / 7) * 7
        val weeks = ArrayList<List<LocalDate>>()
        var d = start
        val last = start.plusDays((cells - 1).toLong())
        while (!d.isAfter(last)) {
            val w = ArrayList<LocalDate>(7)
            for (i in 0 until 7) w.add(d.plusDays(i.toLong()))
            weeks.add(w)
            d = d.plusDays(7)
        }
        return weeks
    }

    /** 웹 앱 layoutWeek과 같은 규칙: 여러 날 일정은 가로 연속 바, 레인 배치·초과분 hidden 집계. */
    private fun layoutWeek(ws: LocalDate, we: LocalDate, week: List<LocalDate>, events: List<CalEvent>, laneCap: Int): WeekLayout {
        val list = ArrayList<CalEvent>()
        for (e in events) {
            val s = parseDate(e.start) ?: continue
            val en = parseDate(e.end) ?: s
            if (en.isBefore(ws) || s.isAfter(we)) continue
            list.add(e)
        }
        list.sortWith(weekComparator())

        val laneEnds = ArrayList<ArrayList<IntArray>>()
        val placed = ArrayList<Placed>()
        for (e in list) {
            val s = parseDate(e.start) ?: continue
            val en = parseDate(e.end) ?: s
            val c1 = diffDays(ws, s).coerceIn(0, 6)
            val c2 = diffDays(ws, en).coerceIn(0, 6)
            var lane = 0
            while (true) {
                val occ = if (lane < laneEnds.size) laneEnds[lane] else null
                if (occ == null) break
                var clash = false
                for (iv in occ) {
                    if (!(c2 < iv[0] || c1 > iv[1])) {
                        clash = true
                        break
                    }
                }
                if (!clash) break
                lane++
            }
            if (lane >= laneEnds.size) laneEnds.add(ArrayList())
            laneEnds[lane].add(intArrayOf(c1, c2))
            placed.add(Placed(e, c1, c2, lane))
        }
        val total = laneEnds.size
        val hidden = IntArray(7)
        val bars = ArrayList<WeekBar>()
        for (p in placed) {
            if (p.lane >= laneCap) {
                for (cc in p.c1..p.c2) hidden[cc]++
            } else {
                val s = parseDate(p.ev.start) ?: continue
                val en = parseDate(p.ev.end) ?: s
                bars.add(WeekBar(p.ev, p.c1, p.c2, p.lane, s.isBefore(ws), en.isAfter(we)))
            }
        }
        return WeekLayout(bars, total, hidden)
    }

    private fun weekComparator(): Comparator<CalEvent> = Comparator { a, b ->
        val sa = parseDate(a.start) ?: return@Comparator 0
        val ea = parseDate(a.end) ?: sa
        val sb = parseDate(b.start) ?: return@Comparator 0
        val eb = parseDate(b.end) ?: sb
        val spanA = diffDays(sa, ea)
        val spanB = diffDays(sb, eb)
        val ga = if (spanA > 0) 0 else if (a.allDay) 1 else 2
        val gb = if (spanB > 0) 0 else if (b.allDay) 1 else 2
        when {
            ga != gb -> return@Comparator ga - gb
            ga == 0 && spanA != spanB -> return@Comparator spanB - spanA
            ga == 0 && sa != sb -> return@Comparator sa.compareTo(sb)
        }
        val ta = if (a.allDay) "" else a.startTime
        val tb = if (b.allDay) "" else b.startTime
        when {
            ta != tb -> return@Comparator ta.compareTo(tb)
            sa != sb -> return@Comparator sa.compareTo(sb)
            else -> a.title.compareTo(b.title)
        }
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }
}
