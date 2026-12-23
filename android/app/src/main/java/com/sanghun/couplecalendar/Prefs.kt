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

    fun sp(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun apiKey(ctx: Context): String = sp(ctx).getString(K_API, "") ?: ""
    fun projectId(ctx: Context): String = sp(ctx).getString(K_PROJECT, "") ?: ""
    fun roomCode(ctx: Context): String = sp(ctx).getString(K_ROOM, "") ?: ""
    fun configJson(ctx: Context): String = sp(ctx).getString(K_CONFIG, "") ?: ""

    fun isConfigured(ctx: Context): Boolean =
        apiKey(ctx).isNotBlank() && projectId(ctx).isNotBlank() && roomCode(ctx).isNotBlank()

    fun setConfig(ctx: Context, configJson: String, apiKey: String, projectId: String, roomCode: String) {
        sp(ctx).edit()
            .putString(K_CONFIG, configJson)
            .putString(K_API, apiKey)
            .putString(K_PROJECT, projectId)
            .putString(K_ROOM, roomCode)
            .apply()
    }

    fun clearConfig(ctx: Context) {
        sp(ctx).edit().remove(K_API).remove(K_PROJECT).remove(K_ROOM).remove(K_CONFIG).apply()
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
}
