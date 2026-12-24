package com.sanghun.couplecalendar

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate

/**
 * v1.3.3 — D-Day 위젯 설정 화면.
 * v1.3.4 — '첫날 포함 (1일부터 세기)' 토글 추가: 기본값은 선택한 D-Day 항목의 includeStartDay를 따르고,
 *          사용자가 켜거나 끄면 이 위젯만 true/false로 덮어쓴다(세 상태: null=항목 따라감).
 * 위젯을 처음 홈 화면에 추가할 때 자동으로 열리고, 위젯 안의 작은 톱니바퀴(⚙)로 다시 열 수 있다.
 * 저장된 캐시를 즉시 보여주고, Firestore에서 최신 D-Day 목록을 백그라운드로 한 번 새로고침한다(읽기 전용).
 */
class DdayWidgetConfigActivity : Activity() {

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var existing = false
    private var ddays: List<DdayItem> = emptyList()
    private var selectedId = ""
    private var themeKey = DdayCalc.THEME_DEFAULT
    private var countMode = DdayCalc.MODE_DDAY
    private var showDate = true
    private var includeOverride: Boolean? = null
    private var syncingInclude = false

    private var density = 1f
    private var previewView: ImageView? = null
    private var listBox: LinearLayout? = null
    private var emptyView: TextView? = null
    private var statusView: TextView? = null
    private var modeGroup: RadioGroup? = null
    private var dateCheck: CheckBox? = null
    private var includeCheck: CheckBox? = null
    private val themeChips = LinkedHashMap<String, TextView>()
    private var loading = false

    private val colText = Color.parseColor("#23252E")
    private val colSub = Color.parseColor("#8B8F9B")
    private val colAccent = Color.parseColor("#F45B84")
    private val colRowBg = Color.parseColor("#F7F7FA")
    private val colRowStroke = Color.parseColor("#ECECF2")
    private val colSelBg = Color.parseColor("#FDECF1")

    private fun dp(v: Int): Int = (v * density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        density = resources.displayMetrics.density
        val cfg = Prefs.ddayConfig(this, appWidgetId)
        existing = cfg != null
        val start = cfg ?: DdayWidgetConfig()
        selectedId = start.ddayId
        themeKey = start.theme
        countMode = start.countMode
        showDate = start.showDate
        includeOverride = start.includeStartDay

        setContentView(buildUi())
        updateThemeChips()
        reloadFromCache()
        if (Prefs.isConfigured(this)) {
            refreshFromFirestore(userInitiated = false)
        } else {
            setStatus("Firebase가 연결되지 않아 저장된 D-Day만 보여요")
        }
    }

    // ============================================================
    // UI 구성
    // ============================================================

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.WHITE) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }
        scroll.addView(root, android.widget.FrameLayout.LayoutParams(-1, -2))

        root.addView(TextView(this).apply {
            text = "커플 달력 · D-Day 위젯"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(colText)
        })
        root.addView(TextView(this).apply {
            text = if (existing) "이 위젯에 보여줄 D-Day와 디자인을 바꿔 주세요."
            else "홈 화면에 보여줄 D-Day와 디자인을 골라 주세요."
            textSize = 12.5f
            setTextColor(colSub)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        // 실제 위젯과 같은 비율의 미리보기
        previewView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            contentDescription = "D-Day 위젯 미리보기"
        }
        root.addView(previewView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        // D-Day 항목
        val listHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        listHeader.addView(TextView(this).apply {
            text = "D-Day 항목"
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(colText)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        listHeader.addView(TextView(this).apply {
            text = "↻ 새로고침"
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(colAccent)
            setPadding(dp(8), dp(6), dp(2), dp(6))
            setOnClickListener { refreshFromFirestore(userInitiated = true) }
        })
        root.addView(listHeader, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        root.addView(listBox, LinearLayout.LayoutParams(-1, -2))

        emptyView = TextView(this).apply {
            text = "아직 D-Day가 없어요.\n앱의 D-Day 탭에서 추가한 뒤 ↻ 새로고침을 눌러 주세요."
            textSize = 12.5f
            setTextColor(colSub)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(18), dp(12), dp(18))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(colRowBg)
            }
            visibility = View.GONE
        }
        root.addView(emptyView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        statusView = TextView(this).apply {
            textSize = 11.5f
            setTextColor(colSub)
        }
        root.addView(statusView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        // 배경 테마 5종
        root.addView(sectionTitle("배경 테마"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 5f
        }
        for (p in DdayThemes.ALL) {
            val chip = TextView(this).apply {
                text = p.label
                textSize = 11.5f
                gravity = Gravity.CENTER
                setTextColor(p.title)
                setPadding(dp(2), dp(11), dp(2), dp(11))
                isClickable = true
                setOnClickListener {
                    themeKey = p.key
                    updateThemeChips()
                    refreshPreview()
                }
            }
            themeChips[p.key] = chip
            themeRow.addView(chip, LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            })
        }
        root.addView(themeRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        // 숫자 표시 방식
        root.addView(sectionTitle("숫자 표시"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val rbDday = RadioButton(this).apply {
            id = View.generateViewId()
            text = "D-Day 자동  (D+146 · D-5 · D-DAY)"
            textSize = 13.5f
            setTextColor(colText)
            tag = DdayCalc.MODE_DDAY
        }
        val rbDays = RadioButton(this).apply {
            id = View.generateViewId()
            text = "일수  (146일 · 5일 남음)"
            textSize = 13.5f
            setTextColor(colText)
            tag = DdayCalc.MODE_DAYS
        }
        group.addView(rbDday)
        group.addView(rbDays)
        group.check(if (countMode == DdayCalc.MODE_DAYS) rbDays.id else rbDday.id)
        group.setOnCheckedChangeListener { _, checkedId ->
            val rb = group.findViewById<RadioButton>(checkedId)
            countMode = (rb?.tag as? String) ?: DdayCalc.MODE_DDAY
            renderList()
            refreshPreview()
        }
        modeGroup = group
        root.addView(group, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })

        dateCheck = CheckBox(this).apply {
            text = "날짜도 함께 표시  (2026.8.1 (토))"
            textSize = 13.5f
            setTextColor(colText)
            isChecked = showDate
            setOnCheckedChangeListener { _, checked ->
                showDate = checked
                refreshPreview()
            }
        }
        root.addView(dateCheck, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        includeCheck = CheckBox(this).apply {
            text = "첫날 포함 (1일부터 세기)"
            textSize = 13.5f
            setTextColor(colText)
            isChecked = effectiveInclude()
            setOnCheckedChangeListener { _, checked ->
                if (syncingInclude) return@setOnCheckedChangeListener
                includeOverride = checked
                renderList()
                refreshPreview()
            }
        }
        root.addView(includeCheck, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        root.addView(TextView(this).apply {
            text = "켜면 시작일을 1일로 세어요 · 예: 2026.8.1 시작 → 2026.12.24 D+146"
            textSize = 11.5f
            setTextColor(colSub)
        }, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(8) })

        // 저장 버튼
        val saveBtn = Button(this).apply {
            text = if (existing) "저장하고 적용하기" else "저장하고 위젯 만들기"
            textSize = 15.5f
            setTypeface(typeface, Typeface.BOLD)
            isAllCaps = false
            setTextColor(Color.WHITE)
            stateListAnimator = null
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(colAccent)
            }
            setOnClickListener { saveAndFinish() }
        }
        root.addView(saveBtn, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(18) })

        val cancelBtn = Button(this).apply {
            text = "취소"
            textSize = 13.5f
            isAllCaps = false
            setTextColor(colSub)
            stateListAnimator = null
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.TRANSPARENT)
            }
            setOnClickListener { finish() }
        }
        root.addView(cancelBtn, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(4) })

        root.addView(TextView(this).apply {
            text = "설정은 이 기기에만 저장돼요. D-Day 목록은 Firestore에서 읽기만 해요."
            textSize = 11f
            setTextColor(colSub)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        return scroll
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13.5f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(colText)
    }

    private fun updateThemeChips() {
        for ((key, chip) in themeChips) {
            val p = DdayThemes.byKey(key)
            val gd = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(p.bgTop, p.bgBottom))
            gd.cornerRadius = dp(16).toFloat()
            val selected = key == themeKey
            if (selected) {
                gd.setStroke(dp(2).coerceAtLeast(2), Color.parseColor("#3A3340"))
                chip.setTypeface(chip.typeface, Typeface.BOLD)
            } else {
                gd.setStroke(dp(1).coerceAtLeast(1), 0x22000000)
                chip.setTypeface(chip.typeface, Typeface.NORMAL)
            }
            chip.background = gd
        }
    }

    // ============================================================
    // 목록 · 미리보기 · 동기화
    // ============================================================

    private fun setStatus(msg: String) {
        statusView?.text = msg
    }

    private fun selectedItem(): DdayItem? {
        ddays.firstOrNull { it.id == selectedId }?.let { return it }
        return DdayCalc.sortForList(ddays, LocalDate.now()).firstOrNull()?.first
    }

    /** 이 위젯에 실제로 적용될 '첫날 포함' 값 — 위젯에서 덮어쓴 값이 없으면 항목 기본값. */
    private fun effectiveInclude(): Boolean =
        DdayCalc.effectiveIncludeStartDay(selectedItem(), includeOverride)

    /** 항목 선택이 바뀌면 체크박스 표시만 맞춘다(사용자 조작으로 저장하지 않음). */
    private fun syncIncludeCheck() {
        val cb = includeCheck ?: return
        val v = effectiveInclude()
        if (cb.isChecked != v) {
            syncingInclude = true
            cb.isChecked = v
            syncingInclude = false
        }
    }

    private fun reloadFromCache() {
        ddays = Prefs.ddays(this)
        renderList()
        refreshPreview()
    }

    private fun renderList() {
        val box = listBox ?: return
        box.removeAllViews()
        val today = LocalDate.now()
        val rows = DdayCalc.sortForList(ddays, today)
        if (rows.isEmpty()) {
            emptyView?.visibility = View.VISIBLE
            return
        }
        emptyView?.visibility = View.GONE
        if (selectedId.isBlank() || rows.none { it.first.id == selectedId }) {
            selectedId = rows.first().first.id
        }
        for ((d, info0) in rows) {
            val selected = d.id == selectedId
            val info = if (selected) DdayCalc.info(d, today, includeOverride) else info0
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(11), dp(10), dp(11))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(if (selected) colSelBg else colRowBg)
                    setStroke(dp(if (selected) 2 else 1).coerceAtLeast(1), if (selected) colAccent else colRowStroke)
                }
                isClickable = true
                setOnClickListener {
                    selectedId = d.id
                    renderList()
                    refreshPreview()
                }
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = d.title
                textSize = 14.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(colText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            val meta = DdayCalc.metaText(d, info) + if (d.note.isNotBlank()) " · ${d.note}" else ""
            texts.addView(TextView(this).apply {
                text = "${DdayCalc.countText(info, countMode)} · $meta"
                textSize = 12f
                setTextColor(colSub)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(TextView(this).apply {
                text = if (selected) "●" else "○"
                textSize = 17f
                setTextColor(if (selected) colAccent else Color.parseColor("#C4C6D0"))
                setPadding(dp(10), 0, dp(2), 0)
            })
            box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    private fun refreshPreview() {
        val iv = previewView ?: return
        val today = LocalDate.now()
        syncIncludeCheck()
        val row = DdayCalc.selectedRow(ddays, selectedId, today, includeOverride)
        val cfg = DdayWidgetConfig(selectedId, themeKey, showDate, countMode, includeOverride)
        val availW = resources.displayMetrics.widthPixels - dp(40)
        val wPx = availW.coerceIn(dp(180), dp(420))
        val hPx = (wPx * (DdayWidgetRenderer.DEFAULT_H_DP / DdayWidgetRenderer.DEFAULT_W_DP)).toInt().coerceAtLeast(dp(60))
        iv.setImageBitmap(DdayWidgetRenderer.renderPreviewBitmap(row?.first, today, cfg, wPx, hPx, density))
    }

    private fun refreshFromFirestore(userInitiated: Boolean) {
        if (!Prefs.isConfigured(this)) {
            if (userInitiated) Toast.makeText(this, "Firebase 설정이 없어 새로고침할 수 없어요", Toast.LENGTH_SHORT).show()
            return
        }
        if (loading) return
        loading = true
        setStatus("Firestore에서 최신 D-Day를 불러오는 중…")
        Thread {
            val res = WidgetSync.syncBlocking(applicationContext)
            runOnUiThread {
                loading = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                ddays = Prefs.ddays(this)
                renderList()
                refreshPreview()
                res.fold(
                    {
                        setStatus("최신 목록으로 갱신했어요 · D-Day ${ddays.size}개")
                        if (userInitiated) Toast.makeText(this, "D-Day ${ddays.size}개를 불러왔어요", Toast.LENGTH_SHORT).show()
                    },
                    { e ->
                        val msg = e.message ?: "오류"
                        if (msg.contains("이미 동기화")) {
                            setStatus("다른 쪽에서 갱신 중이에요 · 저장된 목록을 보여드려요")
                        } else {
                            setStatus("불러오지 못했어요 — 저장된 목록을 보여드려요 ($msg)")
                        }
                        if (userInitiated) Toast.makeText(this, "새로고침 실패: $msg", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }.start()
    }

    private fun saveAndFinish() {
        val cfg = DdayWidgetConfig(
            ddayId = selectedId,
            theme = themeKey,
            showDate = showDate,
            countMode = countMode,
            includeStartDay = includeOverride
        ).normalized()
        Prefs.setDdayConfig(this, appWidgetId, cfg)
        DdayWidgetRenderer.updateWidget(this, appWidgetId)
        setResult(
            Activity.RESULT_OK,
            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        )
        finish()
    }
}
