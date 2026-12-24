package com.sanghun.couplecalendar

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException

/**
 * Firestore REST API 읽기 전용 클라이언트.
 * 위젯은 앱의 WebView와 별개로 네트워크에서 바로 최신 일정을 받아온다.
 * (읽기만 하며, 사진(photos) 필드는 field mask로 제외해 응답을 작게 유지한다.)
 */
object FirestoreClient {
    private val FIELDS = listOf(
        "kind", "title", "start", "end", "allDay", "startTime", "endTime",
        "category", "author", "memo",
        // v1.3.3 — D-Day 문서(kind=dday) 필드 (읽기 전용) · v1.3.4 includeStartDay 추가
        "date", "yearly", "includeStartDay", "note"
    )

    /** 한 번의 items 읽기로 일정(kind=event)과 D-Day(kind=dday)를 함께 가져온다. (v1.3.3) */
    data class FetchedItems(val events: List<CalEvent>, val ddays: List<DdayItem>)

    fun fetchEvents(projectId: String, apiKey: String, roomCode: String): Result<List<CalEvent>> =
        fetchItems(projectId, apiKey, roomCode).map { it.events }

    fun fetchItems(projectId: String, apiKey: String, roomCode: String): Result<FetchedItems> {
        val allEvents = ArrayList<CalEvent>()
        val allDdays = ArrayList<DdayItem>()
        var pageToken: String? = null
        var page = 0
        val deadline = System.currentTimeMillis() + 14_000L
        while (page < 10) {
            val url = buildUrl(projectId, apiKey, roomCode, pageToken)
            val (code, body) = try {
                get(url)
            } catch (e: Exception) {
                return Result.failure(IllegalStateException(friendlyNetworkError(e)))
            }
            if (code !in 200..299) {
                return Result.failure(IllegalStateException(friendlyHttpError(code, body)))
            }
            allEvents.addAll(Models.parseFirestoreEvents(body))
            allDdays.addAll(Models.parseFirestoreDdays(body))
            pageToken = body.optString("nextPageToken", "").ifBlank { null }
            if (pageToken == null) break
            if (System.currentTimeMillis() > deadline) break
            page++
        }
        return Result.success(FetchedItems(allEvents, allDdays))
    }

    private fun buildUrl(projectId: String, apiKey: String, roomCode: String, pageToken: String?): String {
        val enc = "UTF-8"
        val sb = StringBuilder()
        sb.append("https://firestore.googleapis.com/v1/projects/")
        sb.append(URLEncoder.encode(projectId, enc))
        sb.append("/databases/(default)/documents/coupleCalendars/")
        sb.append(URLEncoder.encode(roomCode, enc))
        sb.append("/items?pageSize=300")
        for (f in FIELDS) {
            sb.append("&mask.fieldPaths=").append(URLEncoder.encode(f, enc))
        }
        sb.append("&key=").append(URLEncoder.encode(apiKey, enc))
        if (!pageToken.isNullOrBlank()) {
            sb.append("&pageToken=").append(URLEncoder.encode(pageToken, enc))
        }
        return sb.toString()
    }

    private fun get(urlStr: String): Pair<Int, JSONObject> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 8000
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val obj = if (text.isBlank()) JSONObject() else JSONObject(text)
            return Pair(code, obj)
        } finally {
            conn.disconnect()
        }
    }

    private fun friendlyHttpError(code: Int, body: JSONObject): String {
        val msg = body.optJSONObject("error")?.optString("message", "") ?: ""
        val base = when (code) {
            400 -> "요청 오류 — API 키/프로젝트 ID 확인"
            403 -> "Firestore 권한 거부 — 규칙/API 키 확인"
            404 -> "방을 찾을 수 없어요 — 방 코드 확인"
            else -> "Firestore 오류 HTTP $code"
        }
        return if (msg.isNotBlank()) "$base ($msg)" else base
    }

    private fun friendlyNetworkError(e: Exception): String = when (e) {
        is SocketTimeoutException -> "네트워크 시간 초과"
        is UnknownHostException -> "인터넷에 연결할 수 없어요"
        else -> "네트워크 오류: ${e.message ?: e.javaClass.simpleName}"
    }

    // ============================================================
    // v1.3.0 — 상대방 변경 알림: activity 로그 읽기 (읽기 전용)
    // ============================================================

    /**
     * coupleCalendars/{room}/activity 에서 ts > sinceTs 인 로그를 최신순으로 최대 50건 읽는다.
     * 1) runQuery (서버 필터 ts > sinceTs + orderBy ts desc + limit 50) → 읽기 낭비 최소
     * 2) 실패하면 list (orderBy=ts desc, pageSize=50)로 폴백해 로컬에서 ts 필터링
     */
    fun fetchActivity(
        projectId: String, apiKey: String, roomCode: String, sinceTs: Long
    ): Result<List<ActivityLog>> {
        val base = "https://firestore.googleapis.com/v1/projects/" + enc(projectId) +
            "/databases/(default)/documents/coupleCalendars/" + enc(roomCode)

        // 1) runQuery 우선
        try {
            val qUrl = "$base:runQuery?key=" + enc(apiKey)
            val body = JSONObject().apply {
                put("structuredQuery", JSONObject().apply {
                    put("from", JSONArray().put(JSONObject().put("collectionId", "activity")))
                    put("where", JSONObject().put("fieldFilter", JSONObject().apply {
                        put("field", JSONObject().put("fieldPath", "ts"))
                        put("op", "GREATER_THAN")
                        put("value", JSONObject().put("integerValue", sinceTs.toString()))
                    }))
                    put("orderBy", JSONArray().put(JSONObject().apply {
                        put("field", JSONObject().put("fieldPath", "ts"))
                        put("direction", "DESCENDING")
                    }))
                    put("limit", 50)
                })
            }
            val (code, text) = postJson(qUrl, body.toString())
            if (code in 200..299) {
                val arr = JSONArray(text)
                val out = ArrayList<ActivityLog>()
                for (i in 0 until arr.length()) {
                    val row = arr.optJSONObject(i) ?: continue
                    val doc = row.optJSONObject("document") ?: continue
                    val log = parseActivityDoc(doc) ?: continue
                    if (log.ts > sinceTs) out.add(log)
                }
                return Result.success(out.sortedByDescending { it.ts })
            }
        } catch (_: Exception) {
            // 폴백으로 넘어감
        }

        // 2) list 폴백 (orderBy=ts desc, 최신 50건)
        return try {
            val listUrl = "$base/activity?pageSize=50&orderBy=" + enc("ts desc") + "&key=" + enc(apiKey)
            val (code, text) = getText(listUrl)
            if (code !in 200..299) {
                return Result.failure(IllegalStateException(friendlyHttpError(code, if (text.isBlank()) JSONObject() else JSONObject(text))))
            }
            val obj = if (text.isBlank()) JSONObject() else JSONObject(text)
            val docs = obj.optJSONArray("documents") ?: JSONArray()
            val out = ArrayList<ActivityLog>()
            for (i in 0 until docs.length()) {
                val doc = docs.optJSONObject(i) ?: continue
                val log = parseActivityDoc(doc) ?: continue
                if (log.ts > sinceTs) out.add(log)
            }
            Result.success(out.sortedByDescending { it.ts })
        } catch (e: Exception) {
            Result.failure(IllegalStateException(friendlyNetworkError(e)))
        }
    }

    private fun parseActivityDoc(doc: JSONObject): ActivityLog? {
        val fields = doc.optJSONObject("fields") ?: return null
        val name = doc.optString("name", "")
        val id = name.substringAfterLast('/')
        return ActivityLog(
            id = id,
            ts = fsLong(fields, "ts"),
            kind = fsStr(fields, "kind"),
            action = fsStr(fields, "action"),
            title = fsStr(fields, "title"),
            date = fsStr(fields, "date"),
            endDate = fsStr(fields, "endDate"),
            author = fsStr(fields, "author"),
            actorName = fsStr(fields, "actorName"),
            actorDeviceId = fsStr(fields, "actorDeviceId"),
            detail = fsStr(fields, "detail")   // v1.3.2 — 없으면 ""
        )
    }

    private fun fsStr(fields: JSONObject, key: String): String =
        fields.optJSONObject(key)?.optString("stringValue", "") ?: ""

    private fun fsLong(fields: JSONObject, key: String): Long {
        val v = fields.optJSONObject(key) ?: return 0L
        val iv = v.optString("integerValue", "")
        if (iv.isNotBlank()) return iv.toLongOrNull() ?: 0L
        return when (val dv = v.opt("doubleValue")) {
            is Number -> dv.toLong()
            is String -> dv.toDoubleOrNull()?.toLong() ?: 0L
            else -> 0L
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun getText(urlStr: String): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 8000
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return Pair(code, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun postJson(urlStr: String, body: String): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5000
            readTimeout = 8000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return Pair(code, text)
        } finally {
            conn.disconnect()
        }
    }
}
