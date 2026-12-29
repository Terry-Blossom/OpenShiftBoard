package com.terryblossom.openshiftboard.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import java.util.Locale

data class ImportResult(
    val importedCount: Int,
    val createdWorkplaces: Int,
    val errors: List<CsvRowError>,
)

class ShiftRepository(private val db: AppDatabase) {
    private val workplaceDao = db.workplaceDao()
    private val shiftDao = db.shiftDao()

    fun observeWorkplaces(): Flow<List<WorkplaceEntity>> = workplaceDao.observeAll()

    fun observeShiftsBetween(startEpochDay: Long, endEpochDayExclusive: Long): Flow<List<ShiftWithWorkplace>> =
        shiftDao.observeBetween(startEpochDay, endEpochDayExclusive)

    suspend fun addWorkplace(workplace: WorkplaceEntity): Long {
        val sortOrder = workplaceDao.getAll().size
        return workplaceDao.insert(workplace.copy(sortOrder = sortOrder))
    }

    suspend fun updateWorkplace(workplace: WorkplaceEntity) = workplaceDao.update(workplace)

    suspend fun deleteWorkplace(workplace: WorkplaceEntity) = workplaceDao.delete(workplace)

    suspend fun addShift(shift: ShiftEntity): Long = shiftDao.insert(shift)

    suspend fun updateShift(shift: ShiftEntity) = shiftDao.update(shift)

    suspend fun deleteShift(shift: ShiftEntity) = shiftDao.delete(shift)

    suspend fun exportCsv(): String {
        val rows = shiftDao.getAllWithWorkplace().map { item ->
            CsvShiftRow(
                date = LocalDate.ofEpochDay(item.shift.dateEpochDay),
                workplaceName = item.workplace.name,
                startMinute = item.shift.startMinute,
                endMinute = item.shift.endMinute,
                breakMinutes = item.shift.breakMinutes,
                notes = item.shift.notes,
            )
        }
        return ShiftCsv.encode(rows, withBom = true)
    }

    suspend fun importCsv(text: String): ImportResult {
        val parsed = ShiftCsv.parse(text)
        val errors = parsed.errors.toMutableList()
        var importedCount = 0
        var createdWorkplaces = 0

        db.withTransaction {
            val workplacesByName = workplaceDao.getAll()
                .associateBy { it.name.lowercase(Locale.ROOT) }
                .toMutableMap()

            for (row in parsed.rows) {
                val key = row.workplaceName.lowercase(Locale.ROOT)
                val workplace = workplacesByName[key] ?: run {
                    val nextOrder = workplacesByName.size
                    val created = WorkplaceEntity(
                        name = row.workplaceName,
                        colorArgb = Palette.placeColors[nextOrder % Palette.placeColors.size],
                        baseHourlyRate = 0,
                        nightPremiumPercent = 25,
                        transportAllowance = 0,
                        payPeriodCloseDay = 31,
                        sortOrder = nextOrder,
                    )
                    val id = workplaceDao.insert(created)
                    val saved = created.copy(id = id)
                    workplacesByName[key] = saved
                    createdWorkplaces++
                    saved
                }

                shiftDao.insert(
                    ShiftEntity(
                        workplaceId = workplace.id,
                        dateEpochDay = row.date.toEpochDay(),
                        startMinute = row.startMinute,
                        endMinute = row.endMinute,
                        breakMinutes = row.breakMinutes,
                        notes = row.notes,
                    ),
                )
                importedCount++
            }
        }

        return ImportResult(
            importedCount = importedCount,
            createdWorkplaces = createdWorkplaces,
            errors = errors,
        )
    }
}
