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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.terryblossom.openshiftboard.data.CsvImportType
import com.terryblossom.openshiftboard.data.ImportResult
import com.terryblossom.openshiftboard.desktop.BuildInfo
import com.terryblossom.openshiftboard.desktop.calendar.CalendarSyncService
import com.terryblossom.openshiftboard.desktop.calendar.CalendarSyncSettings
import com.terryblossom.openshiftboard.desktop.calendar.CalendarSyncState
import com.terryblossom.openshiftboard.desktop.calendar.CalendarSyncStatus
import com.terryblossom.openshiftboard.desktop.calendar.CalendarSyncStore
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun SettingsScreen(
    repository: DesktopRepository,
    calendarService: CalendarSyncService,
    onOpenWorkplaces: () -> Unit,
) {
    val data by repository.data.collectAsState()
    val calendarSettings by calendarService.settings.collectAsState()
    val calendarState by calendarService.state.collectAsState()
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
            CalendarSyncSection(
                calendarService = calendarService,
                settings = calendarSettings,
                state = calendarState,
                onMessage = { showMessage(it) },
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
                        text = "変更は自動的に保存されます。通常は外部へ送信しません（Google カレンダー連携を有効にしたときだけ、Google カレンダー API と通信します）。",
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
                        text = "データはこのPC内にのみ保存されます（Google カレンダー連携を有効にした場合のみ、予定を Google カレンダーへ追加します）。",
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

private val SYNC_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")

private fun formatSyncTimestamp(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(SYNC_TIME_FORMATTER)

/**
 * 「設定」画面の「Google カレンダー連携」セクション。
 * 既定は無効で、無効のあいだは接続・同期ボタンも押せない（外部 HTTP 通信を行わない）。
 */
@Composable
private fun CalendarSyncSection(
    calendarService: CalendarSyncService,
    settings: CalendarSyncSettings,
    state: CalendarSyncState,
    onMessage: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var clientIdText by remember(settings.clientId) { mutableStateOf(settings.clientId) }
    var clientSecretText by remember(settings.clientSecret) { mutableStateOf(settings.clientSecret) }
    var calendarIdText by remember(settings.calendarId) { mutableStateOf(settings.calendarId) }

    fun apply(transform: (CalendarSyncSettings) -> CalendarSyncSettings) {
        runCatching { calendarService.updateSettings(transform(calendarService.settings.value)) }
            .onFailure { error -> onMessage("設定を保存できませんでした: ${error.message ?: "不明なエラー"}") }
    }

    val (statusContainer, statusContent) = when (state.status) {
        CalendarSyncStatus.CONNECTED ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        CalendarSyncStatus.ERROR ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        CalendarSyncStatus.SYNCING ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        else ->
            MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }

    SectionTitle("Google カレンダー連携")
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Google カレンダーへのシフト反映",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "既定では無効です。有効にしたときだけ Google と通信し、シフトを予定として追加・更新・削除します。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = settings.enabled,
                    onCheckedChange = { checked -> apply { it.copy(enabled = checked) } },
                    modifier = Modifier.testTag("calendar_sync_enabled_switch"),
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "状態",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(10.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = statusContainer,
                    contentColor = statusContent,
                ) {
                    Text(
                        text = state.statusLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            state.lastSyncedAtEpochMs?.let { epochMs ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "最終同期: ${formatSyncTimestamp(epochMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.lastSummary?.let { summary ->
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "前回の結果: $summary",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.lastError?.takeIf { it.isNotBlank() && settings.enabled }?.let { error ->
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(12.dp))

            Text(
                text = "OAuth クライアント設定",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Google Cloud Console で「デスクトップアプリ」の OAuth クライアントを作成し、" +
                    "ダウンロードした client_secret_*.json を読み込むか、クライアント ID とシークレットを入力してください。" +
                    "値はこのPCのデータフォルダ（calendar-sync.json）にのみ保存されます。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = clientIdText,
                onValueChange = { clientIdText = it },
                label = { Text("クライアント ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("calendar_sync_client_id"),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = clientSecretText,
                onValueChange = { clientSecretText = it },
                label = { Text("クライアント シークレット") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().testTag("calendar_sync_client_secret"),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    val file = chooseClientSecretJsonFile()
                    if (file != null) {
                        scope.launch {
                            val result = runCatching {
                                val text = withContext(Dispatchers.IO) { file.readText(Charsets.UTF_8) }
                                CalendarSyncStore.parseClientSecretJson(text)
                            }
                            result.onSuccess { credentials ->
                                clientIdText = credentials.clientId
                                clientSecretText = credentials.clientSecret
                                onMessage("OAuth クライアント設定を読み込みました。内容を確認して「保存」を押してください。")
                            }.onFailure { error ->
                                onMessage(error.message ?: "OAuth クライアント JSON を読み込めませんでした。")
                            }
                        }
                    }
                },
                modifier = Modifier.testTag("calendar_sync_import_json"),
            ) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("client_secret.json を読み込む")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = calendarIdText,
                onValueChange = { calendarIdText = it },
                label = { Text("カレンダー ID") },
                singleLine = true,
                supportingText = {
                    Text("既定: primary（連携した Google アカウントのメインカレンダー）。共有カレンダーは ID を入力します。")
                },
                modifier = Modifier.fillMaxWidth().testTag("calendar_sync_calendar_id"),
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    val current = calendarService.settings.value
                    val next = current.copy(
                        clientId = clientIdText,
                        clientSecret = clientSecretText,
                        calendarId = calendarIdText,
                    )
                    runCatching { calendarService.updateSettings(next) }
                        .onSuccess { onMessage("Google カレンダー連携の設定を保存しました。") }
                        .onFailure { error ->
                            onMessage("設定を保存できませんでした: ${error.message ?: "不明なエラー"}")
                        }
                },
                modifier = Modifier.testTag("calendar_sync_save"),
            ) {
                Text("保存")
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(12.dp))

            Text(
                text = "Google アカウント連携",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (state.hasTokens) {
                    "このPCに保存されたトークンで連携しています（calendar-oauth-token.json）。"
                } else {
                    "まだ Google アカウントと連携していません。「Google アカウントで連携」を押すとブラウザーで認証します。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            val ok = calendarService.authorizeWithGoogle()
                            if (ok) onMessage("Google アカウントとの連携が完了しました。")
                        }
                    },
                    enabled = settings.enabled && settings.hasCredentials && !state.isAuthenticating,
                    modifier = Modifier.testTag("calendar_sync_connect"),
                ) {
                    Text(if (state.isAuthenticating) "認証中…" else "Google アカウントで連携")
                }
                OutlinedButton(
                    onClick = {
                        calendarService.disconnectGoogle()
                        onMessage("Google カレンダーとの連携を解除しました。")
                    },
                    enabled = state.hasTokens && !state.isAuthenticating,
                    modifier = Modifier.testTag("calendar_sync_disconnect"),
                ) {
                    Text("連携を解除")
                }
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(12.dp))

            Text(
                text = "シフトの反映",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "全職場のシフトを、職場名のタイトル・場所、シフトのメモを説明にした時刻付き予定（Asia/Tokyo）として追加・更新・削除します。" +
                    "既定では今日以降（Asia/Tokyo）のシフトのみを対象とします。" +
                    "同じタイトル・開始・終了の予定が既にあればスキップし、時刻が変わった予定は更新、削除したシフトの予定は削除します。" +
                    "終日予定・タイトルが職場名と一致しない予定・登録されていない職場名の予定には触れません。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "過去のシフトも反映する",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "オフのときは今日以降（Asia/Tokyo）のシフトのみ反映します。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = settings.includePastShifts,
                    onCheckedChange = { checked -> apply { it.copy(includePastShifts = checked) } },
                    enabled = settings.enabled,
                    modifier = Modifier.testTag("calendar_sync_include_past_switch"),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            val result = calendarService.syncNow()
                            if (result.isSuccess) {
                                onMessage(
                                    "Google カレンダーへ反映しました: ${result.addedCount}件追加 / ${result.updatedCount}件更新 / ${result.deletedCount}件削除 / ${result.skippedCount}件スキップ",
                                )
                            } else {
                                onMessage(result.error ?: "Google カレンダーへの反映に失敗しました。")
                            }
                        }
                    },
                    enabled = settings.enabled && !state.isSyncing,
                    modifier = Modifier.testTag("calendar_sync_sync_now"),
                ) {
                    Icon(Icons.Filled.Sync, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.isSyncing) "反映中…" else "今すぐ反映")
                }
                if (settings.enabled && settings.hasCredentials && !state.hasTokens) {
                    Text(
                        text = "反映の前に Google アカウントとの連携が必要です",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "起動時に自動反映",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "アプリの起動後に 1 回だけ反映します。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = settings.autoSyncOnStartup,
                    onCheckedChange = { checked -> apply { it.copy(autoSyncOnStartup = checked) } },
                    enabled = settings.enabled,
                    modifier = Modifier.testTag("calendar_sync_autostart_switch"),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "定期自動反映の間隔",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CalendarSyncSettings.ALLOWED_INTERVALS.forEach { minutes ->
                    val label = CalendarSyncSettings.intervalLabel(minutes)
                    val onClick = { apply { it.copy(autoSyncIntervalMinutes = minutes) } }
                    if (settings.autoSyncIntervalMinutes == minutes) {
                        Button(
                            onClick = onClick,
                            enabled = settings.enabled,
                            modifier = Modifier.testTag("calendar_sync_interval_$minutes"),
                        ) {
                            Text(label)
                        }
                    } else {
                        OutlinedButton(
                            onClick = onClick,
                            enabled = settings.enabled,
                            modifier = Modifier.testTag("calendar_sync_interval_$minutes"),
                        ) {
                            Text(label)
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "「オフ」以外を選ぶと、指定した間隔で最新のシフトを反映します。変更は自動的に保存されます。無効のときは起動時・定期・手動のいずれも Google への通信を行いません。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
