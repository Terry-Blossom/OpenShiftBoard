package com.terryblossom.openshiftboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CsvImportTest {
    /** ShiftboardCsvExportPatch.java が出力する 14 列シフト CSV のヘッダーそのまま。 */
    private val shiftboardShiftHeader =
        "日付,開始,終了,休憩(分),深夜休憩(分),職場,グループ,シフト名,ステータス,日給,深夜手当,交通費,手当,メモ"

    /** ShiftboardCsvExportPatch.java が出力する勤務先 CSV のヘッダーそのまま。 */
    private val shiftboardWorkplaceHeader =
        "shop_id,shop_name,base_hourly_rate,night_premium_percent,transport_allowance,pay_period_close_day,color_argb,group_name"

    private fun shiftsOf(csv: String): ParsedCsvImport.Shifts {
        val parsed = CsvImport.parse(csv)
        assertTrue("expected shifts but was $parsed", parsed is ParsedCsvImport.Shifts)
        return parsed as ParsedCsvImport.Shifts
    }

    private fun workplacesOf(csv: String): ParsedCsvImport.Workplaces {
        val parsed = CsvImport.parse(csv)
        assertTrue("expected workplaces but was $parsed", parsed is ParsedCsvImport.Workplaces)
        return parsed as ParsedCsvImport.Workplaces
    }

    // ---- 既存 6 列シフト CSV ----

    @Test
    fun parse_detectsLegacySixColumnCsvAndKeepsSameResult() {
        val csv = "\uFEFF" + ShiftCsv.HEADER + "\r\n2026-12-29,カフェ,09:00,17:00,60,通常シフト\r\n"

        val parsed = shiftsOf(csv)

        assertEquals(CsvFormat.SHIFT_LEGACY_6COL, parsed.format)
        assertTrue(parsed.errors.isEmpty())
        assertEquals(
            listOf(
                CsvShiftRow(
                    date = LocalDate.of(2026, 12, 29),
                    workplaceName = "カフェ",
                    startMinute = 9 * 60,
                    endMinute = 17 * 60,
                    breakMinutes = 60,
                    notes = "通常シフト",
                ),
            ),
            parsed.rows,
        )
        assertEquals(ShiftCsv.parse(csv).rows, parsed.rows)
        assertEquals(ShiftCsv.parse(csv).errors, parsed.errors)
    }

    @Test
    fun parse_treatsHeaderlessSixColumnCsvAsLegacy() {
        val parsed = shiftsOf("2026-01-02,店,9:00,17:30,45,メモ\n2026-01-03,店,22:00,5:00,0,夜")

        assertEquals(CsvFormat.SHIFT_LEGACY_6COL, parsed.format)
        assertTrue(parsed.errors.isEmpty())
        assertEquals(2, parsed.rows.size)
        assertEquals("店", parsed.rows[0].workplaceName)
        assertEquals("夜", parsed.rows[1].notes)
    }

    // ---- シフトボード 14 列シフト CSV ----

    @Test
    fun parseShiftboardShifts_readsFourteenColumnsWithBomAndCrlf() {
        val csv = "\uFEFF" + listOf(
            shiftboardShiftHeader,
            "2026-12-30,09:00,17:00,60,0,カフェ,飲食,早番,確定,8500,0,500,0,通常シフト",
            "2026-12-31,22:00,05:00,0,30,コンビニ,小売,夜勤,時間変更の申請中,0,0,0,0,\"メモ, カンマあり\"",
        ).joinToString("\r\n") + "\r\n"

        val parsed = shiftsOf(csv)

        assertEquals(CsvFormat.SHIFTBOARD_SHIFTS_14COL, parsed.format)
        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty())
        assertEquals(2, parsed.rows.size)

        val first = parsed.rows[0]
        assertEquals(LocalDate.of(2026, 12, 30), first.date)
        assertEquals("カフェ", first.workplaceName)
        assertEquals(9 * 60, first.startMinute)
        assertEquals(17 * 60, first.endMinute)
        assertEquals(60, first.breakMinutes)
        assertEquals("早番 / 確定 / 通常シフト", first.notes)

        val second = parsed.rows[1]
        assertEquals(LocalDate.of(2026, 12, 31), second.date)
        assertEquals("コンビニ", second.workplaceName)
        assertEquals(22 * 60, second.startMinute)
        assertEquals(5 * 60, second.endMinute)
        assertEquals(0, second.breakMinutes)
        assertEquals("夜勤 / 時間変更の申請中 / メモ, カンマあり", second.notes)
    }

    @Test
    fun parseShiftboardShifts_usesMemoOnlyOrEmptyNotesGracefully() {
        val csv = listOf(
            shiftboardShiftHeader,
            // シフト名・ステータスが空でメモのみ
            "2026-12-30,09:00,17:00,60,0,カフェ,飲食,,,8500,0,0,0,メモだけ",
            // すべて空
            "2026-12-30,09:00,17:00,60,0,カフェ,飲食,,,,,,,",
        ).joinToString("\r\n")

        val parsed = shiftsOf(csv)

        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty())
        assertEquals(listOf("メモだけ", ""), parsed.rows.map { it.notes })
    }

    @Test
    fun parseShiftboardShifts_fallsBackToShiftNameWhenWorkplaceIsBlank() {
        // シフトボードの「単発」シフトは職場列が空で、シフト名列に店名が入る（実データ 2026-12-31 の形そのまま）。
        val csv = listOf(
            shiftboardShiftHeader,
            "2022-12-25,16:00,20:00,0,0,,,ファミマ上池代夫婦坂店,単発,1500,,734,,",
            "2023-03-22,10:30,14:00,0,0,,,イタリアン,単発,4000,,1000,,",
            "2023-04-12,17:00,21:00,0,0,,,単発バイト,単発,1300,,900,,",
        ).joinToString("\r\n")

        val parsed = shiftsOf(csv)

        assertEquals(CsvFormat.SHIFTBOARD_SHIFTS_14COL, parsed.format)
        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty())
        assertEquals(3, parsed.rows.size)
        assertEquals(
            listOf("ファミマ上池代夫婦坂店", "イタリアン", "単発バイト"),
            parsed.rows.map { it.workplaceName },
        )
        // 職場名へフォールバックしたシフト名は notes に重複させない（ステータスのみ残る）
        assertEquals(listOf("単発", "単発", "単発"), parsed.rows.map { it.notes })
        assertEquals(16 * 60, parsed.rows[0].startMinute)
        assertEquals(20 * 60, parsed.rows[0].endMinute)
    }

    @Test
    fun parseShiftboardShifts_fallbackKeepsOtherNotesWithoutDuplicatingShiftName() {
        val csv = listOf(
            shiftboardShiftHeader,
            "2026-12-30,09:00,17:00,60,0,,飲食,単発バイト,単発,1300,0,900,0,直行直帰",
        ).joinToString("\r\n")

        val parsed = shiftsOf(csv)

        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty())
        val row = parsed.rows.single()
        assertEquals("単発バイト", row.workplaceName)
        assertEquals("単発 / 直行直帰", row.notes)
    }

    @Test
    fun parseShiftboardShifts_errorsWhenWorkplaceAndShiftNameAreBothBlank() {
        val csv = listOf(
            shiftboardShiftHeader, // 1
            "2026-12-30,09:00,17:00,60,0,,飲食,,単発,1300,0,900,0,両方空", // 2
        ).joinToString("\r\n")

        val parsed = shiftsOf(csv)

        assertEquals(CsvFormat.SHIFTBOARD_SHIFTS_14COL, parsed.format)
        assertTrue(parsed.rows.isEmpty())
        assertEquals(1, parsed.errors.size)
        assertEquals(2, parsed.errors.single().line)
        assertTrue(parsed.errors.single().message.contains("職場名"))
    }

    @Test
    fun parseShiftboardShifts_treatsBlankBreakAsZero() {
        val csv = listOf(
            shiftboardShiftHeader,
            "2026-12-30,09:00,17:00,,0,カフェ,飲食,早番,確定,8500,0,500,0,メモ",
        ).joinToString("\r\n")

        val parsed = shiftsOf(csv)

        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty())
        assertEquals(0, parsed.rows.single().breakMinutes)
    }

    @Test
    fun parseShiftboardShifts_acceptsHeaderVariationsAndExtraColumns() {
        // 全角括弧・前後空白・大文字小文字・列順の入れ替え・余剰列を含む揺れたヘッダー
        val csv = listOf(
            "\uFEFF 職場 , メモ ,開始,終了,日付,休憩（分）,深夜休憩（分）,グループ,シフト名,ステータス,日給,深夜手当,交通費,手当,備考",
            "居酒屋,バイト,18:00,23:00,2026-12-30,0,0,飲食,ホール,確定,0,0,0,0,無視される列",
        ).joinToString("\r\n")

        val parsed = shiftsOf(csv)

        assertEquals(CsvFormat.SHIFTBOARD_SHIFTS_14COL, parsed.format)
        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty())
        val row = parsed.rows.single()
        assertEquals(LocalDate.of(2026, 12, 30), row.date)
        assertEquals("居酒屋", row.workplaceName)
        assertEquals(18 * 60, row.startMinute)
        assertEquals(23 * 60, row.endMinute)
        assertEquals(0, row.breakMinutes)
        assertEquals("ホール / 確定 / バイト", row.notes)
    }

    @Test
    fun parseShiftboardShifts_reportsInvalidRowsWithLineNumbers() {
        val csv = listOf(
            shiftboardShiftHeader, // 1
            "2026-12-30,09:00,17:00,60,0,カフェ,飲食,早番,確定,8500,0,500,0,ok", // 2
            "2026/12/30,09:00,17:00,60,0,カフェ,飲食,早番,確定,8500,0,500,0,日付不正", // 3
            "2026-12-30,09:00,17:00,60,0,,飲食,,確定,8500,0,500,0,職場もシフト名もなし", // 4
            "2026-12-30,25:00,17:00,60,0,カフェ,飲食,早番,確定,8500,0,500,0,開始不正", // 5
            "2026-12-30,09:00,99:00,60,0,カフェ,飲食,早番,確定,8500,0,500,0,終了不正", // 6
            "2026-12-30,09:00,09:00,60,0,カフェ,飲食,早番,確定,8500,0,500,0,同時刻", // 7
            "2026-12-30,09:00,17:00,abc,0,カフェ,飲食,早番,確定,8500,0,500,0,休憩不正", // 8
            "2026-12-30,09:00,17:00,-5,0,カフェ,飲食,早番,確定,8500,0,500,0,休憩負", // 9
            "2026-12-30,09:00,17:00,480,0,カフェ,飲食,早番,確定,8500,0,500,0,休憩過多", // 10
            "2026-12-30,09:00,17:00,60,0,カフェ,飲食,早番,確定", // 11: 列不足
        ).joinToString("\r\n")

        val parsed = shiftsOf(csv)

        assertEquals(1, parsed.rows.size)
        assertEquals(listOf(3, 4, 5, 6, 7, 8, 9, 10, 11), parsed.errors.map { it.line })
        assertEquals(true, parsed.errors[0].message.contains("日付"))
        assertEquals(true, parsed.errors[1].message.contains("職場名"))
        assertEquals(true, parsed.errors[2].message.contains("開始時刻"))
        assertEquals(true, parsed.errors[3].message.contains("終了時刻"))
        assertEquals(true, parsed.errors[4].message.contains("同じ時刻"))
        assertEquals(true, parsed.errors[5].message.contains("休憩時間"))
        assertEquals(true, parsed.errors[6].message.contains("休憩時間"))
        assertEquals(true, parsed.errors[7].message.contains("休憩時間"))
        assertEquals(true, parsed.errors[8].message.contains("列数"))
    }

    // ---- シフトボード勤務先 CSV ----

    @Test
    fun parseWorkplaces_readsStandardShiftboardHeader() {
        val csv = "\uFEFF" + listOf(
            shiftboardWorkplaceHeader,
            "1,カフェ,1200,25,500,15,-16777216,飲食",
            "2,コンビニ,1500,30,0,31,#2563EB,小売",
            "3,倉庫,1000,20,300,0,#80FF0000,物流",
        ).joinToString("\r\n") + "\r\n"

        val parsed = workplacesOf(csv)

        assertEquals(CsvFormat.SHIFTBOARD_WORKPLACES, parsed.format)
        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty())
        assertEquals(3, parsed.rows.size)

        assertEquals(
            CsvWorkplaceRow(
                workplaceName = "カフェ",
                baseHourlyRate = 1200,
                nightPremiumPercent = 25,
                transportAllowance = 500,
                payPeriodCloseDay = 15,
                colorArgb = 0xFF000000.toInt(),
            ),
            parsed.rows[0],
        )
        assertEquals(0xFF2563EB.toInt(), parsed.rows[1].colorArgb)
        assertEquals(0xFF2563EB.toInt(), parsed.rows[1].colorArgb)
        // 締め日 0 は 1 にクランプ
        assertEquals(1, parsed.rows[2].payPeriodCloseDay)
        assertEquals(0x80FF0000.toInt(), parsed.rows[2].colorArgb)
    }

    @Test
    fun parseWorkplaces_acceptsAliasesMixedCaseAndIgnoresExtraColumns() {
        val csv = listOf(
            "Shop_ID,Shop_Name,Hourly_Rate,Night_Rate_Percent,Transport_Allowance,Close_Day,Color,Group_Name,Extra_Note",
            "10,書店,1300,35,200,25,FF2563EB,販売,無視",
            "11,薬局,1400,35,200,32,#0D9488,医療,無視",
        ).joinToString("\r\n")

        val parsed = workplacesOf(csv)

        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty())
        assertEquals(2, parsed.rows.size)
        assertEquals("書店", parsed.rows[0].workplaceName)
        assertEquals(1300, parsed.rows[0].baseHourlyRate)
        assertEquals(35, parsed.rows[0].nightPremiumPercent)
        assertEquals(200, parsed.rows[0].transportAllowance)
        assertEquals(25, parsed.rows[0].payPeriodCloseDay)
        assertEquals(0xFF2563EB.toInt(), parsed.rows[0].colorArgb)
        // 締め日 32 は 31 にクランプ
        assertEquals(31, parsed.rows[1].payPeriodCloseDay)
        assertEquals(0xFF0D9488.toInt(), parsed.rows[1].colorArgb)
    }

    @Test
    fun parseWorkplaces_acceptsNameAndWorkplaceAliases() {
        val byName = workplacesOf("name,base_hourly_rate\n花屋,1100")
        assertEquals(CsvFormat.SHIFTBOARD_WORKPLACES, byName.format)
        assertEquals("花屋", byName.rows.single().workplaceName)
        assertEquals(1100, byName.rows.single().baseHourlyRate)

        val byWorkplace = workplacesOf("workplace,color,transport_allowance\n喫茶店,#EF4444,150")
        assertEquals("喫茶店", byWorkplace.rows.single().workplaceName)
        assertEquals(0xFFEF4444.toInt(), byWorkplace.rows.single().colorArgb)
        assertEquals(150, byWorkplace.rows.single().transportAllowance)
    }

    @Test
    fun parseWorkplaces_keepsBlankNumericCellsAsNull() {
        val csv = listOf(
            "shop_name,base_hourly_rate,night_premium_percent,transport_allowance,pay_period_close_day,color_argb",
            "本屋,, ,300,, ",
        ).joinToString("\r\n")

        val parsed = workplacesOf(csv)

        assertTrue(parsed.errors.toString(), parsed.errors.isEmpty())
        val row = parsed.rows.single()
        assertEquals("本屋", row.workplaceName)
        assertNull(row.baseHourlyRate)
        assertNull(row.nightPremiumPercent)
        assertEquals(300, row.transportAllowance)
        assertNull(row.payPeriodCloseDay)
        assertNull(row.colorArgb)
    }

    @Test
    fun parseWorkplaces_reportsInvalidRowsWithLineNumbers() {
        val csv = listOf(
            shiftboardWorkplaceHeader, // 1
            "1,カフェ,1200,25,500,15,#2563EB,飲食", // 2
            "2,,1200,25,500,15,#2563EB,飲食", // 3 職場名が空
            "3,A,abc,25,500,15,#2563EB,飲食", // 4 基本時給が数値でない
            "4,B,-1,25,500,15,#2563EB,飲食", // 5 基本時給が負
            "5,C,1200,101,500,15,#2563EB,飲食", // 6 深夜割増が範囲外
            "6,D,1200,25,-5,15,#2563EB,飲食", // 7 交通費が負
            "7,E,1200,25,500,xx,#2563EB,飲食", // 8 締め日が数値でない
            "8,F,1200,25,500,15,not-a-color,飲食", // 9 カラー不正
            "9,G,1200,25,500,15,#12345,飲食", // 10 カラー桁数不正
        ).joinToString("\r\n")

        val parsed = workplacesOf(csv)

        assertEquals(1, parsed.rows.size)
        assertEquals(listOf(3, 4, 5, 6, 7, 8, 9, 10), parsed.errors.map { it.line })
        assertEquals(true, parsed.errors[0].message.contains("職場名"))
        assertEquals(true, parsed.errors[1].message.contains("基本時給"))
        assertEquals(true, parsed.errors[2].message.contains("基本時給"))
        assertEquals(true, parsed.errors[3].message.contains("深夜割増率"))
        assertEquals(true, parsed.errors[4].message.contains("交通費"))
        assertEquals(true, parsed.errors[5].message.contains("締め日"))
        assertEquals(true, parsed.errors[6].message.contains("カラー"))
        assertEquals(true, parsed.errors[7].message.contains("カラー"))
    }

    @Test
    fun parseColorArgb_handlesSupportedFormats() {
        assertEquals(0xFF2563EB.toInt(), CsvImport.parseColorArgb("#2563EB"))
        assertEquals(0x80FF0000.toInt(), CsvImport.parseColorArgb("#80FF0000"))
        assertEquals(0xFF2563EB.toInt(), CsvImport.parseColorArgb("FF2563EB"))
        assertEquals(0xFF000000.toInt(), CsvImport.parseColorArgb("-16777216"))
        assertEquals(-1, CsvImport.parseColorArgb("4294967295"))
        assertEquals(0xFF2563EB.toInt(), CsvImport.parseColorArgb("0xFF2563EB"))
        assertNull(CsvImport.parseColorArgb(""))
        assertNull(CsvImport.parseColorArgb("#12"))
        assertNull(CsvImport.parseColorArgb("xyz"))
        assertNull(CsvImport.parseColorArgb("999999999999"))
    }

    @Test
    fun parse_emptyInputReturnsEmptyShiftResult() {
        val parsed = shiftsOf("")

        assertEquals(CsvFormat.SHIFT_LEGACY_6COL, parsed.format)
        assertTrue(parsed.rows.isEmpty())
        assertTrue(parsed.errors.isEmpty())
    }

    @Test
    fun parse_unterminatedQuoteIsReportedAsError() {
        val csv = "shop_name,base_hourly_rate\n\"閉じていない,1200"

        val parsed = workplacesOf(csv)

        assertTrue(parsed.rows.isEmpty())
        assertEquals(1, parsed.errors.size)
        assertEquals(2, parsed.errors[0].line)
        assertTrue(parsed.errors[0].message.contains("引用符"))
        assertNotNull(parsed.format)
    }
}
