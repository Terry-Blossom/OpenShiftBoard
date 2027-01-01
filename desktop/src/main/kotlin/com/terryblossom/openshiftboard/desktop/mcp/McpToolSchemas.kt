package com.terryblossom.openshiftboard.desktop.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

object McpToolSchemas {
    val toolNames: Set<String> = setOf(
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

    val tools: JsonArray = buildJsonArray {
        add(
            tool(
                name = "list_workplaces",
                description = "登録されている職場（勤務先）の一覧を返します。",
                properties = buildJsonObject { },
            ),
        )
        add(
            tool(
                name = "create_workplace",
                description = "職場を新規作成します。",
                properties = buildJsonObject {
                    put("name", stringProperty("職場名"))
                    put("color", stringProperty("カラー（#RRGGBB または #AARRGGBB）。省略時はパレットから自動選択"))
                    put("baseHourlyRate", integerProperty("時給（円/時）。既定値 1200", minimum = 0))
                    put("nightPremiumPercent", integerProperty("深夜割増率（%）。既定値 25", minimum = 0, maximum = 100))
                    put("transportAllowance", integerProperty("交通費（円/1シフト）。既定値 0", minimum = 0))
                    put("payPeriodCloseDay", integerProperty("給与締め日（1〜31、31は末日）。既定値 31", minimum = 1, maximum = 31))
                },
                required = listOf("name"),
            ),
        )
        add(
            tool(
                name = "update_workplace",
                description = "既存の職場を更新します。指定したフィールドのみ変更します。",
                properties = buildJsonObject {
                    put("id", integerProperty("職場ID"))
                    put("name", stringProperty("職場名"))
                    put("color", stringProperty("カラー（#RRGGBB または #AARRGGBB）"))
                    put("baseHourlyRate", integerProperty("時給（円/時）", minimum = 0))
                    put("nightPremiumPercent", integerProperty("深夜割増率（%）", minimum = 0, maximum = 100))
                    put("transportAllowance", integerProperty("交通費（円/1シフト）", minimum = 0))
                    put("payPeriodCloseDay", integerProperty("給与締め日（1〜31、31は末日）", minimum = 1, maximum = 31))
                },
                required = listOf("id"),
            ),
        )
        add(
            tool(
                name = "delete_workplace",
                description = "職場を削除します。その職場に登録されているシフトもすべて削除されます。",
                properties = buildJsonObject {
                    put("id", integerProperty("職場ID"))
                },
                required = listOf("id"),
            ),
        )
        add(
            tool(
                name = "list_shifts",
                description = "シフトの一覧を返します。yearMonth と workplaceId で絞り込めます（省略時は全期間・全職場）。",
                properties = buildJsonObject {
                    put("yearMonth", stringProperty("対象年月（yyyy-MM、例: 2026-12）"))
                    put("workplaceId", integerProperty("職場IDで絞り込む場合に指定"))
                },
            ),
        )
        add(
            tool(
                name = "create_shift",
                description = "シフトを新規作成します。end が start より前の場合は翌日跨ぎとして扱います。",
                properties = buildJsonObject {
                    put("workplaceId", integerProperty("職場ID"))
                    put("date", stringProperty("日付（yyyy-MM-dd、例: 2026-12-30）"))
                    put("start", stringProperty("開始時刻（HH:mm、例: 09:00）"))
                    put("end", stringProperty("終了時刻（HH:mm、例: 17:00）"))
                    put("breakMinutes", integerProperty("休憩時間（分）。既定値 0", minimum = 0))
                    put("notes", stringProperty("メモ。既定値 空文字"))
                },
                required = listOf("workplaceId", "date", "start", "end"),
            ),
        )
        add(
            tool(
                name = "update_shift",
                description = "既存のシフトを更新します。指定したフィールドのみ変更します。",
                properties = buildJsonObject {
                    put("id", integerProperty("シフトID"))
                    put("workplaceId", integerProperty("職場ID"))
                    put("date", stringProperty("日付（yyyy-MM-dd）"))
                    put("start", stringProperty("開始時刻（HH:mm）"))
                    put("end", stringProperty("終了時刻（HH:mm）"))
                    put("breakMinutes", integerProperty("休憩時間（分）", minimum = 0))
                    put("notes", stringProperty("メモ"))
                },
                required = listOf("id"),
            ),
        )
        add(
            tool(
                name = "delete_shift",
                description = "シフトを削除します。",
                properties = buildJsonObject {
                    put("id", integerProperty("シフトID"))
                },
                required = listOf("id"),
            ),
        )
        add(
            tool(
                name = "get_salary_summary",
                description = "給与の概算を集計します（実働時間・深夜時間・基本給・深夜割増・交通費・概算合計・職場別内訳）。" +
                    "yearMonth と workplaceId で絞り込めます（省略時は全期間・全職場）。",
                properties = buildJsonObject {
                    put("yearMonth", stringProperty("対象年月（yyyy-MM、例: 2026-12）"))
                    put("workplaceId", integerProperty("職場IDで絞り込む場合に指定"))
                },
            ),
        )
        add(
            tool(
                name = "export_csv",
                description = "すべてのシフトを CSV（UTF-8 BOM付き・CRLF、ヘッダー: date,workplace,start,end,break_minutes,notes）として書き出します。" +
                    "path を指定するとファイルにも保存します。",
                properties = buildJsonObject {
                    put(
                        "path",
                        stringProperty(
                            "保存先ファイルパス（省略時は CSV 文字列のみ返す）。" +
                                "データフォルダ配下の csv サブディレクトリ内の .csv ファイルのみ指定可能で、" +
                                "相対パスは csv サブディレクトリ基準で解決される",
                        ),
                    )
                },
            ),
        )
        add(
            tool(
                name = "import_csv",
                description = "CSV を読み込んでシフトまたは勤務先を取り込みます。ヘッダーから形式を自動判別し、対応するのは " +
                    "(1) 従来の6列シフトCSV（date,workplace,start,end,break_minutes,notes）、" +
                    "(2) シフトボード14列シフトCSV（日付,開始,終了,休憩(分),深夜休憩(分),職場,グループ,シフト名,ステータス,日給,深夜手当,交通費,手当,メモ）、" +
                    "(3) シフトボード勤務先CSV（shiftboard_workplaces_*.csv: shop_name,base_hourly_rate,night_premium_percent,transport_allowance,pay_period_close_day,color_argb など）。" +
                    "シフトCSVでは未登録の職場を自動作成し、勤務先CSVでは同名の既存職場を更新します（空欄の列は既存値・既定値を維持）。" +
                    "不正な行は行番号付きの errors として返ります。csv または path のどちらか一方を指定してください。",
                properties = buildJsonObject {
                    put("csv", stringProperty("CSV 文字列（UTF-8 で 10 MiB まで）"))
                    put(
                        "path",
                        stringProperty(
                            "CSV ファイルのパス（UTF-8、10 MiB まで）。" +
                                "データフォルダ配下の csv サブディレクトリ内の .csv ファイルのみ指定可能で、" +
                                "相対パスは csv サブディレクトリ基準で解決される",
                        ),
                    )
                },
            ),
        )
    }

    private fun tool(
        name: String,
        description: String,
        properties: JsonObject,
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        putJsonObject("inputSchema") {
            put("type", "object")
            put("properties", properties)
            if (required.isNotEmpty()) {
                putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
            }
            put("additionalProperties", false)
        }
    }

    private fun stringProperty(description: String): JsonObject = buildJsonObject {
        put("type", "string")
        put("description", description)
    }

    private fun integerProperty(description: String, minimum: Int? = null, maximum: Int? = null): JsonObject =
        buildJsonObject {
            put("type", "integer")
            put("description", description)
            if (minimum != null) put("minimum", minimum)
            if (maximum != null) put("maximum", maximum)
        }
}
