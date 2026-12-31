package com.terryblossom.openshiftboard.data

import com.terryblossom.openshiftboard.domain.ShiftTime
import java.time.LocalDate
import java.util.Locale

data class CsvShiftRow(
    val date: LocalDate,
    val workplaceName: String,
    val startMinute: Int,
    val endMinute: Int,
    val breakMinutes: Int,
    val notes: String,
)

data class CsvRowError(
    val line: Int,
    val message: String,
)

data class CsvParseResult(
    val rows: List<CsvShiftRow>,
    val errors: List<CsvRowError>,
)

/**
 * シフト CSV の変換（RFC 4180 準拠のクォート・カンマ・改行・BOM 対応）。
 *
 * ヘッダー: date,workplace,start,end,break_minutes,notes
 * - date: yyyy-MM-dd
 * - start / end: HH:mm（end < start は翌日跨ぎ）
 * - break_minutes: 0 以上の整数
 */
object ShiftCsv {
    const val HEADER = "date,workplace,start,end,break_minutes,notes"
    const val MAX_CSV_BYTES: Int = 10 * 1024 * 1024
    const val MAX_CSV_ROWS: Int = 50_000
    private val FORMULA_TRIGGERS = setOf('=', '+', '-', '@', '\t', '\r')
    private val HEADER_FIELDS = listOf("date", "workplace", "start", "end", "break_minutes", "notes")

    fun encode(
        rows: List<CsvShiftRow>,
        withBom: Boolean = true,
        lineEnding: String = "\r\n",
        sanitizeFormulas: Boolean = false,
    ): String {
        val sb = StringBuilder()
        if (withBom) sb.append('\uFEFF')
        sb.append(HEADER).append(lineEnding)
        for (row in rows) {
            val fields = listOf(
                row.date.toString(),
                if (sanitizeFormulas) sanitizeFormula(row.workplaceName) else row.workplaceName,
                ShiftTime.formatClockPadded(row.startMinute),
                ShiftTime.formatClockPadded(row.endMinute),
                row.breakMinutes.toString(),
                if (sanitizeFormulas) sanitizeFormula(row.notes) else row.notes,
            )
            sb.append(fields.joinToString(",") { escape(fields = it) }).append(lineEnding)
        }
        return sb.toString()
    }

    fun parse(csv: String): CsvParseResult = parseTokenized(tokenize(csv))

    internal fun parseTokenized(tokenized: Tokenized): CsvParseResult {
        val errors = tokenized.errors.toMutableList()
        val rows = mutableListOf<CsvShiftRow>()
        var headerChecked = false

        for (record in tokenized.records) {
            val fields = record.fields
            if (fields.size == 1 && fields[0].isBlank()) continue

            if (!headerChecked) {
                headerChecked = true
                if (isHeader(fields)) continue
            }

            if (fields.size != 6) {
                errors.add(CsvRowError(record.line, "列数が不正です（6列必要ですが ${fields.size} 列でした）"))
                continue
            }

            val date = runCatching { LocalDate.parse(fields[0].trim()) }.getOrNull()
            if (date == null) {
                errors.add(CsvRowError(record.line, "日付が不正です（yyyy-MM-dd）: ${fields[0]}"))
                continue
            }

            val workplaceName = unsanitizeFormula(fields[1].trim())
            if (workplaceName.isEmpty()) {
                errors.add(CsvRowError(record.line, "職場名が空です"))
                continue
            }

            val start = ShiftTime.parseClock(fields[2])
            if (start == null) {
                errors.add(CsvRowError(record.line, "開始時刻が不正です（HH:mm）: ${fields[2]}"))
                continue
            }

            val end = ShiftTime.parseClock(fields[3])
            if (end == null) {
                errors.add(CsvRowError(record.line, "終了時刻が不正です（HH:mm）: ${fields[3]}"))
                continue
            }

            if (start == end) {
                errors.add(CsvRowError(record.line, "開始と終了が同じ時刻です"))
                continue
            }

            val breakMinutes = fields[4].trim().toIntOrNull()
            if (breakMinutes == null || breakMinutes < 0) {
                errors.add(CsvRowError(record.line, "休憩時間が不正です: ${fields[4]}"))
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
                    notes = unsanitizeFormula(fields[5]),
                ),
            )
        }

        return CsvParseResult(rows = rows, errors = errors)
    }

    internal fun sanitizeFormula(value: String): String =
        if (value.isNotEmpty() && value[0] in FORMULA_TRIGGERS) "'" + value else value

    internal fun unsanitizeFormula(value: String): String =
        if (value.length >= 2 && value[0] == '\'' && value[1] in FORMULA_TRIGGERS) value.substring(1) else value

    private fun escape(fields: String): String {
        val needsQuote = fields.any { it == ',' || it == '"' || it == '\n' || it == '\r' } ||
            fields.startsWith(" ") ||
            fields.endsWith(" ")
        return if (needsQuote) "\"" + fields.replace("\"", "\"\"") + "\"" else fields
    }

    private fun isHeader(fields: List<String>): Boolean {
        if (fields.size != HEADER_FIELDS.size) return false
        return fields.map { it.trim().lowercase(Locale.ROOT) } == HEADER_FIELDS
    }

    internal data class RawRecord(val line: Int, val fields: List<String>)

    internal data class Tokenized(val records: List<RawRecord>, val errors: List<CsvRowError>)

    internal fun tokenize(csv: String): Tokenized {
        if (csv.toByteArray(Charsets.UTF_8).size > MAX_CSV_BYTES) {
            return Tokenized(emptyList(), listOf(CsvRowError(1, "CSVサイズが上限（" + (MAX_CSV_BYTES / 1024 / 1024) + " MiB）を超えています")))
        }
        val text = if (csv.startsWith("\uFEFF")) csv.substring(1) else csv
        val records = mutableListOf<RawRecord>()
        val errors = mutableListOf<CsvRowError>()
        var fields = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var quoteStartLine = 1
        var line = 1
        var recordLine = 1
        var i = 0

        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    if (c == '\n') line++
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> {
                        if (field.isEmpty()) {
                            inQuotes = true
                            quoteStartLine = line
                        } else {
                            field.append('"')
                        }
                    }

                    ',' -> {
                        fields.add(field.toString())
                        field.setLength(0)
                    }

                    '\r', '\n' -> {
                        if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                        fields.add(field.toString())
                        field.setLength(0)
                        records.add(RawRecord(recordLine, fields.toList()))
                        if (records.size > MAX_CSV_ROWS) {
                            errors.add(CsvRowError(recordLine, "CSV行数が上限（" + MAX_CSV_ROWS + "行）を超えています"))
                            return Tokenized(records, errors)
                        }
                        fields = mutableListOf()
                        line++
                        recordLine = line
                    }

                    else -> field.append(c)
                }
            }
            i++
        }

        if (inQuotes) {
            errors.add(CsvRowError(quoteStartLine, "引用符が閉じられていません"))
        } else if (field.isNotEmpty() || fields.isNotEmpty()) {
            fields.add(field.toString())
            records.add(RawRecord(recordLine, fields.toList()))
        }

        return Tokenized(records, errors)
    }
}
