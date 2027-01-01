package com.terryblossom.openshiftboard.desktop.ui

import java.awt.FileDialog
import java.awt.Frame
import java.io.File

fun chooseCsvSaveFile(defaultName: String): File? {
    val dialog = FileDialog(null as Frame?, "CSVをエクスポート", FileDialog.SAVE)
    dialog.file = defaultName
    dialog.isVisible = true
    val directory = dialog.directory ?: return null
    val name = dialog.file ?: return null
    val selected = File(directory, name)
    return if (selected.name.endsWith(".csv", ignoreCase = true)) {
        selected
    } else {
        File(selected.parentFile, "${selected.name}.csv")
    }
}

fun chooseCsvOpenFile(): File? {
    val dialog = FileDialog(null as Frame?, "CSVをインポート", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.endsWith(".csv", ignoreCase = true) }
    dialog.isVisible = true
    val directory = dialog.directory ?: return null
    val name = dialog.file ?: return null
    return File(directory, name)
}

/** Google Cloud Console からダウンロードした OAuth クライアント JSON（client_secret_*.json）を選ぶ。 */
fun chooseClientSecretJsonFile(): File? {
    val dialog = FileDialog(null as Frame?, "OAuth クライアント JSON を選択", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.endsWith(".json", ignoreCase = true) }
    dialog.isVisible = true
    val directory = dialog.directory ?: return null
    val name = dialog.file ?: return null
    return File(directory, name)
}
