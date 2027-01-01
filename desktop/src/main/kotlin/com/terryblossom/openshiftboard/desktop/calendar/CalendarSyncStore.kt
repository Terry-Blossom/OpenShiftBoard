package com.terryblossom.openshiftboard.desktop.calendar

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions

/** `client_secret_*.json` から読み取った OAuth クライアント情報。 */
data class ClientSecretCredentials(
    val clientId: String,
    val clientSecret: String,
)

/** `client_secret_*.json` の読み込みに失敗したことを示す例外（メッセージは日本語）。 */
class ClientSecretParseException(message: String) : Exception(message)

/**
 * Google カレンダー連携の設定とトークンをデータディレクトリ（`data.json` と同じフォルダ）に保存する。
 *
 * - 設定: `calendar-sync.json`
 * - トークン: `calendar-oauth-token.json`（POSIX では owner-only 権限を best-effort で設定）
 * - 書き込みは同じフォルダ内の一時ファイル経由でアトミックに置き換える。
 */
class CalendarSyncStore(private val directory: Path) {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    val settingsFile: Path = directory.resolve(SETTINGS_FILE_NAME)
    val tokenFile: Path = directory.resolve(TOKEN_FILE_NAME)

    fun loadSettings(): CalendarSyncSettings {
        if (!Files.exists(settingsFile)) return CalendarSyncSettings()
        return try {
            val text = String(Files.readAllBytes(settingsFile), Charsets.UTF_8)
            json.decodeFromString<CalendarSyncSettings>(text)
        } catch (_: Exception) {
            CalendarSyncSettings()
        }
    }

    fun saveSettings(settings: CalendarSyncSettings) {
        val bytes = json.encodeToString(settings).toByteArray(Charsets.UTF_8)
        writeAtomically(settingsFile, bytes, ownerOnly = true)
    }

    fun loadTokens(): OAuthTokens? {
        if (!Files.exists(tokenFile)) return null
        return try {
            val text = String(Files.readAllBytes(tokenFile), Charsets.UTF_8)
            val tokens = json.decodeFromString<OAuthTokens>(text)
            if (tokens.accessToken.isBlank() && tokens.refreshToken.isBlank()) null else tokens
        } catch (_: Exception) {
            null
        }
    }

    fun saveTokens(tokens: OAuthTokens) {
        val bytes = json.encodeToString(tokens).toByteArray(Charsets.UTF_8)
        writeAtomically(tokenFile, bytes, ownerOnly = true)
    }

    fun clearTokens() {
        Files.deleteIfExists(tokenFile)
    }

    private fun writeAtomically(target: Path, bytes: ByteArray, ownerOnly: Boolean) {
        val normalized = target.toAbsolutePath().normalize()
        val parent = normalized.parent ?: Paths.get("").toAbsolutePath()
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, "${normalized.fileName}.", ".tmp")
        try {
            Files.write(temp, bytes)
            if (ownerOnly) applyOwnerOnly(temp)
            try {
                Files.move(temp, normalized, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: IOException) {
                Files.move(temp, normalized, StandardCopyOption.REPLACE_EXISTING)
            }
            if (ownerOnly) applyOwnerOnly(normalized)
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
    }

    private fun applyOwnerOnly(path: Path) {
        runCatching {
            val view = Files.getFileAttributeView(path, PosixFileAttributeView::class.java)
            if (view != null) {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
            }
        }
    }

    companion object {
        const val SETTINGS_FILE_NAME = "calendar-sync.json"
        const val TOKEN_FILE_NAME = "calendar-oauth-token.json"

        /** `data.json` のパスから、同じフォルダを使うストアを作る。 */
        fun forDataFile(dataFile: Path): CalendarSyncStore {
            val normalized = dataFile.toAbsolutePath().normalize()
            return CalendarSyncStore(normalized.parent ?: Paths.get("").toAbsolutePath())
        }

        /**
         * Google Cloud Console の「デスクトップアプリ」OAuth クライアント JSON を解析する。
         * トップレベルの `installed` または `web` オブジェクトから `client_id` / `client_secret` を読む。
         */
        fun parseClientSecretJson(text: String): ClientSecretCredentials {
            val root: JsonObject = try {
                val element = Json.parseToJsonElement(text)
                element as? JsonObject
                    ?: throw ClientSecretParseException("OAuth クライアント JSON の形式が不正です（オブジェクトではありません）。")
            } catch (error: ClientSecretParseException) {
                throw error
            } catch (_: Exception) {
                throw ClientSecretParseException("OAuth クライアント JSON を読み込めませんでした（JSON 形式が不正です）。")
            }
            val body = (root["installed"] as? JsonObject)
                ?: (root["web"] as? JsonObject)
                ?: throw ClientSecretParseException(
                    "client_secret.json の形式ではありません（installed または web オブジェクトが見つかりません）。",
                )
            val clientId = body["client_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val clientSecret = body["client_secret"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (clientId.isEmpty() || clientSecret.isEmpty()) {
                throw ClientSecretParseException("client_secret.json に client_id または client_secret がありません。")
            }
            return ClientSecretCredentials(clientId = clientId, clientSecret = clientSecret)
        }
    }
}
