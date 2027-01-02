package com.terryblossom.openshiftboard.desktop.calendar

import com.terryblossom.openshiftboard.data.Palette
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import com.terryblossom.openshiftboard.domain.CalendarEventDraft
import com.terryblossom.openshiftboard.domain.ExistingCalendarEvent
import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

class CalendarSyncServiceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeOAuthTransport : OAuthHttpTransport {
        val requests = ArrayList<Pair<String, Map<String, String>>>()
        var response: HttpTextResponse = HttpTextResponse(
            200,
            """{"access_token":"refreshed-access","expires_in":3600,"scope":"https://www.googleapis.com/auth/calendar.events"}""",
        )

        override fun postForm(url: String, form: Map<String, String>): HttpTextResponse {
            requests.add(url to form)
            return response
        }
    }

    private class FakeCalendarApiClient : CalendarApiClient {
        var listCalls = 0
        var createCalls = 0
        val listTokens = ArrayList<String>()
        val createTokens = ArrayList<String>()
        val listRanges = ArrayList<Pair<Instant?, Instant?>>()
        val created = ArrayList<CalendarEventDraft>()
        val existing = ArrayList<ExistingCalendarEvent>()
        var listError: Exception? = null
        var createError: Exception? = null
        var createFailOnCall: Int? = null

        override fun listEvents(
            calendarId: String,
            accessToken: String,
            timeMin: Instant?,
            timeMax: Instant?,
        ): List<ExistingCalendarEvent> {
            listCalls++
            listTokens.add(accessToken)
            listRanges.add(timeMin to timeMax)
            listError?.let { throw it }
            return existing.toList()
        }

        override fun createEvent(
            calendarId: String,
            accessToken: String,
            draft: CalendarEventDraft,
        ): String {
            createCalls++
            createTokens.add(accessToken)
            val error = createError
            if (error != null && (createFailOnCall == null || createFailOnCall == createCalls)) throw error
            created.add(draft)
            val id = "evt-$createCalls"
            existing.add(
                ExistingCalendarEvent(
                    id = id,
                    summary = draft.summary,
                    startInstant = OffsetDateTime.parse(draft.startDateTime).toInstant(),
                    endInstant = OffsetDateTime.parse(draft.endDateTime).toInstant(),
                ),
            )
            return id
        }
    }

    private class Env(
        val repository: DesktopRepository,
        val store: CalendarSyncStore,
        val api: FakeCalendarApiClient,
        val transport: FakeOAuthTransport,
        val service: CalendarSyncService,
    )

    private fun newEnv(): Env {
        val dir = tempFolder.root.toPath()
        val repository = DesktopRepository(dir.resolve("data.json"))
        val store = CalendarSyncStore.forDataFile(repository.dataFilePath)
        val api = FakeCalendarApiClient()
        val transport = FakeOAuthTransport()
        val clock: () -> Long = { NOW_MS }
        val oauthClient = GoogleOAuthClient(transport, clock)
        val tokenProvider = OAuthTokenProvider(oauthClient, store, clock)
        val service = CalendarSyncService(
            repository = repository,
            store = store,
            apiClient = api,
            tokenProvider = tokenProvider,
            clock = clock,
            ioDispatcher = Dispatchers.Unconfined,
        )
        return Env(repository, store, api, transport, service)
    }

    private fun Env.enable(intervalMinutes: Int = 0, startup: Boolean = false) {
        val current = service.settings.value
        service.updateSettings(
            current.copy(
                enabled = true,
                clientId = "cid",
                clientSecret = "csecret",
                calendarId = "primary",
                autoSyncOnStartup = startup,
                autoSyncIntervalMinutes = intervalMinutes,
            ),
        )
    }

    private fun Env.saveTokens(
        access: String = "access-1",
        refresh: String = "refresh-1",
        expiresAt: Long = NOW_SECONDS + 3600L,
    ) {
        store.saveTokens(
            OAuthTokens(
                accessToken = access,
                refreshToken = refresh,
                expiresAtEpochSecond = expiresAt,
                scope = GoogleOAuthClient.CALENDAR_EVENTS_SCOPE,
            ),
        )
    }

    private fun Env.addWorkplace(name: String): Long = repository.addWorkplace(
        WorkplaceRecord(
            name = name,
            colorArgb = Palette.placeColors.first(),
            baseHourlyRate = 1200,
        ),
    )

    private fun Env.addShift(
        workplaceId: Long,
        date: LocalDate,
        startMinute: Int,
        endMinute: Int,
        notes: String = "",
    ): Long = repository.addShift(
        ShiftRecord(
            workplaceId = workplaceId,
            dateEpochDay = date.toEpochDay(),
            startMinute = startMinute,
            endMinute = endMinute,
            breakMinutes = 0,
            notes = notes,
        ),
    )

    private val jan10 = LocalDate.of(2027, 1, 10)
    private val jan11 = LocalDate.of(2027, 1, 11)

    private fun seedThreeShifts(env: Env): Pair<Long, Long> {
        val cafe = env.addWorkplace("カフェ")
        val izakaya = env.addWorkplace("居酒屋")
        env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "早番")
        env.addShift(cafe, jan10, 22 * 60, 5 * 60, notes = "")
        env.addShift(izakaya, jan11, 10 * 60, 15 * 60, notes = "ランチ")
        return cafe to izakaya
    }

    @Test
    fun defaultSettings_areDisabledAndManualSyncDoesNotCommunicate() {
        val env = newEnv()
        env.saveTokens()
        env.addShift(env.addWorkplace("カフェ"), jan10, 9 * 60, 17 * 60, "早番")

        assertFalse(env.service.settings.value.enabled)
        assertEquals(CalendarSyncStatus.DISABLED, env.service.state.value.status)
        assertEquals("無効", env.service.state.value.statusLabel)

        val result = runBlocking { env.service.syncNow() }
        assertNotNull(result.error)
        assertTrue(result.error!!.contains("無効"))
        assertEquals(0, result.addedCount)
        assertEquals(0, env.api.listCalls)
        assertEquals(0, env.api.createCalls)
        assertTrue(env.transport.requests.isEmpty())
        assertNull(env.store.loadSettings().lastError)
    }

    @Test
    fun disabledWithAutoOptions_startsNoSchedulerAndNeverCommunicates() {
        val env = newEnv()
        env.saveTokens()
        env.addShift(env.addWorkplace("カフェ"), jan10, 9 * 60, 17 * 60, "早番")
        val current = env.service.settings.value
        env.service.updateSettings(
            current.copy(
                enabled = false,
                autoSyncOnStartup = true,
                autoSyncIntervalMinutes = 15,
                clientId = "cid",
                clientSecret = "csecret",
            ),
        )
        runBlocking {
            env.service.startScheduler()
            delay(300)
            env.service.stop()
        }
        assertEquals(0, env.api.listCalls)
        assertEquals(0, env.api.createCalls)
        assertTrue(env.transport.requests.isEmpty())
        assertEquals(CalendarSyncStatus.DISABLED, env.service.state.value.status)
    }

    @Test
    fun firstSync_postsAllShiftsAsTimedTokyoEventsAndPersistsSummary() {
        val env = newEnv()
        seedThreeShifts(env)
        env.saveTokens()
        env.enable()
        assertEquals(CalendarSyncStatus.CONNECTED, env.service.state.value.status)

        val result = runBlocking { env.service.syncNow() }
        assertEquals(null, result.error)
        assertEquals(3, result.addedCount)
        assertEquals(0, result.skippedCount)
        assertEquals(NOW_MS, result.syncedAtEpochMs)
        assertEquals(3, env.api.createCalls)
        assertEquals(1, env.api.listCalls)
        assertTrue(env.api.listTokens.all { it == "access-1" })
        assertTrue(env.api.createTokens.all { it == "access-1" })

        val created = env.api.created
        assertEquals(3, created.size)
        assertEquals(listOf("カフェ", "カフェ", "居酒屋"), created.map { it.summary })
        assertEquals(listOf("カフェ", "カフェ", "居酒屋"), created.map { it.location })
        assertEquals(listOf("早番", "", "ランチ"), created.map { it.description })

        assertEquals("2027-01-10T09:00:00+09:00", created[0].startDateTime)
        assertEquals("2027-01-10T17:00:00+09:00", created[0].endDateTime)
        assertEquals("2027-01-10T22:00:00+09:00", created[1].startDateTime)
        assertEquals("2027-01-11T05:00:00+09:00", created[1].endDateTime)
        assertEquals("2027-01-11T10:00:00+09:00", created[2].startDateTime)
        assertEquals("2027-01-11T15:00:00+09:00", created[2].endDateTime)
        assertTrue(created.all { it.timeZone == "Asia/Tokyo" })

        val range = env.api.listRanges.single()
        assertEquals(Instant.parse("2027-01-08T15:00:00Z"), range.first)
        assertEquals(Instant.parse("2027-01-12T15:00:00Z"), range.second)

        val state = env.service.state.value
        assertEquals(CalendarSyncStatus.CONNECTED, state.status)
        assertFalse(state.isSyncing)
        assertTrue(state.hasTokens)
        assertEquals(NOW_MS, state.lastSyncedAtEpochMs)
        assertEquals("追加 3 件 / スキップ 0 件", state.lastSummary)
        assertNull(state.lastError)

        val saved = env.store.loadSettings()
        assertEquals(NOW_MS, saved.lastSyncedAtEpochMs)
        assertEquals("追加 3 件 / スキップ 0 件", saved.lastSyncSummary)
        assertNull(saved.lastError)
        assertTrue(saved.enabled)
    }

    @Test
    fun secondSync_skipsAllExistingEventsAndNeverDuplicates() {
        val env = newEnv()
        seedThreeShifts(env)
        env.saveTokens()
        env.enable()

        val first = runBlocking { env.service.syncNow() }
        assertEquals(3, first.addedCount)
        val second = runBlocking { env.service.syncNow() }
        assertEquals(null, second.error)
        assertEquals(0, second.addedCount)
        assertEquals(3, second.skippedCount)
        assertEquals(3, env.api.createCalls)
        assertEquals(3, env.api.created.size)
        assertEquals(2, env.api.listCalls)
        assertEquals("追加 0 件 / スキップ 3 件", env.service.state.value.lastSummary)
        assertEquals("追加 0 件 / スキップ 3 件", env.store.loadSettings().lastSyncSummary)
    }

    @Test
    fun syncAfterAddingShift_onlyCreatesTheNewShift() {
        val env = newEnv()
        val (cafe, _) = seedThreeShifts(env)
        env.saveTokens()
        env.enable()
        runBlocking { env.service.syncNow() }
        assertEquals(3, env.api.createCalls)

        env.addShift(cafe, jan11, 18 * 60, 22 * 60, notes = "遅番")
        val result = runBlocking { env.service.syncNow() }
        assertEquals(null, result.error)
        assertEquals(1, result.addedCount)
        assertEquals(3, result.skippedCount)
        assertEquals(4, env.api.created.size)
        assertEquals("遅番", env.api.created.last().description)
        assertEquals("2027-01-11T18:00:00+09:00", env.api.created.last().startDateTime)
    }

    @Test
    fun apiError_recordsLastErrorWithoutCrashingAndRecoversOnNextSync() {
        val env = newEnv()
        seedThreeShifts(env)
        env.saveTokens()
        env.enable()
        env.api.listError = CalendarApiException(
            "Google カレンダー API でエラーが返されました（HTTP 500）: Backend Error",
            statusCode = 500,
        )

        val failed = runBlocking { env.service.syncNow() }
        assertFalse(failed.isSuccess)
        assertTrue(failed.error!!.contains("Backend Error"))
        assertEquals(0, failed.addedCount)
        assertEquals(0, env.api.createCalls)
        assertEquals(1, env.api.listCalls)

        val state = env.service.state.value
        assertEquals(CalendarSyncStatus.ERROR, state.status)
        assertEquals("エラー", state.statusLabel)
        assertFalse(state.isSyncing)
        assertTrue(state.hasTokens)
        assertTrue(state.lastError!!.contains("HTTP 500"))
        assertNull(state.lastSyncedAtEpochMs)
        val saved = env.store.loadSettings()
        assertTrue(saved.lastError!!.contains("Backend Error"))
        assertNull(saved.lastSyncedAtEpochMs)

        env.api.listError = null
        val recovered = runBlocking { env.service.syncNow() }
        assertEquals(null, recovered.error)
        assertEquals(3, recovered.addedCount)
        assertEquals(CalendarSyncStatus.CONNECTED, env.service.state.value.status)
        assertNull(env.service.state.value.lastError)
        assertNull(env.store.loadSettings().lastError)
    }

    @Test
    fun createErrorMidway_nextSyncSkipsCreatedEventsAndCreatesTheRest() {
        val env = newEnv()
        seedThreeShifts(env)
        env.saveTokens()
        env.enable()
        env.api.createError = CalendarApiException(
            "Google カレンダー API でエラーが返されました（HTTP 500）: Backend Error",
            statusCode = 500,
        )
        env.api.createFailOnCall = 2

        val failed = runBlocking { env.service.syncNow() }
        assertFalse(failed.isSuccess)
        assertEquals(2, env.api.createCalls)
        assertEquals(1, env.api.created.size)
        assertEquals(1, env.api.existing.size)
        assertEquals(CalendarSyncStatus.ERROR, env.service.state.value.status)
        assertNotNull(env.service.state.value.lastError)

        env.api.createError = null
        env.api.createFailOnCall = null
        val recovered = runBlocking { env.service.syncNow() }
        assertEquals(null, recovered.error)
        assertEquals(2, recovered.addedCount)
        assertEquals(1, recovered.skippedCount)
        assertEquals(3, env.api.created.size)
        assertEquals(3, env.api.created.map { it.summary + it.startDateTime }.toSet().size)
        assertEquals(CalendarSyncStatus.CONNECTED, env.service.state.value.status)
    }

    @Test
    fun expiredToken_isRefreshedAndRotatedTokensArePersisted() {
        val env = newEnv()
        env.addShift(env.addWorkplace("カフェ"), jan10, 9 * 60, 17 * 60, "早番")
        env.saveTokens(access = "old-access", refresh = "refresh-1", expiresAt = NOW_SECONDS + 30L)
        env.enable()

        val result = runBlocking { env.service.syncNow() }
        assertEquals(null, result.error)
        assertEquals(1, result.addedCount)
        assertEquals(1, env.transport.requests.size)
        val (url, form) = env.transport.requests.single()
        assertEquals(GoogleOAuthClient.TOKEN_ENDPOINT, url)
        assertEquals("refresh_token", form["grant_type"])
        assertEquals("refresh-1", form["refresh_token"])
        assertEquals("cid", form["client_id"])
        assertEquals("csecret", form["client_secret"])

        assertEquals(listOf("refreshed-access"), env.api.listTokens)
        assertEquals(listOf("refreshed-access"), env.api.createTokens)
        val stored = env.store.loadTokens()
        assertNotNull(stored)
        assertEquals("refreshed-access", stored!!.accessToken)
        assertEquals("refresh-1", stored.refreshToken)
        assertEquals(NOW_SECONDS + 3600L, stored.expiresAtEpochSecond)
        assertEquals(GoogleOAuthClient.CALENDAR_EVENTS_SCOPE, stored.scope)
    }

    @Test
    fun validToken_isUsedWithoutRefreshing() {
        val env = newEnv()
        env.addShift(env.addWorkplace("カフェ"), jan10, 9 * 60, 17 * 60, "早番")
        env.saveTokens(expiresAt = NOW_SECONDS + 3600L)
        env.enable()

        val result = runBlocking { env.service.syncNow() }
        assertEquals(null, result.error)
        assertTrue(env.transport.requests.isEmpty())
        assertEquals(listOf("access-1"), env.api.listTokens)
        assertEquals("access-1", env.store.loadTokens()!!.accessToken)
    }

    @Test
    fun invalidGrant_duringRefreshClearsTokensAndShowsReauthErrorInJapanese() {
        val env = newEnv()
        env.addShift(env.addWorkplace("カフェ"), jan10, 9 * 60, 17 * 60, "早番")
        env.saveTokens(access = "old-access", refresh = "revoked-refresh", expiresAt = NOW_SECONDS - 10L)
        env.enable()
        env.transport.response = HttpTextResponse(
            400,
            """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}""",
        )

        val result = runBlocking { env.service.syncNow() }
        assertFalse(result.isSuccess)
        assertTrue(result.error!!.contains("invalid_grant"))
        assertTrue(result.error!!.contains("再認証"))
        assertEquals(1, env.transport.requests.size)
        assertEquals("refresh_token", env.transport.requests.single().second["grant_type"])
        assertEquals(0, env.api.listCalls)
        assertEquals(0, env.api.createCalls)

        assertNull("無効なトークンは削除する", env.store.loadTokens())
        val state = env.service.state.value
        assertFalse(state.hasTokens)
        assertEquals(CalendarSyncStatus.NOT_AUTHENTICATED, state.status)
        assertFalse(state.isSyncing)
        assertTrue(state.lastError!!.contains("invalid_grant"))
        assertTrue(state.lastError!!.contains("再認証"))
        assertTrue(env.store.loadSettings().lastError!!.contains("再認証"))
    }

    @Test
    fun transientRefreshError_keepsTokensAndErrorSoNextSyncCanRetry() {
        val env = newEnv()
        env.addShift(env.addWorkplace("カフェ"), jan10, 9 * 60, 17 * 60, "早番")
        env.saveTokens(access = "old-access", refresh = "refresh-1", expiresAt = NOW_SECONDS - 10L)
        env.enable()
        env.transport.response = HttpTextResponse(503, """{"error":"temporarily_unavailable"}""")

        val result = runBlocking { env.service.syncNow() }
        assertFalse(result.isSuccess)
        assertNotNull(result.error)
        assertFalse(result.error!!.contains("再認証"))
        assertEquals(1, env.transport.requests.size)
        assertEquals(0, env.api.listCalls)
        assertEquals(0, env.api.createCalls)

        // invalid_grant 以外の更新エラーではトークンを破棄せず、エラーだけを記録する。
        val kept = env.store.loadTokens()
        assertNotNull(kept)
        assertEquals("old-access", kept!!.accessToken)
        assertEquals("refresh-1", kept.refreshToken)
        val state = env.service.state.value
        assertTrue(state.hasTokens)
        assertEquals(CalendarSyncStatus.ERROR, state.status)
        assertFalse(state.isSyncing)
        assertNotNull(state.lastError)
        assertNotNull(env.store.loadSettings().lastError)

        // 次回の同期で再試行でき、成功すれば新しいアクセストークンに更新される。
        env.transport.response = HttpTextResponse(
            200,
            """{"access_token":"refreshed-access","expires_in":3600,"scope":"https://www.googleapis.com/auth/calendar.events"}""",
        )
        val retry = runBlocking { env.service.syncNow() }
        assertNull(retry.error)
        assertEquals(1, retry.addedCount)
        assertEquals("refreshed-access", env.store.loadTokens()!!.accessToken)
        assertEquals(CalendarSyncStatus.CONNECTED, env.service.state.value.status)
    }

    @Test
    fun missingTokens_returnsJapaneseErrorWithoutNetwork() {
        val env = newEnv()
        env.addShift(env.addWorkplace("カフェ"), jan10, 9 * 60, 17 * 60, "早番")
        env.enable()
        assertEquals(CalendarSyncStatus.NOT_AUTHENTICATED, env.service.state.value.status)

        val result = runBlocking { env.service.syncNow() }
        assertFalse(result.isSuccess)
        assertTrue(result.error!!.contains("連携されていません"))
        assertEquals(0, env.api.listCalls)
        assertEquals(0, env.api.createCalls)
        assertTrue(env.transport.requests.isEmpty())
        assertEquals(CalendarSyncStatus.NOT_AUTHENTICATED, env.service.state.value.status)
        assertTrue(env.store.loadSettings().lastError!!.contains("連携されていません"))
    }

    @Test
    fun missingCredentials_returnsJapaneseErrorWithoutNetwork() {
        val env = newEnv()
        env.addShift(env.addWorkplace("カフェ"), jan10, 9 * 60, 17 * 60, "早番")
        env.saveTokens()
        val current = env.service.settings.value
        env.service.updateSettings(current.copy(enabled = true, clientId = "", clientSecret = ""))
        assertEquals(CalendarSyncStatus.NOT_CONFIGURED, env.service.state.value.status)

        val result = runBlocking { env.service.syncNow() }
        assertFalse(result.isSuccess)
        assertTrue(result.error!!.contains("クライアント ID"))
        assertEquals(0, env.api.listCalls)
        assertTrue(env.transport.requests.isEmpty())
        assertEquals(CalendarSyncStatus.NOT_CONFIGURED, env.service.state.value.status)
    }

    @Test
    fun api401_invalidatesTokensAndPromptsReauthentication() {
        val env = newEnv()
        env.addShift(env.addWorkplace("カフェ"), jan10, 9 * 60, 17 * 60, "早番")
        env.saveTokens()
        env.enable()
        env.api.listError = CalendarApiAuthException(
            "Google カレンダー API の認証に失敗しました（HTTP 401）。「Google アカウントで連携」から再認証してください。",
        )

        val result = runBlocking { env.service.syncNow() }
        assertFalse(result.isSuccess)
        assertTrue(result.error!!.contains("401"))
        assertTrue(result.error!!.contains("再認証"))
        assertEquals(1, env.api.listCalls)
        assertEquals(0, env.api.createCalls)
        assertNull(env.store.loadTokens())
        val state = env.service.state.value
        assertFalse(state.hasTokens)
        assertEquals(CalendarSyncStatus.NOT_AUTHENTICATED, state.status)
        assertTrue(state.lastError!!.contains("再認証"))
        assertTrue(env.store.loadSettings().lastError!!.contains("再認証"))
    }

    @Test
    fun zeroShifts_succeedsWithZeroCountsWithoutApiCalls() {
        val env = newEnv()
        env.saveTokens()
        env.enable()

        val result = runBlocking { env.service.syncNow() }
        assertEquals(null, result.error)
        assertEquals(0, result.addedCount)
        assertEquals(0, result.skippedCount)
        assertEquals(0, env.api.listCalls)
        assertEquals(0, env.api.createCalls)
        assertTrue(env.transport.requests.isEmpty())
        val state = env.service.state.value
        assertEquals(CalendarSyncStatus.CONNECTED, state.status)
        assertEquals(NOW_MS, state.lastSyncedAtEpochMs)
        assertEquals("追加 0 件 / スキップ 0 件", state.lastSummary)
    }

    @Test
    fun shiftsOfDeletedWorkplace_areNotPostedAndCountAsZeroShifts() {
        val env = newEnv()
        val cafe = env.addWorkplace("カフェ")
        env.addShift(cafe, jan10, 9 * 60, 17 * 60, "早番")
        env.repository.deleteWorkplace(cafe)
        env.saveTokens()
        env.enable()

        val result = runBlocking { env.service.syncNow() }
        assertEquals(null, result.error)
        assertEquals(0, result.addedCount)
        assertEquals(0, result.skippedCount)
        assertEquals(0, env.api.listCalls)
        assertEquals(0, env.api.createCalls)
    }

    @Test
    fun settingsStatusTransitions_andDisconnectClearsTokens() {
        val env = newEnv()
        assertEquals(CalendarSyncStatus.DISABLED, env.service.state.value.status)

        env.service.updateSettings(env.service.settings.value.copy(enabled = true))
        assertEquals(CalendarSyncStatus.NOT_CONFIGURED, env.service.state.value.status)

        env.service.updateSettings(env.service.settings.value.copy(clientId = " cid ", clientSecret = " csecret "))
        assertEquals(CalendarSyncStatus.NOT_AUTHENTICATED, env.service.state.value.status)
        assertEquals("cid", env.service.settings.value.clientId)
        assertEquals("csecret", env.service.settings.value.clientSecret)

        env.saveTokens()
        // 外部で保存されたトークンは次回の状態更新で反映される
        env.service.updateSettings(env.service.settings.value.copy(calendarId = "primary"))
        assertEquals(CalendarSyncStatus.CONNECTED, env.service.state.value.status)
        assertTrue(env.service.state.value.hasTokens)

        env.service.disconnectGoogle()
        assertNull(env.store.loadTokens())
        assertFalse(env.service.state.value.hasTokens)
        assertEquals(CalendarSyncStatus.NOT_AUTHENTICATED, env.service.state.value.status)
        assertNull(env.service.state.value.lastError)
        assertNull(env.store.loadSettings().lastError)
    }

    @Test
    fun updateSettings_normalizesBlankCalendarIdAndInvalidInterval() {
        val env = newEnv()
        env.service.updateSettings(
            env.service.settings.value.copy(
                calendarId = "   ",
                autoSyncIntervalMinutes = 20,
                clientId = " cid ",
                clientSecret = " csecret ",
            ),
        )
        val saved = env.store.loadSettings()
        assertEquals("primary", saved.calendarId)
        assertEquals(0, saved.autoSyncIntervalMinutes)
        assertEquals("cid", saved.clientId)
        assertEquals("csecret", saved.clientSecret)

        env.service.updateSettings(saved.copy(calendarId = "otetcham@gmail.com", autoSyncIntervalMinutes = 15))
        assertEquals("otetcham@gmail.com", env.store.loadSettings().calendarId)
        assertEquals(15, env.store.loadSettings().autoSyncIntervalMinutes)
    }

    @Test
    fun startScheduler_withStartupSyncRunsOnceAndStopsCleanly() {
        val env = newEnv()
        seedThreeShifts(env)
        env.saveTokens()
        env.enable(startup = true)

        runBlocking {
            env.service.startScheduler()
            val reached = withTimeoutOrNull(5_000L) {
                while (env.api.created.size < 3) delay(20)
                true
            }
            assertEquals(true, reached)
            env.service.stop()
            delay(150)
        }
        assertEquals(3, env.api.createCalls)
        assertEquals(3, env.api.created.size)
        assertEquals(1, env.api.listCalls)
        // 停止後の launching は残っていない（追加の list が走らない）
        Thread.sleep(150)
        assertEquals(1, env.api.listCalls)
    }

    @Test
    fun restartingSchedulerAfterSettingsChangeDoesNotRepeatStartupSync() {
        val env = newEnv()
        seedThreeShifts(env)
        env.saveTokens()
        env.enable(startup = true)

        runBlocking {
            env.service.startScheduler()
            val reached = withTimeoutOrNull(5_000L) {
                while (env.api.created.size < 3) delay(20)
                true
            }
            assertEquals(true, reached)
            env.service.stop()

            // 設定変更（間隔の変更）で startScheduler が呼び直されても、起動時同期は 1 回だけ。
            env.service.updateSettings(env.service.settings.value.copy(autoSyncIntervalMinutes = 15))
            env.service.startScheduler()
            delay(300)
            env.service.stop()
        }
        assertEquals(3, env.api.createCalls)
        assertEquals(1, env.api.listCalls)
    }

    @Test
    fun shiftAddedByAnotherInstanceOnSameFile_isPickedUpBySync() {
        val env = newEnv()
        val cafe = env.addWorkplace("カフェ")
        env.saveTokens()
        env.enable()

        // GUI 起動後に別インスタンス（MCP サーバー相当）が同じ data.json へシフトを追加する。
        val mcpRepository = DesktopRepository(env.repository.dataFilePath)
        val newShiftId = mcpRepository.addShift(
            ShiftRecord(
                workplaceId = cafe,
                dateEpochDay = jan10.toEpochDay(),
                startMinute = 9 * 60,
                endMinute = 17 * 60,
                breakMinutes = 0,
                notes = "MCP追加",
            ),
        )
        assertEquals(1L, newShiftId)
        // GUI 側のメモリは同期するまで古いまま。
        assertTrue(env.repository.data.value.shifts.isEmpty())

        val result = runBlocking { env.service.syncNow() }
        assertNull(result.error)
        assertEquals(1, result.addedCount)
        assertEquals(0, result.skippedCount)
        assertEquals(1, env.api.createCalls)
        val created = env.api.created.single()
        assertEquals("カフェ", created.summary)
        assertEquals("2027-01-10T09:00:00+09:00", created.startDateTime)
        assertEquals("2027-01-10T17:00:00+09:00", created.endDateTime)
        assertEquals("MCP追加", created.description)
        // 同期後は GUI 側のメモリもディスクの最新内容に追いついている。
        assertEquals(1, env.repository.data.value.shifts.size)
        assertEquals("MCP追加", env.repository.data.value.shifts.single().notes)
    }

    @Test
    fun secondShiftAddedByAnotherInstance_afterFirstSync_isAlsoPickedUpWithoutDuplicates() {
        val env = newEnv()
        val cafe = env.addWorkplace("カフェ")
        env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "早番")
        env.saveTokens()
        env.enable()
        assertEquals(1, runBlocking { env.service.syncNow() }.addedCount)

        val mcpRepository = DesktopRepository(env.repository.dataFilePath)
        mcpRepository.addShift(
            ShiftRecord(
                workplaceId = cafe,
                dateEpochDay = jan11.toEpochDay(),
                startMinute = 18 * 60,
                endMinute = 22 * 60,
                breakMinutes = 0,
                notes = "MCP遅番",
            ),
        )

        val result = runBlocking { env.service.syncNow() }
        assertNull(result.error)
        assertEquals(1, result.addedCount)
        assertEquals(1, result.skippedCount)
        assertEquals(2, env.api.created.size)
        assertEquals("MCP遅番", env.api.created.last().description)
        assertEquals("2027-01-11T18:00:00+09:00", env.api.created.last().startDateTime)
    }

    @Test
    fun defaultIncludePastShiftsFalse_excludesPastShiftsAndSyncsTodayAndFuture() {
        val env = newEnv()
        val cafe = env.addWorkplace("カフェ")
        env.addShift(cafe, LocalDate.of(2027, 1, 8), 9 * 60, 17 * 60, notes = "昨日")
        env.addShift(cafe, LocalDate.of(2027, 1, 9), 9 * 60, 17 * 60, notes = "今日")
        env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "明日")
        env.saveTokens()
        env.enable()

        assertFalse(env.service.settings.value.includePastShifts)
        val result = runBlocking { env.service.syncNow() }
        assertNull(result.error)
        assertEquals(2, result.addedCount)
        assertEquals(0, result.skippedCount)
        assertEquals(listOf("今日", "明日"), env.api.created.map { it.description })
        val range = env.api.listRanges.single()
        // 対象が 2027-01-09 .. 2027-01-10 -> timeMin = 2027-01-08 00:00 +09:00, timeMax = 2027-01-12 00:00 +09:00
        assertEquals(Instant.parse("2027-01-07T15:00:00Z"), range.first)
        assertEquals(Instant.parse("2027-01-11T15:00:00Z"), range.second)
    }

    @Test
    fun includePastShiftsTrue_syncsPastShiftsToo() {
        val env = newEnv()
        val cafe = env.addWorkplace("カフェ")
        env.addShift(cafe, LocalDate.of(2027, 1, 8), 9 * 60, 17 * 60, notes = "昨日")
        env.addShift(cafe, LocalDate.of(2027, 1, 9), 9 * 60, 17 * 60, notes = "今日")
        env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "明日")
        env.saveTokens()
        env.enable()
        env.service.updateSettings(env.service.settings.value.copy(includePastShifts = true))

        val result = runBlocking { env.service.syncNow() }
        assertNull(result.error)
        assertEquals(3, result.addedCount)
        assertEquals(0, result.skippedCount)
        assertEquals(listOf("昨日", "今日", "明日"), env.api.created.map { it.description })
    }

    private companion object {
        // 2027-01-09T12:00:00+09:00 (2027-01-09T03:00:00Z) — jan10 / jan11 より前
        const val NOW_MS = 1_799_463_600_000L
        const val NOW_SECONDS = NOW_MS / 1000L
    }
}
