package com.terryblossom.openshiftboard.desktop.calendar

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** OAuth トークンエンドポイントが返したエラー（`errorCode` は `invalid_grant` など）。 */
open class OAuthException(val errorCode: String?, message: String) : Exception(message) {
    val isInvalidGrant: Boolean get() = errorCode == "invalid_grant"
}

/** 認証コールバックの `state` が一致しない（CSRF 対策）。 */
class OAuthStateException(message: String) : Exception(message)

/** 認証コールバックがエラーを返した、または認可コードが無い。 */
class OAuthCallbackException(message: String) : Exception(message)

/** ループバックでの認証待ちがタイムアウトした、または中断された。 */
class OAuthTimeoutException(message: String) : Exception(message)

/** 再認証が必要（トークンが無い・期限切れ・`invalid_grant`・HTTP 401）。 */
class CalendarReauthException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** OAuth トークンエンドポイントへの HTTP 応答。 */
data class HttpTextResponse(val statusCode: Int, val body: String)

private fun oauthFormEncode(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

/** OAuth の HTTP 通信を抽象化する（テストでは差し替える）。 */
interface OAuthHttpTransport {
    fun postForm(url: String, form: Map<String, String>): HttpTextResponse
}

/** JDK 標準 `java.net.http.HttpClient` によるフォーム POST 実装。 */
class JdkOAuthHttpTransport(
    private val timeout: Duration = Duration.ofSeconds(30),
) : OAuthHttpTransport {
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .build()

    override fun postForm(url: String, form: Map<String, String>): HttpTextResponse {
        val encoded = form.entries.joinToString("&") { (key, value) ->
            "${oauthFormEncode(key)}=${oauthFormEncode(value)}"
        }
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(encoded, Charsets.UTF_8))
            .build()
        return try {
            val response = client.send(request, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
            HttpTextResponse(response.statusCode(), response.body())
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw OAuthException(null, "Google の認証サーバーとの通信が中断されました。")
        } catch (error: IOException) {
            throw OAuthException(
                null,
                "Google の認証サーバーに接続できませんでした: ${error.message ?: error.javaClass.simpleName}",
            )
        }
    }
}

/** PKCE（RFC 7636）のコード検証子とチャレンジ。 */
data class PkcePair(
    val codeVerifier: String,
    val codeChallenge: String,
    val codeChallengeMethod: String = "S256",
)

/** 認証コードを受け取る 127.0.0.1 のエフェメラルポート HTTP サーバー。 */
class LoopbackReceiver(
    private val expectedState: String,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) : Closeable {
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val latch = CountDownLatch(1)
    private val completed = AtomicBoolean(false)

    @Volatile
    private var authCode: String? = null

    @Volatile
    private var failure: Throwable? = null

    val redirectUri: String

    init {
        server.createContext(CALLBACK_PATH) { exchange -> handleCallback(exchange) }
        server.executor = null
        server.start()
        redirectUri = "http://127.0.0.1:${server.address.port}$CALLBACK_PATH"
    }

    fun awaitCode(): String {
        val finished = try {
            latch.await(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw OAuthTimeoutException("認証が中断されました。もう一度「Google アカウントで連携」からやり直してください。")
        }
        if (!finished) {
            val seconds = (timeoutMillis / 1000).coerceAtLeast(1)
            throw OAuthTimeoutException(
                "認証がタイムアウトしました（${seconds}秒）。もう一度「Google アカウントで連携」からやり直してください。",
            )
        }
        failure?.let { throw it }
        return authCode ?: throw OAuthCallbackException("認証コードを取得できませんでした。")
    }

    override fun close() {
        runCatching { server.stop(0) }
    }

    private fun handleCallback(exchange: HttpExchange) {
        try {
            if (exchange.requestURI.path != CALLBACK_PATH) {
                respond(exchange, 404, page("ページが見つかりません", "このページは利用できません。"))
                return
            }
            if (completed.get()) {
                respond(
                    exchange,
                    200,
                    page("認証済みです", "この認証はすでに処理されました。アプリに戻ってください。"),
                )
                return
            }
            val params = parseQuery(exchange.requestURI.rawQuery)
            val state = params["state"]
            val error = params["error"]?.takeIf { it.isNotBlank() }
            val code = params["code"]
            when {
                state != expectedState -> reject(
                    exchange = exchange,
                    status = 400,
                    error = OAuthStateException(
                        "認証コールバックの state が一致しません。もう一度「Google アカウントで連携」からやり直してください。",
                    ),
                    title = "認証に失敗しました",
                    message = "state の確認に失敗しました。このウィンドウを閉じて、アプリからもう一度お試しください。",
                )

                error != null -> reject(
                    exchange = exchange,
                    status = 400,
                    error = OAuthCallbackException(oauthErrorMessage(error, params["error_description"])),
                    title = "連携できませんでした",
                    message = "Google アカウントとの連携がキャンセルされたか、エラーが返されました。このウィンドウを閉じてアプリに戻ってください。",
                )

                code.isNullOrBlank() -> reject(
                    exchange = exchange,
                    status = 400,
                    error = OAuthCallbackException("認証コードが返されませんでした。もう一度「Google アカウントで連携」からやり直してください。"),
                    title = "認証に失敗しました",
                    message = "認証コードを受け取れませんでした。このウィンドウを閉じて、アプリからもう一度お試しください。",
                )

                else -> {
                    val first = completed.compareAndSet(false, true)
                    if (first) authCode = code
                    // 応答を送り終えてから待機側を起こす（直後のサーバー停止で応答が途切れないように）
                    respond(
                        exchange,
                        200,
                        page(
                            "認証が完了しました",
                            "OpenShiftBoard の Google カレンダー連携が完了しました。このウィンドウを閉じてアプリに戻ってください。",
                        ),
                    )
                    if (first) latch.countDown()
                }
            }
        } catch (_: Exception) {
            runCatching {
                respond(exchange, 500, page("エラー", "認証の処理中にエラーが発生しました。アプリからもう一度お試しください。"))
            }
        } finally {
            runCatching { exchange.close() }
        }
    }

    private fun reject(
        exchange: HttpExchange,
        status: Int,
        error: Throwable,
        title: String,
        message: String,
    ) {
        val first = completed.compareAndSet(false, true)
        if (first) failure = error
        respond(exchange, status, page(title, message))
        if (first) latch.countDown()
    }

    private fun respond(exchange: HttpExchange, status: Int, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "text/html; charset=utf-8")
        exchange.responseHeaders.set("Cache-Control", "no-store")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun page(title: String, message: String): String =
        "<!DOCTYPE html><html lang=\"ja\"><head><meta charset=\"utf-8\">" +
            "<title>$title - OpenShiftBoard</title></head>" +
            "<body style=\"font-family:sans-serif;padding:32px;line-height:1.7\">" +
            "<h1>$title</h1><p>$message</p></body></html>"

    companion object {
        const val CALLBACK_PATH = "/callback"
        const val DEFAULT_TIMEOUT_MILLIS = 180_000L

        internal fun parseQuery(rawQuery: String?): Map<String, String> {
            if (rawQuery.isNullOrEmpty()) return emptyMap()
            val result = LinkedHashMap<String, String>()
            for (part in rawQuery.split("&")) {
                if (part.isEmpty()) continue
                val index = part.indexOf('=')
                val rawKey = if (index < 0) part else part.substring(0, index)
                val rawValue = if (index < 0) "" else part.substring(index + 1)
                val key = decodeQueryComponent(rawKey)
                val value = decodeQueryComponent(rawValue)
                result[key] = value
            }
            return result
        }

        private fun decodeQueryComponent(value: String): String =
            runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)

        fun oauthErrorMessage(error: String, description: String?): String =
            if (error == "access_denied") {
                "Google アカウントとの連携がキャンセルされました。"
            } else {
                "Google の認証でエラーが返されました（$error）" +
                    if (!description.isNullOrBlank()) ": $description" else ""
            }
    }
}

/**
 * Google Calendar API 用の OAuth 2.0 クライアント（デスクトップアプリ向け、PKCE + ループバックリダイレクト）。
 * スコープは最小権限の `calendar.events` のみ。SDK は使わず JDK 標準の HTTP と HttpServer だけで実装する。
 */
class GoogleOAuthClient(
    private val transport: OAuthHttpTransport = JdkOAuthHttpTransport(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    fun buildAuthorizationUrl(
        clientId: String,
        redirectUri: String,
        pkce: PkcePair,
        state: String,
        scope: String = CALENDAR_EVENTS_SCOPE,
    ): String {
        val params = listOf(
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to scope,
            "code_challenge" to pkce.codeChallenge,
            "code_challenge_method" to pkce.codeChallengeMethod,
            "state" to state,
            "access_type" to "offline",
            "prompt" to "consent",
        )
        return AUTH_ENDPOINT + "?" + params.joinToString("&") { (key, value) ->
            "$key=${urlEncode(value)}"
        }
    }

    /**
     * ループバックサーバーを起動し、認証 URL をブラウザで開かせ、コールバックの認可コードをトークンに交換する。
     * ループバックサーバーは成功・失敗・タイムアウトのいずれでも `finally` で必ず停止する。
     */
    fun authorize(
        clientId: String,
        clientSecret: String,
        openBrowser: (String) -> Unit,
        timeoutMillis: Long = LoopbackReceiver.DEFAULT_TIMEOUT_MILLIS,
    ): OAuthTokens {
        val pkce = generatePkce()
        val state = generateState()
        val receiver = LoopbackReceiver(expectedState = state, timeoutMillis = timeoutMillis)
        try {
            val url = buildAuthorizationUrl(
                clientId = clientId,
                redirectUri = receiver.redirectUri,
                pkce = pkce,
                state = state,
            )
            openBrowser(url)
            val code = receiver.awaitCode()
            return exchangeAuthorizationCode(
                clientId = clientId,
                clientSecret = clientSecret,
                code = code,
                redirectUri = receiver.redirectUri,
                codeVerifier = pkce.codeVerifier,
            )
        } finally {
            receiver.close()
        }
    }

    fun exchangeAuthorizationCode(
        clientId: String,
        clientSecret: String,
        code: String,
        redirectUri: String,
        codeVerifier: String,
    ): OAuthTokens {
        val form = linkedMapOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to redirectUri,
            "client_id" to clientId,
            "code_verifier" to codeVerifier,
        )
        if (clientSecret.isNotBlank()) form["client_secret"] = clientSecret
        return requestTokens(form, previousRefreshToken = "")
    }

    fun refreshAccessToken(
        clientId: String,
        clientSecret: String,
        refreshToken: String,
    ): OAuthTokens {
        if (refreshToken.isBlank()) {
            throw OAuthException("invalid_grant", "Google の認証に失敗しました（invalid_grant）: リフレッシュトークンがありません。")
        }
        val form = linkedMapOf(
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
            "client_id" to clientId,
        )
        if (clientSecret.isNotBlank()) form["client_secret"] = clientSecret
        return requestTokens(form, previousRefreshToken = refreshToken)
    }

    private fun requestTokens(form: Map<String, String>, previousRefreshToken: String): OAuthTokens {
        val response = transport.postForm(TOKEN_ENDPOINT, form)
        val json = runCatching { Json.parseToJsonElement(response.body) as? JsonObject }.getOrNull()
        val errorCode = (json?.get("error") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        if (response.statusCode !in 200..299 || errorCode != null || json == null) {
            if (errorCode == "invalid_grant") {
                throw OAuthException(
                    errorCode,
                    "Google の認証に失敗しました（invalid_grant）: 認可コードまたはリフレッシュトークンが無効か期限切れです。",
                )
            }
            val description = (json?.get("error_description") as? JsonPrimitive)?.contentOrNull
            val detail = when {
                !description.isNullOrBlank() -> description
                json == null -> "応答を解釈できませんでした"
                else -> "詳細は返されませんでした"
            }
            throw OAuthException(
                errorCode,
                "Google の認証に失敗しました（${errorCode ?: "HTTP ${response.statusCode}"}）: $detail",
            )
        }
        val accessToken = (json["access_token"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (accessToken.isBlank()) {
            throw OAuthException(null, "Google の認証応答に access_token が含まれていませんでした。")
        }
        val expiresInSeconds = (json["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3600L
        val refreshToken = (json["refresh_token"] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: previousRefreshToken
        val scope = (json["scope"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return OAuthTokens(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtEpochSecond = clock() / 1000L + expiresInSeconds,
            scope = scope,
        )
    }

    companion object {
        const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val CALENDAR_EVENTS_SCOPE = "https://www.googleapis.com/auth/calendar.events"

        private fun base64Url(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        /** 64 バイトのランダム値から PKCE の code_verifier（86 文字）と S256 チャレンジを作る。 */
        fun generatePkce(random: SecureRandom = SecureRandom()): PkcePair {
            val bytes = ByteArray(64)
            random.nextBytes(bytes)
            val verifier = base64Url(bytes)
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            return PkcePair(
                codeVerifier = verifier,
                codeChallenge = base64Url(digest),
                codeChallengeMethod = "S256",
            )
        }

        /** CSRF 対策の state（192 bit のランダム値を URL-safe Base64 にしたもの）。 */
        fun generateState(random: SecureRandom = SecureRandom()): String {
            val bytes = ByteArray(24)
            random.nextBytes(bytes)
            return base64Url(bytes)
        }

        private fun urlEncode(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
