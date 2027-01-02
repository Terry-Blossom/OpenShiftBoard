package com.terryblossom.openshiftboard.desktop.data

import com.terryblossom.openshiftboard.data.CsvImport
import com.terryblossom.openshiftboard.data.CsvShiftRow
import com.terryblossom.openshiftboard.data.ImportResult
import com.terryblossom.openshiftboard.data.Palette
import com.terryblossom.openshiftboard.data.ParsedCsvImport
import com.terryblossom.openshiftboard.data.ShiftCsv
import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.Locale

object DesktopPaths {
    private const val DATA_DIR_PROPERTY = "openshiftboard.dataDir"
    private const val DATA_DIR_ENV = "OPENSHIFTBOARD_DATA_DIR"

    fun defaultDataFile(dataDirOverride: String? = null): Path {
        val override = dataDirOverride?.takeIf { it.isNotBlank() }
            ?: System.getProperty(DATA_DIR_PROPERTY)?.takeIf { it.isNotBlank() }
            ?: System.getenv(DATA_DIR_ENV)?.takeIf { it.isNotBlank() }
        if (override != null) {
            return Paths.get(override, "data.json")
        }
        val appData = System.getenv("APPDATA")
        return if (!appData.isNullOrBlank()) {
            Paths.get(appData, "OpenShiftBoard", "data.json")
        } else {
            Paths.get(System.getProperty("user.home"), ".openshiftboard", "data.json")
        }
    }
}

@Serializable
data class StoredWorkplace(
    val id: Long,
    val name: String,
    val colorArgb: Int,
    val baseHourlyRate: Int,
    val nightPremiumPercent: Int,
    val transportAllowance: Int,
    val payPeriodCloseDay: Int,
    val sortOrder: Int,
)

@Serializable
data class StoredShift(
    val id: Long,
    val workplaceId: Long,
    val dateEpochDay: Long,
    val startMinute: Int,
    val endMinute: Int,
    val breakMinutes: Int,
    val notes: String,
)

@Serializable
data class StoredData(
    val version: Int = 1,
    val workplaces: List<StoredWorkplace> = emptyList(),
    val shifts: List<StoredShift> = emptyList(),
)

data class DesktopData(
    val workplaces: List<WorkplaceRecord> = emptyList(),
    val shifts: List<ShiftRecord> = emptyList(),
)

/**
 * デスクトップ版のローカル保存（JSON ファイル）とシフト・職場操作。
 * 変更のたびに同じフォルダの一時ファイル経由でアトミックに書き出す。
 */
class DesktopRepository(private val file: Path) {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val _data = MutableStateFlow(DesktopData())
    val data: StateFlow<DesktopData> = _data.asStateFlow()

    var loadWarning: String? = null
        private set

    /**
     * シフト・職場などローカルデータの変更が保存・反映された直後に呼ばれるリスナー。
     * デスクトップアプリはここでカレンダーのデバウンス自動同期を予約する。
     * [syncFromDisk]（別プロセスが書いた内容の取り込み）では呼ばれない。
     */
    @Volatile
    var onLocalChange: (() -> Unit)? = null

    /** 最後に読み書きした data.json の内容。別プロセスによる変更検出に使う。 */
    private var lastSyncedBytes: ByteArray? = null

    init {
        load()
    }

    val dataFilePath: Path get() = file

    /**
     * 別プロセス（MCP サーバーなど）が data.json を書き換えていたら、ディスクの最新内容を読み直す。
     *
     * - ファイルが無ければ何もしない（メモリ上のデータを維持する）。
     * - 最後に読み書きした内容とバイト列が同じなら再パースしない。
     * - 再パースに成功したときだけ [data] を更新する。
     * - 壊れていた場合はファイルを退避・変更せず、例外も投げずにメモリ上のデータを維持する。
     */
    @Synchronized
    fun syncFromDisk(): DesktopData {
        val current = _data.value
        if (!Files.exists(file)) return current
        val bytes = try {
            Files.readAllBytes(file)
        } catch (_: Exception) {
            return current
        }
        if (lastSyncedBytes?.contentEquals(bytes) == true) return current
        return try {
            val stored = json.decodeFromString<StoredData>(String(bytes, Charsets.UTF_8))
            val loaded = toDesktopData(stored)
            lastSyncedBytes = bytes
            _data.value = loaded
            loaded
        } catch (_: Exception) {
            // 破損したファイルには触れず、メモリ上の既存データをそのまま使う。
            current
        }
    }

    fun addWorkplace(workplace: WorkplaceRecord): Long {
        val current = _data.value
        val id = (current.workplaces.maxOfOrNull { it.id } ?: 0L) + 1L
        val saved = workplace.copy(
            id = id,
            sortOrder = current.workplaces.size,
        )
        commit(current.copy(workplaces = current.workplaces + saved))
        return id
    }

    fun updateWorkplace(workplace: WorkplaceRecord) {
        val current = _data.value
        val updated = current.workplaces.map { if (it.id == workplace.id) workplace else it }
        commit(current.copy(workplaces = updated))
    }

    fun deleteWorkplace(workplaceId: Long) {
        val current = _data.value
        commit(
            current.copy(
                workplaces = current.workplaces.filterNot { it.id == workplaceId },
                shifts = current.shifts.filterNot { it.workplaceId == workplaceId },
            ),
        )
    }

    fun addShift(shift: ShiftRecord): Long {
        val current = _data.value
        val id = (current.shifts.maxOfOrNull { it.id } ?: 0L) + 1L
        val saved = shift.copy(id = id)
        commit(current.copy(shifts = current.shifts + saved))
        return id
    }

    fun updateShift(shift: ShiftRecord) {
        val current = _data.value
        val updated = current.shifts.map { if (it.id == shift.id) shift else it }
        commit(current.copy(shifts = updated))
    }

    fun deleteShift(shiftId: Long) {
        val current = _data.value
        commit(current.copy(shifts = current.shifts.filterNot { it.id == shiftId }))
    }

    fun exportCsv(): String {
        val current = _data.value
        val workplacesById = current.workplaces.associateBy { it.id }
        val rows = current.shifts
            .sortedWith(compareBy({ it.dateEpochDay }, { it.startMinute }, { it.id }))
            .mapNotNull { shift ->
                val workplace = workplacesById[shift.workplaceId] ?: return@mapNotNull null
                CsvShiftRow(
                    date = LocalDate.ofEpochDay(shift.dateEpochDay),
                    workplaceName = workplace.name,
                    startMinute = shift.startMinute,
                    endMinute = shift.endMinute,
                    breakMinutes = shift.breakMinutes,
                    notes = shift.notes,
                )
            }
        return ShiftCsv.encode(rows, withBom = true)
    }

    /**
     * CSV を自動判別して取り込む。
     * - シフト CSV（従来 6 列 / シフトボード 14 列）: シフトを追加し、未登録の職場は自動作成する
     * - 勤務先 CSV（shiftboard_workplaces_*.csv）: 同名の既存職場は設定を更新し、なければ作成する
     */
    fun importCsv(text: String): ImportResult {
        return when (val parsed = CsvImport.parse(text)) {
            is ParsedCsvImport.Shifts -> importShifts(parsed)
            is ParsedCsvImport.Workplaces -> importWorkplaces(parsed)
        }
    }

    private fun importShifts(parsed: ParsedCsvImport.Shifts): ImportResult {
        val current = _data.value
        val workplaces = current.workplaces.toMutableList()
        val shifts = current.shifts.toMutableList()
        val workplacesByName = workplaces.associateBy { workplaceKey(it.name) }.toMutableMap()

        var nextWorkplaceId = (workplaces.maxOfOrNull { it.id } ?: 0L) + 1L
        var nextShiftId = (shifts.maxOfOrNull { it.id } ?: 0L) + 1L
        var importedCount = 0
        var createdWorkplaces = 0

        for (row in parsed.rows) {
            val key = workplaceKey(row.workplaceName)
            val workplace = workplacesByName[key] ?: run {
                val nextOrder = workplaces.size
                val created = WorkplaceRecord(
                    id = nextWorkplaceId++,
                    name = row.workplaceName,
                    colorArgb = Palette.placeColors[nextOrder % Palette.placeColors.size],
                    baseHourlyRate = 0,
                    nightPremiumPercent = 25,
                    transportAllowance = 0,
                    payPeriodCloseDay = 31,
                    sortOrder = nextOrder,
                )
                workplaces.add(created)
                workplacesByName[key] = created
                createdWorkplaces++
                created
            }

            shifts.add(
                ShiftRecord(
                    id = nextShiftId++,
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

        if (importedCount > 0) {
            commit(DesktopData(workplaces = workplaces.toList(), shifts = shifts.toList()))
        }

        return ImportResult(
            importedCount = importedCount,
            createdWorkplaces = createdWorkplaces,
            errors = parsed.errors,
            updatedWorkplaces = 0,
            format = parsed.format,
        )
    }

    private fun importWorkplaces(parsed: ParsedCsvImport.Workplaces): ImportResult {
        val current = _data.value
        val workplaces = current.workplaces.toMutableList()
        val workplacesByName = workplaces.associateBy { workplaceKey(it.name) }.toMutableMap()

        var nextWorkplaceId = (workplaces.maxOfOrNull { it.id } ?: 0L) + 1L
        var createdCount = 0
        var updatedCount = 0
        var changed = false

        for (row in parsed.rows) {
            val key = workplaceKey(row.workplaceName)
            val existing = workplacesByName[key]
            if (existing != null) {
                // 空欄の列は既存値を維持する
                val merged = existing.copy(
                    baseHourlyRate = row.baseHourlyRate ?: existing.baseHourlyRate,
                    nightPremiumPercent = row.nightPremiumPercent ?: existing.nightPremiumPercent,
                    transportAllowance = row.transportAllowance ?: existing.transportAllowance,
                    payPeriodCloseDay = row.payPeriodCloseDay ?: existing.payPeriodCloseDay,
                    colorArgb = row.colorArgb ?: existing.colorArgb,
                )
                if (merged != existing) {
                    workplaces[workplaces.indexOfFirst { it.id == existing.id }] = merged
                    workplacesByName[key] = merged
                    changed = true
                }
                updatedCount++
            } else {
                val nextOrder = workplaces.size
                val created = WorkplaceRecord(
                    id = nextWorkplaceId++,
                    name = row.workplaceName,
                    colorArgb = row.colorArgb ?: Palette.placeColors[nextOrder % Palette.placeColors.size],
                    baseHourlyRate = row.baseHourlyRate ?: 0,
                    nightPremiumPercent = row.nightPremiumPercent ?: 25,
                    transportAllowance = row.transportAllowance ?: 0,
                    payPeriodCloseDay = row.payPeriodCloseDay ?: 31,
                    sortOrder = nextOrder,
                )
                workplaces.add(created)
                workplacesByName[key] = created
                createdCount++
                changed = true
            }
        }

        if (changed) {
            commit(current.copy(workplaces = workplaces.toList()))
        }

        return ImportResult(
            importedCount = 0,
            createdWorkplaces = createdCount,
            errors = parsed.errors,
            updatedWorkplaces = updatedCount,
            format = parsed.format,
        )
    }

    private fun workplaceKey(name: String): String = name.trim().lowercase(Locale.ROOT)

    @Synchronized
    private fun commit(newData: DesktopData) {
        persist(newData)
        _data.value = newData
        // 保存とメモリ反映のあとに通知する。通知・同期側の例外でシフト保存自体を失敗させない。
        runCatching { onLocalChange?.invoke() }
    }

    private fun toDesktopData(stored: StoredData): DesktopData = DesktopData(
        workplaces = stored.workplaces.map {
            WorkplaceRecord(
                id = it.id,
                name = it.name,
                colorArgb = it.colorArgb,
                baseHourlyRate = it.baseHourlyRate,
                nightPremiumPercent = it.nightPremiumPercent,
                transportAllowance = it.transportAllowance,
                payPeriodCloseDay = it.payPeriodCloseDay,
                sortOrder = it.sortOrder,
            )
        },
        shifts = stored.shifts.map {
            ShiftRecord(
                id = it.id,
                workplaceId = it.workplaceId,
                dateEpochDay = it.dateEpochDay,
                startMinute = it.startMinute,
                endMinute = it.endMinute,
                breakMinutes = it.breakMinutes,
                notes = it.notes,
            )
        },
    )

    private fun load() {
        if (!Files.exists(file)) return
        try {
            val bytes = Files.readAllBytes(file)
            val stored = json.decodeFromString<StoredData>(String(bytes, Charsets.UTF_8))
            val loaded = toDesktopData(stored)
            lastSyncedBytes = bytes
            _data.value = loaded
        } catch (error: Exception) {
            val backupName = "${file.fileName}.corrupt-${System.currentTimeMillis()}.bak"
            val backup = file.resolveSibling(backupName)
            val moved = runCatching { Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING) }.isSuccess
            loadWarning = if (moved) {
                "保存データを読み込めなかったため、元のファイルを $backupName に退避して空のデータで開始しました。"
            } else {
                "保存データを読み込めませんでした（${error.message ?: "不明なエラー"}）。"
            }
        }
    }

    private fun persist(data: DesktopData) {
        val parent = file.parent
        if (parent != null) Files.createDirectories(parent)
        val stored = StoredData(
            workplaces = data.workplaces.map {
                StoredWorkplace(
                    id = it.id,
                    name = it.name,
                    colorArgb = it.colorArgb,
                    baseHourlyRate = it.baseHourlyRate,
                    nightPremiumPercent = it.nightPremiumPercent,
                    transportAllowance = it.transportAllowance,
                    payPeriodCloseDay = it.payPeriodCloseDay,
                    sortOrder = it.sortOrder,
                )
            },
            shifts = data.shifts.map {
                StoredShift(
                    id = it.id,
                    workplaceId = it.workplaceId,
                    dateEpochDay = it.dateEpochDay,
                    startMinute = it.startMinute,
                    endMinute = it.endMinute,
                    breakMinutes = it.breakMinutes,
                    notes = it.notes,
                )
            },
        )
        val payload = json.encodeToString(stored)
        val temp = file.resolveSibling("${file.fileName}.tmp")
        Files.writeString(temp, payload, Charsets.UTF_8)
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
        }
        // 自分が書き出した内容は既知として記録し、次の syncFromDisk() で不要な再パースをしない。
        lastSyncedBytes = payload.toByteArray(Charsets.UTF_8)
    }
}
