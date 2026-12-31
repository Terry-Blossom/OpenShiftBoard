package com.terryblossom.openshiftboard.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Store
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.terryblossom.openshiftboard.data.CsvImportType
import com.terryblossom.openshiftboard.data.ImportResult
import com.terryblossom.openshiftboard.data.ShiftCsv
import com.terryblossom.openshiftboard.desktop.BuildInfo
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.nio.file.Files
import java.time.LocalDate

@Composable
fun SettingsScreen(
    repository: DesktopRepository,
    onOpenWorkplaces: () -> Unit,
) {
    val data by repository.data.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var importResult by remember { mutableStateOf<ImportResult?>(null) }
    var showSyncDesign by remember { mutableStateOf(false) }
    val loadWarning = remember { repository.loadWarning }

    fun showMessage(message: String) {
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = "設定",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(16.dp))

            if (loadWarning != null) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = loadWarning,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(14.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
            }

            SectionTitle("シフト・職場")
            SettingsCardRow(
                icon = Icons.Filled.Store,
                title = "職場管理",
                subtitle = if (data.workplaces.isEmpty()) "職場を登録してシフトを管理" else "${data.workplaces.size}件の職場を登録中",
                onClick = onOpenWorkplaces,
            )

            Spacer(Modifier.height(20.dp))
            SectionTitle("データ（CSV）")
            SettingsCardRow(
                icon = Icons.Filled.FileUpload,
                title = "CSVエクスポート",
                subtitle = "すべてのシフトをCSVファイルに書き出す",
                onClick = {
                    val file = chooseCsvSaveFile("openshiftboard_shifts_${LocalDate.now()}.csv")
                    if (file != null) {
                        scope.launch {
                            val result = runCatching {
                                val csv = repository.exportCsv()
                                withContext(Dispatchers.IO) { file.writeText(csv, Charsets.UTF_8) }
                            }
                            val message = if (result.isSuccess) {
                                "CSVをエクスポートしました: ${file.name}"
                            } else {
                                "エクスポートに失敗しました: ${result.exceptionOrNull()?.message ?: "不明なエラー"}"
                            }
                            snackbarHostState.showSnackbar(message)
                        }
                    }
                },
            )
            Spacer(Modifier.height(8.dp))
            SettingsCardRow(
                icon = Icons.Filled.FileDownload,
                title = "CSVインポート",
                subtitle = "CSVファイルからシフト・勤務先を読み込む",
                onClick = {
                    val file = chooseCsvOpenFile()
                    if (file != null) {
                        scope.launch {
                            val result = runCatching {
                                if (file.length() > ShiftCsv.MAX_CSV_BYTES) {
                                    throw IllegalArgumentException(
                                        "CSVサイズが上限（" + (ShiftCsv.MAX_CSV_BYTES / 1024 / 1024) + " MiB）を超えています",
                                    )
                                }
                                val text = withContext(Dispatchers.IO) { file.readText(Charsets.UTF_8) }
                                repository.importCsv(text)
                            }
                            result.onSuccess { importResult = it }.onFailure { error ->
                                snackbarHostState.showSnackbar(
                                    "インポートに失敗しました: ${error.message ?: "不明なエラー"}",
                                )
                            }
                        }
                    }
                },
            )

            Spacer(Modifier.height(20.dp))
            SectionTitle("データの保存先")
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("ローカル保存（JSON）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = repository.dataFilePath.toString(),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "変更は自動的に保存されます。インターネットには送信しません。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val parent = repository.dataFilePath.parent
                                if (parent != null) {
                                    Files.createDirectories(parent)
                                    Desktop.getDesktop().open(parent.toFile())
                                }
                            }.onFailure {
                                showMessage("フォルダを開けませんでした: ${it.message ?: "不明なエラー"}")
                            }
                        },
                    ) {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("保存先フォルダを開く")
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionTitle("AI連携（MCP）")
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("MCP サーバー（stdio）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "AI クライアントから stdio 経由で職場・シフト・給与・CSV を操作できます。GUI と同じデータファイルを使用します。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "起動コマンド",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "OpenShiftBoard.exe --mcp",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "データフォルダを明示する場合",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val dataDirText = repository.dataFilePath.parent?.toString() ?: repository.dataFilePath.toString()
                    Text(
                        text = "OpenShiftBoard.exe --mcp --data-dir \"$dataDirText\"",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "ツール: list_workplaces / create_workplace / update_workplace / delete_workplace / " +
                            "list_shifts / create_shift / update_shift / delete_shift / get_salary_summary / export_csv / import_csv",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionTitle("同期")
            SettingsCardRow(
                icon = Icons.Filled.Sync,
                title = "同期設計（docs/shiftboard-sync.md）",
                subtitle = "将来のクラウド同期・バックアップ方針を表示",
                onClick = { showSyncDesign = true },
            )

            Spacer(Modifier.height(20.dp))
            SectionTitle("アプリ情報")
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "OpenShiftBoard（デスクトップ版）",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "v${BuildInfo.VERSION}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "オープンソースのシフト管理アプリ（MIT License）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "データはこのPC内にのみ保存されます。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp),
        )

        if (showSyncDesign) {
            SyncDesignDialog(onDismiss = { showSyncDesign = false })
        }

        importResult?.let { result ->
            ImportResultDialog(
                result = result,
                onDismiss = { importResult = null },
            )
        }
    }
}

@Composable
internal fun ImportResultDialog(
    result: ImportResult,
    onDismiss: () -> Unit,
) {
    val isWorkplaceImport = result.importType == CsvImportType.WORKPLACES
    val title = when {
        isWorkplaceImport && result.errors.isEmpty() -> "勤務先CSVインポート完了"
        isWorkplaceImport -> "勤務先CSVインポート完了（一部スキップ）"
        result.errors.isEmpty() -> "インポート完了"
        else -> "インポート完了（一部スキップ）"
    }
    ModalOverlay(
        title = title,
        onDismiss = onDismiss,
        maxWidth = 540.dp,
    ) {
        Text(
            text = "取り込み形式: ${result.format.label}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
        )
        if (isWorkplaceImport) {
            Text("作成した職場: ${result.createdWorkplaces}件")
            Text("更新した職場: ${result.updatedWorkplaces}件")
        } else {
            Text("${result.importedCount}件のシフトを読み込みました。")
            if (result.createdWorkplaces > 0) {
                Text(
                    "未登録の職場を${result.createdWorkplaces}件作成しました。" +
                        "時給・深夜割増率・交通費は職場管理から設定してください。",
                )
            }
            if (result.updatedWorkplaces > 0) {
                Text("既存の職場を${result.updatedWorkplaces}件更新しました。")
            }
        }
        if (result.errors.isNotEmpty()) {
            Text(
                text = "スキップした行: ${result.errors.size}件",
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error,
            )
            result.errors.forEach { error ->
                Text(
                    text = "${error.line}行目: ${error.message}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Button(onClick = onDismiss) { Text("OK") }
        }
    }
}
