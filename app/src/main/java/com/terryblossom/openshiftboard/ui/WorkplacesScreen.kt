package com.terryblossom.openshiftboard.ui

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.terryblossom.openshiftboard.data.WorkplaceEntity
import com.terryblossom.openshiftboard.ui.components.EmptyState
import com.terryblossom.openshiftboard.ui.components.SecondaryHeader

data class WorkplaceEditorTarget(val initial: WorkplaceEntity?)

@Composable
fun WorkplacesScreen(
    viewModel: ShiftBoardViewModel,
    onBack: () -> Unit,
) {
    val workplaces by viewModel.workplaces.collectAsStateWithLifecycle()
    var editorTarget by remember { mutableStateOf<WorkplaceEditorTarget?>(null) }
    var deleteTarget by remember { mutableStateOf<WorkplaceEntity?>(null) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SecondaryHeader(title = "職場管理", onBack = onBack)

            if (workplaces.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.Store,
                    title = "職場がまだありません",
                    message = "職場名・時給・深夜割増率・交通費・締め日を登録すると、シフト登録と給与概算ができます。",
                    actionLabel = "職場を追加",
                    onAction = { editorTarget = WorkplaceEditorTarget(null) },
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(workplaces, key = { it.id }) { workplace ->
                        WorkplaceCard(
                            workplace = workplace,
                            onEdit = { editorTarget = WorkplaceEditorTarget(workplace) },
                            onDelete = { deleteTarget = workplace },
                        )
                    }
                }
            }
        }

        if (workplaces.isNotEmpty()) {
            FloatingActionButton(
                onClick = { editorTarget = WorkplaceEditorTarget(null) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = "職場を追加")
            }
        }
    }

    editorTarget?.let { target ->
        key(target.initial?.id) {
            WorkplaceEditorSheet(
                initial = target.initial,
                onDismiss = { editorTarget = null },
                onSave = { workplace ->
                    if (target.initial == null) {
                        viewModel.addWorkplace(workplace)
                    } else {
                        viewModel.updateWorkplace(workplace)
                    }
                    editorTarget = null
                },
            )
        }
    }

    deleteTarget?.let { workplace ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("職場を削除しますか？") },
            text = {
                Text("「${workplace.name}」に登録されているシフトもすべて削除されます。この操作は元に戻せません。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteWorkplace(workplace)
                        deleteTarget = null
                    },
                ) { Text("削除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("キャンセル") }
            },
        )
    }
}

@Composable
private fun WorkplaceCard(
    workplace: WorkplaceEntity,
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
                        text = "締め日: ${closeDayLabel(workplace.payPeriodCloseDay)}",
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
