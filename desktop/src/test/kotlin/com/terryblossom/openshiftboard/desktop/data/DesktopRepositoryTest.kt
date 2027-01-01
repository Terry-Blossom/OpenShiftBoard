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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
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
        // 初期化時に不要なフォルダ・ロックファイルを作らない
        assertFalse(Files.exists(file.parent))
        assertFalse(Files.exists(file.resolveSibling("${file.fileName}.lock")))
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

    // ---- Issue #2: 複数インスタンス（GUI と MCP の同時起動相当）の相互保存・並列更新・syncFromDisk ----

    @Test
    fun twoInstances_interleavedMutationsReloadBeforeWriteAndKeepAllChanges() {
        val file = newFile("shared.json")
        val gui = DesktopRepository(file)
        val mcp = DesktopRepository(file)

        val guiWorkplace = gui.addWorkplace(workplace(name = "カフェ"))
        assertEquals(1L, guiWorkplace)

        // mcp はファイルが作られる前に起動した（知らない）状態で追加する
        val mcpWorkplace = mcp.addWorkplace(workplace(name = "コンビニ", rate = 1500))
        assertEquals(2L, mcpWorkplace)
        assertEquals(listOf("カフェ", "コンビニ"), mcp.data.value.workplaces.map { it.name })

        // gui は mcp の追加を知らないまま shift を追加するが、mcp の職場や ID は失われない
        val guiShift = gui.addShift(shift(guiWorkplace))
        val mcpShift = mcp.addShift(shift(mcpWorkplace, start = "22:00", end = "05:00", breakMinutes = 0))
        assertEquals(1L, guiShift)
        assertEquals(2L, mcpShift)

        // 片方の workplace 更新が、もう片方の別レコードへの更新を消さない
        gui.updateWorkplace(gui.data.value.workplaces.first { it.id == guiWorkplace }.copy(baseHourlyRate = 1300))
        mcp.updateWorkplace(mcp.data.value.workplaces.first { it.id == mcpWorkplace }.copy(baseHourlyRate = 1600))
        // 削除も最新のディスク状態に対して適用される
        mcp.deleteShift(guiShift)
        gui.addWorkplace(workplace(name = "書店", rate = 1100))

        val fresh = DesktopRepository(file)
        assertEquals(listOf("カフェ", "コンビニ", "書店"), fresh.data.value.workplaces.map { it.name })
        assertEquals(listOf(1L, 2L, 3L), fresh.data.value.workplaces.map { it.id })
        assertEquals(1300, fresh.data.value.workplaces.first { it.id == 1L }.baseHourlyRate)
        assertEquals(1600, fresh.data.value.workplaces.first { it.id == 2L }.baseHourlyRate)
        assertEquals(listOf(2L), fresh.data.value.shifts.map { it.id })
        assertEquals(mcpWorkplace, fresh.data.value.shifts.single().workplaceId)
        assertEquals(fresh.data.value, gui.syncFromDisk())
        assertEquals(fresh.data.value, mcp.syncFromDisk())
        assertEquals(fresh.data.value, gui.data.value)
        assertEquals(fresh.data.value, mcp.data.value)
    }

    @Test
    fun twoInstances_parallelUpdatesDoNotLoseDataOrCollideIds() {
        val file = newFile("parallel.json")
        val anchorId = DesktopRepository(file).addWorkplace(workplace(name = "本店"))
        assertEquals(1L, anchorId)

        val instances = listOf(DesktopRepository(file), DesktopRepository(file))
        val iterations = 20
        val start = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val threads = listOf("A", "B").mapIndexed { index, prefix ->
            val repo = instances[index]
            Thread({
                try {
                    start.await()
                    repeat(iterations) { i ->
                        val workplaceId = repo.addWorkplace(workplace(name = "$prefix-$i", rate = 1000 + i))
                        repo.addShift(shift(workplaceId).copy(notes = "$prefix-$i"))
                        if (i % 5 == 0) {
                            val current = repo.data.value.workplaces.first { it.id == workplaceId }
                            repo.updateWorkplace(current.copy(baseHourlyRate = 2000 + i))
                        }
                    }
                } catch (error: Throwable) {
                    failure.compareAndSet(null, error)
                }
            }, "repo-worker-$prefix").apply { isDaemon = true }
        }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join(60_000L) }
        threads.forEach { assertFalse("worker did not finish", it.isAlive) }
        failure.get()?.let { throw AssertionError("parallel update failed", it) }

        val fresh = DesktopRepository(file)
        val workplaces = fresh.data.value.workplaces
        val shifts = fresh.data.value.shifts
        assertEquals(1 + 2 * iterations, workplaces.size)
        assertEquals(2 * iterations, shifts.size)
        assertEquals((1L..workplaces.size.toLong()).toList(), workplaces.map { it.id }.sorted())
        assertEquals(workplaces.map { it.id }.toSet().size, workplaces.size)
        assertEquals((1L..shifts.size.toLong()).toList(), shifts.map { it.id }.sorted())
        assertEquals(shifts.map { it.id }.toSet().size, shifts.size)
        assertEquals(
            (listOf("本店") + (0 until iterations).flatMap { listOf("A-$it", "B-$it") }).toSet(),
            workplaces.map { it.name }.toSet(),
        )
        // 各スレッドが追加したシフトはすべて対応する職場を指している
        val workplaceIds = workplaces.map { it.id }.toSet()
        assertTrue(shifts.all { it.workplaceId in workplaceIds })
        assertEquals(iterations, shifts.count { it.notes.startsWith("A-") })
        assertEquals(iterations, shifts.count { it.notes.startsWith("B-") })
        // 5 回ごとの workplace 更新も失われていない
        listOf("A", "B").forEach { prefix ->
            (0 until iterations step 5).forEach { i ->
                val updated = workplaces.first { it.name == "$prefix-$i" }
                assertEquals(2000 + i, updated.baseHourlyRate)
            }
        }
        assertEquals(fresh.data.value, instances[0].syncFromDisk())
        assertEquals(fresh.data.value, instances[1].syncFromDisk())
    }

    @Test
    fun syncFromDisk_picksUpExternalWritesAndExternalDeletion() {
        val file = newFile("sync.json")
        val gui = DesktopRepository(file)
        val other = DesktopRepository(file)

        assertTrue(gui.data.value.workplaces.isEmpty())
        val id = other.addWorkplace(workplace(name = "カフェ"))
        val synced = gui.syncFromDisk()
        assertEquals(listOf("カフェ"), synced.workplaces.map { it.name })
        assertEquals(synced, gui.data.value)

        other.addShift(shift(id))
        val synced2 = gui.syncFromDisk()
        assertEquals(1, synced2.shifts.size)
        assertEquals(1L, synced2.shifts.single().id)

        // 外部削除は空データとして反映される
        Files.delete(file)
        val synced3 = gui.syncFromDisk()
        assertTrue(synced3.workplaces.isEmpty())
        assertTrue(synced3.shifts.isEmpty())
        assertTrue(gui.data.value.workplaces.isEmpty())

        // 削除後の追加は id を 1 から再採番し、ファイルを再作成する（他インスタンスの残像を混ぜない）
        val newId = gui.addWorkplace(workplace(name = "書店"))
        assertEquals(1L, newId)
        assertTrue(Files.exists(file))
        val fresh = DesktopRepository(file)
        assertEquals(listOf("書店"), fresh.data.value.workplaces.map { it.name })
        assertTrue(fresh.data.value.shifts.isEmpty())
    }

    @Test
    fun updateAgainstExternallyCorruptedFile_throwsWithoutOverwritingOrBackingUp() {
        val file = newFile("corrupt-external.json")
        val writer = DesktopRepository(file)
        writer.addWorkplace(workplace())
        val gui = DesktopRepository(file)

        Files.writeString(file, "{ broken outside edit", Charsets.UTF_8)
        val error = runCatching { gui.addWorkplace(workplace(name = "コンビニ")) }.exceptionOrNull()
        assertTrue("expected DataFileCorruptedException but was $error", error is DataFileCorruptedException)
        assertEquals("{ broken outside edit", Files.readString(file, Charsets.UTF_8))
        val backups = Files.list(file.parent).use { stream ->
            stream.filter { it.fileName.toString().contains(".corrupt-") }.toList()
        }
        assertTrue(backups.isEmpty())
        // メモリ上の表示データは壊さない
        assertEquals(listOf("カフェ"), gui.data.value.workplaces.map { it.name })

        // 参照系の syncFromDisk も破損ファイルを読めば例外を投げ、ファイルは変更しない
        val syncError = runCatching { gui.syncFromDisk() }.exceptionOrNull()
        assertTrue("expected DataFileCorruptedException but was $syncError", syncError is DataFileCorruptedException)
        assertEquals("{ broken outside edit", Files.readString(file, Charsets.UTF_8))
        val backupsAfterSync = Files.list(file.parent).use { stream ->
            stream.filter { it.fileName.toString().contains(".corrupt-") }.toList()
        }
        assertTrue(backupsAfterSync.isEmpty())
    }

    @Test
    fun persist_usesUniqueTempFileAndCleansUp() {
        val file = newFile("temp.json")
        val repository = DesktopRepository(file)
        repository.addWorkplace(workplace())

        // 旧実装が固定名で使っていた data.json.tmp を先に置いておく
        val legacyTemp = file.resolveSibling("${file.fileName}.tmp")
        Files.writeString(legacyTemp, "sentinel", Charsets.UTF_8)

        repository.addWorkplace(workplace(name = "コンビニ"))
        repository.updateWorkplace(repository.data.value.workplaces.first().copy(baseHourlyRate = 1400))

        // 固定名の一時ファイルには触れず、一意な一時ファイルも残さない
        assertEquals("sentinel", Files.readString(legacyTemp, Charsets.UTF_8))
        val leftovers = Files.list(file.parent).use { stream ->
            stream.filter {
                val name = it.fileName.toString()
                name != legacyTemp.fileName.toString() && name != file.fileName.toString() && !name.endsWith(".lock")
            }.toList()
        }
        assertTrue("unexpected leftover files: $leftovers", leftovers.isEmpty())
        val fresh = DesktopRepository(file)
        assertEquals(listOf("カフェ", "コンビニ"), fresh.data.value.workplaces.map { it.name })
        assertEquals(1400, fresh.data.value.workplaces.first().baseHourlyRate)
    }
}
