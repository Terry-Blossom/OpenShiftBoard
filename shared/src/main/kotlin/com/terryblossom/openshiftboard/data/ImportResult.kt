package com.terryblossom.openshiftboard.data

data class ImportResult(
    val importedCount: Int,
    val createdWorkplaces: Int,
    val errors: List<CsvRowError>,
)
