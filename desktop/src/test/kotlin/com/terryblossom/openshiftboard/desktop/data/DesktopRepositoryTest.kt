package com.terryblossom.openshiftboard.desktop.data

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
}
