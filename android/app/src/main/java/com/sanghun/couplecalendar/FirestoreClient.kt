package com.sanghun.couplecalendar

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
        "category", "author", "memo"
    )

    fun fetchEvents(projectId: String, apiKey: String, roomCode: String): Result<List<CalEvent>> {
        val all = ArrayList<CalEvent>()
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
            all.addAll(Models.parseFirestoreEvents(body))
            pageToken = body.optString("nextPageToken", "").ifBlank { null }
            if (pageToken == null) break
            if (System.currentTimeMillis() > deadline) break
            page++
        }
        return Result.success(all)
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
}
