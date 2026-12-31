package com.terryblossom.openshiftboard.desktop.mcp

import com.terryblossom.openshiftboard.desktop.BuildInfo
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter

/**
 * stdio 上で動作する Model Context Protocol (MCP) サーバー。
 * 1 行 1 メッセージの JSON-RPC 2.0 を読み書きする。ログ等は stdout に書かない。
 */
class McpServer(
    repository: DesktopRepository,
    private val toolHandler: McpToolHandler = McpToolHandler(repository),
) {
    private val prettyJson = Json { prettyPrint = true }

    fun serve(input: InputStream, output: OutputStream) {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val response = handleMessage(line) ?: continue
            writer.write(response)
            writer.newLine()
            writer.flush()
        }
    }

    /** 1 行の JSON-RPC メッセージを処理し、レスポンス JSON（1 行）を返す。通知の場合は null。 */
    fun handleMessage(raw: String): String? {
        val parsed = try {
            Json.parseToJsonElement(raw)
        } catch (error: Exception) {
            return errorResponse(JsonNull, PARSE_ERROR, "Parse error: ${error.message ?: "invalid JSON"}").toString()
        }
        val request = parsed as? JsonObject
            ?: return errorResponse(JsonNull, INVALID_REQUEST, "Invalid Request").toString()
        val hasId = request.containsKey("id")
        val id = request["id"] ?: JsonNull
        val method = (request["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: return if (hasId) {
                errorResponse(id, INVALID_REQUEST, "Invalid Request: method must be a string").toString()
            } else {
                null
            }

        if (!hasId) {
            // notifications/initialized などの通知には応答しない。
            return null
        }

        return try {
            val result: JsonObject = when (method) {
                "initialize" -> initializeResult(request["params"])
                "ping" -> buildJsonObject { }
                "tools/list" -> buildJsonObject { put("tools", McpToolSchemas.tools) }
                "tools/call" -> toolsCall(request["params"])
                else -> return errorResponse(id, METHOD_NOT_FOUND, "Method not found: $method").toString()
            }
            successResponse(id, result).toString()
        } catch (error: RpcException) {
            errorResponse(id, error.code, error.message ?: "Error").toString()
        } catch (error: Throwable) {
            errorResponse(
                id,
                INTERNAL_ERROR,
                "Internal error: ${error.message ?: error::class.simpleName}",
            ).toString()
        }
    }

    private fun initializeResult(params: JsonElement?): JsonObject {
        val requested = ((params as? JsonObject)?.get("protocolVersion") as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
        val protocolVersion = if (requested != null && requested in SUPPORTED_PROTOCOL_VERSIONS) {
            requested
        } else {
            LATEST_PROTOCOL_VERSION
        }
        return buildJsonObject {
            put("protocolVersion", protocolVersion)
            putJsonObject("capabilities") {
                putJsonObject("tools") { }
            }
            putJsonObject("serverInfo") {
                put("name", BuildInfo.APP_NAME)
                put("version", BuildInfo.VERSION)
            }
            put(
                "instructions",
                "OpenShiftBoard のシフト管理データ（職場・シフト・給与概算・CSV）を操作する MCP サーバーです。" +
                    "データはローカルの data.json に保存され、変更は即時にファイルへ書き込まれます。" +
                    "日付は yyyy-MM-dd、時刻は HH:mm、年月は yyyy-MM 形式で指定してください。",
            )
        }
    }

    private fun toolsCall(params: JsonElement?): JsonObject {
        val paramsObject = params as? JsonObject
            ?: throw RpcException(INVALID_PARAMS, "Invalid params: object expected")
        val name = (paramsObject["name"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?: throw RpcException(INVALID_PARAMS, "Invalid params: name is required")
        val argumentsElement = paramsObject["arguments"]
        val arguments = when {
            argumentsElement == null || argumentsElement is JsonNull -> buildJsonObject { }
            argumentsElement is JsonObject -> argumentsElement
            else -> throw RpcException(INVALID_PARAMS, "Invalid params: arguments must be an object")
        }
        if (name !in McpToolSchemas.toolNames) {
            throw RpcException(INVALID_PARAMS, "Unknown tool: $name")
        }

        return try {
            val payload = runBlocking { toolHandler.call(name, arguments) }
            toolResult(payload, isError = false)
        } catch (error: McpToolException) {
            toolResult(JsonPrimitive(error.message ?: "エラー"), isError = true)
        }
    }

    private fun toolResult(payload: JsonElement, isError: Boolean): JsonObject {
        val text = if (payload is JsonPrimitive) {
            payload.content
        } else {
            prettyJson.encodeToString(JsonElement.serializer(), payload)
        }
        return buildJsonObject {
            putJsonArray("content") {
                add(
                    buildJsonObject {
                        put("type", "text")
                        put("text", text)
                    },
                )
            }
            put("isError", isError)
            if (!isError && payload is JsonObject) {
                put("structuredContent", payload)
            }
        }
    }

    private fun successResponse(id: JsonElement, result: JsonObject): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun errorResponse(id: JsonElement, code: Int, message: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }

    companion object {
        const val LATEST_PROTOCOL_VERSION = "2025-06-18"
        val SUPPORTED_PROTOCOL_VERSIONS = listOf("2025-06-18", "2025-03-26", "2024-11-05")

        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602
        const val INTERNAL_ERROR = -32603
    }
}

private class RpcException(val code: Int, message: String) : Exception(message)
