package com.terryblossom.openshiftboard.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Store
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import com.terryblossom.openshiftboard.ui.closeDayLabel
import com.terryblossom.openshiftboard.ui.formatYen
import kotlinx.coroutines.launch

data class WorkplaceEditorTarget(val initial: WorkplaceRecord?)

@Composable
fun WorkplacesScreen(repository: DesktopRepository) {
    val data by repository.data.collectAsState()
    val saveError by repository.saveError.collectAsState()
    val scope = rememberCoroutineScope()
    var editorTarget by remember { mutableStateOf<WorkplaceEditorTarget?>(null) }
    var deleteTarget by remember { mutableStateOf<WorkplaceRecord?>(null) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "職場管理",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { editorTarget = WorkplaceEditorTarget(null) }) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("職場を追加")
                }
            }

            if (saveError != null) {
                Text(
                    text = saveError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(Modifier.height(8.dp))
            }

            if (data.workplaces.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.Store,
                    title = "職場がまだありません",
                    message = "職場名・時給・深夜割増率・交通費・締め日を登録すると、シフト登録と給与概算ができます。",
                    actionLabel = "職場を追加",
                    onAction = { editorTarget = WorkplaceEditorTarget(null) },
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(data.workplaces, key = { it.id }) { workplace ->
                        WorkplaceCard(
                            workplace = workplace,
                            shiftCount = data.shifts.count { it.workplaceId == workplace.id },
                            onEdit = { editorTarget = WorkplaceEditorTarget(workplace) },
                            onDelete = { deleteTarget = workplace },
                        )
                    }
                }
            }
        }

        editorTarget?.let { target ->
            key(target.initial?.id) {
                WorkplaceEditorDialog(
                    initial = target.initial,
                    onDismiss = { editorTarget = null },
                    onSave = { workplace ->
                        scope.launch {
                            runCatching {
                                if (target.initial == null) repository.addWorkplace(workplace) else repository.updateWorkplace(workplace)
                            }
                        }
                        editorTarget = null
                    },
                )
            }
        }

        deleteTarget?.let { workplace ->
            ConfirmDialog(
                title = "職場を削除しますか？",
                message = "「${workplace.name}」に登録されているシフトもすべて削除されます。この操作は元に戻せません。",
                onConfirm = {
                    scope.launch { runCatching { repository.deleteWorkplace(workplace.id) } }
                    deleteTarget = null
                },
                onDismiss = { deleteTarget = null },
            )
        }
    }
}

@Composable
private fun WorkplaceCard(
    workplace: WorkplaceRecord,
    shiftCount: Int,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .width(6.dp)
                        .height(40.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color(workplace.colorArgb)),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = workplace.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "締め日: ${closeDayLabel(workplace.payPeriodCloseDay)} ・ 登録シフト ${shiftCount}件",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, contentDescription = "編集")
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "削除",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                WorkplaceStat(
                    label = "時給",
                    value = "${formatYen(workplace.baseHourlyRate)}/時",
                    modifier = Modifier.weight(1f),
                )
                WorkplaceStat(
                    label = "深夜割増",
                    value = "${workplace.nightPremiumPercent}%",
                    modifier = Modifier.weight(1f),
                )
                WorkplaceStat(
                    label = "交通費",
                    value = "${formatYen(workplace.transportAllowance)}/シフト",
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun WorkplaceStat(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
