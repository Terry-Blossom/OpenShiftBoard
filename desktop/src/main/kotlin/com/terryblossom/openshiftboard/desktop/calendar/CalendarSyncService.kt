package com.terryblossom.openshiftboard.desktop.calendar

import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import com.terryblossom.openshiftboard.domain.CalendarSyncPlanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.net.URI
import java.time.Instant
import java.time.ZoneId

/** 設定不備など、利用者向けメッセージを持つ同期エラー。 */
class CalendarSyncException(message: String) : Exception(message)

/** アクセストークンの取得手段（期限切れならリフレッシュする）。テストでは差し替える。 */
interface CalendarTokenProvider {
    fun hasTokens(): Boolean
    fun invalidateTokens()
    suspend fun validAccessToken(
        settings: CalendarSyncSettings,
        forceRefresh: Boolean = false,
    ): String
}

/**
 * `calendar-oauth-token.json` のトークンを管理する既定のプロバイダー。
 * 有効期限の 60 秒前からリフレッシュし、`invalid_grant` ではトークンを破棄して再認証を促す。
 */
class OAuthTokenProvider(
    private val oauthClient: GoogleOAuthClient,
    private val store: CalendarSyncStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : CalendarTokenProvider {
    override fun hasTokens(): Boolean = store.loadTokens() != null

    override fun invalidateTokens() {
        runCatching { store.clearTokens() }
    }

    override suspend fun validAccessToken(
        settings: CalendarSyncSettings,
        forceRefresh: Boolean,
    ): String {
        val tokens = store.loadTokens()
        if (tokens == null || (tokens.accessToken.isBlank() && tokens.refreshToken.isBlank())) {
            throw CalendarReauthException(
                "Google アカウントと連携されていません。「Google アカウントで連携」を押して認証してください。",
            )
        }
        val nowSeconds = clock() / 1000L
        val needsRefresh = forceRefresh ||
            tokens.accessToken.isBlank() ||
            tokens.expiresAtEpochSecond - EXPIRY_MARGIN_SECONDS <= nowSeconds
        if (!needsRefresh) return tokens.accessToken
        if (tokens.refreshToken.isBlank()) {
            invalidateTokens()
            throw CalendarReauthException(
                "認証の有効期限が切れました。もう一度「Google アカウントで連携」から再認証してください。",
            )
        }
        val refreshed = try {
            oauthClient.refreshAccessToken(settings.clientId, settings.clientSecret, tokens.refreshToken)
        } catch (error: OAuthException) {
            if (error.isInvalidGrant) {
                invalidateTokens()
                throw CalendarReauthException(
                    "認証の有効期限が切れました（invalid_grant）。もう一度「Google アカウントで連携」から再認証してください。",
                    error,
                )
            }
            throw error
        }
        store.saveTokens(refreshed)
        return refreshed.accessToken
    }

    companion object {
        const val EXPIRY_MARGIN_SECONDS = 60L
    }
}

/**
 * OpenShiftBoard のシフトを Google カレンダーへ同期（追加・更新・削除）するサービス。
 *
 * - `Mutex` で同期の同時実行を防ぐ。
 * - `enabled == false` のときはトークン取得・API 呼び出しを一切行わず、通信ゼロで返る。
 * - 有効・設定済み・認証済みなら必ず一覧を取得して差分を計画し、追加（POST）・時刻更新（PATCH）・削除（DELETE）する（冪等）。
 * - 対象シフトが 0 件でも一覧を取得し、管理対象の残存予定を削除できる。
 * - 成功・失敗は `calendar-sync.json` に永続化し、UI 用の [state] を更新する。
 * - [scheduleSyncAfterChange] はシフト・職場などのローカル変更後にデバウンス付きで自動同期を予約する
 *   （有効・設定済み・認証済みのときだけ動く）。
 */
class CalendarSyncService(
    private val repository: DesktopRepository,
    private val store: CalendarSyncStore,
    private val apiClient: CalendarApiClient,
    private val tokenProvider: CalendarTokenProvider,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val oauthClient: GoogleOAuthClient? = null,
    private val openBrowser: (String) -> Unit = { url -> openSystemBrowser(url) },
    private val changeDebounceMs: Long = DEFAULT_CHANGE_SYNC_DEBOUNCE_MS,
) {
    private val mutex = Mutex()
    private var schedulerJob: Job? = null
    private var startupSyncDone = false

    /** ローカル変更後のデバウンス自動同期ワーカー。実行中・待機中はこの 1 ジョブだけが走る。 */
    private var debouncedSyncJob: Job? = null

    /**
     * 自動同期の予約状態。[autoSyncLock] で守る。
     *
     * - [autoSyncRequestVersion] はローカル変更のたびに増える版数。
     * - [autoSyncHandledVersion] は「同期開始時に読み込んだデータへ反映済み」の版数。
     * - ワーカーは版数が進んでいる間だけ、最後の変更から [changeDebounceMs] 静かになるのを待って同期する。
     */
    private val autoSyncLock = Any()
    private var autoSyncRequestVersion = 0L
    private var autoSyncHandledVersion = 0L
    private var autoSyncLastChangeNanos = 0L
    private var autoSyncWorkerRunning = false
    private var autoSyncWorkerId = 0L

    /**
     * 自動反映スケジューラ専用のスコープ。画面のコンポジションスコープには依存しない
     * （画面を離れても動き続け、UI テストの仮想時計にも影響されない）。[stop] / [stopScheduler] でジョブを止める。
     */
    private val schedulerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _settings = MutableStateFlow(store.loadSettings())
    val settings: StateFlow<CalendarSyncSettings> = _settings.asStateFlow()

    private val _state = MutableStateFlow(CalendarSyncState())
    val state: StateFlow<CalendarSyncState> = _state.asStateFlow()

    init {
        refreshState()
    }

    /** 設定を保存して状態を更新する。空のカレンダー ID は `primary` に戻し、間隔は既定値以外を 0 に倒す。 */
    @Synchronized
    fun updateSettings(newSettings: CalendarSyncSettings) {
        val prev = _settings.value
        val calendarId = newSettings.calendarId.trim().ifBlank { "primary" }
        val clientId = newSettings.clientId.trim()
        val clientSecret = newSettings.clientSecret.trim()
        val normalized = newSettings.copy(
            calendarId = calendarId,
            clientId = clientId,
            clientSecret = clientSecret,
            autoSyncIntervalMinutes = if (newSettings.autoSyncIntervalMinutes in CalendarSyncSettings.ALLOWED_INTERVALS) {
                newSettings.autoSyncIntervalMinutes
            } else {
                0
            },
            lastSyncedAtEpochMs = prev.lastSyncedAtEpochMs,
            lastSyncSummary = prev.lastSyncSummary,
        )
        val credentialsChanged = clientId != prev.clientId ||
            clientSecret != prev.clientSecret ||
            calendarId != prev.calendarId
        val updated = normalized.copy(lastError = if (credentialsChanged) null else prev.lastError)
        store.saveSettings(updated)
        _settings.value = updated
        refreshState()
        if (!updated.enabled) cancelDebouncedSync()
    }

    /**
     * シフト・職場などのローカル変更直後に呼ぶ自動同期の予約。
     *
     * - 連携が無効・認証情報未設定・トークン未保存のときは何もしない（通信もジョブ起動もしない）。
     * - 連続して呼ばれたときは、最後の変更から [changeDebounceMs] 経過するのを待って 1 回だけ同期する。
     * - 同期中（[mutex] 保持中）に予約が発火した場合は、実行中の同期の完了を待ってから
     *   最新の状態で 1 回だけ追従同期する。同期中にさらに変更が来ても追従は 1 回にまとまる。
     * - 同期の失敗は [state] / `lastError` に記録し、呼び出し元（シフト保存側）へ例外を投げない。
     *   [CancellationException] だけは再スローしてワーカーを止める。
     */
    @Synchronized
    fun scheduleSyncAfterChange() {
        val current = _settings.value
        if (!current.enabled || !current.hasCredentials) return
        val hasTokens = runCatching { tokenProvider.hasTokens() }.getOrDefault(false)
        if (!hasTokens) return
        var launchWorkerId: Long? = null
        synchronized(autoSyncLock) {
            autoSyncRequestVersion += 1L
            autoSyncLastChangeNanos = System.nanoTime()
            if (!autoSyncWorkerRunning) {
                autoSyncWorkerRunning = true
                autoSyncWorkerId += 1L
                launchWorkerId = autoSyncWorkerId
            }
        }
        launchWorkerId?.let { workerId ->
            debouncedSyncJob = schedulerScope.launch { runAutoSyncLoop(workerId) }
        }
    }

    /** 「今すぐ反映」。無効・未設定・未認証のときは通信せずエラーを返す。 */
    suspend fun syncNow(): CalendarSyncResult = mutex.withLock { syncNowLocked() }

    /** [mutex] を保持した状態で同期 1 回分を実行する。 */
    private suspend fun syncNowLocked(): CalendarSyncResult {
        val current = _settings.value
        val nowMs = clock()
        if (!current.enabled) {
            return CalendarSyncResult(
                addedCount = 0,
                skippedCount = 0,
                syncedAtEpochMs = nowMs,
                error = "Google カレンダー連携が無効です。連携を有効にしてから実行してください。",
            )
        }
        if (!current.hasCredentials) {
            return failSync(
                "クライアント ID とクライアントシークレットを設定して「保存」してから実行してください。",
                nowMs,
            )
        }
        val hasTokens = runCatching { tokenProvider.hasTokens() }.getOrDefault(false)
        if (!hasTokens) {
            return failSync(
                "Google アカウントと連携されていません。「Google アカウントで連携」を押して認証してください。",
                nowMs,
            )
        }

        _state.update { it.copy(isSyncing = true) }
        refreshState()
        return try {
            withContext(ioDispatcher) { performSync(current) }
        } catch (e: CancellationException) {
            _state.update { it.copy(isSyncing = false) }
            refreshState()
            throw e
        } catch (e: CalendarApiAuthException) {
            runCatching { tokenProvider.invalidateTokens() }
            _state.update { it.copy(isSyncing = false) }
            failSync(e.message ?: "Google カレンダー API の認証に失敗しました（HTTP 401）。再認証してください。", clock())
        } catch (e: CalendarReauthException) {
            runCatching { tokenProvider.invalidateTokens() }
            _state.update { it.copy(isSyncing = false) }
            failSync(e.message ?: "再認証が必要です。「Google アカウントで連携」からやり直してください。", clock())
        } catch (e: Throwable) {
            _state.update { it.copy(isSyncing = false) }
            failSync(messageFor(e), clock())
        }
    }

    /**
     * デバウンス付き自動同期ワーカー。1 つの版数について 1 回だけ同期する。
     *
     * 同期の開始前に、その時点の要求版数を「反映済み」として確定してから [performSync] で最新データを読む。
     * 同期中に届いた変更は版数が進んだまま残るので、完了後にもう一度だけデバウンス待ち→同期を行う
     * （連続編集がまとめて 1 回の追従同期になる）。
     */
    private suspend fun runAutoSyncLoop(workerId: Long) {
        try {
            while (true) {
                waitForDebounce()
                val pending = synchronized(autoSyncLock) { autoSyncRequestVersion > autoSyncHandledVersion }
                if (!pending) {
                    markWorkerStopped(workerId)
                    return
                }
                val current = _settings.value
                val hasTokens = runCatching { tokenProvider.hasTokens() }.getOrDefault(false)
                if (!current.enabled || !current.hasCredentials || !hasTokens) {
                    markWorkerStopped(workerId)
                    return
                }
                var handledAtStart = 0L
                mutex.withLock {
                    handledAtStart = synchronized(autoSyncLock) {
                        autoSyncHandledVersion = autoSyncRequestVersion
                        autoSyncRequestVersion
                    }
                    syncQuietlyLocked()
                }
                val finished = synchronized(autoSyncLock) {
                    if (autoSyncRequestVersion > handledAtStart) {
                        false
                    } else if (autoSyncWorkerId == workerId) {
                        autoSyncWorkerRunning = false
                        true
                    } else {
                        // 停止・再起動で世代が替わっている（このワーカーはもう役目を終える）。
                        true
                    }
                }
                if (finished) return
            }
        } catch (e: CancellationException) {
            markWorkerStopped(workerId)
            throw e
        } catch (_: Throwable) {
            // 予期しない失敗でも、次回の変更で自動同期を再開できるようにする。
            markWorkerStopped(workerId)
        }
    }

    /** 最後のローカル変更から [changeDebounceMs] 経過するまで待つ。待機中に変更があれば待ち直す。 */
    private suspend fun waitForDebounce() {
        while (true) {
            val lastChangeNanos = synchronized(autoSyncLock) {
                if (autoSyncRequestVersion <= autoSyncHandledVersion) return
                autoSyncLastChangeNanos
            }
            val elapsedMs = (System.nanoTime() - lastChangeNanos) / 1_000_000L
            val remainingMs = changeDebounceMs - elapsedMs
            if (remainingMs <= 0L) return
            delay(remainingMs)
        }
    }

    /** [mutex] 保持中に呼ぶ。失敗は [state] / `lastError` に記録され、例外は外へ漏れない。 */
    private suspend fun syncQuietlyLocked() {
        try {
            syncNowLocked()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // syncNowLocked が failSync / state 更新を済ませている。保存側へは伝播させない。
        }
    }

    private fun markWorkerStopped(workerId: Long) {
        synchronized(autoSyncLock) {
            if (autoSyncWorkerId == workerId) autoSyncWorkerRunning = false
        }
    }

    /** 待機中・実行中のデバウンス自動同期を止め、未処理の変更要求は消化済みにして捨てる。 */
    private fun cancelDebouncedSync() {
        debouncedSyncJob?.cancel()
        debouncedSyncJob = null
        synchronized(autoSyncLock) {
            autoSyncHandledVersion = autoSyncRequestVersion
            autoSyncWorkerRunning = false
            autoSyncWorkerId += 1L
        }
    }

    private suspend fun performSync(current: CalendarSyncSettings): CalendarSyncResult {
        // 別プロセス（MCP サーバー）が追加・変更したシフトも反映できるよう、ディスクの最新内容を取り込んでから読む。
        val data = repository.syncFromDisk()
        val fromDate = if (current.includePastShifts) {
            null
        } else {
            Instant.ofEpochMilli(clock()).atZone(ZoneId.of(CalendarSyncPlanner.TIME_ZONE_ID)).toLocalDate()
        }
        val probe = CalendarSyncPlanner.plan(data.shifts, data.workplaces, emptyList(), fromDate = fromDate)
        // 対象シフトが 0 件（最後のシフトを削除した場合を含む）でも一覧を取得して、残った管理対象予定を削除する。
        val accessToken = tokenProvider.validAccessToken(current)
        val existing = apiClient.listEvents(current.calendarId, accessToken, probe.timeMin, probe.timeMax)
        val plan = CalendarSyncPlanner.plan(data.shifts, data.workplaces, existing, fromDate = fromDate)
        var added = 0
        var updated = 0
        var deleted = 0
        val skipped = plan.skippedCount
        for (update in plan.toUpdate) {
            apiClient.updateEvent(current.calendarId, accessToken, update)
            updated++
        }
        for (eventId in plan.toDeleteIds) {
            apiClient.deleteEvent(current.calendarId, accessToken, eventId)
            deleted++
        }
        for (draft in plan.toCreate) {
            apiClient.createEvent(current.calendarId, accessToken, draft)
            added++
        }
        val now = clock()
        val summary = "追加 $added 件 / 更新 $updated 件 / 削除 $deleted 件 / スキップ $skipped 件"
        val prev = _settings.value
        val updatedSettings = prev.copy(
            lastSyncedAtEpochMs = now,
            lastSyncSummary = summary,
            lastError = null,
        )
        runCatching { store.saveSettings(updatedSettings) }
        _settings.value = updatedSettings
        _state.update { it.copy(isSyncing = false) }
        refreshState()
        return CalendarSyncResult(
            addedCount = added,
            skippedCount = skipped,
            syncedAtEpochMs = now,
            error = null,
            updatedCount = updated,
            deletedCount = deleted,
        )
    }

    /** 「Google アカウントで連携」。成功したら true。失敗理由は [state] の `lastError` に日本語で入る。 */
    suspend fun authorizeWithGoogle(): Boolean {
        val current = _settings.value
        if (!current.hasCredentials) {
            recordAuthError("クライアント ID とクライアントシークレットを設定して「保存」してから連携してください。")
            return false
        }
        val client = oauthClient
        if (client == null) {
            recordAuthError("OAuth クライアントが初期化されていないため連携できません。")
            return false
        }
        _state.update { it.copy(isAuthenticating = true) }
        refreshState()
        return try {
            val tokens = withContext(ioDispatcher) {
                client.authorize(
                    clientId = current.clientId,
                    clientSecret = current.clientSecret,
                    openBrowser = { url -> openBrowser(url) },
                )
            }
            store.saveTokens(tokens)
            val prev = _settings.value
            val updated = prev.copy(lastError = null)
            runCatching { store.saveSettings(updated) }
            _settings.value = updated
            _state.update { it.copy(isAuthenticating = false) }
            refreshState()
            true
        } catch (e: CancellationException) {
            _state.update { it.copy(isAuthenticating = false) }
            refreshState()
            throw e
        } catch (e: Throwable) {
            _state.update { it.copy(isAuthenticating = false) }
            val message = when (e) {
                is OAuthException, is OAuthStateException, is OAuthCallbackException, is OAuthTimeoutException ->
                    e.message?.takeIf { it.isNotBlank() } ?: "Google アカウントとの連携に失敗しました。"
                else -> "Google アカウントとの連携に失敗しました: ${e.message ?: e.javaClass.simpleName}"
            }
            recordAuthError(message)
            false
        }
    }

    /** 「連携を解除」。保存済みトークンを削除する（設定やシフトは消さない）。 */
    @Synchronized
    fun disconnectGoogle() {
        runCatching { store.clearTokens() }
        cancelDebouncedSync()
        val prev = _settings.value
        val updated = prev.copy(lastError = null)
        runCatching { store.saveSettings(updated) }
        _settings.value = updated
        refreshState()
    }

    /**
     * 起動時 1 回・定期ループの自動反映を開始する。既存のスケジューラがあれば止めてから開始する。
     * 無効、または自動反映が両方オフなら何もしない（通信もスケジュールもしない）。
     *
     * 起動時の自動反映はこのサービス（＝アプリの起動 1 回）につき 1 回だけ実行する。
     * 設定変更で [startScheduler] が呼び直されても、起動時同期を繰り返さない。
     */
    fun startScheduler() {
        stopScheduler()
        val current = _settings.value
        if (!current.enabled) return
        val runStartupSync = current.autoSyncOnStartup && !startupSyncDone
        val intervalMinutes = current.autoSyncIntervalMinutes
        if (!runStartupSync && intervalMinutes <= 0) return
        schedulerJob = schedulerScope.launch {
            if (runStartupSync) {
                startupSyncDone = true
                syncNow()
            }
            if (intervalMinutes > 0) {
                while (isActive) {
                    delay(intervalMinutes * 60_000L)
                    syncNow()
                }
            }
        }
    }

    fun stopScheduler() {
        schedulerJob?.cancel()
        schedulerJob = null
    }

    /**
     * 自動反映スケジューラとデバウンス自動同期の待機を停止する（画面の onDispose から呼ぶ）。
     * [startScheduler] の再呼び出しではデバウンス自動同期は止めない（編集直後の予約を消さないため）。
     */
    fun stop() {
        stopScheduler()
        cancelDebouncedSync()
    }

    private fun failSync(message: String, nowMs: Long): CalendarSyncResult {
        val prev = _settings.value
        val updated = prev.copy(lastError = message)
        runCatching { store.saveSettings(updated) }
        _settings.value = updated
        _state.update { it.copy(isSyncing = false) }
        refreshState()
        return CalendarSyncResult(addedCount = 0, skippedCount = 0, syncedAtEpochMs = nowMs, error = message)
    }

    private fun recordAuthError(message: String) {
        val prev = _settings.value
        val updated = prev.copy(lastError = message)
        runCatching { store.saveSettings(updated) }
        _settings.value = updated
        _state.update { it.copy(isSyncing = false, isAuthenticating = false) }
        refreshState()
    }

    private fun messageFor(error: Throwable): String {
        val raw = error.message?.trim().orEmpty()
        return when (error) {
            is CalendarApiException, is OAuthException, is CalendarReauthException, is CalendarSyncException ->
                raw.ifEmpty { "Google カレンダーとの通信に失敗しました。" }
            else -> "Google カレンダーの同期中にエラーが発生しました: ${raw.ifEmpty { error.javaClass.simpleName }}"
        }
    }

    private fun refreshState() {
        val current = _settings.value
        val previous = _state.value
        val hasTokens = runCatching { tokenProvider.hasTokens() }.getOrDefault(false)
        val syncing = previous.isSyncing
        val authenticating = previous.isAuthenticating
        val status = when {
            !current.enabled -> CalendarSyncStatus.DISABLED
            syncing -> CalendarSyncStatus.SYNCING
            !current.hasCredentials -> CalendarSyncStatus.NOT_CONFIGURED
            !hasTokens -> CalendarSyncStatus.NOT_AUTHENTICATED
            current.lastError != null -> CalendarSyncStatus.ERROR
            else -> CalendarSyncStatus.CONNECTED
        }
        _state.value = CalendarSyncState(
            status = status,
            isSyncing = syncing,
            isAuthenticating = authenticating,
            hasTokens = hasTokens,
            lastSyncedAtEpochMs = current.lastSyncedAtEpochMs,
            lastSummary = current.lastSyncSummary,
            lastError = if (syncing || authenticating) null else current.lastError,
        )
    }

    companion object {
        /** ローカル変更後、自動同期を始めるまでの既定のデバウンス時間（ミリ秒）。 */
        const val DEFAULT_CHANGE_SYNC_DEBOUNCE_MS = 1500L

        /** 実運用の依存（JDK 標準 HTTP・ループバック HttpServer）でサービスを作る。 */
        fun createDefault(
            repository: DesktopRepository,
            clock: () -> Long = { System.currentTimeMillis() },
        ): CalendarSyncService {
            val store = CalendarSyncStore.forDataFile(repository.dataFilePath)
            val oauthClient = GoogleOAuthClient(JdkOAuthHttpTransport(), clock)
            val tokenProvider = OAuthTokenProvider(oauthClient, store, clock)
            val apiClient = HttpGoogleCalendarApiClient()
            return CalendarSyncService(
                repository = repository,
                store = store,
                apiClient = apiClient,
                tokenProvider = tokenProvider,
                clock = clock,
                oauthClient = oauthClient,
                openBrowser = { url -> openSystemBrowser(url) },
            )
        }

        /** 既定のブラウザーで認証 URL を開く。 */
        internal fun openSystemBrowser(url: String) {
            try {
                if (!Desktop.isDesktopSupported()) {
                    throw IllegalStateException("デスクトップ環境が利用できません")
                }
                val desktop = Desktop.getDesktop()
                if (!desktop.isSupported(Desktop.Action.BROWSE)) {
                    throw IllegalStateException("ブラウザーを開く操作に対応していません")
                }
                desktop.browse(URI.create(url))
            } catch (error: Exception) {
                throw CalendarSyncException(
                    "ブラウザーを開けませんでした: ${error.message ?: error.javaClass.simpleName}",
                )
            }
        }
    }
}
