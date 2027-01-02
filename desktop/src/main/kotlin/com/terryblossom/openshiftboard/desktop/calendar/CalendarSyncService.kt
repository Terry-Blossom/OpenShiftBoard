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
) {
    private val mutex = Mutex()
    private var schedulerJob: Job? = null
    private var startupSyncDone = false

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
    }

    /** 「今すぐ反映」。無効・未設定・未認証のときは通信せずエラーを返す。 */
    suspend fun syncNow(): CalendarSyncResult = mutex.withLock {
        val current = _settings.value
        val nowMs = clock()
        if (!current.enabled) {
            return@withLock CalendarSyncResult(
                addedCount = 0,
                skippedCount = 0,
                syncedAtEpochMs = nowMs,
                error = "Google カレンダー連携が無効です。連携を有効にしてから実行してください。",
            )
        }
        if (!current.hasCredentials) {
            return@withLock failSync(
                "クライアント ID とクライアントシークレットを設定して「保存」してから実行してください。",
                nowMs,
            )
        }
        val hasTokens = runCatching { tokenProvider.hasTokens() }.getOrDefault(false)
        if (!hasTokens) {
            return@withLock failSync(
                "Google アカウントと連携されていません。「Google アカウントで連携」を押して認証してください。",
                nowMs,
            )
        }

        _state.update { it.copy(isSyncing = true) }
        refreshState()
        return@withLock try {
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

    /** 自動反映スケジューラを停止する（画面の onDispose から呼ぶ）。 */
    fun stop() {
        stopScheduler()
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
