package com.terryblossom.openshiftboard.data

import com.terryblossom.openshiftboard.domain.ShiftTime
import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale

/** 取り込む CSV の種類。 */
enum class CsvImportType { SHIFTS, WORKPLACES }

/** ヘッダーから自動判別された CSV 形式。 */
enum class CsvFormat(
    val type: CsvImportType,
    val id: String,
    val label: String,
) {
    SHIFT_LEGACY_6COL(CsvImportType.SHIFTS, "shift_legacy_6col", "シフトCSV（6列）"),
    SHIFTBOARD_SHIFTS_14COL(CsvImportType.SHIFTS, "shiftboard_shifts_14col", "シフトボード シフトCSV（14列）"),
    SHIFTBOARD_WORKPLACES(CsvImportType.WORKPLACES, "shiftboard_workplaces", "シフトボード 勤務先CSV"),
}

/**
 * 勤務先 CSV の 1 行。
 * null は「セルが空欄」を表し、更新時は既存値を維持、新規作成時は既定値を使う。
 */
data class CsvWorkplaceRow(
    val workplaceName: String,
    val baseHourlyRate: Int? = null,
    val nightPremiumPercent: Int? = null,
    val transportAllowance: Int? = null,
    val payPeriodCloseDay: Int? = null,
    val colorArgb: Int? = null,
)

/** 自動判別した CSV のパース結果。 */
sealed class ParsedCsvImport {
    abstract val format: CsvFormat
    abstract val errors: List<CsvRowError>

    data class Shifts(
        override val format: CsvFormat,
        val rows: List<CsvShiftRow>,
        override val errors: List<CsvRowError>,
    ) : ParsedCsvImport()

    data class Workplaces(
        override val format: CsvFormat,
        val rows: List<CsvWorkplaceRow>,
        override val errors: List<CsvRowError>,
    ) : ParsedCsvImport()
}

/**
 * シフト・勤務先 CSV の自動判別とパース。
 *
 * 対応形式:
 * 1. 従来の 6 列シフト CSV（`date,workplace,start,end,break_minutes,notes`、ヘッダー省略可）
 * 2. シフトボードパッチ（ShiftboardCsvExportPatch）が出力する 14 列シフト CSV
 *    ヘッダー: `日付,開始,終了,休憩(分),深夜休憩(分),職場,グループ,シフト名,ステータス,日給,深夜手当,交通費,手当,メモ`
 * 3. 同パッチが出力する勤務先 CSV（`shiftboard_workplaces_*.csv`）
 *    ヘッダー: `shop_id,shop_name,base_hourly_rate,night_premium_percent,transport_allowance,pay_period_close_day,color_argb,group_name`
 *
 * ヘッダーは NFKC 正規化・前後空白除去・小文字化し、空白は `_` に置換して照合する（大文字小文字・全角半角を無視）。
 * ヘッダーがどの形式にも一致しない場合は、従来の 6 列シフト CSV（ヘッダーなしを含む）として扱う。
 */
object CsvImport {
    private val LEGACY_HEADER_FIELDS = listOf("date", "workplace", "start", "end", "break_minutes", "notes")

    private enum class ShiftCol { DATE, START, END, BREAK, WORKPLACE, SHIFT_NAME, STATUS, NOTES }

    private val SHIFTBOARD_SHIFT_ALIASES: Map<String, ShiftCol> = mapOf(
        "日付" to ShiftCol.DATE,
        "date" to ShiftCol.DATE,
        "開始" to ShiftCol.START,
        "開始時刻" to ShiftCol.START,
        "start" to ShiftCol.START,
        "終了" to ShiftCol.END,
        "終了時刻" to ShiftCol.END,
        "end" to ShiftCol.END,
        "休憩(分)" to ShiftCol.BREAK,
        "休憩" to ShiftCol.BREAK,
        "休憩時間(分)" to ShiftCol.BREAK,
        "break_minutes" to ShiftCol.BREAK,
        "break" to ShiftCol.BREAK,
        "職場" to ShiftCol.WORKPLACE,
        "勤務先" to ShiftCol.WORKPLACE,
        "workplace" to ShiftCol.WORKPLACE,
        "shop_name" to ShiftCol.WORKPLACE,
        "シフト名" to ShiftCol.SHIFT_NAME,
        "shift_name" to ShiftCol.SHIFT_NAME,
        "ステータス" to ShiftCol.STATUS,
        "status" to ShiftCol.STATUS,
        "メモ" to ShiftCol.NOTES,
        "notes" to ShiftCol.NOTES,
        "memo" to ShiftCol.NOTES,
    )

    private enum class WorkplaceCol { NAME, BASE_RATE, NIGHT_PREMIUM, TRANSPORT, CLOSE_DAY, COLOR }

    private val WORKPLACE_ALIASES: Map<String, WorkplaceCol> = mapOf(
        "shop_name" to WorkplaceCol.NAME,
        "workplace" to WorkplaceCol.NAME,
        "name" to WorkplaceCol.NAME,
        "base_hourly_rate" to WorkplaceCol.BASE_RATE,
        "hourly_rate" to WorkplaceCol.BASE_RATE,
        "night_premium_percent" to WorkplaceCol.NIGHT_PREMIUM,
        "night_rate_percent" to WorkplaceCol.NIGHT_PREMIUM,
        "transport_allowance" to WorkplaceCol.TRANSPORT,
        "pay_period_close_day" to WorkplaceCol.CLOSE_DAY,
        "close_day" to WorkplaceCol.CLOSE_DAY,
        "color_argb" to WorkplaceCol.COLOR,
        "color" to WorkplaceCol.COLOR,
    )

    private val WORKPLACE_NAME_KEYS = setOf("shop_name", "workplace", "name")

    /** 職場名らしき列に加えて、これがあれば勤務先 CSV と判定する列。shop_id と group_name は余剰列として無視する。 */
    private val WORKPLACE_EVIDENCE_KEYS = WORKPLACE_ALIASES.keys + setOf("shop_id", "group_name")

    fun parse(csv: String): ParsedCsvImport {
        val tokenized = ShiftCsv.tokenize(csv)
        val headerIndex = tokenized.records.indexOfFirst { !isBlankRecord(it.fields) }
        if (headerIndex < 0) {
            return ParsedCsvImport.Shifts(CsvFormat.SHIFT_LEGACY_6COL, emptyList(), tokenized.errors)
        }
        val header = tokenized.records[headerIndex].fields.map(::normalizeHeaderCell)
        return when {
            isLegacyHeader(header) -> legacyShifts(tokenized)
            isShiftboardShiftHeader(header) -> parseShiftboardShifts(tokenized, headerIndex, header)
            isWorkplaceHeader(header) -> parseWorkplaces(tokenized, headerIndex, header)
            else -> legacyShifts(tokenized)
        }
    }

    private fun legacyShifts(tokenized: ShiftCsv.Tokenized): ParsedCsvImport.Shifts {
        val result = ShiftCsv.parseTokenized(tokenized)
        return ParsedCsvImport.Shifts(CsvFormat.SHIFT_LEGACY_6COL, result.rows, result.errors)
    }

    private fun normalizeHeaderCell(cell: String): String {
        val nfkc = Normalizer.normalize(cell, Normalizer.Form.NFKC)
        return nfkc.trim().lowercase(Locale.ROOT).replace(WHITESPACE, "_")
    }

    private val WHITESPACE = Regex("\\s+")

    private fun isBlankRecord(fields: List<String>): Boolean =
        fields.size == 1 && fields[0].isBlank()

    private fun isLegacyHeader(header: List<String>): Boolean = header == LEGACY_HEADER_FIELDS

    private fun mapShiftColumns(header: List<String>): Map<ShiftCol, Int> {
        val columns = mutableMapOf<ShiftCol, Int>()
        header.forEachIndexed { index, name ->
            SHIFTBOARD_SHIFT_ALIASES[name]?.let { col ->
                if (col !in columns) columns[col] = index
            }
        }
        return columns
    }

    private fun isShiftboardShiftHeader(header: List<String>): Boolean {
        val columns = mapShiftColumns(header)
        return ShiftCol.DATE in columns &&
            ShiftCol.START in columns &&
            ShiftCol.END in columns &&
            ShiftCol.WORKPLACE in columns
    }

    private fun isWorkplaceHeader(header: List<String>): Boolean {
        if (header.isEmpty()) return false
        if ("shop_name" in header) return true
        if (header.all { it in WORKPLACE_NAME_KEYS }) return true
        if (header.any { it in WORKPLACE_NAME_KEYS }) {
            return header.any { it in WORKPLACE_EVIDENCE_KEYS && it !in WORKPLACE_NAME_KEYS }
        }
        return false
    }

    private fun parseShiftboardShifts(
        tokenized: ShiftCsv.Tokenized,
        headerIndex: Int,
        header: List<String>,
    ): ParsedCsvImport.Shifts {
        val errors = tokenized.errors.toMutableList()
        val columns = mapShiftColumns(header)
        val dateIndex = columns.getValue(ShiftCol.DATE)
        val startIndex = columns.getValue(ShiftCol.START)
        val endIndex = columns.getValue(ShiftCol.END)
        val workplaceIndex = columns.getValue(ShiftCol.WORKPLACE)
        val shiftNameIndex = columns[ShiftCol.SHIFT_NAME]
        val breakIndex = columns[ShiftCol.BREAK]
        val maxMappedIndex = columns.values.maxOrNull() ?: 0
        val rows = mutableListOf<CsvShiftRow>()

        for (recordIndex in headerIndex + 1 until tokenized.records.size) {
            val record = tokenized.records[recordIndex]
            val fields = record.fields
            if (isBlankRecord(fields)) continue

            if (fields.size <= maxMappedIndex) {
                errors.add(
                    CsvRowError(
                        record.line,
                        "列数が不正です（${header.size}列必要ですが ${fields.size} 列でした）",
                    ),
                )
                continue
            }

            val dateText = fields[dateIndex].trim()
            val date = runCatching { LocalDate.parse(dateText) }.getOrNull()
            if (date == null) {
                errors.add(CsvRowError(record.line, "日付が不正です（yyyy-MM-dd）: $dateText"))
                continue
            }

            val rawWorkplaceName = fields[workplaceIndex].trim()
            val shiftName = shiftNameIndex?.let { fields.getOrNull(it)?.trim() }.orEmpty()
            // シフトボードの「単発」シフトは職場列が空で、シフト名列に店名が入る。
            // 職場列が空でもシフト名が非空なら、それを職場名として採用する（両方空なら引き続きエラー）。
            val usedShiftNameAsWorkplace = rawWorkplaceName.isEmpty() && shiftName.isNotEmpty()
            val workplaceName = if (rawWorkplaceName.isEmpty()) shiftName else rawWorkplaceName
            if (workplaceName.isEmpty()) {
                errors.add(CsvRowError(record.line, "職場名が空です"))
                continue
            }

            val startText = fields[startIndex]
            val start = ShiftTime.parseClock(startText)
            if (start == null) {
                errors.add(CsvRowError(record.line, "開始時刻が不正です（HH:mm）: $startText"))
                continue
            }

            val endText = fields[endIndex]
            val end = ShiftTime.parseClock(endText)
            if (end == null) {
                errors.add(CsvRowError(record.line, "終了時刻が不正です（HH:mm）: $endText"))
                continue
            }

            if (start == end) {
                errors.add(CsvRowError(record.line, "開始と終了が同じ時刻です"))
                continue
            }

            val breakText = breakIndex?.let { fields[it].trim() } ?: ""
            val breakMinutes = if (breakText.isEmpty()) 0 else parseWholeNumber(breakText)
            if (breakMinutes == null || breakMinutes < 0) {
                errors.add(CsvRowError(record.line, "休憩時間が不正です: $breakText"))
                continue
            }

            if (breakMinutes >= ShiftTime.spanMinutes(start, end)) {
                errors.add(CsvRowError(record.line, "休憩時間が勤務時間以上です"))
                continue
            }

            rows.add(
                CsvShiftRow(
                    date = date,
                    workplaceName = workplaceName,
                    startMinute = start,
                    endMinute = end,
                    breakMinutes = breakMinutes,
                    notes = buildShiftboardNotes(
                        fields,
                        columns,
                        includeShiftName = !usedShiftNameAsWorkplace,
                    ),
                ),
            )
        }

        return ParsedCsvImport.Shifts(CsvFormat.SHIFTBOARD_SHIFTS_14COL, rows, errors)
    }

    /**
     * 14 列シフト CSV のメモは、シフト名・ステータス・メモのうち空でないものを ` / ` で連結して notes に格納する。
     * グループ・深夜休憩・日給・深夜手当・交通費・手当は取り込み対象外（給与は職場設定から再計算）。
     * シフト名を職場名へフォールバックした行では、同じ文字列が notes に重複しないようシフト名を除外する。
     */
    private fun buildShiftboardNotes(
        fields: List<String>,
        columns: Map<ShiftCol, Int>,
        includeShiftName: Boolean = true,
    ): String =
        listOfNotNull(
            ShiftCol.SHIFT_NAME.takeIf { includeShiftName },
            ShiftCol.STATUS,
            ShiftCol.NOTES,
        )
            .mapNotNull { col ->
                columns[col]?.let { fields.getOrNull(it)?.trim() }?.takeIf { it.isNotEmpty() }
            }
            .joinToString(" / ")

    private fun mapWorkplaceColumns(header: List<String>): Map<WorkplaceCol, Int> {
        val columns = mutableMapOf<WorkplaceCol, Int>()
        header.forEachIndexed { index, name ->
            WORKPLACE_ALIASES[name]?.let { col ->
                if (col !in columns) columns[col] = index
            }
        }
        return columns
    }

    private fun parseWorkplaces(
        tokenized: ShiftCsv.Tokenized,
        headerIndex: Int,
        header: List<String>,
    ): ParsedCsvImport.Workplaces {
        val errors = tokenized.errors.toMutableList()
        val columns = mapWorkplaceColumns(header)
        val nameIndex = columns.getValue(WorkplaceCol.NAME)
        val rows = mutableListOf<CsvWorkplaceRow>()

        for (recordIndex in headerIndex + 1 until tokenized.records.size) {
            val record = tokenized.records[recordIndex]
            val fields = record.fields
            if (isBlankRecord(fields)) continue

            fun cell(col: WorkplaceCol): String =
                columns[col]?.let { fields.getOrNull(it) }?.trim().orEmpty()

            val name = cell(WorkplaceCol.NAME)
            if (name.isEmpty()) {
                errors.add(CsvRowError(record.line, "職場名が空です"))
                continue
            }

            val baseText = cell(WorkplaceCol.BASE_RATE)
            val nightText = cell(WorkplaceCol.NIGHT_PREMIUM)
            val transportText = cell(WorkplaceCol.TRANSPORT)
            val closeText = cell(WorkplaceCol.CLOSE_DAY)
            val colorText = cell(WorkplaceCol.COLOR)

            try {
                val baseHourlyRate = parseOptionalInt(baseText, "基本時給")?.also {
                    if (it < 0) throw CsvFieldException("基本時給は0以上の整数で入力してください: $baseText")
                }
                val nightPremiumPercent = parseOptionalInt(nightText, "深夜割増率")?.also {
                    if (it !in 0..100) throw CsvFieldException("深夜割増率は0〜100の整数で入力してください: $nightText")
                }
                val transportAllowance = parseOptionalInt(transportText, "交通費")?.also {
                    if (it < 0) throw CsvFieldException("交通費は0以上の整数で入力してください: $transportText")
                }
                val payPeriodCloseDay = parseOptionalInt(closeText, "締め日")?.coerceIn(1, 31)
                val colorArgb = if (colorText.isEmpty()) {
                    null
                } else {
                    parseColorArgb(colorText) ?: throw CsvFieldException("カラーが不正です（ARGB整数 または #RRGGBB / #AARRGGBB）: $colorText")
                }

                rows.add(
                    CsvWorkplaceRow(
                        workplaceName = name,
                        baseHourlyRate = baseHourlyRate,
                        nightPremiumPercent = nightPremiumPercent,
                        transportAllowance = transportAllowance,
                        payPeriodCloseDay = payPeriodCloseDay,
                        colorArgb = colorArgb,
                    ),
                )
            } catch (error: CsvFieldException) {
                errors.add(CsvRowError(record.line, error.message ?: "値が不正です"))
            }
        }

        return ParsedCsvImport.Workplaces(CsvFormat.SHIFTBOARD_WORKPLACES, rows, errors)
    }

    private class CsvFieldException(message: String) : Exception(message)

    private fun parseOptionalInt(text: String, label: String): Int? {
        if (text.isEmpty()) return null
        return parseWholeNumber(text) ?: throw CsvFieldException("${label}が不正です: $text")
    }

    /** 整数文字列を読む。`1200.0` のような整数値の小数表記も受け付ける。 */
    internal fun parseWholeNumber(text: String): Int? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        trimmed.toIntOrNull()?.let { return it }
        val value = trimmed.toDoubleOrNull() ?: return null
        if (value.isNaN() || value.isInfinite()) return null
        if (value != Math.floor(value)) return null
        if (value < Int.MIN_VALUE.toDouble() || value > Int.MAX_VALUE.toDouble()) return null
        return value.toInt()
    }

    /**
     * カラーを ARGB の Int に変換する。
     * - `#RRGGBB`（不透明としてアルファ 0xFF を補う）/ `#AARRGGBB`
     * - 10 進の整数（負数・符号なし 32bit 値も可）
     * - `#` なしの 6 桁または 8 桁 16 進（英字を含む場合、または `0x` 接頭辞付き）
     */
    internal fun parseColorArgb(text: String): Int? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("#")) {
            return parseHexColor(trimmed.substring(1))
        }
        if (trimmed.startsWith("0x", ignoreCase = true)) {
            return parseHexColor(trimmed.substring(2))
        }
        if (DECIMAL_INTEGER.matches(trimmed)) {
            val value = trimmed.toLongOrNull() ?: return null
            if (value < Int.MIN_VALUE || value > 0xFFFFFFFFL) return null
            return value.toInt()
        }
        return parseHexColor(trimmed)
    }

    private val DECIMAL_INTEGER = Regex("-?\\d+")

    private fun parseHexColor(hex: String): Int? {
        if (hex.length != 6 && hex.length != 8) return null
        if (!hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        val value = hex.toLong(16)
        return if (hex.length == 6) (value or 0xFF000000L).toInt() else value.toInt()
    }
}
