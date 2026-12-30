package com.terryblossom.openshiftboard.data

/**
 * CSV インポート結果。
 *
 * - [importedCount]: 取り込んだシフト数（勤務先 CSV のときは 0）
 * - [createdWorkplaces]: 作成した職場数
 * - [updatedWorkplaces]: 既存の同名職場を更新した数（勤務先 CSV のとき。値が同じ場合も含む）
 * - [errors]: スキップした行の行番号と理由
 * - [format]: ヘッダーから自動判別した CSV 形式
 */
data class ImportResult(
    val importedCount: Int,
    val createdWorkplaces: Int,
    val errors: List<CsvRowError>,
    val updatedWorkplaces: Int = 0,
    val format: CsvFormat = CsvFormat.SHIFT_LEGACY_6COL,
) {
    val importType: CsvImportType get() = format.type
}
