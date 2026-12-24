package com.sanghun.couplecalendar

import android.content.Context
import android.content.SharedPreferences

/**
 * 기기 로컬(SharedPreferences) 설정·캐시.
 * Firebase 설정/방 코드는 APK나 GitHub 저장소에 들어가지 않고,
 * 사용자가 앱의 위젯 설정에서 입력하거나 웹 앱 설정에서 넘어온 값만 여기 저장된다.
 */
object Prefs {
    private const val NAME = "couple_calendar_prefs"
    private const val K_API = "api_key"
    private const val K_PROJECT = "project_id"
    private const val K_ROOM = "room_code"
    private const val K_CONFIG = "config_json"
    private const val K_THEME = "theme"
    private const val K_MAX_LANES = "max_lanes"
    private const val K_EVENTS = "events_json"
    private const val K_LAST_SYNC = "last_sync_ms"
    private const val K_LAST_ERROR = "last_error"
    private const val K_OFFSET_PREFIX = "offset_"
    // v1.3.0 — 상대방 변경 알림
    private const val K_NOTIFY_ENABLED = "notify_enabled"
    private const val K_MY_AUTHOR = "my_author"
    private const val K_LAST_SEEN_TS = "activity_last_seen_ts"
    private const val K_WEB_DEVICE_ID = "web_device_id"
    private const val K_WEB_MY_AUTHOR = "web_my_author"
    private const val K_NOTIF_PERM_ASKED = "notif_perm_asked"
    // v1.3.3 — D-Day 위젯
    private const val K_DDAYS = "ddays_json"
    private const val K_DDAY_CFG_PREFIX = "dday_cfg_"

    fun sp(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun apiKey(ctx: Context): String = sp(ctx).getString(K_API, "") ?: ""
    fun projectId(ctx: Context): String = sp(ctx).getString(K_PROJECT, "") ?: ""
    fun roomCode(ctx: Context): String = sp(ctx).getString(K_ROOM, "") ?: ""
    fun configJson(ctx: Context): String = sp(ctx).getString(K_CONFIG, "") ?: ""

    fun isConfigured(ctx: Context): Boolean =
        apiKey(ctx).isNotBlank() && projectId(ctx).isNotBlank() && roomCode(ctx).isNotBlank()

    fun setConfig(ctx: Context, configJson: String, apiKey: String, projectId: String, roomCode: String) {
        val changed = this.apiKey(ctx) != apiKey || this.projectId(ctx) != projectId || this.roomCode(ctx) != roomCode
        val ed = sp(ctx).edit()
            .putString(K_CONFIG, configJson)
            .putString(K_API, apiKey)
            .putString(K_PROJECT, projectId)
            .putString(K_ROOM, roomCode)
        // 방을 처음 연결하거나 바꿀 때 과거 활동이 한꺼번에 알림으로 쏟아지지 않도록 기준 시각을 지금으로 리셋
        if (changed || lastSeenTs(ctx) <= 0L) {
            ed.putLong(K_LAST_SEEN_TS, System.currentTimeMillis())
        }
        ed.apply()
    }

    fun clearConfig(ctx: Context) {
        sp(ctx).edit()
            .remove(K_API).remove(K_PROJECT).remove(K_ROOM).remove(K_CONFIG)
            .remove(K_LAST_SEEN_TS)
            .apply()
    }

    fun theme(ctx: Context): String = sp(ctx).getString(K_THEME, "auto") ?: "auto"
    fun setTheme(ctx: Context, t: String) {
        sp(ctx).edit().putString(K_THEME, t).apply()
    }

    fun maxLanes(ctx: Context): Int = sp(ctx).getInt(K_MAX_LANES, 6).coerceIn(2, 12)
    fun setMaxLanes(ctx: Context, n: Int) {
        sp(ctx).edit().putInt(K_MAX_LANES, n.coerceIn(2, 12)).apply()
    }

    fun eventsJson(ctx: Context): String = sp(ctx).getString(K_EVENTS, "[]") ?: "[]"
    fun events(ctx: Context): List<CalEvent> = Models.parseLocalEvents(eventsJson(ctx))
    fun setEventsCache(ctx: Context, json: String) {
        sp(ctx).edit().putString(K_EVENTS, json).apply()
    }

    fun lastSync(ctx: Context): Long = sp(ctx).getLong(K_LAST_SYNC, 0L)
    fun setLastSync(ctx: Context, ms: Long) {
        sp(ctx).edit().putLong(K_LAST_SYNC, ms).apply()
    }

    fun lastError(ctx: Context): String = sp(ctx).getString(K_LAST_ERROR, "") ?: ""
    fun setLastError(ctx: Context, msg: String) {
        sp(ctx).edit().putString(K_LAST_ERROR, msg).apply()
    }

    fun offset(ctx: Context, widgetId: Int): Int = sp(ctx).getInt(K_OFFSET_PREFIX + widgetId, 0)
    fun setOffset(ctx: Context, widgetId: Int, v: Int) {
        sp(ctx).edit().putInt(K_OFFSET_PREFIX + widgetId, v).apply()
    }

    fun removeWidget(ctx: Context, widgetId: Int) {
        sp(ctx).edit().remove(K_OFFSET_PREFIX + widgetId).apply()
    }

    // ---- v1.3.0 상대방 변경 알림 ----
    fun notifyEnabled(ctx: Context): Boolean = sp(ctx).getBoolean(K_NOTIFY_ENABLED, true)
    fun setNotifyEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean(K_NOTIFY_ENABLED, on).apply()
    }

    /** 내 이름: "sanghoon" | "jaehee" | "none"(안 가림) */
    fun myAuthor(ctx: Context): String = sp(ctx).getString(K_MY_AUTHOR, "sanghoon") ?: "sanghoon"
    fun setMyAuthor(ctx: Context, v: String) {
        val norm = when (v) { "jaehee", "none" -> v; else -> "sanghoon" }
        sp(ctx).edit().putString(K_MY_AUTHOR, norm).apply()
    }
    fun myAuthorLabel(ctx: Context): String = when (myAuthor(ctx)) {
        "jaehee" -> "재희"
        "sanghoon" -> "상훈"
        else -> ""
    }

    fun lastSeenTs(ctx: Context): Long = sp(ctx).getLong(K_LAST_SEEN_TS, 0L)
    fun setLastSeenTs(ctx: Context, ms: Long) {
        sp(ctx).edit().putLong(K_LAST_SEEN_TS, ms).apply()
    }

    /** 웹 앱(localStorage cc_device_id_v1)의 이 기기 ID — 내 변경을 거를 때 사용 */
    fun webDeviceId(ctx: Context): String = sp(ctx).getString(K_WEB_DEVICE_ID, "") ?: ""
    fun setWebDeviceId(ctx: Context, id: String) {
        if (id.isNotBlank()) sp(ctx).edit().putString(K_WEB_DEVICE_ID, id).apply()
    }

    /** 웹 설정(cc_prefs_v1.myAuthor)에서 마지막으로 읽은 값 — 웹에서 바뀐 경우에만 네이티브 값을 따라가게 함 */
    fun webMyAuthor(ctx: Context): String = sp(ctx).getString(K_WEB_MY_AUTHOR, "") ?: ""
    fun setWebMyAuthor(ctx: Context, v: String) {
        sp(ctx).edit().putString(K_WEB_MY_AUTHOR, v).apply()
    }

    fun notifPermAsked(ctx: Context): Boolean = sp(ctx).getBoolean(K_NOTIF_PERM_ASKED, false)
    fun setNotifPermAsked(ctx: Context, v: Boolean) {
        sp(ctx).edit().putBoolean(K_NOTIF_PERM_ASKED, v).apply()
    }

    // ==== v1.3.3 — D-Day 목록 캐시 · 위젯(appWidgetId)별 설정 ====
    fun ddaysJson(ctx: Context): String = sp(ctx).getString(K_DDAYS, "[]") ?: "[]"
    fun ddays(ctx: Context): List<DdayItem> = Models.parseLocalDdays(ddaysJson(ctx))
    fun setDdaysCache(ctx: Context, json: String) {
        sp(ctx).edit().putString(K_DDAYS, json).apply()
    }

    fun ddayConfig(ctx: Context, widgetId: Int): DdayWidgetConfig? =
        DdayWidgetConfig.fromJson(sp(ctx).getString(K_DDAY_CFG_PREFIX + widgetId, ""))

    fun setDdayConfig(ctx: Context, widgetId: Int, cfg: DdayWidgetConfig) {
        sp(ctx).edit().putString(K_DDAY_CFG_PREFIX + widgetId, cfg.normalized().toJson()).apply()
    }

    fun removeDdayWidget(ctx: Context, widgetId: Int) {
        sp(ctx).edit().remove(K_DDAY_CFG_PREFIX + widgetId).apply()
    }
}
