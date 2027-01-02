package com.terryblossom.openshiftboard.desktop.calendar

import kotlinx.serialization.Serializable

/**
 * Google カレンダー連携の設定。`calendar-sync.json` に保存する。
 * 既定は無効（`enabled = false`）で、無効のあいだは外部 HTTP 通信を一切行わない。
 */
@Serializable
data class CalendarSyncSettings(
    val enabled: Boolean = false,
    val autoSyncOnStartup: Boolean = false,
    val autoSyncIntervalMinutes: Int = 0,
    val includePastShifts: Boolean = false,
    val calendarId: String = "primary",
    val clientId: String = "",
    val clientSecret: String = "",
    val lastSyncedAtEpochMs: Long? = null,
    val lastSyncSummary: String? = null,
    val lastError: String? = null,
) {
    /** クライアント ID とシークレットが揃っているか。 */
    val hasCredentials: Boolean get() = clientId.isNotBlank() && clientSecret.isNotBlank()

    companion object {
        val ALLOWED_INTERVALS: List<Int> = listOf(0, 15, 30, 60, 360)

        fun intervalLabel(minutes: Int): String = when (minutes) {
            0 -> "オフ"
            15 -> "15分"
            30 -> "30分"
            60 -> "60分"
            360 -> "6時間"
            else -> "オフ"
        }
    }
}

/** OAuth 2.0 のトークン。`calendar-oauth-token.json` にのみ保存し、リポジトリには含めない。 */
@Serializable
data class OAuthTokens(
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtEpochSecond: Long = 0L,
    val scope: String = "",
)

/** 1 回の同期結果。 */
data class CalendarSyncResult(
    val addedCount: Int,
    val skippedCount: Int,
    val syncedAtEpochMs: Long,
    val error: String? = null,
    val updatedCount: Int = 0,
    val deletedCount: Int = 0,
) {
    val isSuccess: Boolean get() = error == null
}

/** 設定画面に表示する連携状態。 */
enum class CalendarSyncStatus(val label: String) {
    DISABLED("無効"),
    NOT_CONFIGURED("未設定"),
    NOT_AUTHENTICATED("未認証"),
    CONNECTED("連携済み"),
    SYNCING("同期中"),
    ERROR("エラー"),
}

/** UI 用の StateFlow モデル。 */
data class CalendarSyncState(
    val status: CalendarSyncStatus = CalendarSyncStatus.DISABLED,
    val isSyncing: Boolean = false,
    val isAuthenticating: Boolean = false,
    val hasTokens: Boolean = false,
    val lastSyncedAtEpochMs: Long? = null,
    val lastSummary: String? = null,
    val lastError: String? = null,
) {
    /** 画面に出す状態ラベル（認証処理中は「認証中」を優先表示する）。 */
    val statusLabel: String
        get() = when {
            isAuthenticating -> "認証中"
            isSyncing -> "同期中"
            else -> status.label
        }
}
