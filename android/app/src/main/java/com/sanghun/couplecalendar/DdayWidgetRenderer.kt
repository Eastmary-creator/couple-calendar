package com.sanghun.couplecalendar

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.widget.RemoteViews
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** D-Day 위젯 배경 테마 5종 (파스텔 로즈 · 스카이 · 라벤더 · 크림 · 다크). */
data class DdayPalette(
    val key: String,
    val label: String,
    val bgTop: Int,
    val bgBottom: Int,
    val blobs: IntArray,
    val petals: IntArray,
    val petalsAlt: IntArray,
    val leaf: Int,
    val center: Int,
    val title: Int,
    val count: Int,
    val date: Int,
    val gear: Int,
    val border: Int
)

object DdayThemes {
    private fun c(hex: String): Int = Color.parseColor(hex)

    val ROSE = DdayPalette(
        key = DdayCalc.THEME_ROSE, label = "로즈",
        bgTop = c("#FFF3F6"), bgBottom = c("#FFD6E2"),
        blobs = intArrayOf(c("#FFB8CC"), c("#FFE9D2"), c("#C9E8FF")),
        petals = intArrayOf(c("#EE8CA3"), c("#F7B8C6"), c("#FBD9E0")),
        petalsAlt = intArrayOf(c("#7FB6D9"), c("#A9D2EA"), c("#D7ECF7")),
        leaf = c("#A8CDB6"), center = c("#FFF1C9"),
        title = c("#7B3B52"), count = c("#7B3B52"), date = c("#A3697D"),
        gear = c("#B07A8C"), border = 0x22000000
    )

    val SKY = DdayPalette(
        key = DdayCalc.THEME_SKY, label = "스카이",
        bgTop = c("#EAF8FF"), bgBottom = c("#D2F1EA"),
        blobs = intArrayOf(c("#B5E3FF"), c("#CBEFE0"), c("#FFF2CD")),
        petals = intArrayOf(c("#7EC4EC"), c("#B9E2F7"), c("#E4F4FC")),
        petalsAlt = intArrayOf(c("#F3B7A2"), c("#FAD7C7"), c("#FDEFE8")),
        leaf = c("#8FCDB9"), center = c("#FFF4D0"),
        title = c("#1F5670"), count = c("#1F5670"), date = c("#568BA2"),
        gear = c("#6E9EB2"), border = 0x22000000
    )

    val LAVENDER = DdayPalette(
        key = DdayCalc.THEME_LAVENDER, label = "라벤더",
        bgTop = c("#F5EEFF"), bgBottom = c("#E2D5FF"),
        blobs = intArrayOf(c("#D7C2FF"), c("#EDE0FF"), c("#FFE2EE")),
        petals = intArrayOf(c("#AD92EE"), c("#D5C6F8"), c("#ECE4FF")),
        petalsAlt = intArrayOf(c("#F2A6C2"), c("#F9C9DA"), c("#FCE8F0")),
        leaf = c("#B2C2E4"), center = c("#FFF0D6"),
        title = c("#4A397C"), count = c("#4A397C"), date = c("#786AA2"),
        gear = c("#8A7DB0"), border = 0x22000000
    )

    val CREAM = DdayPalette(
        key = DdayCalc.THEME_CREAM, label = "크림",
        bgTop = c("#FFFEFB"), bgBottom = c("#FFF1DE"),
        blobs = intArrayOf(c("#FFE4C2"), c("#FFF2E2"), c("#E4EEFF")),
        petals = intArrayOf(c("#EDBE91"), c("#F8DFC6"), c("#FFF5EA")),
        petalsAlt = intArrayOf(c("#E9B7B0"), c("#F5D6D1"), c("#FBF0EE")),
        leaf = c("#C0D3B0"), center = c("#FFF3D2"),
        title = c("#4B3A2C"), count = c("#4B3A2C"), date = c("#8A7460"),
        gear = c("#A08C78"), border = 0x22000000
    )

    val DARK = DdayPalette(
        key = DdayCalc.THEME_DARK, label = "다크",
        bgTop = c("#2B2F40"), bgBottom = c("#171926"),
        blobs = intArrayOf(c("#3C4260"), c("#4A3F6E"), c("#2D4C5A")),
        petals = intArrayOf(c("#6B5BA0"), c("#8B7AC4"), c("#403A60")),
        petalsAlt = intArrayOf(c("#4E6F9E"), c("#6F93C2"), c("#313E5A")),
        leaf = c("#3C655E"), center = c("#D9C9FF"),
        title = c("#F2F3FA"), count = c("#FFFFFF"), date = c("#A9AEC6"),
        gear = c("#C3C7DC"), border = 0x40FFFFFF
    )

    val ALL: List<DdayPalette> = listOf(ROSE, SKY, LAVENDER, CREAM, DARK)

    fun byKey(key: String?): DdayPalette = ALL.firstOrNull { it.key == key } ?: ROSE
}

/**
 * v1.3.3 — 홈 화면 D-Day 위젯 렌더러. (v1.3.4 — config.includeStartDay 덮어쓰기 반영)
 * 캡처(오른쪽 위 알약형 위젯)처럼 둥근 모서리 파스텔 카드에
 * 수채화 꽃·블롭 장식과 제목 / 큰 일수 / 작은 날짜를 고해상도 Bitmap(ARGB_8888)으로 그린다.
 */
object DdayWidgetRenderer {
    private const val TAG = "CalendarWidget"
    const val DEFAULT_W_DP = 160f
    const val DEFAULT_H_DP = 62f

    // ARGB_8888(4바이트/px) 기준. 작은 위젯은 density 그대로 1:1, 아주 크게 키운 위젯만 면적 상한으로 축소.
    private const val MAX_BITMAP_AREA = 1_000_000f
    private val FALLBACK_BITMAP_AREAS = floatArrayOf(MAX_BITMAP_AREA, 500_000f, 250_000f)

    private const val REQ_OPEN_BASE = 0x70000
    private const val REQ_CONFIG_BASE = 0x60000

    fun updateAll(context: Context) {
        try {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, DdayWidgetProvider::class.java))
            for (id in ids) updateWidget(context, id)
        } catch (t: Throwable) {
            Log.w(TAG, "dday updateAll failed", t)
        }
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
                Log.w(TAG, "dday updateWidget($appWidgetId) failed (cap=$areaCap px)", t)
            }
        }
        Log.w(TAG, "dday updateWidget($appWidgetId) gave up after ${FALLBACK_BITMAP_AREAS.size} attempts", lastError)
    }

    private fun buildViews(
        context: Context, appWidgetId: Int, mgr: AppWidgetManager, maxAreaPx: Float
    ): RemoteViews {
        val density = context.resources.displayMetrics.density
        val options = mgr.getAppWidgetOptions(appWidgetId)
        val wMin = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        val wMax = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
        val hMin = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        val hMax = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
        val landscape = context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        var widthDp = if (landscape) (if (wMax > 0) wMax else wMin) else (if (wMin > 0) wMin else wMax)
        var heightDp = if (landscape) (if (hMin > 0) hMin else hMax) else (if (hMax > 0) hMax else hMin)
        if (widthDp <= 0) widthDp = DEFAULT_W_DP.toInt()
        if (heightDp <= 0) heightDp = DEFAULT_H_DP.toInt()
        widthDp = widthDp.coerceIn(80, 1200)
        heightDp = heightDp.coerceIn(40, 800)

        val scale = fitScale(widthDp, heightDp, density, maxAreaPx)
        val wPx = (widthDp * scale).toInt().coerceAtLeast(96)
        val hPx = (heightDp * scale).toInt().coerceAtLeast(72)

        val cfg = Prefs.ddayConfig(context, appWidgetId) ?: DdayWidgetConfig()
        val theme = DdayThemes.byKey(cfg.theme)
        val ddays = Prefs.ddays(context)
        val today = LocalDate.now()
        val row = DdayCalc.selectedRow(ddays, cfg.ddayId, today, cfg.includeStartDay)

        val bitmap = if (row != null) {
            renderCard(row.first, row.second, theme, cfg.showDate, cfg.countMode, wPx, hPx, scale)
        } else {
            val sub = if (!Prefs.isConfigured(context)) "탭해서 앱에서 추가" else "탭해서 D-Day 추가"
            renderEmptyCard(theme, wPx, hPx, scale, "커플 달력 · D-Day", sub)
        }

        val views = RemoteViews(context.packageName, R.layout.widget_dday)
        views.setImageViewBitmap(R.id.dday_widget_image, bitmap)
        views.setTextColor(R.id.dday_widget_gear, withAlpha(theme.gear, 170))
        val openPi = openDdayPendingIntent(context, appWidgetId)
        views.setOnClickPendingIntent(R.id.dday_widget_root, openPi)
        views.setOnClickPendingIntent(R.id.dday_widget_image, openPi)
        views.setOnClickPendingIntent(R.id.dday_widget_gear, configPendingIntent(context, appWidgetId))
        return views
    }

    private fun fitScale(widthDp: Int, heightDp: Int, density: Float, maxAreaPx: Float): Float {
        var s = density
        val area = widthDp.toFloat() * heightDp.toFloat() * s * s
        if (area > maxAreaPx) s *= sqrt(maxAreaPx / area)
        return s
    }

    fun openDdayPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = "couplecal://open/dday"
            data = Uri.parse("couplecal://open/dday")
            putExtra(MainActivity.EXTRA_OPEN_WHAT, "dday")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            REQ_OPEN_BASE + appWidgetId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun configPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
        val intent = Intent(context, DdayWidgetConfigActivity::class.java).apply {
            action = "com.sanghun.couplecalendar.action.CONFIGURE_DDAY"
            data = Uri.parse("couplecal://ddaywidget/$appWidgetId/configure")
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            context,
            REQ_CONFIG_BASE + appWidgetId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 설정 화면 미리보기용 — 주어진 크기(px)·배율(density)로 실제 위젯과 같은 비트맵을 그린다. */
    fun renderPreviewBitmap(
        dday: DdayItem?, today: LocalDate, config: DdayWidgetConfig,
        wPx: Int, hPx: Int, scale: Float
    ): Bitmap {
        val theme = DdayThemes.byKey(config.theme)
        if (dday == null) {
            return renderEmptyCard(theme, wPx, hPx, scale, "커플 달력 · D-Day", "D-Day를 추가해 주세요")
        }
        val info = DdayCalc.info(dday, today, config.includeStartDay)
        return renderCard(dday, info, theme, config.showDate, config.countMode, wPx, hPx, scale)
    }

    fun renderCard(
        dday: DdayItem, info: DdayInfo, theme: DdayPalette,
        showDate: Boolean, countMode: String, w: Int, h: Int, scale: Float
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        drawCardBackground(c, w.toFloat(), h.toFloat(), scale, theme)
        drawContent(c, w.toFloat(), h.toFloat(), scale, theme, dday, info, showDate, countMode)
        return bmp
    }

    fun renderEmptyCard(
        theme: DdayPalette, w: Int, h: Int, scale: Float, title: String, sub: String
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val wf = w.toFloat()
        val hf = h.toFloat()
        drawCardBackground(c, wf, hf, scale, theme)

        val padL = max(12f * scale, wf * 0.065f).coerceAtMost(wf * 0.13f)
        val maxTextW = (wf - padL - wf * 0.30f - 8f * scale).coerceAtLeast(wf * 0.4f)
        val tp = makeTextPaint(Typeface.create("sans-serif-medium", Typeface.NORMAL), theme.title)
        val sp = makeTextPaint(Typeface.create("sans-serif", Typeface.NORMAL), theme.date)
        fitPaintToWidth(tp, title, (hf * 0.20f).coerceIn(10.5f * scale, 15.5f * scale), 8.5f * scale, maxTextW)
        fitPaintToWidth(sp, sub, (hf * 0.175f).coerceIn(8.5f * scale, 12.5f * scale), 7f * scale, maxTextW)
        val gap = hf * 0.03f
        val total = (tp.descent() - tp.ascent()) + gap + (sp.descent() - sp.ascent())
        var y = (hf - total) / 2f
        drawEllipsized(c, title, tp, padL, y - tp.ascent(), maxTextW)
        y += (tp.descent() - tp.ascent()) + gap
        drawEllipsized(c, sub, sp, padL, y - sp.ascent(), maxTextW)
        return bmp
    }

    // ============================================================
    // 그리기 — 배경 · 수채화 장식
    // ============================================================

    private fun drawCardBackground(c: Canvas, w: Float, h: Float, scale: Float, theme: DdayPalette) {
        val radius = min(h / 2f, 34f * scale)
        val card = RectF(0f, 0f, w, h)
        val path = Path().apply { addRoundRect(card, radius, radius, Path.Direction.CW) }
        c.save()
        c.clipPath(path)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = LinearGradient(0f, 0f, w, h, theme.bgTop, theme.bgBottom, Shader.TileMode.CLAMP)
        }
        c.drawRect(card, bg)
        drawWatercolor(c, w, h, scale, theme)
        c.restore()

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, 0.9f * scale)
            color = theme.border
        }
        c.drawRoundRect(card, radius, radius, border)
    }

    private fun drawWatercolor(c: Canvas, w: Float, h: Float, scale: Float, t: DdayPalette) {
        val u = h
        // 부드러운 원형 블롭 (오른쪽 꽃밭 뒤 + 왼쪽 은은한 빛)
        blob(c, w * 0.86f, h * 0.22f, u * 0.80f, t.blobs[0], 175)
        blob(c, w * 0.99f, h * 0.80f, u * 0.70f, t.blobs[1], 150)
        blob(c, w * 0.68f, h * 0.95f, u * 0.48f, t.blobs[2], 120)
        blob(c, w * 0.60f, h * 0.05f, u * 0.34f, t.blobs[1], 75)
        blob(c, w * 0.06f, h * 0.08f, u * 0.40f, t.blobs[0], 38)
        blob(c, w * 0.10f, h * 0.98f, u * 0.42f, t.blobs[2], 40)

        // 잎
        leaf(c, w * 0.79f, h * 0.56f, u * 0.34f, -38f, t.leaf, 105)
        leaf(c, w * 0.93f, h * 0.40f, u * 0.27f, 52f, t.leaf, 95)
        leaf(c, w * 0.69f, h * 0.84f, u * 0.25f, -72f, t.leaf, 85)
        leaf(c, w * 0.97f, h * 0.94f, u * 0.22f, 22f, t.leaf, 80)

        // 수채화 장미 느낌 꽃 3송이
        rose(c, w * 0.85f, h * 0.30f, u * 0.34f, t.petals, t.center)
        rose(c, w * 0.97f, h * 0.58f, u * 0.26f, t.petalsAlt, t.center)
        rose(c, w * 0.71f, h * 0.80f, u * 0.19f, t.petalsAlt, t.center)

        // 작은 물방울/보케
        dot(c, w * 0.64f, h * 0.30f, max(1.1f * scale, u * 0.012f), withAlpha(0xFFFFFFFF.toInt(), 130))
        dot(c, w * 0.75f, h * 0.12f, max(0.9f * scale, u * 0.009f), withAlpha(0xFFFFFFFF.toInt(), 110))
        dot(c, w * 0.98f, h * 0.42f, max(1.0f * scale, u * 0.011f), withAlpha(0xFFFFFFFF.toInt(), 90))
    }

    private fun blob(c: Canvas, cx: Float, cy: Float, r: Float, color: Int, alpha: Int) {
        if (r <= 0f) return
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(
                cx, cy, r,
                intArrayOf(withAlpha(color, alpha), withAlpha(color, alpha * 3 / 5), withAlpha(color, 0)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawCircle(cx, cy, r, p)
    }

    private fun leaf(c: Canvas, cx: Float, cy: Float, len: Float, angleDeg: Float, color: Int, alpha: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(
                cx, cy, len,
                intArrayOf(withAlpha(color, alpha), withAlpha(color, alpha / 2), withAlpha(color, 0)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.save()
        c.rotate(angleDeg, cx, cy)
        c.drawOval(RectF(cx - len, cy - len * 0.34f, cx + len, cy + len * 0.34f), p)
        c.restore()
    }

    private fun rose(c: Canvas, cx: Float, cy: Float, r: Float, petals: IntArray, center: Int) {
        if (r <= 0f) return
        val glow = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
            shader = RadialGradient(
                cx, cy, r * 1.25f,
                intArrayOf(withAlpha(petals[1], 170), withAlpha(petals[1], 0)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawCircle(cx, cy, r * 1.25f, glow)

        val pp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        for (ring in 0..1) {
            val n = if (ring == 0) 7 else 5
            val rr = if (ring == 0) r else r * 0.58f
            for (i in 0 until n) {
                val col = petals[(i + ring) % petals.size]
                pp.shader = RadialGradient(
                    cx, cy - rr * 0.55f, rr * 1.05f,
                    intArrayOf(withAlpha(col, 232), withAlpha(col, 120), withAlpha(col, 20)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.save()
                c.rotate(i * 360f / n + ring * 22f, cx, cy)
                c.drawOval(RectF(cx - rr * 0.46f, cy - rr * 1.08f, cx + rr * 0.46f, cy - rr * 0.12f), pp)
                c.restore()
            }
        }
        val cp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { color = withAlpha(center, 190) }
        c.drawCircle(cx, cy, r * 0.20f, cp)
        val hl = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(0xFFFFFFFF.toInt(), 105) }
        c.drawCircle(cx - r * 0.10f, cy - r * 0.12f, r * 0.11f, hl)
    }

    private fun dot(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { this.color = color }
        c.drawCircle(cx, cy, r, p)
    }

    // ============================================================
    // 그리기 — 텍스트 (제목 · 큰 일수 · 작은 날짜)
    // ============================================================

    private fun drawContent(
        c: Canvas, w: Float, h: Float, scale: Float, theme: DdayPalette,
        dday: DdayItem, info: DdayInfo, showDate: Boolean, countMode: String
    ) {
        val padL = max(12f * scale, w * 0.065f).coerceAtMost(w * 0.13f)
        val aspect = if (h > 0f) w / h else 2f
        val artFrac = when {
            aspect >= 1.5f -> 0.34f
            aspect >= 1.1f -> 0.28f
            else -> 0.24f
        }
        val maxTextW = (w - padL - w * artFrac - 8f * scale).coerceAtLeast(w * 0.4f)

        val titleText = dday.title
        val countText = DdayCalc.countText(info, countMode)
        val dateText = DdayCalc.metaText(dday, info)

        val titlePaint = makeTextPaint(Typeface.create("sans-serif-medium", Typeface.NORMAL), theme.title)
        val countPaint = makeTextPaint(Typeface.create("sans-serif", Typeface.BOLD), theme.count)
        val datePaint = makeTextPaint(Typeface.create("sans-serif", Typeface.NORMAL), theme.date)

        val titlePx = (h * (if (showDate) 0.20f else 0.22f)).coerceIn(10.5f * scale, 15.5f * scale)
        val countPx = (h * (if (showDate) 0.34f else 0.42f)).coerceIn(15f * scale, 36f * scale)
        val datePx = (h * 0.125f).coerceIn(7.2f * scale, 11.5f * scale)

        fitPaintToWidth(titlePaint, titleText, titlePx, 8.5f * scale, maxTextW)
        fitPaintToWidth(countPaint, countText, countPx, 13f * scale, maxTextW)
        if (showDate) fitPaintToWidth(datePaint, dateText, datePx, 6.2f * scale, maxTextW)

        val gap1 = h * 0.012f
        val gap2 = h * 0.008f
        var hTitle = titlePaint.descent() - titlePaint.ascent()
        var hCount = countPaint.descent() - countPaint.ascent()
        var hDate = if (showDate) datePaint.descent() - datePaint.ascent() else 0f
        var total = hTitle + gap1 + hCount + (if (showDate) gap2 + hDate else 0f)

        val maxTotal = h * 0.84f
        if (total > maxTotal && total > 0f) {
            val k = maxTotal / total
            titlePaint.textSize *= k
            countPaint.textSize *= k
            datePaint.textSize *= k
            hTitle = titlePaint.descent() - titlePaint.ascent()
            hCount = countPaint.descent() - countPaint.ascent()
            hDate = if (showDate) datePaint.descent() - datePaint.ascent() else 0f
            total = hTitle + gap1 + hCount + (if (showDate) gap2 + hDate else 0f)
        }

        var y = (h - total) / 2f
        drawEllipsized(c, titleText, titlePaint, padL, y - titlePaint.ascent(), maxTextW)
        y += hTitle + gap1
        drawEllipsized(c, countText, countPaint, padL, y - countPaint.ascent(), maxTextW)
        y += hCount
        if (showDate) {
            y += gap2
            drawEllipsized(c, dateText, datePaint, padL, y - datePaint.ascent(), maxTextW)
        }
    }

    private fun makeTextPaint(tf: Typeface, color: Int): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = tf
        this.color = color
        isSubpixelText = true
        isLinearText = true
        isFilterBitmap = false
        hinting = Paint.HINTING_ON
    }

    private fun fitPaintToWidth(tp: TextPaint, text: String, sizePx: Float, minPx: Float, maxW: Float) {
        tp.textSize = sizePx
        val measured = tp.measureText(text)
        if (measured > maxW && measured > 0f) {
            tp.textSize = max(minPx, sizePx * maxW / measured)
        }
    }

    private fun drawEllipsized(c: Canvas, text: String, tp: TextPaint, x: Float, baseline: Float, maxW: Float) {
        val label = if (tp.measureText(text) > maxW) {
            TextUtils.ellipsize(text, tp, maxW, TextUtils.TruncateAt.END).toString()
        } else {
            text
        }
        c.drawText(label, x, baseline, tp)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}
