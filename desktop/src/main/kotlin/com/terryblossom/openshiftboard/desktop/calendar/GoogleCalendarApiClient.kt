package com.terryblossom.openshiftboard.desktop.calendar

import com.terryblossom.openshiftboard.domain.CalendarEventDraft
import com.terryblossom.openshiftboard.domain.CalendarEventUpdate
import com.terryblossom.openshiftboard.domain.ExistingCalendarEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Google カレンダー API のエラー（メッセージは日本語）。 */
open class CalendarApiException(
    message: String,
    val statusCode: Int? = null,
    val errorCode: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/** HTTP 401。トークンを無効化して再認証を促す。 */
class CalendarApiAuthException(message: String) : CalendarApiException(message, statusCode = 401)

/**
 * カレンダー API のうち、このアプリが必要とする操作だけを定義する。
 * 予定一覧（GET）・追加（POST）・時刻更新（PATCH）・削除（DELETE）を行う。
 */
interface CalendarApiClient {
    fun listEvents(
        calendarId: String,
        accessToken: String,
        timeMin: Instant?,
        timeMax: Instant?,
    ): List<ExistingCalendarEvent>

    fun createEvent(
        calendarId: String,
        accessToken: String,
        draft: CalendarEventDraft,
    ): String

    /** 既存予定の開始・終了時刻だけを更新する。タイトル・場所・説明は変更しない。 */
    fun updateEvent(
        calendarId: String,
        accessToken: String,
        update: CalendarEventUpdate,
    )

    /** 既存予定を削除する。すでに削除済み（HTTP 404 / 410）は成功として扱う。 */
    fun deleteEvent(
        calendarId: String,
        accessToken: String,
        eventId: String,
    )
}

/**
 * JDK 標準 `java.net.http.HttpClient` による Google Calendar API v3 クライアント。
 * GET（予定一覧・ページネーション）・POST（予定追加）・PATCH（時刻更新）・DELETE（予定削除）を送信する。
 */
class HttpGoogleCalendarApiClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .build(),
) : CalendarApiClient {

    override fun listEvents(
        calendarId: String,
        accessToken: String,
        timeMin: Instant?,
        timeMax: Instant?,
    ): List<ExistingCalendarEvent> {
        val result = ArrayList<ExistingCalendarEvent>()
        var pageToken: String? = null
        var page = 0
        do {
            val query = ArrayList<Pair<String, String>>()
            query.add("singleEvents" to "true")
            query.add("maxResults" to MAX_RESULTS)
            if (timeMin != null) query.add("timeMin" to DateTimeFormatter.ISO_INSTANT.format(timeMin))
            if (timeMax != null) query.add("timeMax" to DateTimeFormatter.ISO_INSTANT.format(timeMax))
            if (!pageToken.isNullOrBlank()) query.add("pageToken" to pageToken)
            val request = HttpRequest.newBuilder(URI.create(eventsUrl(calendarId, query)))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .GET()
                .build()
            val response = send(request)
            ensureSuccess(response)
            val body = parseObject(response.body())
                ?: throw CalendarApiException("Google カレンダー API の応答を解釈できませんでした。", response.statusCode())
            val items = (body["items"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
            for (item in items) {
                parseExistingEvent(item)?.let { result.add(it) }
            }
            pageToken = (body["nextPageToken"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            page++
        } while (!pageToken.isNullOrBlank() && page < MAX_PAGES)
        return result
    }

    override fun createEvent(
        calendarId: String,
        accessToken: String,
        draft: CalendarEventDraft,
    ): String {
        val payload = buildJsonObject {
            put("summary", draft.summary)
            if (draft.location.isNotBlank()) put("location", draft.location)
            if (draft.description.isNotBlank()) put("description", draft.description)
            putJsonObject("start") {
                put("dateTime", draft.startDateTime)
                put("timeZone", draft.timeZone)
            }
            putJsonObject("end") {
                put("dateTime", draft.endDateTime)
                put("timeZone", draft.timeZone)
            }
            putJsonObject("extendedProperties") {
                putJsonObject("private") {
                    draft.privateProperties.forEach { (key, value) -> put(key, value) }
                }
            }
        }
        val request = HttpRequest.newBuilder(URI.create(eventsUrl(calendarId, emptyList())))
            .timeout(REQUEST_TIMEOUT)
            .header("Authorization", "Bearer $accessToken")
            .header("Content-Type", "application/json; charset=UTF-8")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), Charsets.UTF_8))
            .build()
        val response = send(request)
        ensureSuccess(response)
        val body = parseObject(response.body())
        return (body?.get("id") as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    override fun updateEvent(
        calendarId: String,
        accessToken: String,
        update: CalendarEventUpdate,
    ) {
        // summary / location / description は送らない（Google 側の既存値をそのまま残す）。
        val payload = buildJsonObject {
            putJsonObject("start") {
                put("dateTime", update.startDateTime)
                put("timeZone", update.timeZone)
            }
            putJsonObject("end") {
                put("dateTime", update.endDateTime)
                put("timeZone", update.timeZone)
            }
            putJsonObject("extendedProperties") {
                putJsonObject("private") {
                    update.privateProperties.forEach { (key, value) -> put(key, value) }
                }
            }
        }
        val request = HttpRequest.newBuilder(URI.create(eventUrl(calendarId, update.eventId)))
            .timeout(REQUEST_TIMEOUT)
            .header("Authorization", "Bearer $accessToken")
            .header("Content-Type", "application/json; charset=UTF-8")
            .header("Accept", "application/json")
            .method("PATCH", HttpRequest.BodyPublishers.ofString(payload.toString(), Charsets.UTF_8))
            .build()
        val response = send(request)
        ensureSuccess(response)
    }

    override fun deleteEvent(
        calendarId: String,
        accessToken: String,
        eventId: String,
    ) {
        val request = HttpRequest.newBuilder(URI.create(eventUrl(calendarId, eventId)))
            .timeout(REQUEST_TIMEOUT)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .DELETE()
            .build()
        val response = send(request)
        val status = response.statusCode()
        // 既に削除済み（404 Not Found / 410 Gone）なら目的は達成済みなので成功として扱う。
        if (status == 404 || status == 410) return
        ensureSuccess(response)
    }

    private fun eventsUrl(calendarId: String, query: List<Pair<String, String>>): String {
        val encodedId = urlEncode(calendarId)
        val base = baseUrl.trimEnd('/')
        val queryString = query.joinToString("&") { (key, value) -> "${urlEncode(key)}=${urlEncode(value)}" }
        val suffix = if (queryString.isEmpty()) "" else "?$queryString"
        return "$base/calendars/$encodedId/events$suffix"
    }

    private fun eventUrl(calendarId: String, eventId: String): String {
        val base = baseUrl.trimEnd('/')
        return "$base/calendars/${urlEncode(calendarId)}/events/${urlEncode(eventId)}"
    }

    private fun send(request: HttpRequest): HttpResponse<String> {
        return try {
            httpClient.send(request, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CalendarApiException("Google カレンダー API との通信が中断されました。")
        } catch (error: IOException) {
            throw CalendarApiException(
                "Google カレンダー API に接続できませんでした: ${error.message ?: error.javaClass.simpleName}",
                cause = error,
            )
        }
    }

    private fun ensureSuccess(response: HttpResponse<String>) {
        val status = response.statusCode()
        if (status in 200..299) return
        val body = parseObject(response.body())
        val errorValue = body?.get("error")
        val errorObject = errorValue as? JsonObject
        val detail = (errorObject?.get("message") as? JsonPrimitive)?.contentOrNull
            ?: (errorValue as? JsonPrimitive)?.contentOrNull
            ?: "詳細は返されませんでした"
        val reason = ((errorObject?.get("errors") as? JsonArray)?.firstOrNull() as? JsonObject)
            ?.get("reason")
            ?.let { (it as? JsonPrimitive)?.contentOrNull }
        when (status) {
            401 -> throw CalendarApiAuthException(
                "Google カレンダー API の認証に失敗しました（HTTP 401）。「Google アカウントで連携」から再認証してください。",
            )
            403 -> throw CalendarApiException(
                "Google カレンダー API へのアクセスが拒否されました（HTTP 403）: $detail。" +
                    "Google Cloud Console で Calendar API が有効か、OAuth 同意画面のテストユーザーに使うアカウントが含まれているか確認してください。",
                statusCode = status,
                errorCode = reason,
            )
            404 -> throw CalendarApiException(
                "カレンダーが見つかりません（HTTP 404）: カレンダー ID を確認してください（$detail）。",
                statusCode = status,
                errorCode = reason,
            )
            429 -> throw CalendarApiException(
                "Google カレンダー API の利用上限に達しました（HTTP 429）: $detail。しばらく待ってから再度お試しください。",
                statusCode = status,
                errorCode = reason,
            )
            else -> throw CalendarApiException(
                "Google カレンダー API でエラーが返されました（HTTP $status）: $detail",
                statusCode = status,
                errorCode = reason,
            )
        }
    }

    private fun parseExistingEvent(obj: JsonObject): ExistingCalendarEvent? {
        val id = (obj["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val summary = (obj["summary"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val status = (obj["status"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val start = obj["start"] as? JsonObject
        val end = obj["end"] as? JsonObject
        val startDateTime = (start?.get("dateTime") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val endDateTime = (end?.get("dateTime") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val startDate = (start?.get("date") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val endDate = (end?.get("date") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val isAllDay = startDateTime == null || endDateTime == null || startDate != null || endDate != null
        val cancelled = status.equals("cancelled", ignoreCase = true)
        val privateProperties = parsePrivateProperties(obj)
        val startInstant = startDateTime?.let { parseGoogleInstant(it) } ?: startDate?.let { parseGoogleDateStartInstant(it) }
        val endInstant = endDateTime?.let { parseGoogleInstant(it) } ?: endDate?.let { parseGoogleDateStartInstant(it) }
        if (startInstant == null || endInstant == null) {
            if (!isAllDay) return null
            return ExistingCalendarEvent(
                id = id,
                summary = summary,
                startInstant = Instant.EPOCH,
                endInstant = Instant.EPOCH,
                isAllDay = true,
                isCancelled = cancelled,
                privateProperties = privateProperties,
            )
        }
        return ExistingCalendarEvent(
            id = id,
            summary = summary,
            startInstant = startInstant,
            endInstant = endInstant,
            isAllDay = isAllDay,
            isCancelled = cancelled,
            privateProperties = privateProperties,
        )
    }

    /** `extendedProperties.private` を Map として読む（文字列以外の値は無視）。 */
    private fun parsePrivateProperties(obj: JsonObject): Map<String, String> {
        val extended = obj["extendedProperties"] as? JsonObject ?: return emptyMap()
        val private = extended["private"] as? JsonObject ?: return emptyMap()
        val result = LinkedHashMap<String, String>()
        for ((key, value) in private) {
            val text = (value as? JsonPrimitive)?.contentOrNull
            if (text != null) result[key] = text
        }
        return result
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://www.googleapis.com/calendar/v3"
        private const val MAX_RESULTS = "2500"
        private const val MAX_PAGES = 100
        private val REQUEST_TIMEOUT: Duration = Duration.ofSeconds(30)
        private val TOKYO: ZoneId = ZoneId.of("Asia/Tokyo")

        private fun urlEncode(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        private fun parseObject(text: String): JsonObject? =
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

        /** `dateTime`（例: `2027-01-10T09:00:00+09:00` / `...Z`）を Instant にする。オフセット省略時は Asia/Tokyo とみなす。 */
        internal fun parseGoogleInstant(text: String): Instant? =
            runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
                ?: runCatching { LocalDateTime.parse(text).atZone(TOKYO).toInstant() }.getOrNull()

        /** 終日予定の `date`（`yyyy-MM-dd`）を、その日の Asia/Tokyo 0:00 とみなす（照合には使わない）。 */
        private fun parseGoogleDateStartInstant(text: String): Instant? =
            runCatching { LocalDate.parse(text).atStartOfDay(TOKYO).toInstant() }.getOrNull()
    }
}
