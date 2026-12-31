package com.terryblossom.openshiftboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ShiftCsvTest {
    private fun row(
        date: String = "2026-12-29",
        workplace: String = "カフェ",
        start: String = "09:00",
        end: String = "17:00",
        breakMinutes: Int = 60,
        notes: String = "通常シフト",
    ): CsvShiftRow = CsvShiftRow(
        date = LocalDate.parse(date),
        workplaceName = workplace,
        startMinute = requireNotNull(com.terryblossom.openshiftboard.domain.ShiftTime.parseClock(start)),
        endMinute = requireNotNull(com.terryblossom.openshiftboard.domain.ShiftTime.parseClock(end)),
        breakMinutes = breakMinutes,
        notes = notes,
    )

    @Test
    fun encode_writesHeaderCrlfAndBom() {
        val csv = ShiftCsv.encode(listOf(row()))

        assertTrue(csv.startsWith("\uFEFFdate,workplace,start,end,break_minutes,notes\r\n"))
        assertTrue(csv.endsWith("2026-12-29,カフェ,09:00,17:00,60,通常シフト\r\n"))
    }

    @Test
    fun encode_canOmitBomAndUseCustomLineEnding() {
        val csv = ShiftCsv.encode(listOf(row()), withBom = false, lineEnding = "\n")

        assertFalse(csv.startsWith("\uFEFF"))
        assertEquals(
            "date,workplace,start,end,break_minutes,notes\n2026-12-29,カフェ,09:00,17:00,60,通常シフト\n",
            csv,
        )
    }

    @Test
    fun encode_escapesCommasQuotesAndNewlines() {
        val row = row(
            workplace = "カフェ, 本店",
            notes = "\"特別\"メモ, 2行目\n3行目",
        )
        val csv = ShiftCsv.encode(listOf(row), withBom = false)

        assertTrue(csv.contains("\"カフェ, 本店\""))
        assertTrue(csv.contains("\"\"\"特別\"\"メモ, 2行目\n3行目\""))

        val parsed = ShiftCsv.parse(csv)
        assertEquals(emptyList<CsvRowError>(), parsed.errors)
        assertEquals(listOf(row), parsed.rows)
    }

    @Test
    fun roundTrip_preservesAllRows() {
        val rows = listOf(
            row(date = "2026-12-01", workplace = "カフェ", start = "09:00", end = "17:00", breakMinutes = 60, notes = "朝番"),
            row(date = "2026-12-01", workplace = "コンビニ", start = "22:00", end = "05:00", breakMinutes = 0, notes = "夜勤, 深夜手当あり"),
            row(date = "2026-12-02", workplace = "倉庫 \"A\"", start = "17:30", end = "22:15", breakMinutes = 15, notes = "改行\nあり"),
        )

        val csv = ShiftCsv.encode(rows)
        val parsed = ShiftCsv.parse(csv)

        assertTrue(parsed.errors.isEmpty())
        assertEquals(rows, parsed.rows)
    }

    @Test
    fun parse_acceptsHeaderlessLfAndShortHours() {
        val csv = "2026-01-02,店,9:00,17:30,45,メモ\n2026-01-03,店,22:00,5:00,0,夜"

        val parsed = ShiftCsv.parse(csv)

        assertTrue(parsed.errors.isEmpty())
        assertEquals(2, parsed.rows.size)
        val first = parsed.rows[0]
        assertEquals(LocalDate.of(2026, 1, 2), first.date)
        assertEquals("店", first.workplaceName)
        assertEquals(9 * 60, first.startMinute)
        assertEquals(17 * 60 + 30, first.endMinute)
        assertEquals(45, first.breakMinutes)
        assertEquals("メモ", first.notes)

        val second = parsed.rows[1]
        assertEquals(22 * 60, second.startMinute)
        assertEquals(5 * 60, second.endMinute)
        assertEquals(0, second.breakMinutes)
    }

    @Test
    fun parse_handlesBomAndCaseInsensitiveHeader() {
        val csv = "\uFEFFDATE,WORKPLACE,START,END,BREAK_MINUTES,NOTES\r\n2026-12-29,カフェ,09:00,17:00,60,通常\r\n"

        val parsed = ShiftCsv.parse(csv)

        assertTrue(parsed.errors.isEmpty())
        assertEquals(1, parsed.rows.size)
        assertEquals("カフェ", parsed.rows[0].workplaceName)
    }

    @Test
    fun parse_skipsBlankLines() {
        val csv = "\uFEFF" + ShiftCsv.HEADER + "\r\n\r\n2026-12-29,カフェ,09:00,17:00,60,通常\r\n\r\n"

        val parsed = ShiftCsv.parse(csv)

        assertTrue(parsed.errors.isEmpty())
        assertEquals(1, parsed.rows.size)
    }

    @Test
    fun parse_reportsInvalidRowsWithLineNumbers() {
        val csv = listOf(
            ShiftCsv.HEADER, // 1
            "2026-12-29,カフェ,09:00,17:00,60,ok", // 2
            "2026/12/29,カフェ,09:00,17:00,60,bad date", // 3
            "2026-12-29,カフェ,09:00,09:00,60,same time", // 4
            "2026-12-29,カフェ,09:00,17:00,480,break too long", // 5
            "2026-12-29,カフェ,09:00,17:00", // 6
            "2026-12-29,,09:00,17:00,60,no workplace", // 7
            "2026-12-29,カフェ,25:00,17:00,60,bad time", // 8
            "2026-12-29,カフェ,09:00,17:00,-5,negative break", // 9
        ).joinToString("\r\n")

        val parsed = ShiftCsv.parse(csv)

        assertEquals(1, parsed.rows.size)
        assertEquals(7, parsed.errors.size)
        assertEquals(listOf(3, 4, 5, 6, 7, 8, 9), parsed.errors.map { it.line })
        assertEquals(3, parsed.errors[0].line)
        assertTrue(parsed.errors[1].message.contains("同じ時刻"))
        assertTrue(parsed.errors[2].message.contains("休憩時間"))
        assertTrue(parsed.errors[3].message.contains("列数"))
        assertTrue(parsed.errors[4].message.contains("職場名"))
        assertTrue(parsed.errors[5].message.contains("開始時刻"))
        assertTrue(parsed.errors[6].message.contains("休憩時間"))
    }

    @Test
    fun parse_reportsUnterminatedQuote() {
        val csv = "date,workplace,start,end,break_minutes,notes\n2026-12-29,カフェ,09:00,17:00,60,\"閉じていない"

        val parsed = ShiftCsv.parse(csv)

        assertEquals(0, parsed.rows.size)
        assertEquals(1, parsed.errors.size)
        assertEquals(2, parsed.errors[0].line)
        assertTrue(parsed.errors[0].message.contains("引用符"))
    }

    @Test
    fun parse_skipsBreakEqualToOrLongerThanShift() {
        val csv = "2026-12-29,カフェ,09:00,17:00,480,equal\n2026-12-29,カフェ,09:00,17:00,600,longer"

        val parsed = ShiftCsv.parse(csv)

        assertEquals(0, parsed.rows.size)
        assertEquals(2, parsed.errors.size)
        assertEquals(listOf(1, 2), parsed.errors.map { it.line })
    }

    @Test
    fun parse_emptyInputReturnsEmptyResult() {
        val parsed = ShiftCsv.parse("")

        assertTrue(parsed.rows.isEmpty())
        assertTrue(parsed.errors.isEmpty())
    }

    @Test
    fun encode_sanitizeFormulas_prefixesTextColumnsOnlyWhenEnabled() {
        val dangerous = row(workplace = "=cmd", notes = "@evil")
        val sanitized = ShiftCsv.encode(listOf(dangerous), withBom = false, sanitizeFormulas = true)
        assertTrue(sanitized.contains(",'=cmd,"))
        assertTrue(sanitized.contains(",'@evil"))
        // 日付・時刻・休憩時間などの非テキスト列はそのまま
        assertTrue(sanitized.contains("2026-12-29,'=cmd,09:00,17:00,60,'@evil"))

        val plain = ShiftCsv.encode(listOf(dangerous), withBom = false)
        assertTrue(plain.contains(",=cmd,"))
        assertEquals(listOf(dangerous), ShiftCsv.parse(sanitized).rows)
    }

    @Test
    fun parse_oversizedCsv_reportsSizeError() {
        val parsed = ShiftCsv.parse("x".repeat(ShiftCsv.MAX_CSV_BYTES + 1))
        assertTrue(parsed.rows.isEmpty())
        assertEquals(1, parsed.errors.size)
        assertTrue(parsed.errors[0].message.contains("サイズ"))
    }

    @Test
    fun parse_tooManyRows_reportsRowLimitError() {
        val line = "2026-12-29,カフェ,09:00,17:00,60,メモ\n"
        val csv = ShiftCsv.HEADER + "\n" + line.repeat(ShiftCsv.MAX_CSV_ROWS + 1)
        val parsed = ShiftCsv.parse(csv)
        assertTrue(parsed.errors.any { it.message.contains("行数") })
    }
}
