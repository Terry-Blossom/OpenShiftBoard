package com.terryblossom.openshiftboard.desktop.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.util.Base64

class GoogleOAuthClientTest {
    private class FakeTransport(
        private val responder: (String, Map<String, String>) -> HttpTextResponse,
    ) : OAuthHttpTransport {
        val requests = ArrayList<Pair<String, Map<String, String>>>()

        override fun postForm(url: String, form: Map<String, String>): HttpTextResponse {
            requests.add(url to form)
            return responder(url, form)
        }
    }

    private fun parseUrlParams(url: String): Map<String, String> {
        val raw = URI(url).rawQuery ?: return emptyMap()
        return raw.split("&").associate { part ->
            val index = part.indexOf('=')
            val key = URLDecoder.decode(part.substring(0, index), "UTF-8")
            val value = URLDecoder.decode(part.substring(index + 1), "UTF-8")
            key to value
        }
    }

    private fun httpGet(url: String): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create(url)).GET().build()
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun generatePkce_producesValidVerifierAndS256Challenge() {
        val pkce = GoogleOAuthClient.generatePkce()
        assertTrue(pkce.codeVerifier.matches(Regex("[A-Za-z0-9_-]{43,128}")))
        assertEquals(86, pkce.codeVerifier.length)
        assertEquals("S256", pkce.codeChallengeMethod)
        val expected = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(pkce.codeVerifier.toByteArray(Charsets.US_ASCII)),
        )
        assertEquals(expected, pkce.codeChallenge)
        assertTrue(pkce.codeChallenge.matches(Regex("[A-Za-z0-9_-]+")))
        assertNotEquals(pkce.codeVerifier, GoogleOAuthClient.generatePkce().codeVerifier)
        assertNotEquals(GoogleOAuthClient.generateState(), GoogleOAuthClient.generateState())
    }

    @Test
    fun buildAuthorizationUrl_hasRequiredPkceAndLoopbackParameters() {
        val client = GoogleOAuthClient(FakeTransport { _, _ -> HttpTextResponse(500, "") })
        val pkce = PkcePair(codeVerifier = "verifier-value", codeChallenge = "challenge-value", codeChallengeMethod = "S256")
        val url = client.buildAuthorizationUrl(
            clientId = "client-123.apps.googleusercontent.com",
            redirectUri = "http://127.0.0.1:45678/callback",
            pkce = pkce,
            state = "state-xyz",
        )
        val uri = URI(url)
        assertEquals("https", uri.scheme)
        assertEquals("accounts.google.com", uri.host)
        assertEquals("/o/oauth2/v2/auth", uri.path)
        val params = parseUrlParams(url)
        assertEquals("client-123.apps.googleusercontent.com", params["client_id"])
        assertEquals("http://127.0.0.1:45678/callback", params["redirect_uri"])
        assertEquals("code", params["response_type"])
        assertEquals("https://www.googleapis.com/auth/calendar.events", params["scope"])
        assertEquals("challenge-value", params["code_challenge"])
        assertEquals("S256", params["code_challenge_method"])
        assertEquals("state-xyz", params["state"])
        assertEquals("offline", params["access_type"])
        assertEquals("consent", params["prompt"])
        assertFalse("code_verifier を認証 URL に載せない", url.contains("verifier-value"))
    }

    @Test
    fun exchangeAuthorizationCode_postsFormAndParsesTokens() {
        val transport = FakeTransport { _, _ ->
            HttpTextResponse(
                200,
                """{"access_token":"access-abc","expires_in":3599,"refresh_token":"refresh-xyz","scope":"https://www.googleapis.com/auth/calendar.events","token_type":"Bearer"}""",
            )
        }
        val client = GoogleOAuthClient(transport, clock = { 1_700_000_000_000L })
        val tokens = client.exchangeAuthorizationCode(
            clientId = "cid",
            clientSecret = "csecret",
            code = "auth-code",
            redirectUri = "http://127.0.0.1:45678/callback",
            codeVerifier = "verifier-1",
        )
        assertEquals(1, transport.requests.size)
        val (url, form) = transport.requests.single()
        assertEquals(GoogleOAuthClient.TOKEN_ENDPOINT, url)
        assertEquals("authorization_code", form["grant_type"])
        assertEquals("auth-code", form["code"])
        assertEquals("http://127.0.0.1:45678/callback", form["redirect_uri"])
        assertEquals("cid", form["client_id"])
        assertEquals("csecret", form["client_secret"])
        assertEquals("verifier-1", form["code_verifier"])
        assertEquals("access-abc", tokens.accessToken)
        assertEquals("refresh-xyz", tokens.refreshToken)
        assertEquals(1_700_000_000L + 3599L, tokens.expiresAtEpochSecond)
        assertEquals(GoogleOAuthClient.CALENDAR_EVENTS_SCOPE, tokens.scope)
    }

    @Test
    fun refreshAccessToken_keepsPreviousRefreshTokenWhenResponseOmitsIt() {
        val transport = FakeTransport { _, _ ->
            HttpTextResponse(
                200,
                """{"access_token":"fresh-access","expires_in":3600,"scope":"https://www.googleapis.com/auth/calendar.events"}""",
            )
        }
        val client = GoogleOAuthClient(transport, clock = { 1_800_000_000_000L })
        val tokens = client.refreshAccessToken(clientId = "cid", clientSecret = "csecret", refreshToken = "refresh-old")
        val (url, form) = transport.requests.single()
        assertEquals(GoogleOAuthClient.TOKEN_ENDPOINT, url)
        assertEquals("refresh_token", form["grant_type"])
        assertEquals("refresh-old", form["refresh_token"])
        assertEquals("cid", form["client_id"])
        assertEquals("csecret", form["client_secret"])
        assertEquals("fresh-access", tokens.accessToken)
        assertEquals("refresh-old", tokens.refreshToken)
        assertEquals(1_800_000_000L + 3600L, tokens.expiresAtEpochSecond)
    }

    @Test
    fun refreshAccessToken_invalidGrantRaisesJapaneseOAuthException() {
        val transport = FakeTransport { _, _ ->
            HttpTextResponse(400, """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}""")
        }
        val client = GoogleOAuthClient(transport)
        try {
            client.refreshAccessToken(clientId = "cid", clientSecret = "csecret", refreshToken = "revoked")
            fail("invalid_grant は例外になるべき")
        } catch (error: OAuthException) {
            assertTrue(error.isInvalidGrant)
            assertEquals("invalid_grant", error.errorCode)
            assertTrue(error.message!!.contains("invalid_grant"))
            assertTrue(error.message!!.contains("認証に失敗しました"))
            assertFalse(error.message!!.contains("revoked"))
        }
    }

    @Test
    fun refreshAccessToken_nonJsonErrorRaisesOAuthExceptionWithStatus() {
        val transport = FakeTransport { _, _ -> HttpTextResponse(503, "<html>Service Unavailable</html>") }
        val client = GoogleOAuthClient(transport)
        try {
            client.refreshAccessToken(clientId = "cid", clientSecret = "csecret", refreshToken = "rt")
            fail("HTTP エラーは例外になるべき")
        } catch (error: OAuthException) {
            assertFalse(error.isInvalidGrant)
            assertTrue(error.message!!.contains("HTTP 503"))
        }
    }

    @Test
    fun loopbackReceiver_acceptsMatchingStateAndReturnsCodeWithJapanesePage() {
        val receiver = LoopbackReceiver(expectedState = "state-ok", timeoutMillis = 5_000L)
        try {
            val response = httpGet("${receiver.redirectUri}?state=state-ok&code=abc-123")
            assertEquals(200, response.statusCode())
            assertTrue(response.body().contains("認証が完了しました"))
            assertTrue(response.body().contains("OpenShiftBoard"))
            assertEquals("abc-123", receiver.awaitCode())
        } finally {
            receiver.close()
        }
    }

    @Test
    fun loopbackReceiver_rejectsStateMismatch() {
        val receiver = LoopbackReceiver(expectedState = "expected-state", timeoutMillis = 5_000L)
        try {
            val response = httpGet("${receiver.redirectUri}?state=wrong-state&code=abc-123")
            assertEquals(400, response.statusCode())
            assertTrue(response.body().contains("認証に失敗しました"))
            try {
                receiver.awaitCode()
                fail("state 不一致は拒否されるべき")
            } catch (error: OAuthStateException) {
                assertTrue(error.message!!.contains("state"))
                assertTrue(error.message!!.contains("一致しません"))
            }
        } finally {
            receiver.close()
        }
    }

    @Test
    fun loopbackReceiver_reportsAccessDeniedInJapanese() {
        val receiver = LoopbackReceiver(expectedState = "state-ok", timeoutMillis = 5_000L)
        try {
            val response = httpGet("${receiver.redirectUri}?state=state-ok&error=access_denied")
            assertEquals(400, response.statusCode())
            assertTrue(response.body().contains("連携できませんでした"))
            try {
                receiver.awaitCode()
                fail("access_denied は例外になるべき")
            } catch (error: OAuthCallbackException) {
                assertTrue(error.message!!.contains("キャンセル"))
            }
        } finally {
            receiver.close()
        }
    }

    @Test
    fun loopbackReceiver_timesOutWithJapaneseMessage() {
        val receiver = LoopbackReceiver(expectedState = "state-ok", timeoutMillis = 200L)
        try {
            try {
                receiver.awaitCode()
                fail("コールバックが無ければタイムアウトするべき")
            } catch (error: OAuthTimeoutException) {
                assertTrue(error.message!!.contains("タイムアウト"))
            }
        } finally {
            receiver.close()
        }
    }

    @Test
    fun authorize_fullFlowOverLoopbackUsesPkceAndExchangesCode() {
        val transport = FakeTransport { _, form ->
            if (form["code"] == "code-from-browser" && form["grant_type"] == "authorization_code") {
                HttpTextResponse(
                    200,
                    """{"access_token":"at-1","expires_in":3600,"refresh_token":"rt-1","scope":"https://www.googleapis.com/auth/calendar.events"}""",
                )
            } else {
                HttpTextResponse(400, """{"error":"invalid_request"}""")
            }
        }
        val client = GoogleOAuthClient(transport, clock = { 1_700_000_000_000L })
        var openedUrl: String? = null
        var callbackResponse: HttpResponse<String>? = null
        val tokens = client.authorize(
            clientId = "cid",
            clientSecret = "csecret",
            timeoutMillis = 5_000L,
            openBrowser = { url ->
                openedUrl = url
                val params = parseUrlParams(url)
                val redirectUri = params.getValue("redirect_uri")
                val state = params.getValue("state")
                val thread = Thread {
                    runCatching {
                        callbackResponse = httpGet("$redirectUri?state=$state&code=code-from-browser")
                    }
                }
                thread.start()
            },
        )
        assertTrue(openedUrl!!.startsWith(GoogleOAuthClient.AUTH_ENDPOINT))
        val authParams = parseUrlParams(openedUrl!!)
        assertTrue(authParams.getValue("redirect_uri").startsWith("http://127.0.0.1:"))
        assertTrue(authParams.getValue("redirect_uri").endsWith("/callback"))
        assertEquals("S256", authParams["code_challenge_method"])

        assertEquals("at-1", tokens.accessToken)
        assertEquals("rt-1", tokens.refreshToken)
        assertEquals(1_700_000_000L + 3600L, tokens.expiresAtEpochSecond)

        val form = transport.requests.single().second
        assertEquals("authorization_code", form["grant_type"])
        assertEquals("code-from-browser", form["code"])
        assertEquals(authParams.getValue("redirect_uri"), form["redirect_uri"])
        // code_verifier はチャレンジの元になっている（認証 URL には載せない）
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(form.getValue("code_verifier").toByteArray(Charsets.US_ASCII)),
        )
        assertEquals(authParams["code_challenge"], challenge)

        // コールバックには日本語の完了ページが返る
        val deadline = System.currentTimeMillis() + 3_000L
        while (callbackResponse == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(200, callbackResponse?.statusCode())
        assertTrue(callbackResponse!!.body().contains("認証が完了しました"))
    }
}
