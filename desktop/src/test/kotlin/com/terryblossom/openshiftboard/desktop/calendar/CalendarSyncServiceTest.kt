package com.terryblossom.openshiftboard.desktop.calendar

import com.terryblossom.openshiftboard.data.Palette
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import com.terryblossom.openshiftboard.domain.CalendarEventDraft
import com.terryblossom.openshiftboard.domain.CalendarEventUpdate
import com.terryblossom.openshiftboard.domain.ExistingCalendarEvent
import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
import java.util.concurrent.CountDownLatch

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
        var updateCalls = 0
        var deleteCalls = 0
        val listTokens = ArrayList<String>()
        val createTokens = ArrayList<String>()
        val updateTokens = ArrayList<String>()
        val deleteTokens = ArrayList<String>()
        val listRanges = ArrayList<Pair<Instant?, Instant?>>()
        val created = ArrayList<CalendarEventDraft>()
        val updated = ArrayList<CalendarEventUpdate>()
        val deletedEventIds = ArrayList<String>()
        val existing = ArrayList<ExistingCalendarEvent>()
        var listError: Exception? = null
        /** 設定すると listEvents がこのラッチの解放まで止まる（同期中の追従を再現するため）。 */
        var listGate: CountDownLatch? = null
        var createError: Exception? = null
        var createFailOnCall: Int? = null
        var updateError: Exception? = null
        var updateFailOnCall: Int? = null
        var deleteError: Exception? = null
        var deleteFailOnCall: Int? = null

        override fun listEvents(
            calendarId: String,
            accessToken: String,
            timeMin: Instant?,
            timeMax: Instant?,
        ): List<ExistingCalendarEvent> {
            listCalls++
            listTokens.add(accessToken)
            listRanges.add(timeMin to timeMax)
            listGate?.await()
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
                    privateProperties = draft.privateProperties,
                ),
            )
            return id
        }

        override fun updateEvent(
            calendarId: String,
            accessToken: String,
            update: CalendarEventUpdate,
        ) {
            updateCalls++
            updateTokens.add(accessToken)
            val error = updateError
            if (error != null && (updateFailOnCall == null || updateFailOnCall == updateCalls)) throw error
            updated.add(update)
            // サーバー側で時刻が書き換わった状態を再現する（タイトル・場所・説明は変えない）。
            val index = existing.indexOfFirst { it.id == update.eventId }
            if (index >= 0) {
                val old = existing[index]
                existing[index] = old.copy(
                    startInstant = OffsetDateTime.parse(update.startDateTime).toInstant(),
                    endInstant = OffsetDateTime.parse(update.endDateTime).toInstant(),
                    privateProperties = update.privateProperties,
                )
            }
        }

        override fun deleteEvent(
            calendarId: String,
            accessToken: String,
            eventId: String,
        ) {
            deleteCalls++
            deleteTokens.add(accessToken)
            val error = deleteError
            if (error != null && (deleteFailOnCall == null || deleteFailOnCall == deleteCalls)) throw error
            deletedEventIds.add(eventId)
            existing.removeAll { it.id == eventId }
        }
    }

    private class Env(
        val repository: DesktopRepository,
        val store: CalendarSyncStore,
        val api: FakeCalendarApiClient,
        val transport: FakeOAuthTransport,
        val service: CalendarSyncService,
    )

    private var envSequence = 0

    private fun newEnv(changeDebounceMs: Long = CalendarSyncService.DEFAULT_CHANGE_SYNC_DEBOUNCE_MS): Env {
        // 1 テスト内で複数のサービスを作っても設定・トークンが混ざらないよう、環境ごとに別フォルダを使う。
        val dir = tempFolder.root.toPath().resolve("env-${envSequence++}")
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
            changeDebounceMs = changeDebounceMs,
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
        // fromDate = 2027-01-09（NOW の Asia/Tokyo 日付）
        // timeMin = fromDate - 1 日 00:00 +09:00 = 2027-01-07T15:00:00Z
        assertEquals(Instant.parse("2027-01-07T15:00:00Z"), range.first)
        // timeMax = max(fromDate + 400 日, 最終シフト日 2027-01-11 + 2 日) = 2028-02-13 00:00 +09:00 = 2028-02-12T15:00:00Z
        assertEquals(Instant.parse("2028-02-12T15:00:00Z"), range.second)

        val state = env.service.state.value
        assertEquals(CalendarSyncStatus.CONNECTED, state.status)
        assertFalse(state.isSyncing)
        assertTrue(state.hasTokens)
        assertEquals(NOW_MS, state.lastSyncedAtEpochMs)
        assertEquals("追加 3 件 / 更新 0 件 / 削除 0 件 / スキップ 0 件", state.lastSummary)
        assertNull(state.lastError)

        val saved = env.store.loadSettings()
        assertEquals(NOW_MS, saved.lastSyncedAtEpochMs)
        assertEquals("追加 3 件 / 更新 0 件 / 削除 0 件 / スキップ 0 件", saved.lastSyncSummary)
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
        assertEquals("追加 0 件 / 更新 0 件 / 削除 0 件 / スキップ 3 件", env.service.state.value.lastSummary)
        assertEquals("追加 0 件 / 更新 0 件 / 削除 0 件 / スキップ 3 件", env.store.loadSettings().lastSyncSummary)
        assertEquals(0, second.updatedCount)
        assertEquals(0, second.deletedCount)
        assertEquals(0, env.api.updateCalls)
        assertEquals(0, env.api.deleteCalls)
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
    fun zeroShifts_listsEventsWithDeletionRangeButChangesNothing() {
        val env = newEnv()
        env.saveTokens()
        env.enable()

        val result = runBlocking { env.service.syncNow() }
        assertEquals(null, result.error)
        assertEquals(0, result.addedCount)
        assertEquals(0, result.updatedCount)
        assertEquals(0, result.deletedCount)
        assertEquals(0, result.skippedCount)
        // 対象シフトが 0 件でも、残った管理対象予定を削除できるよう一覧を取得する。
        assertEquals(1, env.api.listCalls)
        assertEquals(0, env.api.createCalls)
        assertEquals(0, env.api.updateCalls)
        assertEquals(0, env.api.deleteCalls)
        assertTrue(env.transport.requests.isEmpty())
        val range = env.api.listRanges.single()
        // fromDate = 2027-01-09: timeMin = 2027-01-08 00:00 +09:00, timeMax = fromDate + 400 日 00:00 +09:00
        assertEquals(Instant.parse("2027-01-07T15:00:00Z"), range.first)
        assertEquals(Instant.parse("2028-02-12T15:00:00Z"), range.second)
        val state = env.service.state.value
        assertEquals(CalendarSyncStatus.CONNECTED, state.status)
        assertEquals(NOW_MS, state.lastSyncedAtEpochMs)
        assertEquals("追加 0 件 / 更新 0 件 / 削除 0 件 / スキップ 0 件", state.lastSummary)
    }

    @Test
    fun shiftsOfDeletedWorkplace_areNotPostedAndNothingIsDeleted() {
        val env = newEnv()
        val cafe = env.addWorkplace("カフェ")
        env.addShift(cafe, jan10, 9 * 60, 17 * 60, "早番")
        env.repository.deleteWorkplace(cafe)
        env.saveTokens()
        env.enable()

        val result = runBlocking { env.service.syncNow() }
        assertEquals(null, result.error)
        assertEquals(0, result.addedCount)
        assertEquals(0, result.updatedCount)
        assertEquals(0, result.deletedCount)
        assertEquals(0, result.skippedCount)
        // 職場が削除済みなら、その職場名の既存予定は管理対象外なので削除もしない。
        assertEquals(1, env.api.listCalls)
        assertEquals(0, env.api.createCalls)
        assertEquals(0, env.api.updateCalls)
        assertEquals(0, env.api.deleteCalls)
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
        // fromDate = 2027-01-09 -> timeMin = 2027-01-08 00:00 +09:00
        assertEquals(Instant.parse("2027-01-07T15:00:00Z"), range.first)
        // timeMax = max(fromDate + 400 日, 最終シフト日 2027-01-10 + 2 日) = 2028-02-13 00:00 +09:00
        assertEquals(Instant.parse("2028-02-12T15:00:00Z"), range.second)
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

    // ---- v0.2.3: 更新（PATCH）・削除（DELETE） ----

    @Test
    fun shiftTimeChanged_updatesExistingEventThroughPatch() {
        val env = newEnv()
        val cafe = env.addWorkplace("カフェ")
        val shiftId = env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "早番")
        env.saveTokens()
        env.enable()
        val first = runBlocking { env.service.syncNow() }
        assertEquals(1, first.addedCount)
        assertEquals(1, env.api.createCalls)
        assertEquals("evt-1", env.api.existing.single().id)

        val original = env.repository.data.value.shifts.single { it.id == shiftId }
        env.repository.updateShift(original.copy(startMinute = 10 * 60, endMinute = 17 * 60))

        val result = runBlocking { env.service.syncNow() }
        assertNull(result.error)
        assertEquals(0, result.addedCount)
        assertEquals(1, result.updatedCount)
        assertEquals(0, result.deletedCount)
        assertEquals(0, result.skippedCount)
        assertEquals(2, env.api.listCalls)
        assertEquals(1, env.api.createCalls)
        assertEquals(1, env.api.updateCalls)
        assertEquals(0, env.api.deleteCalls)
        assertEquals(listOf("access-1"), env.api.updateTokens)

        val update = env.api.updated.single()
        assertEquals("evt-1", update.eventId)
        assertEquals("2027-01-10T10:00:00+09:00", update.startDateTime)
        assertEquals("2027-01-10T17:00:00+09:00", update.endDateTime)
        assertEquals("Asia/Tokyo", update.timeZone)
        assertEquals(mapOf("osb" to "1"), update.privateProperties)

        // 既存予定のタイトルはそのまま（時刻だけ更新される）。
        val stored = env.api.existing.single()
        assertEquals("evt-1", stored.id)
        assertEquals("カフェ", stored.summary)
        assertEquals(Instant.parse("2027-01-10T01:00:00Z"), stored.startInstant)
        assertEquals(Instant.parse("2027-01-10T08:00:00Z"), stored.endInstant)
        assertEquals(mapOf("osb" to "1"), stored.privateProperties)

        val expected = "追加 0 件 / 更新 1 件 / 削除 0 件 / スキップ 0 件"
        assertEquals(expected, env.service.state.value.lastSummary)
        assertEquals(expected, env.store.loadSettings().lastSyncSummary)
        assertNull(env.service.state.value.lastError)
        assertEquals(CalendarSyncStatus.CONNECTED, env.service.state.value.status)

        // 更新後の再実行は完全一致としてスキップされ、二重更新しない。
        val third = runBlocking { env.service.syncNow() }
        assertNull(third.error)
        assertEquals(0, third.addedCount)
        assertEquals(0, third.updatedCount)
        assertEquals(0, third.deletedCount)
        assertEquals(1, third.skippedCount)
        assertEquals(1, env.api.updateCalls)
        assertEquals("追加 0 件 / 更新 0 件 / 削除 0 件 / スキップ 1 件", env.service.state.value.lastSummary)
    }

    @Test
    fun deletedShift_deletesCorrespondingEventAndKeepsOthers() {
        val env = newEnv()
        val cafe = env.addWorkplace("カフェ")
        val firstShiftId = env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "早番")
        env.addShift(cafe, jan11, 10 * 60, 15 * 60, notes = "ランチ")
        env.saveTokens()
        env.enable()
        val first = runBlocking { env.service.syncNow() }
        assertEquals(2, first.addedCount)
        assertEquals(listOf("evt-1", "evt-2"), env.api.existing.map { it.id })

        env.repository.deleteShift(firstShiftId)
        val result = runBlocking { env.service.syncNow() }
        assertNull(result.error)
        assertEquals(0, result.addedCount)
        assertEquals(0, result.updatedCount)
        assertEquals(1, result.deletedCount)
        assertEquals(1, result.skippedCount)
        assertEquals(2, env.api.listCalls)
        assertEquals(0, env.api.updateCalls)
        assertEquals(1, env.api.deleteCalls)
        assertEquals(2, env.api.createCalls)
        assertEquals(listOf("evt-1"), env.api.deletedEventIds)
        assertEquals(listOf("access-1"), env.api.deleteTokens)
        assertEquals(listOf("evt-2"), env.api.existing.map { it.id })

        val expected = "追加 0 件 / 更新 0 件 / 削除 1 件 / スキップ 1 件"
        assertEquals(expected, env.service.state.value.lastSummary)
        assertEquals(expected, env.store.loadSettings().lastSyncSummary)
    }

    @Test
    fun deletingLastShift_deletesItsEventEvenWithZeroTargetShifts() {
        val env = newEnv()
        val cafe = env.addWorkplace("カフェ")
        val shiftId = env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "早番")
        env.saveTokens()
        env.enable()
        val first = runBlocking { env.service.syncNow() }
        assertEquals(1, first.addedCount)
        assertEquals(1, env.api.existing.size)

        env.repository.deleteShift(shiftId)
        val result = runBlocking { env.service.syncNow() }
        assertNull(result.error)
        assertEquals(0, result.addedCount)
        assertEquals(0, result.updatedCount)
        assertEquals(1, result.deletedCount)
        assertEquals(0, result.skippedCount)
        assertEquals(2, env.api.listCalls)
        // 初回同期の 1 回だけで、2 回目は追加しない。
        assertEquals(1, env.api.createCalls)
        assertEquals(0, env.api.updateCalls)
        assertEquals(1, env.api.deleteCalls)
        assertEquals(listOf("evt-1"), env.api.deletedEventIds)
        assertEquals(listOf("access-1"), env.api.deleteTokens)
        assertTrue(env.api.existing.isEmpty())

        val range = env.api.listRanges.last()
        // 対象シフトが 0 件でも fromDate 基準の範囲で一覧を取得する。
        assertEquals(Instant.parse("2027-01-07T15:00:00Z"), range.first)
        assertEquals(Instant.parse("2028-02-12T15:00:00Z"), range.second)

        val expected = "追加 0 件 / 更新 0 件 / 削除 1 件 / スキップ 0 件"
        assertEquals(expected, env.service.state.value.lastSummary)
        assertEquals(expected, env.store.loadSettings().lastSyncSummary)
        assertNull(env.service.state.value.lastError)
        assertEquals(CalendarSyncStatus.CONNECTED, env.service.state.value.status)

        // 削除済みの予定は次の一覧に現れないので、再実行しても二重削除しない。
        val again = runBlocking { env.service.syncNow() }
        assertNull(again.error)
        assertEquals(0, again.addedCount)
        assertEquals(0, again.updatedCount)
        assertEquals(0, again.deletedCount)
        assertEquals(0, again.skippedCount)
        assertEquals(1, env.api.deleteCalls)
        assertEquals("追加 0 件 / 更新 0 件 / 削除 0 件 / スキップ 0 件", env.service.state.value.lastSummary)
    }

    @Test
    fun oneSync_reportsAddedUpdatedDeletedAndSkippedInResultAndSummary() {
        val env = newEnv()
        val cafe = env.addWorkplace("カフェ")
        env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "維持")
        val changeShiftId = env.addShift(cafe, jan11, 9 * 60, 17 * 60, notes = "変更")
        val deleteShiftId = env.addShift(cafe, LocalDate.of(2027, 1, 12), 9 * 60, 17 * 60, notes = "削除")
        env.saveTokens()
        env.enable()
        val first = runBlocking { env.service.syncNow() }
        assertEquals(3, first.addedCount)
        assertEquals(0, first.updatedCount)
        assertEquals(0, first.deletedCount)
        assertEquals(listOf("evt-1", "evt-2", "evt-3"), env.api.existing.map { it.id })

        val changeShift = env.repository.data.value.shifts.single { it.id == changeShiftId }
        env.repository.updateShift(changeShift.copy(startMinute = 10 * 60))
        env.repository.deleteShift(deleteShiftId)
        env.addShift(cafe, LocalDate.of(2027, 1, 13), 18 * 60, 22 * 60, notes = "新規")

        val result = runBlocking { env.service.syncNow() }
        assertNull(result.error)
        assertEquals(1, result.addedCount)
        assertEquals(1, result.updatedCount)
        assertEquals(1, result.deletedCount)
        assertEquals(1, result.skippedCount)
        assertEquals(NOW_MS, result.syncedAtEpochMs)
        assertTrue(result.isSuccess)

        assertEquals("新規", env.api.created.last().description)
        assertEquals("2027-01-13T18:00:00+09:00", env.api.created.last().startDateTime)
        assertEquals("evt-2", env.api.updated.single().eventId)
        assertEquals("2027-01-11T10:00:00+09:00", env.api.updated.single().startDateTime)
        assertEquals(listOf("evt-3"), env.api.deletedEventIds)
        assertEquals(2, env.api.listCalls)
        assertEquals(listOf("evt-1", "evt-2", "evt-4"), env.api.existing.map { it.id })

        val expected = "追加 1 件 / 更新 1 件 / 削除 1 件 / スキップ 1 件"
        assertEquals(expected, env.service.state.value.lastSummary)
        assertEquals(expected, env.store.loadSettings().lastSyncSummary)
        assertNull(env.service.state.value.lastError)
    }

    // ---- v0.2.4: シフト保存後のデバウンス自動同期 ----

    private val fastDebounce = 80L

    /** 条件が満たされるまで実時間で最大 [timeoutMs] 待つ。 */
    private fun waitUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean): Boolean = runBlocking {
        withTimeoutOrNull(timeoutMs) {
            while (!condition()) delay(10)
            true
        } == true
    }

    @Test
    fun scheduleSyncAfterChange_syncsAddedUpdatedAndDeletedOnceAfterDebounce() {
        val env = newEnv(changeDebounceMs = fastDebounce)
        val cafe = env.addWorkplace("カフェ")
        val keepId = env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "変更")
        val deleteId = env.addShift(cafe, jan11, 10 * 60, 15 * 60, notes = "削除")
        env.saveTokens()
        env.enable()
        val first = runBlocking { env.service.syncNow() }
        assertEquals(2, first.addedCount)
        assertEquals(1, env.api.listCalls)

        // ローカル変更（時刻変更・削除・追加）のあと、保存側から予約が飛ぶ想定で 1 回呼ぶ。
        val keep = env.repository.data.value.shifts.single { it.id == keepId }
        env.repository.updateShift(keep.copy(endMinute = 18 * 60))
        env.repository.deleteShift(deleteId)
        env.addShift(cafe, LocalDate.of(2027, 1, 12), 18 * 60, 22 * 60, notes = "新規")
        env.service.scheduleSyncAfterChange()

        val expected = "追加 1 件 / 更新 1 件 / 削除 1 件 / スキップ 0 件"
        assertTrue(waitUntil { env.api.createCalls == 3 && env.api.updateCalls == 1 && env.api.deleteCalls == 1 })
        assertTrue(waitUntil { env.service.state.value.lastSummary == expected })
        // 予約 1 回につき同期は 1 回だけ（初回同期の一覧取得 + 自動同期の一覧取得）。
        assertEquals(2, env.api.listCalls)
        assertEquals("evt-1", env.api.updated.single().eventId)
        assertEquals("2027-01-10T09:00:00+09:00", env.api.updated.single().startDateTime)
        assertEquals("2027-01-10T18:00:00+09:00", env.api.updated.single().endDateTime)
        assertEquals(listOf("evt-2"), env.api.deletedEventIds)
        assertEquals("新規", env.api.created.last().description)
        assertEquals("2027-01-12T18:00:00+09:00", env.api.created.last().startDateTime)
        assertNull(env.service.state.value.lastError)
        assertEquals(CalendarSyncStatus.CONNECTED, env.service.state.value.status)
        assertFalse(env.service.state.value.isSyncing)
        assertEquals(expected, env.store.loadSettings().lastSyncSummary)
        assertEquals(NOW_MS, env.store.loadSettings().lastSyncedAtEpochMs)

        // 追従のための余分な再同期は走らない。
        runBlocking { delay(300) }
        assertEquals(2, env.api.listCalls)
        assertEquals(3, env.api.createCalls)
        env.service.stop()
    }

    @Test
    fun consecutiveScheduleCalls_areCoalescedIntoOneSync() {
        assertEquals(1500L, CalendarSyncService.DEFAULT_CHANGE_SYNC_DEBOUNCE_MS)
        val env = newEnv(changeDebounceMs = 120L)
        val cafe = env.addWorkplace("カフェ")
        env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "早番")
        env.saveTokens()
        env.enable()
        assertEquals(1, runBlocking { env.service.syncNow() }.addedCount)

        for (i in 1..4) {
            env.addShift(cafe, jan10.plusDays(i.toLong()), 9 * 60, 17 * 60, notes = "追加$i")
            env.service.scheduleSyncAfterChange()
            runBlocking { delay(20) }
        }
        assertTrue(waitUntil { env.api.createCalls == 5 })
        val expected = "追加 4 件 / 更新 0 件 / 削除 0 件 / スキップ 1 件"
        assertTrue(waitUntil { env.service.state.value.lastSummary == expected })
        assertEquals(2, env.api.listCalls)
        assertEquals(listOf("追加1", "追加2", "追加3", "追加4"), env.api.created.drop(1).map { it.description })
        assertNull(env.service.state.value.lastError)

        runBlocking { delay(400) }
        assertEquals(2, env.api.listCalls)
        assertEquals(5, env.api.createCalls)
        env.service.stop()
    }

    @Test
    fun scheduleSyncAfterChange_doesNothingWhenDisabledUnconfiguredOrUnauthenticated() {
        // 無効（トークン・認証情報・シフトは揃っているが enabled == false）
        val disabled = newEnv(changeDebounceMs = fastDebounce)
        val cafe1 = disabled.addWorkplace("カフェ")
        disabled.addShift(cafe1, jan10, 9 * 60, 17 * 60, notes = "早番")
        disabled.saveTokens()
        disabled.service.scheduleSyncAfterChange()
        runBlocking { delay(250) }
        assertEquals(0, disabled.api.listCalls)
        assertTrue(disabled.transport.requests.isEmpty())
        assertEquals(CalendarSyncStatus.DISABLED, disabled.service.state.value.status)
        assertNull(disabled.service.state.value.lastError)
        disabled.service.stop()

        // 有効だが認証情報（クライアント ID / シークレット）が未設定
        val noCreds = newEnv(changeDebounceMs = fastDebounce)
        val cafe2 = noCreds.addWorkplace("カフェ")
        noCreds.addShift(cafe2, jan10, 9 * 60, 17 * 60, notes = "早番")
        noCreds.saveTokens()
        noCreds.service.updateSettings(
            noCreds.service.settings.value.copy(enabled = true, clientId = "", clientSecret = ""),
        )
        assertEquals(CalendarSyncStatus.NOT_CONFIGURED, noCreds.service.state.value.status)
        noCreds.service.scheduleSyncAfterChange()
        runBlocking { delay(250) }
        assertEquals(0, noCreds.api.listCalls)
        assertTrue(noCreds.transport.requests.isEmpty())
        assertNull(noCreds.service.state.value.lastError)
        assertNull(noCreds.store.loadSettings().lastError)
        noCreds.service.stop()

        // 有効・認証情報ありだがトークン未保存
        val noTokens = newEnv(changeDebounceMs = fastDebounce)
        val cafe3 = noTokens.addWorkplace("カフェ")
        noTokens.addShift(cafe3, jan10, 9 * 60, 17 * 60, notes = "早番")
        noTokens.enable()
        assertEquals(CalendarSyncStatus.NOT_AUTHENTICATED, noTokens.service.state.value.status)
        noTokens.service.scheduleSyncAfterChange()
        runBlocking { delay(250) }
        assertEquals(0, noTokens.api.listCalls)
        assertTrue(noTokens.transport.requests.isEmpty())
        assertNull(noTokens.service.state.value.lastError)
        assertNull(noTokens.store.loadSettings().lastError)
        noTokens.service.stop()
    }

    @Test
    fun autoSyncFailure_isRecordedInStateWithoutEscapingAndRecoversOnNextChange() {
        val env = newEnv(changeDebounceMs = fastDebounce)
        val cafe = env.addWorkplace("カフェ")
        env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "早番")
        env.saveTokens()
        env.enable()
        env.api.listError = CalendarApiException(
            "Google カレンダー API でエラーが返されました（HTTP 500）: Backend Error",
            statusCode = 500,
        )

        // 予約は呼び出し元へ例外を投げず、失敗は既存の lastError / state に乗る。
        env.service.scheduleSyncAfterChange()
        assertTrue(waitUntil { env.service.state.value.status == CalendarSyncStatus.ERROR })
        val state = env.service.state.value
        assertFalse(state.isSyncing)
        assertEquals("エラー", state.statusLabel)
        assertTrue(state.lastError!!.contains("HTTP 500"))
        assertNull(state.lastSyncedAtEpochMs)
        assertTrue(env.service.settings.value.lastError!!.contains("Backend Error"))
        assertTrue(env.store.loadSettings().lastError!!.contains("Backend Error"))
        assertEquals(1, env.api.listCalls)
        assertEquals(0, env.api.createCalls)

        // 失敗後もワーカーは止まらず、次の変更で再試行して回復できる。
        env.api.listError = null
        env.service.scheduleSyncAfterChange()
        assertTrue(waitUntil { env.api.created.size == 1 && env.service.state.value.status == CalendarSyncStatus.CONNECTED })
        assertNull(env.service.state.value.lastError)
        assertNull(env.store.loadSettings().lastError)
        assertEquals(1, env.api.createCalls)
        assertEquals("追加 1 件 / 更新 0 件 / 削除 0 件 / スキップ 0 件", env.service.state.value.lastSummary)
        env.service.stop()
    }

    @Test
    fun scheduleDuringInFlightSync_waitsForCompletionAndFollowsUpOnceWithLatestState() {
        val env = newEnv(changeDebounceMs = fastDebounce)
        val cafe = env.addWorkplace("カフェ")
        val changedId = env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "変更")
        val deletedId = env.addShift(cafe, jan11, 10 * 60, 15 * 60, notes = "削除")
        env.saveTokens()
        env.enable()

        val gate = CountDownLatch(1)
        env.api.listGate = gate
        runBlocking {
            val firstSync = async(Dispatchers.Default) { env.service.syncNow() }
            // 最初の同期が一覧取得で止まっている間に、ローカル変更と予約を重ねる。
            assertTrue(withTimeoutOrNull(5_000L) { while (env.api.listCalls < 1) delay(5); true } == true)
            assertTrue(env.service.state.value.isSyncing)

            val changed = env.repository.data.value.shifts.single { it.id == changedId }
            env.repository.updateShift(changed.copy(startMinute = 10 * 60))
            env.repository.deleteShift(deletedId)
            env.addShift(cafe, LocalDate.of(2027, 1, 12), 18 * 60, 22 * 60, notes = "新規")
            repeat(3) {
                env.service.scheduleSyncAfterChange()
                delay(15)
            }
            // 予約が発火しても mutex 待ちになり、最初の同期と並行実行はされない。
            delay(fastDebounce + 120L)
            assertEquals(1, env.api.listCalls)
            assertEquals(0, env.api.createCalls)
            assertTrue(env.service.state.value.isSyncing)

            gate.countDown()
            val first = firstSync.await()
            assertEquals(2, first.addedCount)

            val expected = "追加 1 件 / 更新 1 件 / 削除 1 件 / スキップ 0 件"
            assertTrue(
                withTimeoutOrNull(5_000L) {
                    while (env.api.updateCalls < 1 || env.api.deleteCalls < 1 || env.api.createCalls < 3 || env.service.state.value.lastSummary != expected) {
                        delay(10)
                    }
                    true
                } == true,
            )
            // 初回同期 + 追従同期の 1 回だけ。連続予約は 1 回の追従にまとまる。
            assertEquals(2, env.api.listCalls)
            assertEquals(3, env.api.createCalls)
            assertEquals(1, env.api.updateCalls)
            assertEquals(1, env.api.deleteCalls)
            assertEquals("evt-1", env.api.updated.single().eventId)
            assertEquals("2027-01-10T10:00:00+09:00", env.api.updated.single().startDateTime)
            assertEquals("2027-01-10T17:00:00+09:00", env.api.updated.single().endDateTime)
            assertEquals(listOf("evt-2"), env.api.deletedEventIds)
            assertEquals("新規", env.api.created.last().description)
            assertNull(env.service.state.value.lastError)
            assertFalse(env.service.state.value.isSyncing)
            assertEquals(CalendarSyncStatus.CONNECTED, env.service.state.value.status)

            delay(350)
            assertEquals(2, env.api.listCalls)
            assertEquals(3, env.api.createCalls)
        }
        env.service.stop()
    }

    @Test
    fun disablingOrStopping_cancelsPendingAutoSyncWithoutCommunication() {
        val disabled = newEnv(changeDebounceMs = 300L)
        val cafe1 = disabled.addWorkplace("カフェ")
        disabled.addShift(cafe1, jan10, 9 * 60, 17 * 60, notes = "早番")
        disabled.saveTokens()
        disabled.enable()
        disabled.service.scheduleSyncAfterChange()
        runBlocking { delay(40) }
        disabled.service.updateSettings(disabled.service.settings.value.copy(enabled = false))
        runBlocking { delay(650) }
        assertEquals(0, disabled.api.listCalls)
        assertTrue(disabled.transport.requests.isEmpty())
        assertEquals(CalendarSyncStatus.DISABLED, disabled.service.state.value.status)
        assertNull(disabled.store.loadSettings().lastError)
        disabled.service.stop()

        val stopped = newEnv(changeDebounceMs = 300L)
        val cafe2 = stopped.addWorkplace("カフェ")
        stopped.addShift(cafe2, jan10, 9 * 60, 17 * 60, notes = "早番")
        stopped.saveTokens()
        stopped.enable()
        stopped.service.scheduleSyncAfterChange()
        runBlocking { delay(40) }
        stopped.service.stop()
        runBlocking { delay(650) }
        assertEquals(0, stopped.api.listCalls)
        assertTrue(stopped.transport.requests.isEmpty())
        assertNull(stopped.store.loadSettings().lastError)
    }

    @Test
    fun restartingScheduler_doesNotCancelPendingAutoSync() {
        val env = newEnv(changeDebounceMs = 120L)
        val cafe = env.addWorkplace("カフェ")
        env.addShift(cafe, jan10, 9 * 60, 17 * 60, notes = "早番")
        env.saveTokens()
        env.enable()
        env.service.scheduleSyncAfterChange()
        // 設定変更などで startScheduler が呼び直されても、編集直後の予約は消えない。
        env.service.startScheduler()
        env.service.startScheduler()
        assertTrue(waitUntil { env.api.createCalls == 1 })
        assertEquals(1, env.api.listCalls)
        assertEquals("追加 1 件 / 更新 0 件 / 削除 0 件 / スキップ 0 件", env.service.state.value.lastSummary)
        env.service.stop()
    }

    private companion object {
        // 2027-01-09T12:00:00+09:00 (2027-01-09T03:00:00Z) — jan10 / jan11 より前
        const val NOW_MS = 1_799_463_600_000L
        const val NOW_SECONDS = NOW_MS / 1000L
    }
}
