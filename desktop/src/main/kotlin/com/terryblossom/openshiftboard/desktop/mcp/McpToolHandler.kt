package com.terryblossom.openshiftboard.desktop.mcp

import com.terryblossom.openshiftboard.data.Palette
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import com.terryblossom.openshiftboard.domain.SalaryCalculator
import com.terryblossom.openshiftboard.domain.ShiftTime
import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import com.terryblossom.openshiftboard.ui.formatDuration
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

class McpToolException(message: String) : Exception(message)

/**
 * OpenShiftBoard の MCP ツール実装。
 * DesktopRepository を介してローカル JSON データを読み書きし、GUI と同じ検証を行う。
 *
 * CSV のファイル入出力は [allowedCsvDir]（既定は `--data-dir` 配下の `csv` サブディレクトリ）内の
 * `.csv` ファイルだけを許可し、ディレクトリ外・`..`・シンボリックリンク・10 MiB 超を拒否する。
 */
class McpToolHandler(
    private val repository: DesktopRepository,
    private val allowedCsvDir: Path = defaultCsvDir(repository.dataFilePath),
) {
    private val csvRoot: Path = allowedCsvDir.toAbsolutePath().normalize()

    fun call(name: String, arguments: JsonObject): JsonObject = when (name) {
        "list_workplaces" -> listWorkplaces(arguments)
        "create_workplace" -> createWorkplace(arguments)
        "update_workplace" -> updateWorkplace(arguments)
        "delete_workplace" -> deleteWorkplace(arguments)
        "list_shifts" -> listShifts(arguments)
        "create_shift" -> createShift(arguments)
        "update_shift" -> updateShift(arguments)
        "delete_shift" -> deleteShift(arguments)
        "get_salary_summary" -> getSalarySummary(arguments)
        "export_csv" -> exportCsv(arguments)
        "import_csv" -> importCsv(arguments)
        else -> throw McpToolException("不明なツールです: $name")
    }

    private fun listWorkplaces(arguments: JsonObject): JsonObject {
        arguments.ensureOnly()
        repository.syncFromDisk()
        return buildJsonObject {
            putJsonArray("workplaces") {
                repository.data.value.workplaces.forEach { add(it.toJson()) }
            }
        }
    }

    private fun createWorkplace(arguments: JsonObject): JsonObject {
        arguments.ensureOnly(
            "name", "color", "baseHourlyRate", "nightPremiumPercent", "transportAllowance", "payPeriodCloseDay",
        )
        repository.syncFromDisk()
        val name = (arguments.stringValue("name") ?: throw McpToolException("name は必須です")).trim()
        validateWorkplaceName(name)
        val color = arguments.stringValue("color")?.let { parseColor(it) }
            ?: Palette.placeColors[repository.data.value.workplaces.size % Palette.placeColors.size]
        val baseHourlyRate = arguments.intValue("baseHourlyRate") ?: 1200
        val nightPremiumPercent = arguments.intValue("nightPremiumPercent") ?: 25
        val transportAllowance = arguments.intValue("transportAllowance") ?: 0
        val payPeriodCloseDay = arguments.intValue("payPeriodCloseDay") ?: 31
        validateWorkplaceFields(baseHourlyRate, nightPremiumPercent, transportAllowance, payPeriodCloseDay)

        val id = repository.addWorkplace(
            WorkplaceRecord(
                name = name,
                colorArgb = color,
                baseHourlyRate = baseHourlyRate,
                nightPremiumPercent = nightPremiumPercent,
                transportAllowance = transportAllowance,
                payPeriodCloseDay = payPeriodCloseDay,
            ),
        )
        val saved = requireWorkplace(id)
        return buildJsonObject { put("workplace", saved.toJson()) }
    }

    private fun updateWorkplace(arguments: JsonObject): JsonObject {
        arguments.ensureOnly(
            "id", "name", "color", "baseHourlyRate", "nightPremiumPercent", "transportAllowance", "payPeriodCloseDay",
        )
        repository.syncFromDisk()
        val id = arguments.requiredLong("id")
        val existing = requireWorkplace(id)
        val name = arguments.stringValue("name")?.trim()?.also { validateWorkplaceName(it) } ?: existing.name
        val color = arguments.stringValue("color")?.let { parseColor(it) } ?: existing.colorArgb
        val baseHourlyRate = arguments.intValue("baseHourlyRate") ?: existing.baseHourlyRate
        val nightPremiumPercent = arguments.intValue("nightPremiumPercent") ?: existing.nightPremiumPercent
        val transportAllowance = arguments.intValue("transportAllowance") ?: existing.transportAllowance
        val payPeriodCloseDay = arguments.intValue("payPeriodCloseDay") ?: existing.payPeriodCloseDay
        validateWorkplaceFields(baseHourlyRate, nightPremiumPercent, transportAllowance, payPeriodCloseDay)

        val updated = existing.copy(
            name = name,
            colorArgb = color,
            baseHourlyRate = baseHourlyRate,
            nightPremiumPercent = nightPremiumPercent,
            transportAllowance = transportAllowance,
            payPeriodCloseDay = payPeriodCloseDay,
        )
        repository.updateWorkplace(updated)
        return buildJsonObject { put("workplace", updated.toJson()) }
    }

    private fun deleteWorkplace(arguments: JsonObject): JsonObject {
        arguments.ensureOnly("id")
        repository.syncFromDisk()
        val id = arguments.requiredLong("id")
        requireWorkplace(id)
        val deletedShiftCount = repository.data.value.shifts.count { it.workplaceId == id }
        repository.deleteWorkplace(id)
        return buildJsonObject {
            put("deleted", true)
            put("id", id)
            put("deletedShiftCount", deletedShiftCount)
        }
    }

    private fun listShifts(arguments: JsonObject): JsonObject {
        arguments.ensureOnly("yearMonth", "workplaceId")
        repository.syncFromDisk()
        val yearMonth = arguments.stringValue("yearMonth")?.let { parseYearMonth(it) }
        val workplaceId = arguments.longValue("workplaceId")
        if (workplaceId != null) requireWorkplace(workplaceId)

        val workplacesById = repository.data.value.workplaces.associateBy { it.id }
        val shifts = filterShifts(yearMonth, workplaceId)
            .sortedWith(compareBy({ it.dateEpochDay }, { it.startMinute }, { it.id }))
        return buildJsonObject {
            putJsonArray("shifts") {
                shifts.forEach { add(shiftJson(it, workplacesById[it.workplaceId])) }
            }
            put("count", shifts.size)
        }
    }

    private fun createShift(arguments: JsonObject): JsonObject {
        arguments.ensureOnly("workplaceId", "date", "start", "end", "breakMinutes", "notes")
        repository.syncFromDisk()
        val workplaceId = arguments.requiredLong("workplaceId")
        val workplace = requireWorkplace(workplaceId)
        val date = parseDate(arguments.stringValue("date") ?: throw McpToolException("date は必須です"))
        val start = parseTime(arguments.stringValue("start") ?: throw McpToolException("start は必須です"), "start")
        val end = parseTime(arguments.stringValue("end") ?: throw McpToolException("end は必須です"), "end")
        val breakMinutes = arguments.intValue("breakMinutes") ?: 0
        val notes = arguments.stringValue("notes") ?: ""
        validateShiftTimes(start, end, breakMinutes)

        val id = repository.addShift(
            ShiftRecord(
                workplaceId = workplaceId,
                dateEpochDay = date.toEpochDay(),
                startMinute = start,
                endMinute = end,
                breakMinutes = breakMinutes,
                notes = notes.trim(),
            ),
        )
        val saved = repository.data.value.shifts.first { it.id == id }
        return buildJsonObject { put("shift", shiftJson(saved, workplace)) }
    }

    private fun updateShift(arguments: JsonObject): JsonObject {
        arguments.ensureOnly("id", "workplaceId", "date", "start", "end", "breakMinutes", "notes")
        repository.syncFromDisk()
        val id = arguments.requiredLong("id")
        val existing = repository.data.value.shifts.firstOrNull { it.id == id }
            ?: throw McpToolException("シフトが見つかりません: id=$id")
        val workplaceId = arguments.longValue("workplaceId") ?: existing.workplaceId
        val workplace = requireWorkplace(workplaceId)
        val dateEpochDay = arguments.stringValue("date")?.let { parseDate(it).toEpochDay() } ?: existing.dateEpochDay
        val start = arguments.stringValue("start")?.let { parseTime(it, "start") } ?: existing.startMinute
        val end = arguments.stringValue("end")?.let { parseTime(it, "end") } ?: existing.endMinute
        val breakMinutes = arguments.intValue("breakMinutes") ?: existing.breakMinutes
        val notes = arguments.stringValue("notes")?.trim() ?: existing.notes
        validateShiftTimes(start, end, breakMinutes)

        val updated = existing.copy(
            workplaceId = workplaceId,
            dateEpochDay = dateEpochDay,
            startMinute = start,
            endMinute = end,
            breakMinutes = breakMinutes,
            notes = notes,
        )
        repository.updateShift(updated)
        return buildJsonObject { put("shift", shiftJson(updated, workplace)) }
    }

    private fun deleteShift(arguments: JsonObject): JsonObject {
        arguments.ensureOnly("id")
        repository.syncFromDisk()
        val id = arguments.requiredLong("id")
        val existing = repository.data.value.shifts.firstOrNull { it.id == id }
            ?: throw McpToolException("シフトが見つかりません: id=$id")
        repository.deleteShift(existing.id)
        return buildJsonObject {
            put("deleted", true)
            put("id", id)
        }
    }

    private fun getSalarySummary(arguments: JsonObject): JsonObject {
        arguments.ensureOnly("yearMonth", "workplaceId")
        repository.syncFromDisk()
        val yearMonth = arguments.stringValue("yearMonth")?.let { parseYearMonth(it) }
        val workplaceId = arguments.longValue("workplaceId")
        if (workplaceId != null) requireWorkplace(workplaceId)

        val workplacesById = repository.data.value.workplaces.associateBy { it.id }
        val filtered = filterShifts(yearMonth, workplaceId)
            .sortedWith(compareBy({ it.dateEpochDay }, { it.startMinute }, { it.id }))
        val summary = SalaryCalculator.summarize(filtered, workplacesById)

        return buildJsonObject {
            put("yearMonth", yearMonth?.toString())
            put("workplaceId", workplaceId)
            put("shiftCount", summary.shiftCount)
            put("workDays", summary.workDays)
            put("totalWorkMinutes", summary.totalWorkMinutes)
            put("totalNightMinutes", summary.totalNightMinutes)
            put("basePay", summary.basePay)
            put("nightAllowance", summary.nightAllowance)
            put("transport", summary.transport)
            put("estimatedTotal", summary.estimatedTotal)
            putJsonArray("byWorkplace") {
                summary.byWorkplace.forEach { item ->
                    add(
                        buildJsonObject {
                            put("workplaceId", item.workplaceId)
                            put("workplaceName", item.workplaceName)
                            put("color", colorHex(item.colorArgb))
                            put("shiftCount", item.shiftCount)
                            put("workMinutes", item.workMinutes)
                            put("nightMinutes", item.nightMinutes)
                            put("basePay", item.basePay)
                            put("nightAllowance", item.nightAllowance)
                            put("transport", item.transport)
                            put("total", item.total)
                        },
                    )
                }
            }
        }
    }

    private fun exportCsv(arguments: JsonObject): JsonObject {
        arguments.ensureOnly("path")
        val pathText = arguments.stringValue("path")
        repository.syncFromDisk()
        val csv = repository.exportCsv()
        val shiftCount = repository.data.value.shifts.size
        var writtenPath: String? = null
        if (pathText != null) {
            val path = prepareExportPath(pathText)
            try {
                Files.writeString(path, csv, Charsets.UTF_8)
            } catch (error: Exception) {
                throw McpToolException("CSV の書き出しに失敗しました: ${error.message ?: "不明なエラー"}")
            }
            writtenPath = path.toString()
        }
        return buildJsonObject {
            put("shiftCount", shiftCount)
            put("csv", csv)
            if (writtenPath != null) put("path", writtenPath)
        }
    }

    private fun importCsv(arguments: JsonObject): JsonObject {
        arguments.ensureOnly("csv", "path")
        val csvText = arguments.stringValue("csv")
        val pathText = arguments.stringValue("path")
        if (csvText == null && pathText == null) {
            throw McpToolException("csv または path を指定してください")
        }
        if (csvText != null && pathText != null) {
            throw McpToolException("csv と path はどちらか一方のみ指定してください")
        }
        val text = if (csvText != null) {
            if (csvText.toByteArray(Charsets.UTF_8).size > MAX_CSV_BYTES) {
                throw McpToolException("csv が大きすぎます（上限 10 MiB）")
            }
            csvText
        } else {
            readCsvFile(pathText ?: "")
        }
        val result = repository.importCsv(text)
        return buildJsonObject {
            put("importType", result.importType.name.lowercase(Locale.ROOT))
            put("format", result.format.id)
            put("importedCount", result.importedCount)
            put("createdWorkplaces", result.createdWorkplaces)
            put("updatedWorkplaces", result.updatedWorkplaces)
            putJsonArray("errors") {
                result.errors.forEach { rowError ->
                    add(
                        buildJsonObject {
                            put("line", rowError.line)
                            put("message", rowError.message)
                        },
                    )
                }
            }
        }
    }

    private fun readCsvFile(pathText: String): String {
        val path = resolveImportPath(pathText)
        val size = try {
            Files.size(path)
        } catch (error: Exception) {
            throw McpToolException("CSV ファイルを読み込めませんでした: ${error.message ?: "不明なエラー"}")
        }
        if (size > MAX_CSV_BYTES) {
            throw McpToolException("CSV ファイルが大きすぎます（上限 10 MiB）")
        }
        return try {
            Files.readString(path, Charsets.UTF_8)
        } catch (error: Exception) {
            throw McpToolException("CSV ファイルを読み込めませんでした: ${error.message ?: "不明なエラー"}")
        }
    }

    /**
     * path 文字列を検証し、許可ディレクトリ配下の正規化済み絶対パスを返す。
     * 拡張子（.csv）・空のファイル名・`..` 要素・許可ディレクトリ外を拒否する。
     */
    private fun validatedCsvTarget(text: String): Path {
        if (text.isBlank()) throw McpToolException("path が空です")
        if (text.endsWith("/") || text.endsWith("\\")) {
            throw McpToolException("path にはファイルを指定してください（ディレクトリは指定できません）")
        }
        val raw = try {
            Paths.get(text)
        } catch (_: Exception) {
            throw McpToolException("path が不正です")
        }
        for (part in raw) {
            if (part.toString() == "..") throw McpToolException("path に .. は使用できません（許可ディレクトリ外へは移動できません）")
        }
        val fileName = raw.fileName?.toString()
            ?: throw McpToolException("path にはファイル名を指定してください")
        val lowerName = fileName.lowercase(Locale.ROOT)
        if (!lowerName.endsWith(".csv") || fileName.length <= CSV_EXTENSION.length || fileName.dropLast(CSV_EXTENSION.length).isBlank()) {
            throw McpToolException("path は拡張子 .csv のファイル名を指定してください")
        }
        val resolved = if (raw.isAbsolute) raw.normalize() else csvRoot.resolve(raw).normalize()
        if (resolved == csvRoot || !resolved.startsWith(csvRoot)) {
            throw McpToolException("path はデータフォルダの csv サブディレクトリ内を指定してください")
        }
        return resolved
    }

    /**
     * 書き出し先を検証する。許可ディレクトリを作成し、途中の既存ディレクトリと対象ファイルに
     * シンボリックリンクがないことを確認したうえで、書き出し可能なパスを返す。
     */
    private fun prepareExportPath(text: String): Path {
        val target = validatedCsvTarget(text)
        try {
            Files.createDirectories(csvRoot)
        } catch (error: Exception) {
            throw McpToolException("CSV 保存先フォルダを作成できませんでした: ${error.message ?: "不明なエラー"}")
        }
        if (!Files.isDirectory(csvRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw McpToolException("CSV 保存先がディレクトリではありません")
        }
        val realRoot = try {
            csvRoot.toRealPath()
        } catch (error: Exception) {
            throw McpToolException("CSV 保存先フォルダを開けませんでした: ${error.message ?: "不明なエラー"}")
        }
        val segments = csvRoot.relativize(target).map { it.toString() }
        var current = realRoot
        for (index in 0 until segments.size - 1) {
            current = current.resolve(segments[index])
            if (Files.isSymbolicLink(current)) {
                throw McpToolException("path にシンボリックリンクは使用できません")
            }
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                throw McpToolException("path の途中にディレクトリでないものがあります")
            }
            try {
                Files.createDirectories(current)
            } catch (error: Exception) {
                throw McpToolException("保存先のフォルダを作成できませんでした: ${error.message ?: "不明なエラー"}")
            }
            val realCurrent = try {
                current.toRealPath()
            } catch (error: Exception) {
                throw McpToolException("保存先のフォルダを開けませんでした: ${error.message ?: "不明なエラー"}")
            }
            if (realCurrent == realRoot || !realCurrent.startsWith(realRoot)) {
                throw McpToolException("path はデータフォルダの csv サブディレクトリ内を指定してください")
            }
        }
        val leaf = current.resolve(segments.last())
        if (Files.isSymbolicLink(leaf)) {
            throw McpToolException("path に対象ファイルのシンボリックリンクは使用できません")
        }
        if (Files.exists(leaf, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(leaf, LinkOption.NOFOLLOW_LINKS)) {
                throw McpToolException("path には通常のファイルを指定してください")
            }
            val realLeaf = try {
                leaf.toRealPath()
            } catch (error: Exception) {
                throw McpToolException("CSV の書き出し先を開けませんでした: ${error.message ?: "不明なエラー"}")
            }
            if (!realLeaf.startsWith(realRoot) || realLeaf == realRoot) {
                throw McpToolException("path はデータフォルダの csv サブディレクトリ内を指定してください")
            }
        }
        return leaf
    }

    /**
     * 読み込み元を検証する。許可ディレクトリが存在しなければ失敗。
     * 途中のディレクトリ・対象ファイルのシンボリックリンクを拒否し、
     * toRealPath() が許可ディレクトリ配下の通常ファイルであることを確認する。
     */
    private fun resolveImportPath(text: String): Path {
        val target = validatedCsvTarget(text)
        if (!Files.isDirectory(csvRoot)) {
            throw McpToolException("CSV フォルダが存在しないため読み込めません（データフォルダの csv サブディレクトリが必要です）")
        }
        val realRoot = try {
            csvRoot.toRealPath()
        } catch (error: Exception) {
            throw McpToolException("CSV フォルダを開けませんでした: ${error.message ?: "不明なエラー"}")
        }
        val segments = csvRoot.relativize(target).map { it.toString() }
        var current = realRoot
        for (index in 0 until segments.size - 1) {
            current = current.resolve(segments[index])
            if (Files.isSymbolicLink(current)) {
                throw McpToolException("path にシンボリックリンクは使用できません")
            }
        }
        val candidate = current.resolve(segments.last())
        if (Files.isSymbolicLink(candidate)) {
            throw McpToolException("path に対象ファイルのシンボリックリンクは使用できません")
        }
        if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw McpToolException("CSV ファイルを読み込めませんでした（ファイルが存在しません）")
        }
        val realPath = try {
            candidate.toRealPath()
        } catch (error: Exception) {
            throw McpToolException("CSV ファイルを読み込めませんでした: ${error.message ?: "不明なエラー"}")
        }
        if (realPath == realRoot || !realPath.startsWith(realRoot)) {
            throw McpToolException("path はデータフォルダの csv サブディレクトリ内を指定してください")
        }
        if (!Files.isRegularFile(realPath, LinkOption.NOFOLLOW_LINKS)) {
            throw McpToolException("path には通常のファイルを指定してください")
        }
        return realPath
    }

    private fun filterShifts(yearMonth: YearMonth?, workplaceId: Long?): List<ShiftRecord> {
        val start = yearMonth?.atDay(1)?.toEpochDay()
        val end = yearMonth?.plusMonths(1)?.atDay(1)?.toEpochDay()
        return repository.data.value.shifts.filter { shift ->
            (workplaceId == null || shift.workplaceId == workplaceId) &&
                (start == null || end == null || (shift.dateEpochDay >= start && shift.dateEpochDay < end))
        }
    }

    private fun requireWorkplace(id: Long): WorkplaceRecord =
        repository.data.value.workplaces.firstOrNull { it.id == id }
            ?: throw McpToolException("職場が見つかりません: id=$id")

    private fun validateWorkplaceName(name: String) {
        if (name.isBlank()) throw McpToolException("職場名を入力してください")
    }

    private fun validateWorkplaceFields(
        baseHourlyRate: Int,
        nightPremiumPercent: Int,
        transportAllowance: Int,
        payPeriodCloseDay: Int,
    ) {
        if (baseHourlyRate < 0) throw McpToolException("時給は0以上の整数で入力してください")
        if (nightPremiumPercent !in 0..100) throw McpToolException("深夜割増は0〜100の整数で入力してください")
        if (transportAllowance < 0) throw McpToolException("交通費は0以上の整数で入力してください")
        if (payPeriodCloseDay !in 1..31) throw McpToolException("締め日は1〜31の整数で入力してください")
    }

    private fun validateShiftTimes(startMinute: Int, endMinute: Int, breakMinutes: Int) {
        if (startMinute == endMinute) throw McpToolException("開始時刻と終了時刻が同じです")
        if (breakMinutes < 0) throw McpToolException("休憩時間は0以上の整数で入力してください")
        val span = ShiftTime.spanMinutes(startMinute, endMinute)
        if (breakMinutes >= span) {
            throw McpToolException("休憩時間は勤務時間（${formatDuration(span)}）より短くしてください")
        }
    }

    private fun parseDate(text: String): LocalDate = try {
        LocalDate.parse(text.trim())
    } catch (_: Exception) {
        throw McpToolException("date は yyyy-MM-dd 形式で指定してください: $text")
    }

    private fun parseTime(text: String, field: String): Int =
        ShiftTime.parseClock(text) ?: throw McpToolException("$field は HH:mm 形式で指定してください: $text")

    private fun parseYearMonth(text: String): YearMonth = try {
        YearMonth.parse(text.trim())
    } catch (_: Exception) {
        throw McpToolException("yearMonth は yyyy-MM 形式で指定してください: $text")
    }

    private fun parseColor(text: String): Int {
        val hex = text.trim().removePrefix("#")
        if (hex.length != 6 && hex.length != 8) {
            throw McpToolException("color は #RRGGBB または #AARRGGBB 形式で指定してください: $text")
        }
        if (!hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            throw McpToolException("color は16進カラーで指定してください: $text")
        }
        val value = hex.toLong(16)
        return if (hex.length == 6) (0xFF000000L or value).toInt() else value.toInt()
    }

    private fun colorHex(argb: Int): String = String.format(Locale.ROOT, "#%06X", argb and 0xFFFFFF)

    private fun WorkplaceRecord.toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("color", colorHex(colorArgb))
        put("colorArgb", colorArgb)
        put("baseHourlyRate", baseHourlyRate)
        put("nightPremiumPercent", nightPremiumPercent)
        put("transportAllowance", transportAllowance)
        put("payPeriodCloseDay", payPeriodCloseDay)
        put("sortOrder", sortOrder)
    }

    private fun shiftJson(shift: ShiftRecord, workplace: WorkplaceRecord?): JsonObject = buildJsonObject {
        put("id", shift.id)
        put("workplaceId", shift.workplaceId)
        put("workplaceName", workplace?.name)
        put("date", LocalDate.ofEpochDay(shift.dateEpochDay).toString())
        put("start", ShiftTime.formatClockPadded(shift.startMinute))
        put("end", ShiftTime.formatClockPadded(shift.endMinute))
        put("breakMinutes", shift.breakMinutes)
        put("notes", shift.notes)
        if (workplace != null) {
            val pay = SalaryCalculator.calculateShift(shift, workplace)
            put("workMinutes", pay.workMinutes)
            put("nightMinutes", pay.nightMinutes)
            put("estimatedPay", pay.total)
        }
    }

    companion object {
        /** import_csv で読み込める CSV の上限（10 MiB）。 */
        const val MAX_CSV_BYTES: Long = 10L * 1024 * 1024
        private const val CSV_EXTENSION = ".csv"

        /** `--data-dir` 配下の `csv` サブディレクトリ。 */
        fun defaultCsvDir(dataFilePath: Path): Path =
            dataFilePath.toAbsolutePath().normalize().parent?.resolve("csv")
                ?: Paths.get("csv").toAbsolutePath().normalize()
    }
}

private fun JsonObject.ensureOnly(vararg allowed: String) {
    val unknown = (keys - allowed.toSet()).sorted()
    if (unknown.isNotEmpty()) {
        throw McpToolException("不明な引数です: ${unknown.joinToString(", ")}")
    }
}

private fun JsonObject.stringValue(key: String): String? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: throw McpToolException("$key は文字列で指定してください")
    if (!primitive.isString) throw McpToolException("$key は文字列で指定してください")
    return primitive.content
}

private fun JsonObject.longValue(key: String): Long? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: throw McpToolException("$key は整数で指定してください")
    if (primitive.isString) throw McpToolException("$key は整数で指定してください")
    return primitive.longOrNull ?: throw McpToolException("$key は整数で指定してください")
}

private fun JsonObject.intValue(key: String): Int? {
    val long = longValue(key) ?: return null
    if (long < Int.MIN_VALUE || long > Int.MAX_VALUE) {
        throw McpToolException("$key は整数の範囲を超えています")
    }
    return long.toInt()
}

private fun JsonObject.requiredLong(key: String): Long =
    longValue(key) ?: throw McpToolException("$key は必須です")
