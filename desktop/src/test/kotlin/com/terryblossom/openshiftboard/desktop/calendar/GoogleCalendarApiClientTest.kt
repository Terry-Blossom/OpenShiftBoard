package com.terryblossom.openshiftboard.desktop.calendar

import com.sun.net.httpserver.HttpServer
import com.terryblossom.openshiftboard.domain.CalendarEventDraft
import com.terryblossom.openshiftboard.domain.CalendarEventUpdate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Instant
import java.util.Collections

class GoogleCalendarApiClientTest {
    private data class RecordedRequest(
        val method: String,
        val rawPath: String,
        val rawQuery: String?,
        val authorization: String?,
        val contentType: String?,
        val body: String,
    )

    private data class FakeResponse(val status: Int, val body: String)

    private class FakeServer(
        private val handler: (RecordedRequest) -> FakeResponse,
    ) : Closeable {
        private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests: MutableList<RecordedRequest> = Collections.synchronizedList(ArrayList())
        val baseUrl: String get() = "http://127.0.0.1:${server.address.port}/calendar/v3"

        init {
            server.createContext("/") { exchange ->
                try {
                    val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
                    val recorded = RecordedRequest(
                        method = exchange.requestMethod,
                        rawPath = exchange.requestURI.rawPath,
                        rawQuery = exchange.requestURI.rawQuery,
                        authorization = exchange.requestHeaders.getFirst("Authorization"),
                        contentType = exchange.requestHeaders.getFirst("Content-Type"),
                        body = body,
                    )
                    requests.add(recorded)
                    val response = handler(recorded)
                    val bytes = response.body.toByteArray(Charsets.UTF_8)
                    exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
                    exchange.sendResponseHeaders(response.status, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                } catch (_: Exception) {
                    runCatching { exchange.sendResponseHeaders(500, -1) }
                } finally {
                    runCatching { exchange.close() }
                }
            }
            server.start()
        }

        override fun close() {
            server.stop(0)
        }
    }

    private fun queryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        return rawQuery.split("&").associate { part ->
            val index = part.indexOf('=')
            val key = URLDecoder.decode(part.substring(0, index), "UTF-8")
            val value = URLDecoder.decode(part.substring(index + 1), "UTF-8")
            key to value
        }
    }

    @Test
    fun interface_hasListCreateUpdateAndDelete() {
        val names = CalendarApiClient::class.java.declaredMethods.map { it.name }.toSet()
        assertEquals(setOf("listEvents", "createEvent", "updateEvent", "deleteEvent"), names)
    }

    @Test
    fun listEvents_followsPaginationAndParsesTimedAllDayAndCancelled() {
        val page1 = """
            {
              "items": [
                {"id":"e1","status":"confirmed","summary":"カフェ",
                 "extendedProperties":{"private":{"osb":"1","source":"openShiftBoard"}},
                 "start":{"dateTime":"2027-01-10T09:00:00+09:00"},
                 "end":{"dateTime":"2027-01-10T17:00:00+09:00"}},
                {"id":"e2","status":"confirmed","summary":"終日イベント",
                 "start":{"date":"2027-01-11"},"end":{"date":"2027-01-12"}},
                {"id":"e3","status":"cancelled","summary":"カフェ",
                 "start":{"dateTime":"2027-01-12T09:00:00+09:00"},
                 "end":{"dateTime":"2027-01-12T17:00:00+09:00"}}
              ],
              "nextPageToken": "page-2"
            }
        """.trimIndent()
        val page2 = """
            {
              "items": [
                {"id":"e4","status":"confirmed","summary":"居酒屋",
                 "start":{"dateTime":"2027-01-10T00:00:00Z"},
                 "end":{"dateTime":"2027-01-10T08:00:00Z"}}
              ]
            }
        """.trimIndent()
        FakeServer { request ->
            if (queryParams(request.rawQuery)["pageToken"] == "page-2") FakeResponse(200, page2)
            else FakeResponse(200, page1)
        }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            val timeMin = Instant.parse("2027-01-08T15:00:00Z")
            val timeMax = Instant.parse("2027-01-13T15:00:00Z")
            val events = client.listEvents("primary", "token-1", timeMin, timeMax)

            assertEquals(4, events.size)
            assertEquals(listOf("e1", "e2", "e3", "e4"), events.map { it.id })

            val timed = events[0]
            assertEquals("カフェ", timed.summary)
            assertFalse(timed.isAllDay)
            assertFalse(timed.isCancelled)
            assertEquals(Instant.parse("2027-01-10T00:00:00Z"), timed.startInstant)
            assertEquals(Instant.parse("2027-01-10T08:00:00Z"), timed.endInstant)
            assertEquals(mapOf("osb" to "1", "source" to "openShiftBoard"), timed.privateProperties)
            assertTrue(timed.isOsbManaged)

            val allDay = events[1]
            assertTrue(allDay.isAllDay)
            assertFalse(allDay.isCancelled)
            assertTrue(allDay.privateProperties.isEmpty())
            assertFalse(allDay.isOsbManaged)

            val cancelled = events[2]
            assertTrue(cancelled.isCancelled)
            assertTrue(cancelled.privateProperties.isEmpty())

            val utcEvent = events[3]
            assertEquals(Instant.parse("2027-01-10T00:00:00Z"), utcEvent.startInstant)
            assertTrue(utcEvent.privateProperties.isEmpty())
            assertFalse(utcEvent.isOsbManaged)

            assertEquals(2, server.requests.size)
            val first = server.requests[0]
            assertEquals("GET", first.method)
            assertEquals("/calendar/v3/calendars/primary/events", first.rawPath)
            assertEquals("Bearer token-1", first.authorization)
            val firstQuery = queryParams(first.rawQuery)
            assertEquals("true", firstQuery["singleEvents"])
            assertEquals("2500", firstQuery["maxResults"])
            assertEquals("2027-01-08T15:00:00Z", firstQuery["timeMin"])
            assertEquals("2027-01-13T15:00:00Z", firstQuery["timeMax"])
            assertFalse(firstQuery.containsKey("pageToken"))

            val secondQuery = queryParams(server.requests[1].rawQuery)
            assertEquals("page-2", secondQuery["pageToken"])
            assertEquals("true", secondQuery["singleEvents"])
        }
    }

    @Test
    fun listEvents_encodesCalendarIdAndOmitsEmptyTimeRange() {
        FakeServer { FakeResponse(200, """{"items":[]}""") }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            val events = client.listEvents("otetcham@gmail.com", "token-1", null, null)
            assertTrue(events.isEmpty())
            val request = server.requests.single()
            assertEquals("GET", request.method)
            assertTrue(request.rawPath.endsWith("/calendars/otetcham%40gmail.com/events"))
            val query = queryParams(request.rawQuery)
            assertFalse(query.containsKey("timeMin"))
            assertFalse(query.containsKey("timeMax"))
        }
    }

    @Test
    fun createEvent_postsTimedEventWithTokyoTimeZone() {
        FakeServer { FakeResponse(200, """{"id":"evt-123","status":"confirmed"}""") }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            val draft = CalendarEventDraft(
                summary = "カフェ",
                location = "カフェ",
                description = "早番 / 確定",
                startDateTime = "2027-01-10T22:00:00+09:00",
                endDateTime = "2027-01-11T05:00:00+09:00",
                timeZone = "Asia/Tokyo",
            )
            val id = client.createEvent("primary", "token-2", draft)
            assertEquals("evt-123", id)

            val request = server.requests.single()
            assertEquals("POST", request.method)
            assertEquals("/calendar/v3/calendars/primary/events", request.rawPath)
            assertEquals("Bearer token-2", request.authorization)
            assertTrue(request.contentType!!.startsWith("application/json"))

            val body: JsonObject = Json.parseToJsonElement(request.body).jsonObject
            assertEquals("カフェ", body["summary"]?.jsonPrimitive?.contentOrNull)
            assertEquals("カフェ", body["location"]?.jsonPrimitive?.contentOrNull)
            assertEquals("早番 / 確定", body["description"]?.jsonPrimitive?.contentOrNull)
            val start = body["start"]?.jsonObject
            assertNotNull(start)
            assertEquals("2027-01-10T22:00:00+09:00", start!!["dateTime"]?.jsonPrimitive?.contentOrNull)
            assertEquals("Asia/Tokyo", start["timeZone"]?.jsonPrimitive?.contentOrNull)
            val end = body["end"]?.jsonObject
            assertEquals("2027-01-11T05:00:00+09:00", end!!["dateTime"]?.jsonPrimitive?.contentOrNull)
            assertEquals("Asia/Tokyo", end["timeZone"]?.jsonPrimitive?.contentOrNull)
            val privateProperties = body["extendedProperties"]?.jsonObject?.get("private")?.jsonObject
            assertNotNull(privateProperties)
            assertEquals("1", privateProperties!!["osb"]?.jsonPrimitive?.contentOrNull)
            assertEquals(setOf("osb"), privateProperties.keys)
        }
    }

    @Test
    fun createEvent_serializesCustomPrivateProperties() {
        FakeServer { FakeResponse(200, """{"id":"evt-custom"}""") }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            client.createEvent(
                calendarId = "primary",
                accessToken = "token",
                draft = CalendarEventDraft(
                    summary = "カフェ",
                    location = "カフェ",
                    description = "",
                    startDateTime = "2027-01-10T09:00:00+09:00",
                    endDateTime = "2027-01-10T17:00:00+09:00",
                    privateProperties = mapOf("osb" to "1", "shiftId" to "42"),
                ),
            )
            val body = Json.parseToJsonElement(server.requests.single().body).jsonObject
            val privateProperties = body["extendedProperties"]?.jsonObject?.get("private")?.jsonObject
            assertNotNull(privateProperties)
            assertEquals("1", privateProperties!!["osb"]?.jsonPrimitive?.contentOrNull)
            assertEquals("42", privateProperties["shiftId"]?.jsonPrimitive?.contentOrNull)
        }
    }

    @Test
    fun updateEvent_sendsPatchWithOnlyStartEndAndPrivateMarker() {
        FakeServer { FakeResponse(200, """{"id":"evt-123","status":"confirmed"}""") }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            val update = CalendarEventUpdate(
                eventId = "evt-123",
                startDateTime = "2027-01-10T10:00:00+09:00",
                endDateTime = "2027-01-10T18:00:00+09:00",
                timeZone = "Asia/Tokyo",
                privateProperties = mapOf("osb" to "1"),
            )
            client.updateEvent("primary", "token-3", update)

            val request = server.requests.single()
            assertEquals("PATCH", request.method)
            assertEquals("/calendar/v3/calendars/primary/events/evt-123", request.rawPath)
            assertEquals("Bearer token-3", request.authorization)
            assertTrue(request.contentType!!.startsWith("application/json"))

            val body = Json.parseToJsonElement(request.body).jsonObject
            // 送るのは start / end / extendedProperties.private だけ。タイトル・場所・説明は送らない。
            assertEquals(setOf("start", "end", "extendedProperties"), body.keys)
            assertFalse(body.containsKey("summary"))
            assertFalse(body.containsKey("location"))
            assertFalse(body.containsKey("description"))
            val start = body["start"]?.jsonObject
            assertNotNull(start)
            assertEquals("2027-01-10T10:00:00+09:00", start!!["dateTime"]?.jsonPrimitive?.contentOrNull)
            assertEquals("Asia/Tokyo", start["timeZone"]?.jsonPrimitive?.contentOrNull)
            val end = body["end"]?.jsonObject
            assertNotNull(end)
            assertEquals("2027-01-10T18:00:00+09:00", end!!["dateTime"]?.jsonPrimitive?.contentOrNull)
            assertEquals("Asia/Tokyo", end["timeZone"]?.jsonPrimitive?.contentOrNull)
            val privateProperties = body["extendedProperties"]?.jsonObject?.get("private")?.jsonObject
            assertEquals(setOf("osb"), privateProperties!!.keys)
            assertEquals("1", privateProperties["osb"]?.jsonPrimitive?.contentOrNull)
        }
    }

    @Test
    fun updateEvent_401ThrowsAuthException() {
        FakeServer {
            FakeResponse(401, """{"error":{"code":401,"message":"Invalid Credentials","errors":[{"reason":"authError"}]}}""")
        }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            try {
                client.updateEvent(
                    "primary",
                    "expired-token",
                    CalendarEventUpdate(
                        eventId = "evt-1",
                        startDateTime = "2027-01-10T10:00:00+09:00",
                        endDateTime = "2027-01-10T18:00:00+09:00",
                    ),
                )
                fail("401 は CalendarApiAuthException になるべき")
            } catch (error: CalendarApiAuthException) {
                assertEquals(401, error.statusCode)
                assertTrue(error.message!!.contains("再認証"))
            }
        }
    }

    @Test
    fun deleteEvent_sendsDeleteRequestAndAccepts204() {
        FakeServer { FakeResponse(204, "") }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            client.deleteEvent("primary", "token-4", "evt-123")

            val request = server.requests.single()
            assertEquals("DELETE", request.method)
            assertEquals("/calendar/v3/calendars/primary/events/evt-123", request.rawPath)
            assertEquals("Bearer token-4", request.authorization)
            assertEquals("", request.body)
        }
    }

    @Test
    fun deleteEvent_404And410AreTreatedAsAlreadyDeleted() {
        for (status in listOf(404, 410)) {
            FakeServer {
                FakeResponse(status, """{"error":{"code":$status,"message":"Resource has been deleted"}}""")
            }.use { server ->
                val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
                // 例外を投げずに戻ること
                client.deleteEvent("primary", "token-4", "evt-gone-$status")
                val request = server.requests.single()
                assertEquals("DELETE", request.method)
                assertTrue(request.rawPath.endsWith("/events/evt-gone-$status"))
            }
        }
    }

    @Test
    fun deleteEvent_otherErrorThrowsCalendarApiException() {
        FakeServer {
            FakeResponse(500, """{"error":{"code":500,"message":"Backend Error"}}""")
        }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            try {
                client.deleteEvent("primary", "token-4", "evt-123")
                fail("HTTP 500 は CalendarApiException になるべき")
            } catch (error: CalendarApiException) {
                assertEquals(500, error.statusCode)
                assertTrue(error.message!!.contains("Backend Error"))
            }
        }
    }

    @Test
    fun createEvent_omitsBlankDescription() {
        FakeServer { FakeResponse(200, """{"id":"evt-1"}""") }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            client.createEvent(
                calendarId = "primary",
                accessToken = "token",
                draft = CalendarEventDraft(
                    summary = "カフェ",
                    location = "カフェ",
                    description = "",
                    startDateTime = "2027-01-10T09:00:00+09:00",
                    endDateTime = "2027-01-10T17:00:00+09:00",
                ),
            )
            val body = Json.parseToJsonElement(server.requests.single().body).jsonObject
            assertFalse(body.containsKey("description"))
        }
    }

    @Test
    fun listEvents_401ThrowsAuthExceptionWithReauthMessage() {
        FakeServer {
            FakeResponse(401, """{"error":{"code":401,"message":"Invalid Credentials","errors":[{"reason":"authError"}]}}""")
        }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            try {
                client.listEvents("primary", "expired-token", null, null)
                fail("401 は CalendarApiAuthException になるべき")
            } catch (error: CalendarApiAuthException) {
                assertEquals(401, error.statusCode)
                assertTrue(error.message!!.contains("401"))
                assertTrue(error.message!!.contains("再認証"))
            }
        }
    }

    @Test
    fun listEvents_403IncludesApiEnablementHint() {
        FakeServer {
            FakeResponse(403, """{"error":{"code":403,"message":"Google Calendar API has not been used in project","errors":[{"reason":"accessNotConfigured"}]}}""")
        }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            try {
                client.listEvents("primary", "token", null, null)
                fail("403 は CalendarApiException になるべき")
            } catch (error: CalendarApiException) {
                assertEquals(403, error.statusCode)
                assertEquals("accessNotConfigured", error.errorCode)
                assertTrue(error.message!!.contains("Calendar API"))
                assertTrue(error.message!!.contains("テストユーザー"))
                assertTrue(error.message!!.contains("403"))
            }
        }
    }

    @Test
    fun createEvent_500ThrowsCalendarApiExceptionWithoutCrashing() {
        FakeServer {
            FakeResponse(500, """{"error":{"code":500,"message":"Backend Error"}}""")
        }.use { server ->
            val client = HttpGoogleCalendarApiClient(baseUrl = server.baseUrl)
            try {
                client.createEvent(
                    "primary",
                    "token",
                    CalendarEventDraft(
                        summary = "カフェ",
                        location = "カフェ",
                        description = "",
                        startDateTime = "2027-01-10T09:00:00+09:00",
                        endDateTime = "2027-01-10T17:00:00+09:00",
                    ),
                )
                fail("HTTP 500 は CalendarApiException になるべき")
            } catch (error: CalendarApiException) {
                assertEquals(500, error.statusCode)
                assertTrue(error.message!!.contains("500"))
                assertTrue(error.message!!.contains("Backend Error"))
            }
        }
    }
}
