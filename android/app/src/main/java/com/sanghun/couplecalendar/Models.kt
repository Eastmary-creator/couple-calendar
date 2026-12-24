package com.sanghun.couplecalendar

import org.json.JSONArray
import org.json.JSONObject

data class CalEvent(
    val id: String,
    val title: String,
    val start: String,
    val end: String,
    val allDay: Boolean,
    val startTime: String,
    val endTime: String,
    val category: String,
    val author: String,
    val memo: String
)

/** coupleCalendars/{room}/activity/{logId} — 상대방 변경 알림용 활동 로그 1건 (v1.3.0)
 *  v1.3.2 — detail: 선택 필드(수정 요약, 예: "날짜 1/12→1/13 · 시간 14:00→16:00"). 기존 로그에는 없으므로 기본값 "". */
data class ActivityLog(
    val id: String,
    val ts: Long,
    val kind: String,
    val action: String,
    val title: String,
    val date: String,
    val endDate: String,
    val author: String,
    val actorName: String,
    val actorDeviceId: String,
    val detail: String = ""
)

/** coupleCalendars/{room}/items 에 함께 저장되는 D-Day 항목 (kind == "dday").
 *  웹 앱 normalizeDday() 와 같은 필드: id, title, date(YYYY-MM-DD), yearly, includeStartDay, note, category.
 *  v1.3.4 — includeStartDay: 첫날 포함(시작일을 1일로 세기). 기존 문서에는 없으므로 기본값 false. */
data class DdayItem(
    val id: String,
    val title: String,
    val date: String,
    val yearly: Boolean,
    val note: String,
    val category: String,
    val includeStartDay: Boolean = false
)

object Models {
    private val VALID_CATS = setOf("work", "personal", "love", "friend")
    private val ISO_RE = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    fun isValidIso(s: String): Boolean = ISO_RE.matches(s)

    /** 웹 앱 localStorage(cc_events_v1)의 일정 배열을 읽는다. */
    fun parseLocalEvents(json: String?): List<CalEvent> {
        val out = ArrayList<CalEvent>()
        if (json.isNullOrBlank()) return out
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val e = fromJsonObject(o, o.optString("id", "ev_$i")) ?: continue
                out.add(e)
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun fromJsonObject(o: JSONObject, fallbackId: String): CalEvent? {
        val title = o.optString("title", "")
        val start = o.optString("start", "")
        if (title.isBlank() || !isValidIso(start)) return null
        var end = o.optString("end", "")
        if (!isValidIso(end) || end < start) end = start
        val allDay = o.optBoolean("allDay", false)
        val cat = o.optString("category", "personal").let { if (it in VALID_CATS) it else "personal" }
        val id = o.optString("id", "").ifBlank { fallbackId }
        return CalEvent(
            id = id,
            title = title,
            start = start,
            end = end,
            allDay = allDay,
            startTime = if (allDay) "" else o.optString("startTime", ""),
            endTime = if (allDay) "" else o.optString("endTime", ""),
            category = cat,
            author = o.optString("author", ""),
            memo = o.optString("memo", "")
        )
    }

    /** Firestore REST list 응답(coupleCalendars/{room}/items)에서 kind=event 문서만 읽는다. */
    fun parseFirestoreEvents(response: JSONObject): List<CalEvent> {
        val out = ArrayList<CalEvent>()
        val docs = response.optJSONArray("documents") ?: return out
        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            val fields = doc.optJSONObject("fields") ?: continue
            if (fsStr(fields, "kind") != "event") continue
            val name = doc.optString("name", "")
            val id = name.substringAfterLast('/').ifBlank { "ev_$i" }
            val title = fsStr(fields, "title")
            val start = fsStr(fields, "start")
            if (title.isBlank() || !isValidIso(start)) continue
            var end = fsStr(fields, "end")
            if (!isValidIso(end) || end < start) end = start
            val allDay = fields.optJSONObject("allDay")?.optBoolean("booleanValue", false) ?: false
            val cat = fsStr(fields, "category").let { if (it in VALID_CATS) it else "personal" }
            out.add(
                CalEvent(
                    id = id,
                    title = title,
                    start = start,
                    end = end,
                    allDay = allDay,
                    startTime = if (allDay) "" else fsStr(fields, "startTime"),
                    endTime = if (allDay) "" else fsStr(fields, "endTime"),
                    category = cat,
                    author = fsStr(fields, "author"),
                    memo = fsStr(fields, "memo")
                )
            )
        }
        return out
    }

    private fun fsStr(fields: JSONObject, key: String): String =
        fields.optJSONObject(key)?.optString("stringValue", "") ?: ""

    fun toCacheJson(list: List<CalEvent>): String {
        val arr = JSONArray()
        for (e in list) {
            val o = JSONObject()
            o.put("id", e.id)
            o.put("title", e.title)
            o.put("start", e.start)
            o.put("end", e.end)
            o.put("allDay", e.allDay)
            o.put("startTime", e.startTime)
            o.put("endTime", e.endTime)
            o.put("category", e.category)
            o.put("author", e.author)
            o.put("memo", e.memo)
            arr.put(o)
        }
        return arr.toString()
    }

    // ============================================================
    // v1.3.3 — D-Day 위젯: D-Day 목록 파싱·캐시 (읽기 전용)
    // ============================================================

    private fun normalizeDdayJson(o: JSONObject, fallbackId: String): DdayItem? {
        val title = o.optString("title", "")
        val date = o.optString("date", "")
        if (title.isBlank() || !isValidIso(date)) return null
        val id = o.optString("id", "").ifBlank { fallbackId }
        val yearly = o.optBoolean("yearly", false)
        val inc = o.optBoolean("includeStartDay", false)
        val note = o.optString("note", "")
        val cat = o.optString("category", "love").let { if (it in VALID_CATS) it else "love" }
        return DdayItem(id, title, date, yearly, note, cat, inc)
    }

    /** 웹 앱 localStorage(cc_ddays_v1)의 D-Day 배열을 읽는다. */
    fun parseLocalDdays(json: String?): List<DdayItem> {
        val out = ArrayList<DdayItem>()
        if (json.isNullOrBlank()) return out
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                normalizeDdayJson(o, "dd_$i")?.let { out.add(it) }
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** Firestore REST list 응답(coupleCalendars/{room}/items)에서 kind=dday 문서만 읽는다. */
    fun parseFirestoreDdays(response: JSONObject): List<DdayItem> {
        val out = ArrayList<DdayItem>()
        val docs = response.optJSONArray("documents") ?: return out
        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            val fields = doc.optJSONObject("fields") ?: continue
            if (fsStr(fields, "kind") != "dday") continue
            val name = doc.optString("name", "")
            val id = name.substringAfterLast('/').ifBlank { "dd_$i" }
            val title = fsStr(fields, "title")
            val date = fsStr(fields, "date")
            if (title.isBlank() || !isValidIso(date)) continue
            val yearly = fields.optJSONObject("yearly")?.optBoolean("booleanValue", false) ?: false
            val inc = fields.optJSONObject("includeStartDay")?.optBoolean("booleanValue", false) ?: false
            val note = fsStr(fields, "note")
            val cat = fsStr(fields, "category").let { if (it in VALID_CATS) it else "love" }
            out.add(DdayItem(id, title, date, yearly, note, cat, inc))
        }
        return out
    }

    fun toDdayCacheJson(list: List<DdayItem>): String {
        val arr = JSONArray()
        for (d in list) {
            val o = JSONObject()
            o.put("id", d.id)
            o.put("title", d.title)
            o.put("date", d.date)
            o.put("yearly", d.yearly)
            o.put("includeStartDay", d.includeStartDay)
            o.put("note", d.note)
            o.put("category", d.category)
            arr.put(o)
        }
        return arr.toString()
    }
}
