package com.terryblossom.openshiftboard.desktop.data

import com.terryblossom.openshiftboard.data.CsvFormat
import com.terryblossom.openshiftboard.data.CsvImportType
import com.terryblossom.openshiftboard.data.Palette
import com.terryblossom.openshiftboard.data.ShiftCsv
import com.terryblossom.openshiftboard.domain.ShiftTime
import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.time.LocalDate
import kotlin.streams.toList

class DesktopRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newFile(name: String = "data.json") =
        tempFolder.root.toPath().resolve("nested-$name").resolve("data.json")

    private fun workplace(name: String = "カフェ", rate: Int = 1200) = WorkplaceRecord(
        name = name,
        colorArgb = Palette.placeColors.first(),
        baseHourlyRate = rate,
        nightPremiumPercent = 25,
        transportAllowance = 500,
        payPeriodCloseDay = 31,
    )

    private fun shift(workplaceId: Long, start: String = "09:00", end: String = "17:00", breakMinutes: Int = 60) =
        ShiftRecord(
            workplaceId = workplaceId,
            dateEpochDay = LocalDate.of(2026, 12, 29).toEpochDay(),
            startMinute = requireNotNull(ShiftTime.parseClock(start)),
            endMinute = requireNotNull(ShiftTime.parseClock(end)),
            breakMinutes = breakMinutes,
            notes = "通常シフト",
        )

    @Test
    fun newRepository_startsEmptyWithoutCreatingFileUntilMutation() {
        val file = newFile()
        val repository = DesktopRepository(file)

        assertTrue(repository.data.value.workplaces.isEmpty())
        assertTrue(repository.data.value.shifts.isEmpty())
        assertFalse(Files.exists(file))
    }

    @Test
    fun addAndUpdate_persistAcrossReload() {
        val file = newFile()
        val repository = DesktopRepository(file)

        val workplaceId = repository.addWorkplace(workplace())
        val secondId = repository.addWorkplace(workplace(name = "コンビニ", rate = 1500))
        val shiftId = repository.addShift(shift(workplaceId))

        assertEquals(1L, workplaceId)
        assertEquals(2L, secondId)
        assertEquals(1L, shiftId)
        assertEquals(listOf(0, 1), repository.data.value.workplaces.map { it.sortOrder })

        val reloaded = DesktopRepository(file)
        assertEquals(repository.data.value, reloaded.data.value)

        reloaded.updateShift(shift(workplaceId).copy(id = shiftId, breakMinutes = 45, notes = "更新済み"))
        reloaded.updateWorkplace(reloaded.data.value.workplaces.first().copy(baseHourlyRate = 1350))

        val again = DesktopRepository(file)
        assertEquals(45, again.data.value.shifts.single().breakMinutes)
        assertEquals("更新済み", again.data.value.shifts.single().notes)
        assertEquals(1350, again.data.value.workplaces.first().baseHourlyRate)
    }

    @Test
    fun deleteOperations_removeOnlyTheTarget() {
        val repository = DesktopRepository(newFile())
        val cafeId = repository.addWorkplace(workplace())
        val konbiniId = repository.addWorkplace(workplace(name = "コンビニ"))
        val cafeShift = repository.addShift(shift(cafeId))
        val konbiniShift = repository.addShift(shift(konbiniId))

        repository.deleteShift(cafeShift)
        assertEquals(listOf(konbiniShift), repository.data.value.shifts.map { it.id })

        repository.addShift(shift(cafeId))
        repository.deleteWorkplace(cafeId)

        assertEquals(listOf(konbiniId), repository.data.value.workplaces.map { it.id })
        assertEquals(1, repository.data.value.shifts.size)
        assertEquals(konbiniId, repository.data.value.shifts.single().workplaceId)
    }

    @Test
    fun importCsv_createsMissingWorkplacesCaseInsensitivelyAndReportsErrors() {
        val file = newFile()
        val repository = DesktopRepository(file)
        val csv = listOf(
            ShiftCsv.HEADER,
            "2026-12-29,Cafe,09:00,17:00,60,朝番",
            "2026-12-30,CAFE,22:00,05:00,0,夜勤",
            "2026/12/31,Cafe,09:00,17:00,60,日付不正",
        ).joinToString("\r\n")

        val result = repository.importCsv(csv)

        assertEquals(2, result.importedCount)
        assertEquals(1, result.createdWorkplaces)
        assertEquals(1, result.errors.size)
        assertEquals(4, result.errors.single().line)

        val created = repository.data.value.workplaces.single()
        assertEquals("Cafe", created.name)
        assertEquals(Palette.placeColors.first(), created.colorArgb)
        assertEquals(0, created.baseHourlyRate)
        assertEquals(25, created.nightPremiumPercent)
        assertEquals(31, created.payPeriodCloseDay)
        assertEquals(2, repository.data.value.shifts.size)
        assertTrue(repository.data.value.shifts.all { it.workplaceId == created.id })

        val second = repository.importCsv("2026-12-31,cafe,10:00,14:00,0,再利用")
        assertEquals(1, second.importedCount)
        assertEquals(0, second.createdWorkplaces)
        assertTrue(second.errors.isEmpty())
        assertEquals(1, repository.data.value.workplaces.size)

        val reloaded = DesktopRepository(file)
        assertEquals(3, reloaded.data.value.shifts.size)
    }

    @Test
    fun exportCsv_roundTripsAllShifts() {
        val repository = DesktopRepository(newFile())
        val cafeId = repository.addWorkplace(workplace())
        repository.addShift(shift(cafeId, start = "09:00", end = "17:00", breakMinutes = 60))
        repository.addShift(
            shift(cafeId, start = "22:00", end = "05:00", breakMinutes = 0).copy(
                dateEpochDay = LocalDate.of(2026, 12, 30).toEpochDay(),
                notes = "夜勤, 手当あり",
            ),
        )

        val csv = repository.exportCsv()

        assertTrue(csv.startsWith("\uFEFFdate,workplace,start,end,break_minutes,notes\r\n"))
        val parsed = ShiftCsv.parse(csv)
        assertTrue(parsed.errors.isEmpty())
        assertEquals(2, parsed.rows.size)
        assertEquals("2026-12-29", parsed.rows[0].date.toString())
        assertEquals("09:00", ShiftTime.formatClockPadded(parsed.rows[0].startMinute))
        assertEquals("夜勤, 手当あり", parsed.rows[1].notes)

        val target = DesktopRepository(newFile("target.json"))
        val importResult = target.importCsv(csv)
        assertEquals(2, importResult.importedCount)
        assertEquals(1, importResult.createdWorkplaces)
        assertEquals(repository.exportCsv(), target.exportCsv())
    }

    @Test
    fun corruptFile_isMovedAsideAndReported() {
        val file = newFile()
        Files.createDirectories(file.parent)
        Files.writeString(file, "{ not valid json", Charsets.UTF_8)

        val repository = DesktopRepository(file)

        assertNotNull(repository.loadWarning)
        assertTrue(repository.data.value.workplaces.isEmpty())
        assertFalse(Files.exists(file))
        val backups = Files.list(file.parent).use { stream ->
            stream.filter { it.fileName.toString().contains(".corrupt-") }.toList()
        }
        assertEquals(1, backups.size)

        repository.addWorkplace(workplace())
        assertTrue(Files.exists(file))
    }

    private val shiftboardShiftHeader =
        "日付,開始,終了,休憩(分),深夜休憩(分),職場,グループ,シフト名,ステータス,日給,深夜手当,交通費,手当,メモ"

    private val shiftboardWorkplaceHeader =
        "shop_id,shop_name,base_hourly_rate,night_premium_percent,transport_allowance,pay_period_close_day,color_argb,group_name"

    @Test
    fun importCsv_shiftboard14Columns_createsWorkplacesAndImportsShifts() {
        val file = newFile()
        val repository = DesktopRepository(file)
        val csv = "\uFEFF" + listOf(
            shiftboardShiftHeader,
            "2026-12-30,09:00,17:00,60,0,Cafe,飲食,早番,確定,8500,0,500,0,通常シフト",
            "2026-12-31,22:00,05:00,0,30,Konbini,小売,夜勤,時間変更の申請中,0,0,0,0,\"メモ, カンマあり\"",
            "2027-01-01,10:00,14:00,,0,CAFE,飲食,昼番,確定,0,0,0,0,",
            "2027/01/02,10:00,14:00,0,0,Cafe,飲食,昼番,確定,0,0,0,0,日付不正",
        ).joinToString("\r\n")

        val result = repository.importCsv(csv)

        assertEquals(CsvFormat.SHIFTBOARD_SHIFTS_14COL, result.format)
        assertEquals(CsvImportType.SHIFTS, result.importType)
        assertEquals(3, result.importedCount)
        assertEquals(2, result.createdWorkplaces)
        assertEquals(0, result.updatedWorkplaces)
        assertEquals(1, result.errors.size)
        assertEquals(5, result.errors.single().line)

        val data = repository.data.value
        assertEquals(listOf("Cafe", "Konbini"), data.workplaces.map { it.name })
        assertEquals(listOf(0, 1), data.workplaces.map { it.sortOrder })
        assertEquals(Palette.placeColors[0], data.workplaces[0].colorArgb)
        assertEquals(Palette.placeColors[1], data.workplaces[1].colorArgb)
        // 14 列シフト CSV の自動作成は従来どおり既定値
        assertEquals(0, data.workplaces[0].baseHourlyRate)
        assertEquals(25, data.workplaces[0].nightPremiumPercent)
        assertEquals(31, data.workplaces[0].payPeriodCloseDay)

        assertEquals(3, data.shifts.size)
        val cafeShift = data.shifts[0]
        assertEquals(data.workplaces[0].id, cafeShift.workplaceId)
        assertEquals(LocalDate.of(2026, 12, 30).toEpochDay(), cafeShift.dateEpochDay)
        assertEquals(9 * 60, cafeShift.startMinute)
        assertEquals(17 * 60, cafeShift.endMinute)
        assertEquals(60, cafeShift.breakMinutes)
        assertEquals("早番 / 確定 / 通常シフト", cafeShift.notes)

        val nightShift = data.shifts[1]
        assertEquals(data.workplaces[1].id, nightShift.workplaceId)
        assertEquals(22 * 60, nightShift.startMinute)
        assertEquals(5 * 60, nightShift.endMinute)
        assertEquals(0, nightShift.breakMinutes)
        assertEquals("夜勤 / 時間変更の申請中 / メモ, カンマあり", nightShift.notes)

        // 大文字小文字を無視して既存の Cafe に紐づき、休憩の空欄は 0 分になる
        val thirdShift = data.shifts[2]
        assertEquals(data.workplaces[0].id, thirdShift.workplaceId)
        assertEquals(0, thirdShift.breakMinutes)
        assertEquals("昼番 / 確定", thirdShift.notes)

        val reloaded = DesktopRepository(file)
        assertEquals(data, reloaded.data.value)
    }

    @Test
    fun importCsv_workplaceCsv_createsAndUpdatesExistingWorkplacesByName() {
        val file = newFile()
        val repository = DesktopRepository(file)
        val cafeId = repository.addWorkplace(workplace(name = "カフェ", rate = 1200))
        repository.addShift(shift(cafeId))

        val csv = "\uFEFF" + listOf(
            shiftboardWorkplaceHeader,
            "1,カフェ,1350,30,,20,#EF4444,飲食",
            "2,コンビニ,1500,,300,,#2563EB,小売",
        ).joinToString("\r\n")

        val result = repository.importCsv(csv)

        assertEquals(CsvFormat.SHIFTBOARD_WORKPLACES, result.format)
        assertEquals(CsvImportType.WORKPLACES, result.importType)
        assertEquals(0, result.importedCount)
        assertEquals(1, result.createdWorkplaces)
        assertEquals(1, result.updatedWorkplaces)
        assertTrue(result.errors.isEmpty())

        val data = repository.data.value
        assertEquals(listOf("カフェ", "コンビニ"), data.workplaces.map { it.name })
        assertEquals(1, data.shifts.size)

        val cafe = data.workplaces[0]
        assertEquals(cafeId, cafe.id)
        assertEquals(1350, cafe.baseHourlyRate)
        assertEquals(30, cafe.nightPremiumPercent)
        // 空欄の交通費は既存値 500 を維持
        assertEquals(500, cafe.transportAllowance)
        assertEquals(20, cafe.payPeriodCloseDay)
        assertEquals(0xFFEF4444.toInt(), cafe.colorArgb)
        assertEquals(0, cafe.sortOrder)

        val konbini = data.workplaces[1]
        assertEquals("コンビニ", konbini.name)
        assertEquals(1500, konbini.baseHourlyRate)
        // 空欄の深夜割増・締め日は新規作成の既定値
        assertEquals(25, konbini.nightPremiumPercent)
        assertEquals(300, konbini.transportAllowance)
        assertEquals(31, konbini.payPeriodCloseDay)
        assertEquals(0xFF2563EB.toInt(), konbini.colorArgb)
        assertEquals(1, konbini.sortOrder)

        val reloaded = DesktopRepository(file)
        assertEquals(data, reloaded.data.value)

        // 別名ヘッダー + 余剰列 + 空欄: 指定列だけ更新し、他は既存値を維持
        val aliasCsv = listOf(
            "Shop_ID,Shop_Name,Hourly_Rate,Night_Rate_Percent,Transport_Allowance,Close_Day,Color,Group_Name,Extra_Note",
            "10,カフェ,1400,,,25,#0D9488,飲食,無視される値",
            "11,書店,,,,,#334155,書籍,",
        ).joinToString("\r\n")

        val second = repository.importCsv(aliasCsv)

        assertEquals(CsvFormat.SHIFTBOARD_WORKPLACES, second.format)
        assertEquals(1, second.createdWorkplaces)
        assertEquals(1, second.updatedWorkplaces)
        assertTrue(second.errors.isEmpty())

        val afterAlias = repository.data.value
        val cafeAfter = afterAlias.workplaces.first { it.name == "カフェ" }
        assertEquals(1400, cafeAfter.baseHourlyRate)
        assertEquals(30, cafeAfter.nightPremiumPercent)
        assertEquals(500, cafeAfter.transportAllowance)
        assertEquals(25, cafeAfter.payPeriodCloseDay)
        assertEquals(0xFF0D9488.toInt(), cafeAfter.colorArgb)

        val bookstore = afterAlias.workplaces.first { it.name == "書店" }
        assertEquals(0, bookstore.baseHourlyRate)
        assertEquals(25, bookstore.nightPremiumPercent)
        assertEquals(0, bookstore.transportAllowance)
        assertEquals(31, bookstore.payPeriodCloseDay)
        assertEquals(0xFF334155.toInt(), bookstore.colorArgb)
        assertEquals(2, bookstore.sortOrder)
        assertEquals(1, afterAlias.shifts.size)
    }

    @Test
    fun importCsv_workplaceCsv_reportsInvalidRowsAndStillAppliesValidRows() {
        val repository = DesktopRepository(newFile())
        val csv = listOf(
            "shop_name,base_hourly_rate,color_argb",
            "カフェ,1300,#2563EB",
            ",1200,#2563EB",
            "コンビニ,abc,#2563EB",
            "書店,1100,not-a-color",
        ).joinToString("\r\n")

        val result = repository.importCsv(csv)

        assertEquals(CsvFormat.SHIFTBOARD_WORKPLACES, result.format)
        assertEquals(0, result.importedCount)
        assertEquals(1, result.createdWorkplaces)
        assertEquals(0, result.updatedWorkplaces)
        assertEquals(listOf(3, 4, 5), result.errors.map { it.line })
        assertEquals(true, result.errors[0].message.contains("職場名"))
        assertEquals(true, result.errors[1].message.contains("基本時給"))
        assertEquals(true, result.errors[2].message.contains("カラー"))
        assertEquals(listOf("カフェ"), repository.data.value.workplaces.map { it.name })
        assertEquals(1300, repository.data.value.workplaces.single().baseHourlyRate)
    }

    @Test
    fun syncFromDisk_picksUpChangesWrittenByAnotherInstance() {
        val file = newFile()
        val gui = DesktopRepository(file)
        val workplaceId = gui.addWorkplace(workplace())
        gui.addShift(shift(workplaceId))

        // 別インスタンス（MCP サーバー相当）が同じファイルへ追加する。
        val other = DesktopRepository(file)
        other.addShift(shift(workplaceId).copy(notes = "別プロセス追加"))

        // syncFromDisk() を呼ぶまでは GUI 側のメモリは古いまま。
        assertEquals(1, gui.data.value.shifts.size)

        val synced = gui.syncFromDisk()
        assertEquals(2, synced.shifts.size)
        assertEquals(2, gui.data.value.shifts.size)
        assertEquals(setOf("通常シフト", "別プロセス追加"), gui.data.value.shifts.map { it.notes }.toSet())
    }

    @Test
    fun syncFromDisk_keepsMemoryWhenFileIsMissing() {
        val file = newFile()
        val repository = DesktopRepository(file)
        val workplaceId = repository.addWorkplace(workplace())
        repository.addShift(shift(workplaceId))
        Files.delete(file)

        val synced = repository.syncFromDisk()

        assertEquals(1, synced.shifts.size)
        assertEquals(1, repository.data.value.shifts.size)
        assertFalse(Files.exists(file))
    }

    @Test
    fun syncFromDisk_leavesCorruptFileUntouchedAndKeepsExistingMemoryData() {
        val file = newFile()
        val repository = DesktopRepository(file)
        val workplaceId = repository.addWorkplace(workplace())
        repository.addShift(shift(workplaceId))
        val before = repository.data.value

        val corrupt = "{ this is not valid json".toByteArray(Charsets.UTF_8)
        Files.write(file, corrupt)

        val synced = repository.syncFromDisk()

        assertEquals(before, synced)
        assertEquals(before, repository.data.value)
        assertTrue(Files.exists(file))
        assertTrue(Files.readAllBytes(file).contentEquals(corrupt))
        val backups = Files.list(file.parent).use { stream ->
            stream.filter { it.fileName.toString().contains(".corrupt-") }.toList()
        }
        assertTrue(backups.isEmpty())

        // 壊れたファイルは次回の書き込みで正常な内容に置き換わる。
        repository.addShift(shift(workplaceId).copy(notes = "復旧後"))
        val reloaded = DesktopRepository(file)
        assertEquals(2, reloaded.data.value.shifts.size)
    }

    // ---- v0.2.4: ローカル変更フック（カレンダー自動同期の予約） ----

    @Test
    fun localChanges_notifyOnLocalChangeForShiftsAndWorkplaces() {
        val repository = DesktopRepository(newFile())
        var calls = 0
        repository.onLocalChange = { calls++ }

        val workplaceId = repository.addWorkplace(workplace())
        assertEquals(1, calls)
        val shiftId = repository.addShift(shift(workplaceId))
        assertEquals(2, calls)

        // メモだけの変更でも通知される
        repository.updateShift(shift(workplaceId).copy(id = shiftId, notes = "メモ変更"))
        assertEquals(3, calls)
        assertEquals("メモ変更", repository.data.value.shifts.single().notes)

        repository.updateWorkplace(repository.data.value.workplaces.single().copy(baseHourlyRate = 1350))
        assertEquals(4, calls)

        repository.deleteShift(shiftId)
        assertEquals(5, calls)

        repository.deleteWorkplace(workplaceId)
        assertEquals(6, calls)
        assertTrue(repository.data.value.workplaces.isEmpty())
    }

    @Test
    fun csvImport_notifiesOnLocalChangeOnlyWhenDataChanges() {
        val repository = DesktopRepository(newFile())
        var calls = 0
        repository.onLocalChange = { calls++ }

        val shifts = repository.importCsv("2026-12-29,Cafe,09:00,17:00,60,朝番")
        assertEquals(1, shifts.importedCount)
        assertEquals(1, calls)
        assertEquals(1, repository.data.value.workplaces.size)
        assertEquals(1, repository.data.value.shifts.size)

        // 行が無い CSV は保存も commit もされないので通知されない
        val empty = repository.importCsv("")
        assertEquals(0, empty.importedCount)
        assertEquals(1, calls)

        // 職場 CSV の新規作成でも通知される
        val workplaces = repository.importCsv("shop_name,base_hourly_rate\r\n書店,1100")
        assertEquals(1, workplaces.createdWorkplaces)
        assertEquals(2, calls)
    }

    @Test
    fun syncFromDisk_doesNotNotifyOnLocalChange() {
        val file = newFile()
        val gui = DesktopRepository(file)
        val workplaceId = gui.addWorkplace(workplace())
        gui.addShift(shift(workplaceId))

        // 別インスタンス（MCP サーバー相当）が同じファイルへ追加する。
        val other = DesktopRepository(file)
        other.addShift(shift(workplaceId).copy(notes = "別プロセス追加"))

        var calls = 0
        gui.onLocalChange = { calls++ }
        val synced = gui.syncFromDisk()
        assertEquals(2, synced.shifts.size)
        assertEquals("別プロセス追加", gui.data.value.shifts.last().notes)
        assertEquals(0, calls)

        // 変更のない 2 回目も通知しない。
        gui.syncFromDisk()
        assertEquals(0, calls)
    }

    @Test
    fun onLocalChangeFailure_doesNotBreakSavingOrInMemoryUpdate() {
        val file = newFile()
        val repository = DesktopRepository(file)
        var calls = 0
        repository.onLocalChange = {
            calls++
            throw IllegalStateException("sync listener failed")
        }

        val workplaceId = repository.addWorkplace(workplace())
        assertEquals(1, calls)
        val shiftId = repository.addShift(shift(workplaceId))
        assertEquals(2, calls)
        assertEquals("通常シフト", repository.data.value.shifts.single().notes)

        repository.updateShift(shift(workplaceId).copy(id = shiftId, notes = "更新後"))
        assertEquals(3, calls)
        assertEquals("更新後", repository.data.value.shifts.single().notes)
        assertEquals("更新後", DesktopRepository(file).data.value.shifts.single().notes)

        repository.deleteShift(shiftId)
        assertEquals(4, calls)
        assertTrue(repository.data.value.shifts.isEmpty())
        assertTrue(DesktopRepository(file).data.value.shifts.isEmpty())
        assertEquals(1, repository.data.value.workplaces.size)
    }
}
