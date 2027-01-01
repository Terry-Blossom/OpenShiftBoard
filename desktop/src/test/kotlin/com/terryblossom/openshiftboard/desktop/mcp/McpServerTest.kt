package com.terryblossom.openshiftboard.desktop.mcp

import com.terryblossom.openshiftboard.data.Palette
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.streams.toList

class McpServerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newServer(): Pair<McpServer, DesktopRepository> {
        val repository = DesktopRepository(tempFolder.root.toPath().resolve("mcp-data.json"))
        return McpServer(repository) to repository
    }

    /** MCP の CSV ツールが既定で使える `--data-dir` 配下の csv サブディレクトリ。 */
    private fun csvDir(): Path {
        val dir = tempFolder.root.toPath().resolve("csv").toAbsolutePath().normalize()
        Files.createDirectories(dir)
        return dir
    }

    private fun request(id: Int, method: String, params: JsonElement? = null): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", method)
        if (params != null) put("params", params)
    }.toString()

    private fun callRaw(
        server: McpServer,
        id: Int,
        name: String,
        arguments: JsonObject = buildJsonObject { },
    ): JsonObject {
        val response = server.handleMessage(
            request(
                id,
                "tools/call",
                buildJsonObject {
                    put("name", name)
                    put("arguments", arguments)
                },
            ),
        )
        return Json.parseToJsonElement(response!!).jsonObject
    }

    private fun toolResult(
        server: McpServer,
        id: Int,
        name: String,
        arguments: JsonObject = buildJsonObject { },
    ): JsonObject {
        val response = callRaw(server, id, name, arguments)
        val result = response["result"]!!.jsonObject
        assertEquals("tool $name failed: $result", false, result["isError"]!!.jsonPrimitive.boolean)
        return result
    }

    private fun structured(
        server: McpServer,
        id: Int,
        name: String,
        arguments: JsonObject = buildJsonObject { },
    ): JsonObject = toolResult(server, id, name, arguments)["structuredContent"]!!.jsonObject

    private fun toolError(server: McpServer, id: Int, name: String, arguments: JsonObject): String {
        val response = callRaw(server, id, name, arguments)
        val result = response["result"]!!.jsonObject
        assertTrue("expected tool error for $name", result["isError"]!!.jsonPrimitive.boolean)
        return result["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
    }

    private fun seedCafe(server: McpServer): Long = structured(
        server,
        1,
        "create_workplace",
        buildJsonObject {
            put("name", "カフェ")
            put("color", "#2563EB")
            put("baseHourlyRate", 1200)
            put("transportAllowance", 500)
        },
    )["workplace"]!!.jsonObject["id"]!!.jsonPrimitive.long

    @Test
    fun initialize_negotiatesProtocolVersionAndAdvertisesTools() {
        val (server, _) = newServer()
        val response = Json.parseToJsonElement(
            server.handleMessage(
                request(
                    1,
                    "initialize",
                    buildJsonObject {
                        put("protocolVersion", "2025-03-26")
                        put("capabilities", buildJsonObject { })
                        put("clientInfo", buildJsonObject { put("name", "test"); put("version", "1.0") })
                    },
                ),
            )!!,
        ).jsonObject

        assertEquals("2.0", response["jsonrpc"]!!.jsonPrimitive.content)
        assertEquals(1, response["id"]!!.jsonPrimitive.int)
        val result = response["result"]!!.jsonObject
        assertEquals("2025-03-26", result["protocolVersion"]!!.jsonPrimitive.content)
        assertTrue(result["capabilities"]!!.jsonObject.containsKey("tools"))
        val serverInfo = result["serverInfo"]!!.jsonObject
        assertEquals("OpenShiftBoard", serverInfo["name"]!!.jsonPrimitive.content)
        assertEquals("0.2.0", serverInfo["version"]!!.jsonPrimitive.content)
        assertTrue(result["instructions"]!!.jsonPrimitive.content.isNotBlank())

        val fallback = Json.parseToJsonElement(
            server.handleMessage(
                request(2, "initialize", buildJsonObject { put("protocolVersion", "1999-01-01") }),
            )!!,
        ).jsonObject["result"]!!.jsonObject
        assertEquals(McpServer.LATEST_PROTOCOL_VERSION, fallback["protocolVersion"]!!.jsonPrimitive.content)
    }

    @Test
    fun notificationsAndProtocolErrors_areHandled() {
        val (server, _) = newServer()

        assertNull(server.handleMessage("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        assertNull(server.handleMessage("""{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":1}}"""))

        val ping = Json.parseToJsonElement(server.handleMessage(request(1, "ping"))!!).jsonObject
        assertEquals("2.0", ping["jsonrpc"]!!.jsonPrimitive.content)
        assertEquals(JsonObject(emptyMap()), ping["result"]!!.jsonObject)

        val unknownMethod = Json.parseToJsonElement(server.handleMessage(request(2, "resources/list"))!!).jsonObject
        assertEquals(McpServer.METHOD_NOT_FOUND, unknownMethod["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)

        val parseError = Json.parseToJsonElement(server.handleMessage("{not valid json")!!).jsonObject
        assertEquals(McpServer.PARSE_ERROR, parseError["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        assertTrue(parseError["id"] is JsonNull)

        val missingName = Json.parseToJsonElement(server.handleMessage(request(3, "tools/call", buildJsonObject { }))!!).jsonObject
        assertEquals(McpServer.INVALID_PARAMS, missingName["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)

        val unknownTool = Json.parseToJsonElement(
            server.handleMessage(request(4, "tools/call", buildJsonObject { put("name", "nope") }))!!,
        ).jsonObject
        assertEquals(McpServer.INVALID_PARAMS, unknownTool["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        assertTrue(unknownTool["error"]!!.jsonObject["message"]!!.jsonPrimitive.content.contains("Unknown tool"))
    }

    @Test
    fun toolsList_exposesAllToolsWithInputSchemas() {
        val (server, _) = newServer()
        val response = Json.parseToJsonElement(server.handleMessage(request(1, "tools/list"))!!).jsonObject
        val tools = response["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject }
        val names = tools.map { it["name"]!!.jsonPrimitive.content }.toSet()
        val expected = setOf(
            "list_workplaces",
            "create_workplace",
            "update_workplace",
            "delete_workplace",
            "list_shifts",
            "create_shift",
            "update_shift",
            "delete_shift",
            "get_salary_summary",
            "export_csv",
            "import_csv",
        )
        assertEquals(expected, names)
        assertEquals(McpToolSchemas.toolNames, names)
        assertEquals(11, tools.size)
        tools.forEach { tool ->
            assertTrue(tool["description"]!!.jsonPrimitive.content.isNotBlank())
            val schema = tool["inputSchema"]!!.jsonObject
            assertEquals("object", schema["type"]!!.jsonPrimitive.content)
            assertFalse(schema["additionalProperties"]!!.jsonPrimitive.boolean)
        }
        val createShift = tools.first { it["name"]!!.jsonPrimitive.content == "create_shift" }
        val required = createShift["inputSchema"]!!.jsonObject["required"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("workplaceId", "date", "start", "end"), required)
    }

    @Test
    fun workplaceTools_crudAndValidation() {
        val (server, repository) = newServer()
        val created = structured(
            server,
            1,
            "create_workplace",
            buildJsonObject {
                put("name", "カフェ")
                put("color", "#2563EB")
                put("baseHourlyRate", 1200)
                put("nightPremiumPercent", 25)
                put("transportAllowance", 500)
                put("payPeriodCloseDay", 31)
            },
        )["workplace"]!!.jsonObject
        assertEquals(1L, created["id"]!!.jsonPrimitive.long)
        assertEquals("カフェ", created["name"]!!.jsonPrimitive.content)
        assertEquals("#2563EB", created["color"]!!.jsonPrimitive.content)
        assertEquals(0xFF2563EB.toInt(), created["colorArgb"]!!.jsonPrimitive.int)
        assertEquals(1200, created["baseHourlyRate"]!!.jsonPrimitive.int)
        assertEquals(500, created["transportAllowance"]!!.jsonPrimitive.int)

        val defaults = structured(
            server,
            2,
            "create_workplace",
            buildJsonObject { put("name", "コンビニ") },
        )["workplace"]!!.jsonObject
        assertEquals(2L, defaults["id"]!!.jsonPrimitive.long)
        assertEquals("#0D9488", defaults["color"]!!.jsonPrimitive.content)
        assertEquals(1200, defaults["baseHourlyRate"]!!.jsonPrimitive.int)
        assertEquals(25, defaults["nightPremiumPercent"]!!.jsonPrimitive.int)
        assertEquals(0, defaults["transportAllowance"]!!.jsonPrimitive.int)
        assertEquals(31, defaults["payPeriodCloseDay"]!!.jsonPrimitive.int)

        val updated = structured(
            server,
            3,
            "update_workplace",
            buildJsonObject {
                put("id", 1)
                put("baseHourlyRate", 1350)
                put("nightPremiumPercent", 30)
            },
        )["workplace"]!!.jsonObject
        assertEquals("カフェ", updated["name"]!!.jsonPrimitive.content)
        assertEquals(1350, updated["baseHourlyRate"]!!.jsonPrimitive.int)
        assertEquals(30, updated["nightPremiumPercent"]!!.jsonPrimitive.int)
        assertEquals("#2563EB", updated["color"]!!.jsonPrimitive.content)

        val list = structured(server, 4, "list_workplaces")["workplaces"]!!.jsonArray
        assertEquals(2, list.size)
        assertTrue(Files.exists(repository.dataFilePath))

        val deleted = structured(server, 5, "delete_workplace", buildJsonObject { put("id", 2) })
        assertEquals(true, deleted["deleted"]!!.jsonPrimitive.boolean)
        assertEquals(0, deleted["deletedShiftCount"]!!.jsonPrimitive.int)
        assertEquals(1, repository.data.value.workplaces.size)

        assertTrue(
            toolError(server, 6, "create_workplace", buildJsonObject { put("name", "  ") }).contains("職場名"),
        )
        assertTrue(
            toolError(server, 7, "create_workplace", buildJsonObject { put("name", "A"); put("color", "red") })
                .contains("color"),
        )
        assertTrue(
            toolError(
                server,
                8,
                "create_workplace",
                buildJsonObject { put("name", "A"); put("nightPremiumPercent", 101) },
            ).contains("深夜割増"),
        )
        assertTrue(
            toolError(server, 9, "create_workplace", buildJsonObject { put("name", "A"); put("baseHourlyRate", -1) })
                .contains("時給"),
        )
        assertTrue(
            toolError(server, 10, "update_workplace", buildJsonObject { put("id", 999); put("name", "X") })
                .contains("職場が見つかりません"),
        )
        assertTrue(
            toolError(server, 11, "create_workplace", buildJsonObject { put("name", "A"); put("unknownField", 1) })
                .contains("不明な引数"),
        )
        assertTrue(
            toolError(
                server,
                12,
                "create_workplace",
                buildJsonObject { put("name", "A"); put("baseHourlyRate", "1200") },
            ).contains("整数"),
        )
    }

    @Test
    fun shiftTools_crudFiltersAndValidation() {
        val (server, repository) = newServer()
        val cafeId = seedCafe(server)
        val konbiniId = structured(
            server,
            2,
            "create_workplace",
            buildJsonObject {
                put("name", "コンビニ")
                put("baseHourlyRate", 1500)
                put("nightPremiumPercent", 30)
            },
        )["workplace"]!!.jsonObject["id"]!!.jsonPrimitive.long

        val dayShift = structured(
            server,
            3,
            "create_shift",
            buildJsonObject {
                put("workplaceId", cafeId)
                put("date", "2026-12-29")
                put("start", "09:00")
                put("end", "17:00")
                put("breakMinutes", 60)
                put("notes", "通常シフト")
            },
        )["shift"]!!.jsonObject
        assertEquals(1L, dayShift["id"]!!.jsonPrimitive.long)
        assertEquals("カフェ", dayShift["workplaceName"]!!.jsonPrimitive.content)
        assertEquals("2026-12-29", dayShift["date"]!!.jsonPrimitive.content)
        assertEquals("09:00", dayShift["start"]!!.jsonPrimitive.content)
        assertEquals("17:00", dayShift["end"]!!.jsonPrimitive.content)
        assertEquals(420, dayShift["workMinutes"]!!.jsonPrimitive.int)
        assertEquals(0, dayShift["nightMinutes"]!!.jsonPrimitive.int)
        assertEquals(8900, dayShift["estimatedPay"]!!.jsonPrimitive.int)

        val nightShift = structured(
            server,
            4,
            "create_shift",
            buildJsonObject {
                put("workplaceId", cafeId)
                put("date", "2026-12-30")
                put("start", "22:00")
                put("end", "05:00")
            },
        )["shift"]!!.jsonObject
        assertEquals(2L, nightShift["id"]!!.jsonPrimitive.long)
        assertEquals(420, nightShift["workMinutes"]!!.jsonPrimitive.int)
        assertEquals(420, nightShift["nightMinutes"]!!.jsonPrimitive.int)
        assertEquals(11000, nightShift["estimatedPay"]!!.jsonPrimitive.int)
        assertEquals("", nightShift["notes"]!!.jsonPrimitive.content)

        structured(
            server,
            5,
            "create_shift",
            buildJsonObject {
                put("workplaceId", konbiniId)
                put("date", "2026-12-31")
                put("start", "10:00")
                put("end", "14:00")
            },
        )
        structured(
            server,
            6,
            "create_shift",
            buildJsonObject {
                put("workplaceId", cafeId)
                put("date", "2027-01-05")
                put("start", "10:00")
                put("end", "14:00")
            },
        )

        val decShifts = structured(server, 7, "list_shifts", buildJsonObject { put("yearMonth", "2026-12") })
        assertEquals(3, decShifts["count"]!!.jsonPrimitive.int)
        assertEquals(
            listOf("2026-12-29", "2026-12-30", "2026-12-31"),
            decShifts["shifts"]!!.jsonArray.map { it.jsonObject["date"]!!.jsonPrimitive.content },
        )

        val cafeDec = structured(
            server,
            8,
            "list_shifts",
            buildJsonObject {
                put("yearMonth", "2026-12")
                put("workplaceId", cafeId)
            },
        )
        assertEquals(2, cafeDec["count"]!!.jsonPrimitive.int)

        val allShifts = structured(server, 9, "list_shifts")
        assertEquals(4, allShifts["count"]!!.jsonPrimitive.int)

        val updated = structured(
            server,
            10,
            "update_shift",
            buildJsonObject {
                put("id", 1)
                put("breakMinutes", 0)
                put("notes", "更新済み")
            },
        )["shift"]!!.jsonObject
        assertEquals("2026-12-29", updated["date"]!!.jsonPrimitive.content)
        assertEquals(480, updated["workMinutes"]!!.jsonPrimitive.int)
        assertEquals(10100, updated["estimatedPay"]!!.jsonPrimitive.int)
        assertEquals("更新済み", updated["notes"]!!.jsonPrimitive.content)

        structured(server, 11, "delete_shift", buildJsonObject { put("id", 4) })
        assertEquals(3, repository.data.value.shifts.size)

        assertTrue(
            toolError(
                server,
                12,
                "create_shift",
                buildJsonObject {
                    put("workplaceId", 999)
                    put("date", "2026-12-29")
                    put("start", "09:00")
                    put("end", "17:00")
                },
            ).contains("職場が見つかりません"),
        )
        assertTrue(
            toolError(
                server,
                13,
                "create_shift",
                buildJsonObject {
                    put("workplaceId", cafeId)
                    put("date", "2026/12/29")
                    put("start", "09:00")
                    put("end", "17:00")
                },
            ).contains("yyyy-MM-dd"),
        )
        assertTrue(
            toolError(
                server,
                14,
                "create_shift",
                buildJsonObject {
                    put("workplaceId", cafeId)
                    put("date", "2026-12-29")
                    put("start", "09:00")
                    put("end", "09:00")
                },
            ).contains("同じです"),
        )
        assertTrue(
            toolError(
                server,
                15,
                "create_shift",
                buildJsonObject {
                    put("workplaceId", cafeId)
                    put("date", "2026-12-29")
                    put("start", "09:00")
                    put("end", "17:00")
                    put("breakMinutes", 480)
                },
            ).contains("休憩時間"),
        )
        assertTrue(
            toolError(
                server,
                16,
                "create_shift",
                buildJsonObject {
                    put("workplaceId", cafeId)
                    put("date", "2026-12-29")
                    put("start", "25:00")
                    put("end", "17:00")
                },
            ).contains("HH:mm"),
        )
        assertTrue(
            toolError(server, 17, "list_shifts", buildJsonObject { put("yearMonth", "2026-13") })
                .contains("yyyy-MM"),
        )
        assertTrue(
            toolError(server, 18, "delete_shift", buildJsonObject { put("id", 999) })
                .contains("シフトが見つかりません"),
        )
    }

    @Test
    fun deleteWorkplace_cascadesShifts() {
        val (server, repository) = newServer()
        val cafeId = seedCafe(server)
        structured(
            server,
            2,
            "create_shift",
            buildJsonObject {
                put("workplaceId", cafeId)
                put("date", "2026-12-29")
                put("start", "09:00")
                put("end", "17:00")
            },
        )

        val deleted = structured(server, 3, "delete_workplace", buildJsonObject { put("id", cafeId) })

        assertEquals(1, deleted["deletedShiftCount"]!!.jsonPrimitive.int)
        assertTrue(repository.data.value.shifts.isEmpty())
        assertTrue(repository.data.value.workplaces.isEmpty())
    }

    @Test
    fun salarySummaryTool_aggregatesAndFilters() {
        val (server, _) = newServer()
        val cafeId = seedCafe(server)
        structured(
            server,
            2,
            "create_shift",
            buildJsonObject {
                put("workplaceId", cafeId)
                put("date", "2026-12-29")
                put("start", "09:00")
                put("end", "17:00")
                put("breakMinutes", 60)
            },
        )
        structured(
            server,
            3,
            "create_shift",
            buildJsonObject {
                put("workplaceId", cafeId)
                put("date", "2026-12-30")
                put("start", "22:00")
                put("end", "05:00")
            },
        )
        val otherId = structured(
            server,
            4,
            "create_workplace",
            buildJsonObject {
                put("name", "コンビニ")
                put("baseHourlyRate", 1500)
                put("nightPremiumPercent", 30)
            },
        )["workplace"]!!.jsonObject["id"]!!.jsonPrimitive.long
        structured(
            server,
            5,
            "create_shift",
            buildJsonObject {
                put("workplaceId", otherId)
                put("date", "2026-12-31")
                put("start", "10:00")
                put("end", "14:00")
            },
        )

        val summary = structured(server, 6, "get_salary_summary", buildJsonObject { put("yearMonth", "2026-12") })
        assertEquals("2026-12", summary["yearMonth"]!!.jsonPrimitive.content)
        assertEquals(3, summary["shiftCount"]!!.jsonPrimitive.int)
        assertEquals(3, summary["workDays"]!!.jsonPrimitive.int)
        assertEquals(1080, summary["totalWorkMinutes"]!!.jsonPrimitive.int)
        assertEquals(420, summary["totalNightMinutes"]!!.jsonPrimitive.int)
        assertEquals(22800, summary["basePay"]!!.jsonPrimitive.int)
        assertEquals(2100, summary["nightAllowance"]!!.jsonPrimitive.int)
        assertEquals(1000, summary["transport"]!!.jsonPrimitive.int)
        assertEquals(25900, summary["estimatedTotal"]!!.jsonPrimitive.int)
        assertEquals(2, summary["byWorkplace"]!!.jsonArray.size)

        val cafeSummary = structured(
            server,
            7,
            "get_salary_summary",
            buildJsonObject {
                put("yearMonth", "2026-12")
                put("workplaceId", cafeId)
            },
        )
        assertEquals(2, cafeSummary["shiftCount"]!!.jsonPrimitive.int)
        assertEquals(19900, cafeSummary["estimatedTotal"]!!.jsonPrimitive.int)
        assertEquals(1, cafeSummary["byWorkplace"]!!.jsonArray.size)

        val empty = structured(server, 8, "get_salary_summary", buildJsonObject { put("yearMonth", "2027-01") })
        assertEquals(0, empty["shiftCount"]!!.jsonPrimitive.int)
        assertEquals(0, empty["estimatedTotal"]!!.jsonPrimitive.int)

        val allTime = structured(server, 9, "get_salary_summary")
        assertEquals(3, allTime["shiftCount"]!!.jsonPrimitive.int)
        assertTrue(allTime["yearMonth"] is JsonNull)
        assertTrue(allTime["workplaceId"] is JsonNull)

        assertTrue(
            toolError(server, 10, "get_salary_summary", buildJsonObject { put("workplaceId", 999) })
                .contains("職場が見つかりません"),
        )
    }

    @Test
    fun csvTools_exportAndImport() {
        val (server, repository) = newServer()
        val cafeId = seedCafe(server)
        structured(
            server,
            2,
            "create_shift",
            buildJsonObject {
                put("workplaceId", cafeId)
                put("date", "2026-12-29")
                put("start", "09:00")
                put("end", "17:00")
                put("breakMinutes", 60)
                put("notes", "通常シフト")
            },
        )

        val exported = structured(server, 3, "export_csv")
        assertEquals(1, exported["shiftCount"]!!.jsonPrimitive.int)
        val csv = exported["csv"]!!.jsonPrimitive.content
        assertTrue(csv.startsWith("\uFEFFdate,workplace,start,end,break_minutes,notes\r\n"))
        assertTrue(csv.contains("2026-12-29,カフェ,09:00,17:00,60,通常シフト\r\n"))
        assertFalse(exported.containsKey("path"))

        val outPath = csvDir().resolve("out.csv")
        val exportedFile = structured(server, 4, "export_csv", buildJsonObject { put("path", outPath.toString()) })
        assertEquals(outPath.toAbsolutePath().normalize().toString(), exportedFile["path"]!!.jsonPrimitive.content)
        assertEquals(csv, Files.readString(outPath, Charsets.UTF_8))

        val importCsv = listOf(
            "date,workplace,start,end,break_minutes,notes",
            "2026-12-30,居酒屋,18:00,23:00,0,バイト",
            "2026/12/31,居酒屋,18:00,23:00,0,不正",
        ).joinToString("\r\n")
        val imported = structured(server, 5, "import_csv", buildJsonObject { put("csv", importCsv) })
        assertEquals(1, imported["importedCount"]!!.jsonPrimitive.int)
        assertEquals(1, imported["createdWorkplaces"]!!.jsonPrimitive.int)
        val errors = imported["errors"]!!.jsonArray
        assertEquals(1, errors.size)
        assertEquals(3, errors.single().jsonObject["line"]!!.jsonPrimitive.int)
        assertEquals(2, repository.data.value.shifts.size)
        assertTrue(repository.data.value.workplaces.any { it.name == "居酒屋" })

        val importedFile = structured(server, 6, "import_csv", buildJsonObject { put("path", outPath.toString()) })
        assertEquals(1, importedFile["importedCount"]!!.jsonPrimitive.int)
        assertEquals(0, importedFile["createdWorkplaces"]!!.jsonPrimitive.int)
        assertEquals(3, repository.data.value.shifts.size)

        assertTrue(toolError(server, 7, "import_csv", buildJsonObject { }).contains("csv または path"))
        assertTrue(
            toolError(server, 8, "import_csv", buildJsonObject { put("csv", "x"); put("path", "y") })
                .contains("どちらか一方"),
        )
        assertTrue(
            toolError(
                server,
                9,
                "import_csv",
                buildJsonObject { put("path", csvDir().resolve("missing.csv").toString()) },
            ).contains("読み込めません"),
        )
    }

    @Test
    fun csvTools_importShiftboardShiftAndWorkplaceCsvReportCounts() {
        val (server, repository) = newServer()
        seedCafe(server)

        val shiftCsv = listOf(
            "日付,開始,終了,休憩(分),深夜休憩(分),職場,グループ,シフト名,ステータス,日給,深夜手当,交通費,手当,メモ",
            "2026-12-30,09:00,17:00,60,0,カフェ,飲食,早番,確定,8500,0,500,0,通常シフト",
            "2026-12-31,22:00,05:00,0,30,コンビニ,小売,夜勤,確定,0,0,0,0,夜勤メモ",
        ).joinToString("\r\n")
        val shifts = structured(server, 2, "import_csv", buildJsonObject { put("csv", shiftCsv) })
        assertEquals("shifts", shifts["importType"]!!.jsonPrimitive.content)
        assertEquals("shiftboard_shifts_14col", shifts["format"]!!.jsonPrimitive.content)
        assertEquals(2, shifts["importedCount"]!!.jsonPrimitive.int)
        assertEquals(1, shifts["createdWorkplaces"]!!.jsonPrimitive.int)
        assertEquals(0, shifts["updatedWorkplaces"]!!.jsonPrimitive.int)
        assertEquals(0, shifts["errors"]!!.jsonArray.size)
        assertEquals(2, repository.data.value.shifts.size)
        assertTrue(repository.data.value.workplaces.any { it.name == "コンビニ" })
        assertEquals("早番 / 確定 / 通常シフト", repository.data.value.shifts.first().notes)

        val workplaceCsv = listOf(
            "shop_id,shop_name,base_hourly_rate,night_premium_percent,transport_allowance,pay_period_close_day,color_argb,group_name",
            "1,カフェ,1350,30,,20,#EF4444,飲食",
            "2,書店,1100,25,200,31,#0D9488,書籍",
            "3,コンビニ,1500,,0,,#2563EB,小売",
            "4,,1200,25,0,31,#2563EB,飲食",
        ).joinToString("\r\n")
        val workplaces = structured(server, 3, "import_csv", buildJsonObject { put("csv", workplaceCsv) })
        assertEquals("workplaces", workplaces["importType"]!!.jsonPrimitive.content)
        assertEquals("shiftboard_workplaces", workplaces["format"]!!.jsonPrimitive.content)
        assertEquals(0, workplaces["importedCount"]!!.jsonPrimitive.int)
        assertEquals(1, workplaces["createdWorkplaces"]!!.jsonPrimitive.int)
        assertEquals(2, workplaces["updatedWorkplaces"]!!.jsonPrimitive.int)
        val errors = workplaces["errors"]!!.jsonArray
        assertEquals(1, errors.size)
        assertEquals(5, errors.single().jsonObject["line"]!!.jsonPrimitive.int)
        assertTrue(errors.single().jsonObject["message"]!!.jsonPrimitive.content.contains("職場名"))

        val listed = structured(server, 4, "list_workplaces")
        val workplacesJson = listed["workplaces"]!!.jsonArray.map { it.jsonObject }
        assertEquals(3, workplacesJson.size)
        val cafe = workplacesJson.first { it["name"]!!.jsonPrimitive.content == "カフェ" }
        assertEquals(1350, cafe["baseHourlyRate"]!!.jsonPrimitive.int)
        assertEquals(30, cafe["nightPremiumPercent"]!!.jsonPrimitive.int)
        // 勤務先 CSV の空欄は既存値（seedCafe の交通費 500）を維持する
        assertEquals(500, cafe["transportAllowance"]!!.jsonPrimitive.int)
        assertEquals(20, cafe["payPeriodCloseDay"]!!.jsonPrimitive.int)
        assertEquals("#EF4444", cafe["color"]!!.jsonPrimitive.content)
        val konbini = workplacesJson.first { it["name"]!!.jsonPrimitive.content == "コンビニ" }
        assertEquals(1500, konbini["baseHourlyRate"]!!.jsonPrimitive.int)
        assertEquals(25, konbini["nightPremiumPercent"]!!.jsonPrimitive.int)
        assertEquals(31, konbini["payPeriodCloseDay"]!!.jsonPrimitive.int)
        assertEquals("#2563EB", konbini["color"]!!.jsonPrimitive.content)
        assertEquals(2, repository.data.value.shifts.size)

        val path = csvDir().resolve("shiftboard_workplaces_20261231.csv")
        Files.writeString(path, workplaceCsv, Charsets.UTF_8)
        val fromFile = structured(server, 5, "import_csv", buildJsonObject { put("path", path.toString()) })
        assertEquals("workplaces", fromFile["importType"]!!.jsonPrimitive.content)
        assertEquals(0, fromFile["createdWorkplaces"]!!.jsonPrimitive.int)
        assertEquals(3, fromFile["updatedWorkplaces"]!!.jsonPrimitive.int)
        assertEquals(1, fromFile["errors"]!!.jsonArray.size)

        val legacyCsv = listOf(
            "date,workplace,start,end,break_minutes,notes",
            "2027-01-01,書店,10:00,18:00,45,レガシー",
        ).joinToString("\r\n")
        val legacy = structured(server, 6, "import_csv", buildJsonObject { put("csv", legacyCsv) })
        assertEquals("shifts", legacy["importType"]!!.jsonPrimitive.content)
        assertEquals("shift_legacy_6col", legacy["format"]!!.jsonPrimitive.content)
        assertEquals(1, legacy["importedCount"]!!.jsonPrimitive.int)
        assertEquals(0, legacy["createdWorkplaces"]!!.jsonPrimitive.int)
        assertEquals(3, repository.data.value.shifts.size)
    }

    @Test
    fun serve_readsNewlineDelimitedMessagesAndWritesSingleLineResponses() {
        val (server, _) = newServer()
        val requests = listOf(
            request(1, "initialize", buildJsonObject { put("protocolVersion", "2025-06-18") }),
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            "",
            request(2, "tools/list"),
            request(
                3,
                "tools/call",
                buildJsonObject {
                    put("name", "list_workplaces")
                    put("arguments", buildJsonObject { })
                },
            ),
        ).joinToString("\n") + "\n"

        val output = ByteArrayOutputStream()
        server.serve(ByteArrayInputStream(requests.toByteArray(Charsets.UTF_8)), output)

        val lines = output.toString(Charsets.UTF_8.name()).trim().lines()
        assertEquals(3, lines.size)
        assertTrue(lines.all { it.isNotBlank() && !it.contains('\n') })
        assertEquals(
            listOf(1, 2, 3),
            lines.map { Json.parseToJsonElement(it).jsonObject["id"]!!.jsonPrimitive.int },
        )
        val third = Json.parseToJsonElement(lines[2]).jsonObject["result"]!!.jsonObject
        assertEquals(false, third["isError"]!!.jsonPrimitive.boolean)
        assertTrue(third.containsKey("structuredContent"))
    }

    // ---- Issue #2: CSV パスの制限・シンボリックリンク・サイズ上限・エラー無害化 ----

    private fun seedCafeWithShift(server: McpServer): Long {
        val cafeId = seedCafe(server)
        structured(
            server,
            900,
            "create_shift",
            buildJsonObject {
                put("workplaceId", cafeId)
                put("date", "2026-12-29")
                put("start", "09:00")
                put("end", "17:00")
                put("breakMinutes", 60)
                put("notes", "通常シフト")
            },
        )
        return cafeId
    }

    @Test
    fun csvTools_allowRelativePathsAndSubdirectoriesInsideCsvDir() {
        val (server, _) = newServer()
        seedCafeWithShift(server)

        val exported = structured(server, 2, "export_csv", buildJsonObject { put("path", "relative.csv") })
        val expected = csvDir().resolve("relative.csv")
        assertEquals(expected.toString(), exported["path"]!!.jsonPrimitive.content)
        assertTrue(Files.exists(expected))

        val nested = structured(server, 3, "export_csv", buildJsonObject { put("path", "sub/dir/nested.CSV") })
        val nestedPath = csvDir().resolve("sub").resolve("dir").resolve("nested.CSV")
        assertEquals(nestedPath.toString(), nested["path"]!!.jsonPrimitive.content)
        assertTrue(Files.exists(nestedPath))

        val imported = structured(server, 4, "import_csv", buildJsonObject { put("path", "relative.csv") })
        assertEquals(1, imported["importedCount"]!!.jsonPrimitive.int)
        val importedNested = structured(server, 5, "import_csv", buildJsonObject { put("path", nestedPath.toString()) })
        assertEquals(1, importedNested["importedCount"]!!.jsonPrimitive.int)
    }

    @Test
    fun csvTools_useCustomAllowedCsvDirWhenProvided() {
        val repository = DesktopRepository(tempFolder.root.toPath().resolve("custom-data.json"))
        val customDir = tempFolder.root.toPath().resolve("custom-csv").toAbsolutePath().normalize()
        val handler = McpToolHandler(repository, customDir)
        val server = McpServer(repository, handler)
        seedCafeWithShift(server)

        val exported = structured(server, 2, "export_csv", buildJsonObject { put("path", "custom.csv") })
        assertEquals(customDir.resolve("custom.csv").toString(), exported["path"]!!.jsonPrimitive.content)
        assertTrue(Files.exists(customDir.resolve("custom.csv")))

        val defaultDir = tempFolder.root.toPath().resolve("csv").toAbsolutePath().normalize()
        val defaultError = toolError(
            server,
            3,
            "export_csv",
            buildJsonObject { put("path", defaultDir.resolve("escape.csv").toString()) },
        )
        assertTrue(defaultError.contains("csv サブディレクトリ"))
        assertFalse(Files.exists(defaultDir.resolve("escape.csv")))
    }

    @Test
    fun csvTools_rejectPathsOutsideCsvDirAndTraversal() {
        val (server, repository) = newServer()
        seedCafeWithShift(server)
        val validCsv = "date,workplace,start,end,break_minutes,notes\r\n2026-12-30,カフェ,09:00,17:00,0,外のファイル"

        val outsideDir = Files.createTempDirectory(tempFolder.root.toPath(), "outside-").toAbsolutePath().normalize()
        val outsideExport = outsideDir.resolve("exported.csv")
        val outsideImport = outsideDir.resolve("imported.csv")
        Files.writeString(outsideImport, validCsv, Charsets.UTF_8)

        val rejectedExportPaths = listOf(
            outsideExport.toString(),
            "../exported.csv",
            "sub/../../exported.csv",
            outsideImport.toString().replace("imported.csv", "x/exported.csv"),
        )
        rejectedExportPaths.forEachIndexed { index, path ->
            val error = toolError(server, 10 + index, "export_csv", buildJsonObject { put("path", path) })
            assertTrue("export [$path]: $error", error.contains("csv サブディレクトリ") || error.contains(".."))
        }
        assertFalse(Files.exists(outsideExport))
        assertFalse(Files.exists(outsideDir.resolve("x")))

        val rejectedImportPaths = listOf(
            outsideImport.toString(),
            "../" + outsideDir.fileName.toString() + "/imported.csv",
            "sub/../../" + outsideDir.fileName.toString() + "/imported.csv",
        )
        rejectedImportPaths.forEachIndexed { index, path ->
            val error = toolError(server, 20 + index, "import_csv", buildJsonObject { put("path", path) })
            assertTrue("import [$path]: $error", error.contains("csv サブディレクトリ") || error.contains(".."))
        }
        assertEquals(1, repository.data.value.shifts.size)

        // 未許可ディレクトリに export もファイルを作らない
        assertFalse(Files.exists(tempFolder.root.toPath().resolve("exported.csv")))
        // 名前が前方一致するだけの兄弟ディレクトリも拒否する
        val siblingDir = tempFolder.root.toPath().resolve("csv2")
        Files.createDirectories(siblingDir)
        val sibling = toolError(
            server,
            30,
            "export_csv",
            buildJsonObject { put("path", siblingDir.resolve("sibling.csv").toString()) },
        )
        assertTrue(sibling.contains("csv サブディレクトリ"))
        assertFalse(Files.exists(siblingDir.resolve("sibling.csv")))
    }

    @Test
    fun csvTools_rejectNonCsvExtensionsBlankAndDirectoryTargets() {
        val (server, _) = newServer()
        val dir = csvDir()
        val directoryNamedCsv = dir.resolve("indir.csv")
        Files.createDirectories(directoryNamedCsv)

        val badPaths = listOf(
            "",
            "   ",
            "out.txt",
            "out",
            ".csv",
            " .csv",
            "out.csv/",
            "out.csv\\",
            "out.txt.csv.bak",
            "sub/out.csv/x",
            "../out.txt",
        )
        badPaths.forEachIndexed { index, path ->
            val exportError = toolError(server, 100 + index * 2, "export_csv", buildJsonObject { put("path", path) })
            assertTrue("export [$path] should be rejected: $exportError", exportError.isNotBlank())
            val importError = toolError(server, 101 + index * 2, "import_csv", buildJsonObject { put("path", path) })
            assertTrue("import [$path] should be rejected: $importError", importError.isNotBlank())
        }

        val dirExport = toolError(server, 200, "export_csv", buildJsonObject { put("path", "indir.csv") })
        assertTrue(dirExport.contains("通常のファイル"))
        val dirImport = toolError(server, 201, "import_csv", buildJsonObject { put("path", "indir.csv") })
        assertTrue(dirImport.contains("通常のファイル"))

        val remaining = Files.list(dir).use { stream -> stream.map { it.fileName.toString() }.toList() }
        assertEquals(listOf("indir.csv"), remaining)
        assertFalse(Files.exists(tempFolder.root.toPath().resolve("out.txt")))
    }

    @Test
    fun csvTools_rejectSymlinkEscapes() {
        val (server, repository) = newServer()
        seedCafeWithShift(server)
        val dir = csvDir()

        val outsideDir = Files.createTempDirectory(tempFolder.root.toPath(), "symlink-outside-").toAbsolutePath().normalize()
        val outsideSecret = outsideDir.resolve("secret.csv")
        Files.writeString(
            outsideSecret,
            "date,workplace,start,end,break_minutes,notes\r\n2026-12-30,カフェ,09:00,17:00,0,秘密のメモ",
            Charsets.UTF_8,
        )
        val secretBefore = Files.readString(outsideSecret, Charsets.UTF_8)

        // 1) 実シンボリックリンク: OS が作成を許可する環境でのみ検証する
        val fileLink = dir.resolve("file-link.csv")
        val fileLinkCreated = runCatching { Files.createSymbolicLink(fileLink, outsideSecret) }.isSuccess
        if (fileLinkCreated) {
            assertTrue(Files.isSymbolicLink(fileLink))
            val exportError = toolError(server, 1, "export_csv", buildJsonObject { put("path", "file-link.csv") })
            assertTrue(exportError.contains("シンボリックリンク"))
            assertEquals(secretBefore, Files.readString(outsideSecret, Charsets.UTF_8))

            val importError = toolError(server, 2, "import_csv", buildJsonObject { put("path", "file-link.csv") })
            assertTrue(importError.contains("シンボリックリンク"))
            assertEquals(1, repository.data.value.shifts.size)
        }

        val dirLink = dir.resolve("dir-link")
        val dirLinkCreated = runCatching { Files.createSymbolicLink(dirLink, outsideDir) }.isSuccess
        if (dirLinkCreated) {
            assertTrue(Files.isSymbolicLink(dirLink))
            val exportError = toolError(server, 3, "export_csv", buildJsonObject { put("path", "dir-link/out.csv") })
            assertTrue(exportError.contains("シンボリックリンク"))
            assertFalse(Files.exists(outsideDir.resolve("out.csv")))

            val importError = toolError(server, 4, "import_csv", buildJsonObject { put("path", "dir-link/secret.csv") })
            assertTrue(importError.contains("シンボリックリンク"))
        }

        // 2) Windows ジャンクション（特権なしで作成できるディレクトリリンク）でも、
        //    toRealPath() が許可ディレクトリ外を指すため脱出を拒否する。
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        if (isWindows) {
            val junction = dir.resolve("junction-dir")
            val process = ProcessBuilder("cmd.exe", "/c", "mklink", "/J", junction.toString(), outsideDir.toString())
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            val exit = process.waitFor()
            assertEquals("mklink /J failed: $output", 0, exit)
            assertTrue(Files.isDirectory(junction))

            val exportError = toolError(server, 5, "export_csv", buildJsonObject { put("path", "junction-dir/out.csv") })
            assertTrue("junction export: $exportError", exportError.contains("csv サブディレクトリ"))
            assertFalse(Files.exists(outsideDir.resolve("out.csv")))

            val importError = toolError(server, 6, "import_csv", buildJsonObject { put("path", "junction-dir/secret.csv") })
            assertTrue("junction import: $importError", importError.contains("csv サブディレクトリ"))
            assertEquals(1, repository.data.value.shifts.size)
            // 既存の対象ファイルが通常ファイルでも、外を指すジャンクション経由は書き換えない
            val overwriteError = toolError(server, 7, "export_csv", buildJsonObject { put("path", "junction-dir/secret.csv") })
            assertTrue(overwriteError.contains("csv サブディレクトリ"))
            assertEquals(secretBefore, Files.readString(outsideSecret, Charsets.UTF_8))
        }
    }

    @Test
    fun csvTools_rejectFilesOverTenMiB() {
        val (server, repository) = newServer()
        val dir = csvDir()
        val big = dir.resolve("big.csv")
        RandomAccessFile(big.toFile(), "rw").use { it.setLength(McpToolHandler.MAX_CSV_BYTES + 1) }

        val fileError = toolError(server, 1, "import_csv", buildJsonObject { put("path", "big.csv") })
        assertTrue(fileError, fileError.contains("10 MiB"))
        assertTrue(fileError, fileError.contains("大きすぎます"))
        assertEquals(0, repository.data.value.shifts.size)

        // 上限ちょうどはサイズでは拒否しない（中身は空行のみとして扱われる）
        val exact = dir.resolve("exact.csv")
        RandomAccessFile(exact.toFile(), "rw").use { it.setLength(McpToolHandler.MAX_CSV_BYTES) }
        val exactResult = structured(server, 2, "import_csv", buildJsonObject { put("path", "exact.csv") })
        assertEquals(0, exactResult["importedCount"]!!.jsonPrimitive.int)
        assertFalse(exactResult.toString().contains("10 MiB"))

        // インライン csv も UTF-8 バイト数で上限を超えれば拒否する
        val huge = "a".repeat((McpToolHandler.MAX_CSV_BYTES + 1).toInt())
        val inlineError = toolError(server, 3, "import_csv", buildJsonObject { put("csv", huge) })
        assertTrue(inlineError, inlineError.contains("10 MiB"))

        // マルチバイト文字は UTF-8 バイト数で判定される（約 3 bytes/文字 × 400 万文字 > 10 MiB）
        val multibyte = "あ".repeat(4_000_000)
        val multibyteError = toolError(server, 4, "import_csv", buildJsonObject { put("csv", multibyte) })
        assertTrue(multibyteError, multibyteError.contains("10 MiB"))
    }

    @Test
    fun importCsv_errorsDoNotEchoRawCellValues() {
        val (server, repository) = newServer()
        val collected = mutableListOf<String>()

        fun messages(imported: JsonObject): List<String> {
            val errors = imported["errors"]!!.jsonArray
            val list = errors.map { it.jsonObject["message"]!!.jsonPrimitive.content }
            collected.addAll(list)
            return list
        }

        val legacy = listOf(
            "date,workplace,start,end,break_minutes,notes",
            "SECRET_DATE_SENTINEL,カフェ,09:00,17:00,0,メモ",
            "2026-12-30,カフェ,SECRET_START_SENTINEL,17:00,0,メモ",
            "2026-12-30,カフェ,09:00,SECRET_END_SENTINEL,0,メモ",
            "2026-12-30,カフェ,09:00,17:00,SECRET_BREAK_SENTINEL,メモ",
        ).joinToString("\r\n")
        val legacyErrors = messages(structured(server, 1, "import_csv", buildJsonObject { put("csv", legacy) }))
        assertEquals(4, legacyErrors.size)
        assertTrue(legacyErrors[0].contains("日付"))
        assertTrue(legacyErrors[1].contains("開始時刻"))
        assertTrue(legacyErrors[2].contains("終了時刻"))
        assertTrue(legacyErrors[3].contains("休憩時間"))

        val shiftboard = listOf(
            "日付,開始,終了,休憩(分),深夜休憩(分),職場,グループ,シフト名,ステータス,日給,深夜手当,交通費,手当,メモ",
            "SECRET_DATE_SENTINEL,09:00,17:00,0,0,カフェ,飲食,早番,確定,0,0,0,0,メモ",
            "2026-12-30,SECRET_START_SENTINEL,17:00,0,0,カフェ,飲食,早番,確定,0,0,0,0,メモ",
            "2026-12-30,09:00,SECRET_END_SENTINEL,0,0,カフェ,飲食,早番,確定,0,0,0,0,メモ",
            "2026-12-30,09:00,17:00,SECRET_BREAK_SENTINEL,0,カフェ,飲食,早番,確定,0,0,0,0,メモ",
        ).joinToString("\r\n")
        val shiftboardErrors = messages(structured(server, 2, "import_csv", buildJsonObject { put("csv", shiftboard) }))
        assertEquals(4, shiftboardErrors.size)
        assertTrue(shiftboardErrors[0].contains("日付"))
        assertTrue(shiftboardErrors[1].contains("開始時刻"))
        assertTrue(shiftboardErrors[2].contains("終了時刻"))
        assertTrue(shiftboardErrors[3].contains("休憩時間"))

        val workplaces = listOf(
            "shop_name,base_hourly_rate,night_premium_percent,transport_allowance,pay_period_close_day,color_argb",
            "カフェ,SECRET_RATE_SENTINEL,25,0,31,#2563EB",
            "カフェ,1200,SECRET_NIGHT_SENTINEL,0,31,#2563EB",
            "カフェ,1200,25,SECRET_TRANSPORT_SENTINEL,31,#2563EB",
            "カフェ,1200,25,0,SECRET_CLOSE_SENTINEL,#2563EB",
            "カフェ,1200,25,0,31,SECRET_COLOR_SENTINEL",
            "カフェ,-91,25,0,31,#2563EB",
        ).joinToString("\r\n")
        val workplaceErrors = messages(structured(server, 3, "import_csv", buildJsonObject { put("csv", workplaces) }))
        assertEquals(6, workplaceErrors.size)
        assertTrue(workplaceErrors[0].contains("基本時給"))
        assertTrue(workplaceErrors[1].contains("深夜割増率"))
        assertTrue(workplaceErrors[2].contains("交通費"))
        assertTrue(workplaceErrors[3].contains("締め日"))
        assertTrue(workplaceErrors[4].contains("カラー"))
        assertTrue(workplaceErrors[5].contains("基本時給"))

        // ファイル経由の import_csv でも同様に生のセル値を返さない
        val path = csvDir().resolve("sanitize.csv")
        Files.writeString(path, legacy, Charsets.UTF_8)
        val fileErrors = messages(structured(server, 4, "import_csv", buildJsonObject { put("path", "sanitize.csv") }))
        assertEquals(4, fileErrors.size)

        collected.forEach { message ->
            assertFalse("error leaked raw cell value: $message", message.contains("SECRET_"))
            assertFalse("error ended with raw-value delimiter: $message", message.contains(": "))
        }
        assertTrue(repository.data.value.shifts.isEmpty())
    }

    // ---- Issue #2: GUI（別リポジトリインスタンス）が追加した職場・シフトを更新系ツールも即座に扱えること ----

    @Test
    fun writeTools_syncFromDiskBeforeValidatingGuiSideChanges() {
        val dataFile = tempFolder.root.toPath().resolve("mcp-data.json")
        val (server, mcpRepository) = newServer()
        // MCP 側が先に空のデータを読み込み、メモリ上の状態が古いままの状況を作る
        assertTrue(mcpRepository.data.value.workplaces.isEmpty())
        val guiRepository = DesktopRepository(dataFile)

        // GUI 相当が新しい職場を作成（MCP はまだ知らない）
        val guiWorkplaceId = guiRepository.addWorkplace(
            WorkplaceRecord(
                name = "書店",
                colorArgb = 0xFF0D9488.toInt(),
                baseHourlyRate = 1100,
                transportAllowance = 300,
            ),
        )
        assertTrue(mcpRepository.data.value.workplaces.isEmpty())

        // list_workplaces が GUI 追加直後の職場を認識する
        val listed = structured(server, 1, "list_workplaces")
        assertEquals(1, listed["workplaces"]!!.jsonArray.size)
        assertEquals(
            guiWorkplaceId,
            listed["workplaces"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.long,
        )

        // update_workplace が GUI 追加直後の職場を認識して更新できる
        val updatedWorkplace = structured(
            server,
            2,
            "update_workplace",
            buildJsonObject {
                put("id", guiWorkplaceId)
                put("name", "書店（更新）")
                put("baseHourlyRate", 1250)
            },
        )["workplace"]!!.jsonObject
        assertEquals("書店（更新）", updatedWorkplace["name"]!!.jsonPrimitive.content)
        assertEquals(1250, updatedWorkplace["baseHourlyRate"]!!.jsonPrimitive.int)

        // create_shift が GUI 追加の職場を認識して成功する
        val createdShift = structured(
            server,
            3,
            "create_shift",
            buildJsonObject {
                put("workplaceId", guiWorkplaceId)
                put("date", "2026-12-30")
                put("start", "09:00")
                put("end", "17:00")
                put("breakMinutes", 60)
            },
        )["shift"]!!.jsonObject
        assertEquals(guiWorkplaceId, createdShift["workplaceId"]!!.jsonPrimitive.long)
        assertEquals("書店（更新）", createdShift["workplaceName"]!!.jsonPrimitive.content)

        // GUI 相当が別のシフトを直接追加（MCP のメモリにはまだ無い）
        val guiShiftId = guiRepository.addShift(
            ShiftRecord(
                workplaceId = guiWorkplaceId,
                dateEpochDay = LocalDate.parse("2026-12-31").toEpochDay(),
                startMinute = 10 * 60,
                endMinute = 18 * 60,
                notes = "GUI追加",
            ),
        )
        assertTrue(mcpRepository.data.value.shifts.none { it.id == guiShiftId })

        // update_shift が GUI 追加直後のシフトを認識して更新できる
        val updatedShift = structured(
            server,
            4,
            "update_shift",
            buildJsonObject {
                put("id", guiShiftId)
                put("start", "11:00")
                put("end", "19:00")
                put("notes", "MCP更新")
            },
        )["shift"]!!.jsonObject
        assertEquals("11:00", updatedShift["start"]!!.jsonPrimitive.content)
        assertEquals("19:00", updatedShift["end"]!!.jsonPrimitive.content)
        assertEquals("MCP更新", updatedShift["notes"]!!.jsonPrimitive.content)

        // GUI 相当がさらにもう1件シフトを追加 → delete_shift がそれを認識して削除できる
        val guiShiftId2 = guiRepository.addShift(
            ShiftRecord(
                workplaceId = guiWorkplaceId,
                dateEpochDay = LocalDate.parse("2027-01-02").toEpochDay(),
                startMinute = 8 * 60,
                endMinute = 12 * 60,
            ),
        )
        val deletedShift = structured(server, 5, "delete_shift", buildJsonObject { put("id", guiShiftId2) })
        assertEquals(true, deletedShift["deleted"]!!.jsonPrimitive.boolean)
        assertEquals(guiShiftId2, deletedShift["id"]!!.jsonPrimitive.long)

        // GUI 相当がもう1つ職場を作成 → create_workplace は同期後の件数で既定カラーを選び、id も衝突しない
        val guiWorkplaceId2 = guiRepository.addWorkplace(
            WorkplaceRecord(name = "倉庫", colorArgb = 0xFF16A34A.toInt(), baseHourlyRate = 1000),
        )
        val createdWorkplace = structured(
            server,
            6,
            "create_workplace",
            buildJsonObject { put("name", "カフェ") },
        )["workplace"]!!.jsonObject
        val createdWorkplaceId = createdWorkplace["id"]!!.jsonPrimitive.long
        assertTrue(
            "new id $createdWorkplaceId must not collide with GUI-created ids",
            createdWorkplaceId != guiWorkplaceId && createdWorkplaceId != guiWorkplaceId2,
        )
        val expectedColor = String.format(java.util.Locale.ROOT, "#%06X", Palette.placeColors[2] and 0xFFFFFF)
        assertEquals(expectedColor, createdWorkplace["color"]!!.jsonPrimitive.content)

        // delete_workplace が GUI 追加の職場を認識して削除できる
        val deletedWorkplace = structured(server, 7, "delete_workplace", buildJsonObject { put("id", guiWorkplaceId2) })
        assertEquals(true, deletedWorkplace["deleted"]!!.jsonPrimitive.boolean)
        assertEquals(0, deletedWorkplace["deletedShiftCount"]!!.jsonPrimitive.int)

        // 最終状態がディスクと一致し、GUI 側の残り（書店とそのシフト）は消えていない
        val remainingNames = structured(server, 8, "list_workplaces")["workplaces"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(listOf("書店（更新）", "カフェ"), remainingNames)

        val fresh = DesktopRepository(dataFile)
        assertEquals(listOf("書店（更新）", "カフェ"), fresh.data.value.workplaces.map { it.name })
        assertEquals(2, fresh.data.value.shifts.size)
        assertTrue(fresh.data.value.shifts.any { it.id == guiShiftId && it.notes == "MCP更新" })
    }
}
