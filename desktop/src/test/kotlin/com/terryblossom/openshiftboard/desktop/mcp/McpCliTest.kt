package com.terryblossom.openshiftboard.desktop.mcp

import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class McpCliTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseArgs_supportsMcpDataDirHelpAndVersion() {
        val defaults = McpCli.parseArgs(emptyArray())
        assertFalse(defaults.mcp)
        assertNull(defaults.dataDir)
        assertFalse(defaults.help)
        assertFalse(defaults.showVersion)

        val mcp = McpCli.parseArgs(arrayOf("--mcp"))
        assertTrue(mcp.mcp)
        assertNull(mcp.dataDir)

        val spaced = McpCli.parseArgs(arrayOf("--mcp", "--data-dir", "C:\\data\\osb"))
        assertTrue(spaced.mcp)
        assertEquals("C:\\data\\osb", spaced.dataDir)

        val equals = McpCli.parseArgs(arrayOf("--data-dir=C:\\data\\other", "--mcp"))
        assertTrue(equals.mcp)
        assertEquals("C:\\data\\other", equals.dataDir)

        assertTrue(McpCli.parseArgs(arrayOf("--help")).help)
        assertTrue(McpCli.parseArgs(arrayOf("--version")).showVersion)
        assertTrue(McpCli.usage().contains("--mcp"))

        val missingValue = runCatching { McpCli.parseArgs(arrayOf("--mcp", "--data-dir")) }.exceptionOrNull()
        assertTrue(missingValue is IllegalArgumentException)
        val unknown = runCatching { McpCli.parseArgs(arrayOf("--bogus")) }.exceptionOrNull()
        assertTrue(unknown is IllegalArgumentException)
    }

    @Test
    fun runServer_usesDataDirAndPersistsToolChanges() {
        val dataDir = tempFolder.newFolder("mcp-cli").toPath()
        val initialize = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"test","version":"1.0"}}}"""
        val create = """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"create_workplace","arguments":{"name":"カフェ","baseHourlyRate":1200}}}"""
        val list = """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_workplaces","arguments":{}}}"""
        val input = "$initialize\n$create\n$list\n"
        val output = ByteArrayOutputStream()
        val error = ByteArrayOutputStream()

        val exit = McpCli.runServer(
            dataDir = dataDir.toString(),
            input = ByteArrayInputStream(input.toByteArray(Charsets.UTF_8)),
            output = output,
            error = PrintStream(error, true, Charsets.UTF_8.name()),
        )

        assertEquals(0, exit)
        val lines = output.toString(Charsets.UTF_8.name()).trim().lines()
        assertEquals(3, lines.size)
        val createResult = Json.parseToJsonElement(lines[1]).jsonObject["result"]!!.jsonObject
        assertEquals(false, createResult["isError"]!!.jsonPrimitive.boolean)
        val listResult = Json.parseToJsonElement(lines[2]).jsonObject["result"]!!.jsonObject
        val workplaces = listResult["structuredContent"]!!.jsonObject["workplaces"]!!.jsonArray
        assertEquals(1, workplaces.size)

        val persisted = DesktopRepository(dataDir.resolve("data.json"))
        assertEquals(1, persisted.data.value.workplaces.size)
        assertEquals("カフェ", persisted.data.value.workplaces.single().name)
        assertEquals(1200, persisted.data.value.workplaces.single().baseHourlyRate)
    }
}
