package com.terryblossom.openshiftboard.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Store
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.terryblossom.openshiftboard.BuildConfig
import com.terryblossom.openshiftboard.data.ImportResult
import com.terryblossom.openshiftboard.ui.components.SectionTitle
import com.terryblossom.openshiftboard.ui.components.SettingsCardRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

data class ImportDialogState(val result: ImportResult)

@Composable
fun SettingsScreen(
    viewModel: ShiftBoardViewModel,
    onOpenWorkplaces: () -> Unit,
    onOpenSyncDesign: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val workplaces by viewModel.workplaces.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var importDialogState by remember { mutableStateOf<ImportDialogState?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = runCatching {
                    val csv = viewModel.exportCsv()
                    withContext(Dispatchers.IO) {
                        val stream = context.contentResolver.openOutputStream(uri)
                            ?: error("出力先を開けませんでした")
                        stream.use { out ->
                            out.write(csv.toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                    }
                }
                val message = if (result.isSuccess) {
                    "CSVをエクスポートしました"
                } else {
                    "エクスポートに失敗しました: ${result.exceptionOrNull()?.message ?: "不明なエラー"}"
                }
                snackbarHostState.showSnackbar(message)
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = runCatching {
                    val text = withContext(Dispatchers.IO) {
                        val stream = context.contentResolver.openInputStream(uri)
                            ?: error("ファイルを開けませんでした")
                        stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    }
                    viewModel.importCsv(text)
                }
                result.onSuccess { importResult ->
                    importDialogState = ImportDialogState(importResult)
                }.onFailure { error ->
                    snackbarHostState.showSnackbar(
                        "インポートに失敗しました: ${error.message ?: "不明なエラー"}",
                    )
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = "設定",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(16.dp))

            SectionTitle("シフト・職場")
            SettingsCardRow(
                icon = Icons.Filled.Store,
                title = "職場管理",
                subtitle = if (workplaces.isEmpty()) "職場を登録してシフトを管理" else "${workplaces.size}件の職場を登録中",
                onClick = onOpenWorkplaces,
            )

            Spacer(Modifier.height(20.dp))
            SectionTitle("データ（CSV）")
            SettingsCardRow(
                icon = Icons.Filled.FileUpload,
                title = "CSVエクスポート",
                subtitle = "すべてのシフトをCSVファイルに書き出す",
                onClick = {
                    exportLauncher.launch("openshiftboard_shifts_${LocalDate.now()}.csv")
                },
            )
            Spacer(Modifier.height(8.dp))
            SettingsCardRow(
                icon = Icons.Filled.FileDownload,
                title = "CSVインポート",
                subtitle = "CSVファイルからシフトを読み込む",
                onClick = { importLauncher.launch(arrayOf("*/*")) },
            )

            Spacer(Modifier.height(20.dp))
            SectionTitle("同期")
            SettingsCardRow(
                icon = Icons.Filled.Sync,
                title = "同期設計（docs/shiftboard-sync.md）",
                subtitle = "将来のクラウド同期・バックアップ方針を表示",
                onClick = onOpenSyncDesign,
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
                            text = "OpenShiftBoard",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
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
                        text = "データは端末内にのみ保存されます。",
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
    }

    importDialogState?.let { state ->
        ImportResultDialog(
            state = state,
            onDismiss = { importDialogState = null },
        )
    }
}

@Composable
private fun ImportResultDialog(
    state: ImportDialogState,
    onDismiss: () -> Unit,
) {
    val result = state.result
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (result.errors.isEmpty()) "インポート完了" else "インポート完了（一部スキップ）")
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("${result.importedCount}件のシフトを読み込みました。")
                if (result.createdWorkplaces > 0) {
                    Text(
                        "未登録の職場を${result.createdWorkplaces}件作成しました。" +
                            "時給・深夜割増率・交通費は職場管理から設定してください。",
                    )
                }
                if (result.errors.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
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
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("OK") }
        },
    )
}
