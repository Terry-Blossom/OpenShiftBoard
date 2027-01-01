package com.terryblossom.openshiftboard.desktop.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class CalendarSyncStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun store(): CalendarSyncStore {
        val dir = tempFolder.root.toPath().resolve("data")
        return CalendarSyncStore(dir)
    }

    @Test
    fun defaults_areDisabledAndHaveNoCredentialsOrTokens() {
        val store = store()
        val settings = store.loadSettings()
        assertFalse(settings.enabled)
        assertFalse(settings.autoSyncOnStartup)
        assertEquals(0, settings.autoSyncIntervalMinutes)
        assertEquals("primary", settings.calendarId)
        assertEquals("", settings.clientId)
        assertEquals("", settings.clientSecret)
        assertNull(settings.lastSyncedAtEpochMs)
        assertNull(settings.lastSyncSummary)
        assertNull(settings.lastError)
        assertNull(store.loadTokens())
        assertFalse(store.settingsFile.toFile().exists())
    }

    @Test
    fun settings_saveAndReloadRoundTrip() {
        val store = store()
        val settings = CalendarSyncSettings(
            enabled = true,
            autoSyncOnStartup = true,
            autoSyncIntervalMinutes = 30,
            calendarId = "otetcham@gmail.com",
            clientId = "client-123.apps.googleusercontent.com",
            clientSecret = "secret-abc",
            lastSyncedAtEpochMs = 1_767_000_000_000L,
            lastSyncSummary = "追加 3 件 / スキップ 1 件",
            lastError = null,
        )
        store.saveSettings(settings)

        val reloaded = CalendarSyncStore(tempFolder.root.toPath().resolve("data")).loadSettings()
        assertEquals(settings, reloaded)
        assertTrue(Files.exists(store.settingsFile))
        assertEquals("calendar-sync.json", store.settingsFile.fileName.toString())
        // 設定はデータフォルダ内（data.json と同じフォルダ）に保存される
        assertEquals(tempFolder.root.toPath().resolve("data"), store.settingsFile.parent)
    }

    @Test
    fun tokens_saveReloadAndClear() {
        val store = store()
        val tokens = OAuthTokens(
            accessToken = "access-1",
            refreshToken = "refresh-1",
            expiresAtEpochSecond = 1_800_000_000L,
            scope = GoogleOAuthClient.CALENDAR_EVENTS_SCOPE,
        )
        store.saveTokens(tokens)
        assertEquals(tokens, store.loadTokens())
        assertEquals("calendar-oauth-token.json", store.tokenFile.fileName.toString())
        assertEquals(store.settingsFile.parent, store.tokenFile.parent)

        // 再読込しても同じ内容
        assertEquals(tokens, CalendarSyncStore(tempFolder.root.toPath().resolve("data")).loadTokens())

        store.clearTokens()
        assertNull(store.loadTokens())
        assertFalse(Files.exists(store.tokenFile))
    }

    @Test
    fun corruptSettingsAndTokens_fallBackSafely() {
        val store = store()
        Files.createDirectories(store.settingsFile.parent)
        Files.writeString(store.settingsFile, "{ not json", Charsets.UTF_8)
        Files.writeString(store.tokenFile, "broken", Charsets.UTF_8)

        val settings = store.loadSettings()
        assertFalse("壊れた設定ファイルでは無効に倒す", settings.enabled)
        assertEquals("primary", settings.calendarId)
        assertNull(store.loadTokens())
    }

    @Test
    fun saveTokens_overwritesExistingAtomically() {
        val store = store()
        store.saveTokens(OAuthTokens(accessToken = "old", refreshToken = "r-old", expiresAtEpochSecond = 1L))
        store.saveTokens(OAuthTokens(accessToken = "new", refreshToken = "r-new", expiresAtEpochSecond = 2L))
        val loaded = store.loadTokens()
        assertNotNull(loaded)
        assertEquals("new", loaded!!.accessToken)
        assertEquals("r-new", loaded.refreshToken)
        // 一時ファイルが残らない
        val leftovers = Files.list(store.tokenFile.parent).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".tmp") }.count()
        }
        assertEquals(0L, leftovers)
    }

    @Test
    fun parseClientSecretJson_readsInstalledDesktopClient() {
        val json = """
            {
              "installed": {
                "client_id": "123456-abc.apps.googleusercontent.com",
                "project_id": "openshiftboard-test",
                "auth_uri": "https://accounts.google.com/o/oauth2/auth",
                "token_uri": "https://oauth2.googleapis.com/token",
                "client_secret": "GOCSPX-test-secret",
                "redirect_uris": ["http://localhost"]
              }
            }
        """.trimIndent()
        val credentials = CalendarSyncStore.parseClientSecretJson(json)
        assertEquals("123456-abc.apps.googleusercontent.com", credentials.clientId)
        assertEquals("GOCSPX-test-secret", credentials.clientSecret)
    }

    @Test
    fun parseClientSecretJson_readsWebClientAndTrimsValues() {
        val json = """
            {"web": {"client_id": " web-client ", "client_secret": " web-secret "}}
        """.trimIndent()
        val credentials = CalendarSyncStore.parseClientSecretJson(json)
        assertEquals("web-client", credentials.clientId)
        assertEquals("web-secret", credentials.clientSecret)
    }

    @Test
    fun parseClientSecretJson_rejectsInvalidJsonWithJapaneseMessage() {
        try {
            CalendarSyncStore.parseClientSecretJson("this is not json")
            fail("不正な JSON は例外になるべき")
        } catch (error: ClientSecretParseException) {
            assertTrue(error.message!!.contains("JSON"))
            assertTrue(error.message!!.contains("読み込めませんでした"))
        }
    }

    @Test
    fun parseClientSecretJson_rejectsMissingObjectOrFields() {
        try {
            CalendarSyncStore.parseClientSecretJson("""{"installed": {"client_id": ""}}""")
            fail("client_id / client_secret が無い JSON は例外になるべき")
        } catch (error: ClientSecretParseException) {
            assertTrue(error.message!!.contains("client_id"))
        }
        try {
            CalendarSyncStore.parseClientSecretJson("""{"foo": {}}""")
            fail("installed / web が無い JSON は例外になるべき")
        } catch (error: ClientSecretParseException) {
            assertTrue(error.message!!.contains("installed"))
        }
    }
}
