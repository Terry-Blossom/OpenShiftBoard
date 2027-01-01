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
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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

/** 更新時の再読込で data.json が破損していたことを示す例外。元のファイルは変更しない。 */
class DataFileCorruptedException(message: String) : Exception(message)

/**
 * デスクトップ版のローカル保存（JSON ファイル）とシフト・職場操作。
 *
 * - すべての書き込みは JVM 内の排他（[inProcessLock]）と OS プロセス間の排他（`data.json.lock`）で直列化する。
 * - 書き込みの前にディスクの `data.json` を再読込し（Read-Modify-Write）、GUI と MCP の同時起動でも
 *   片方の変更が上書き消失しないようにする。
 * - 書き出しは一意な一時ファイル経由でアトミックに置き換える。
 */
class DesktopRepository(private val file: Path) {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /** OS プロセス間の排他ロックに使うファイル（data.json と同じディレクトリ）。 */
    private val lockFile: Path = file.resolveSibling("${file.fileName}.lock")

    /** 同じファイルを扱う全インスタンス・全スレッドで共有するプロセス内ロック。 */
    private val inProcessLock: Any = inProcessLocks.computeIfAbsent(lockKey(file)) { Any() }

    private val _data = MutableStateFlow(DesktopData())
    val data: StateFlow<DesktopData> = _data.asStateFlow()

    var loadWarning: String? = null
        private set

    /** 最後に読み込み／書き込みした data.json のバイト列。外部プロセスによる変更検知に使う。 */
    private var lastSyncedBytes: ByteArray? = null

    init {
        load()
    }

    val dataFilePath: Path get() = file

    fun addWorkplace(workplace: WorkplaceRecord): Long = withExclusiveLock {
        reloadIfChangedLocked()
        val current = _data.value
        val id = (current.workplaces.maxOfOrNull { it.id } ?: 0L) + 1L
        val saved = workplace.copy(
            id = id,
            sortOrder = current.workplaces.size,
        )
        commitLocked(current.copy(workplaces = current.workplaces + saved))
        id
    }

    fun updateWorkplace(workplace: WorkplaceRecord) = withExclusiveLock {
        reloadIfChangedLocked()
        val current = _data.value
        val updated = current.workplaces.map { if (it.id == workplace.id) workplace else it }
        commitLocked(current.copy(workplaces = updated))
    }

    fun deleteWorkplace(workplaceId: Long) = withExclusiveLock {
        reloadIfChangedLocked()
        val current = _data.value
        commitLocked(
            current.copy(
                workplaces = current.workplaces.filterNot { it.id == workplaceId },
                shifts = current.shifts.filterNot { it.workplaceId == workplaceId },
            ),
        )
    }

    fun addShift(shift: ShiftRecord): Long = withExclusiveLock {
        reloadIfChangedLocked()
        val current = _data.value
        val id = (current.shifts.maxOfOrNull { it.id } ?: 0L) + 1L
        val saved = shift.copy(id = id)
        commitLocked(current.copy(shifts = current.shifts + saved))
        id
    }

    fun updateShift(shift: ShiftRecord) = withExclusiveLock {
        reloadIfChangedLocked()
        val current = _data.value
        val updated = current.shifts.map { if (it.id == shift.id) shift else it }
        commitLocked(current.copy(shifts = updated))
    }

    fun deleteShift(shiftId: Long) = withExclusiveLock {
        reloadIfChangedLocked()
        val current = _data.value
        commitLocked(current.copy(shifts = current.shifts.filterNot { it.id == shiftId }))
    }

    /**
     * ロックを取得してディスク上の data.json の変更を反映し、最新のデータを返す。
     * 外部プロセス（MCP サーバーなど）が保存した内容を参照する前に呼ぶ。
     */
    fun syncFromDisk(): DesktopData {
        if (lastSyncedBytes == null && !Files.exists(file)) return _data.value
        return withExclusiveLock {
            reloadIfChangedLocked()
            _data.value
        }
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
        val parsed = CsvImport.parse(text)
        return withExclusiveLock {
            reloadIfChangedLocked()
            when (parsed) {
                is ParsedCsvImport.Shifts -> importShiftsLocked(parsed)
                is ParsedCsvImport.Workplaces -> importWorkplacesLocked(parsed)
            }
        }
    }

    private fun importShiftsLocked(parsed: ParsedCsvImport.Shifts): ImportResult {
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
            commitLocked(DesktopData(workplaces = workplaces.toList(), shifts = shifts.toList()))
        }

        return ImportResult(
            importedCount = importedCount,
            createdWorkplaces = createdWorkplaces,
            errors = parsed.errors,
            updatedWorkplaces = 0,
            format = parsed.format,
        )
    }

    private fun importWorkplacesLocked(parsed: ParsedCsvImport.Workplaces): ImportResult {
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
            commitLocked(current.copy(workplaces = workplaces.toList()))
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

    // ---- 排他制御 ----

    private fun <T> withExclusiveLock(block: () -> T): T = synchronized(inProcessLock) {
        val parent = file.toAbsolutePath().normalize().parent
        if (parent != null) Files.createDirectories(parent)
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            val lock = acquireOsLock(channel)
            try {
                block()
            } finally {
                runCatching { lock.release() }
            }
        }
    }

    private fun acquireOsLock(channel: FileChannel): FileLock {
        var attempts = 0
        while (true) {
            try {
                return channel.lock()
            } catch (error: OverlappingFileLockException) {
                // 通常は inProcessLock により起きない。別クラスローダー等で重なった場合のみ短時間待って再試行する。
                attempts++
                if (attempts >= MAX_LOCK_ATTEMPTS) {
                    throw IOException("データファイルのロックを取得できませんでした", error)
                }
                Thread.sleep(LOCK_RETRY_MILLIS)
            }
        }
    }

    // ---- 再読込・保存 ----

    /**
     * ロック保持中に呼ぶ。ディスク上の data.json が最後の読み書きから変わっていれば読み直す。
     * 外部で削除されていれば空データへ戻す。破損ファイルには触らず例外を送出する。
     */
    private fun reloadIfChangedLocked() {
        if (!Files.exists(file)) {
            if (lastSyncedBytes != null) {
                lastSyncedBytes = null
                _data.value = DesktopData()
            }
            return
        }
        val bytes = try {
            Files.readAllBytes(file)
        } catch (error: IOException) {
            throw IOException("保存データを読み込めませんでした: ${error.message ?: "入出力エラー"}", error)
        }
        val previous = lastSyncedBytes
        if (previous != null && bytes.contentEquals(previous)) return
        val stored = try {
            json.decodeFromString<StoredData>(String(bytes, Charsets.UTF_8))
        } catch (_: Exception) {
            throw DataFileCorruptedException("保存データが破損しているため更新を中止しました（元のファイルは変更していません）")
        }
        _data.value = stored.toDesktopData()
        lastSyncedBytes = bytes
    }

    private fun commitLocked(newData: DesktopData) {
        persistLocked(newData)
        _data.value = newData
    }

    private fun load() {
        if (!Files.exists(file)) return
        try {
            val bytes = Files.readAllBytes(file)
            val stored = json.decodeFromString<StoredData>(String(bytes, Charsets.UTF_8))
            _data.value = stored.toDesktopData()
            lastSyncedBytes = bytes
        } catch (error: Exception) {
            val backupName = "${file.fileName}.corrupt-${System.currentTimeMillis()}.bak"
            val backup = file.resolveSibling(backupName)
            val moved = runCatching { Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING) }.isSuccess
            loadWarning = if (moved) {
                "保存データを読み込めなかったため、元のファイルを $backupName に退避して空のデータで開始しました。"
            } else {
                "保存データを読み込めませんでした（${error.message ?: "不明なエラー"}）。"
            }
            lastSyncedBytes = null
            _data.value = DesktopData()
        }
    }

    private fun persistLocked(data: DesktopData) {
        val target = file.toAbsolutePath().normalize()
        val parent = target.parent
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
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val tempDir = parent ?: Paths.get("").toAbsolutePath()
        val temp = Files.createTempFile(tempDir, "${target.fileName}.", ".tmp")
        try {
            Files.write(temp, bytes)
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: IOException) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
        lastSyncedBytes = bytes
    }

    private fun StoredData.toDesktopData(): DesktopData = DesktopData(
        workplaces = workplaces.map {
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
        shifts = shifts.map {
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

    private companion object {
        private const val MAX_LOCK_ATTEMPTS = 1000
        private const val LOCK_RETRY_MILLIS = 10L
        private val inProcessLocks = ConcurrentHashMap<String, Any>()

        private fun lockKey(path: Path): String {
            val normalized = path.toAbsolutePath().normalize().toString()
            return if (java.io.File.separatorChar == '\\') normalized.lowercase(Locale.ROOT) else normalized
        }
    }
}
