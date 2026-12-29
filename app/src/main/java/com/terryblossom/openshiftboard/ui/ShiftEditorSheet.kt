@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.terryblossom.openshiftboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.terryblossom.openshiftboard.data.ShiftEntity
import com.terryblossom.openshiftboard.data.ShiftWithWorkplace
import com.terryblossom.openshiftboard.data.WorkplaceEntity
import com.terryblossom.openshiftboard.domain.SalaryCalculator
import com.terryblossom.openshiftboard.domain.ShiftTime
import com.terryblossom.openshiftboard.ui.components.PickerField
import com.terryblossom.openshiftboard.ui.components.SelectorDropdown
import java.time.LocalDate

@Composable
fun ShiftEditorSheet(
    initial: ShiftWithWorkplace?,
    initialDateEpochDay: Long,
    workplaces: List<WorkplaceEntity>,
    onDismiss: () -> Unit,
    onSave: (ShiftEntity) -> Unit,
    onDelete: (ShiftEntity) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var workplaceId by remember { mutableStateOf<Long?>(initial?.shift?.workplaceId ?: workplaces.firstOrNull()?.id) }
    var dateEpochDay by remember { mutableStateOf(initial?.shift?.dateEpochDay ?: initialDateEpochDay) }
    var startMinute by remember { mutableStateOf(initial?.shift?.startMinute ?: (9 * 60)) }
    var endMinute by remember { mutableStateOf(initial?.shift?.endMinute ?: (17 * 60)) }
    var breakText by remember { mutableStateOf((initial?.shift?.breakMinutes ?: 60).toString()) }
    var notes by remember { mutableStateOf(initial?.shift?.notes ?: "") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showStartPicker by remember { mutableStateOf(false) }
    var showEndPicker by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(workplaces) {
        if (workplaceId == null || workplaces.none { it.id == workplaceId }) {
            workplaceId = workplaces.firstOrNull()?.id
        }
    }

    val selectedWorkplace = workplaces.firstOrNull { it.id == workplaceId }
    val date = LocalDate.ofEpochDay(dateEpochDay)
    val span = ShiftTime.spanMinutes(startMinute, endMinute)
    val parsedBreak = if (breakText.isBlank()) 0 else breakText.trim().toIntOrNull()
    val timesValid = startMinute != endMinute && parsedBreak != null && parsedBreak >= 0 && parsedBreak < span
    val previewPay = if (timesValid && selectedWorkplace != null) {
        SalaryCalculator.calculateShift(
            ShiftEntity(
                workplaceId = selectedWorkplace.id,
                dateEpochDay = dateEpochDay,
                startMinute = startMinute,
                endMinute = endMinute,
                breakMinutes = parsedBreak ?: 0,
            ),
            selectedWorkplace,
        )
    } else {
        null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (initial == null) "シフトを追加" else "シフトを編集",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "閉じる")
                }
            }

            if (workplaces.isEmpty()) {
                Text(
                    text = "職場が登録されていません。先に設定から職場を追加してください。",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            SelectorDropdown(
                label = "職場",
                selectedText = selectedWorkplace?.name ?: "職場を選択",
                options = workplaces,
                optionText = { it.name },
                leadingColor = { Color(it.colorArgb) },
                selectedLeadingColor = selectedWorkplace?.let { Color(it.colorArgb) },
                onSelected = { workplaceId = it.id },
                enabled = workplaces.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            )

            PickerField(
                label = "日付",
                value = formatDateLong(date),
                onClick = { showDatePicker = true },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PickerField(
                    label = "開始",
                    value = ShiftTime.formatClockPadded(startMinute),
                    onClick = { showStartPicker = true },
                    modifier = Modifier.weight(1f),
                )
                PickerField(
                    label = "終了（翌日跨ぎ可）",
                    value = if (endMinute < startMinute || (startMinute != endMinute && endMinute <= startMinute)) {
                        "翌 " + ShiftTime.formatClockPadded(endMinute)
                    } else {
                        ShiftTime.formatClockPadded(endMinute)
                    },
                    onClick = { showEndPicker = true },
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = breakText,
                    onValueChange = { newValue ->
                        if (newValue.length <= 4 && newValue.all { it.isDigit() }) breakText = newValue
                    },
                    label = { Text("休憩（分）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.weight(1f),
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(
                            text = "実働時間",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (timesValid) formatDuration(span - (parsedBreak ?: 0)) else "--",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text("メモ（任意）") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("概算", style = MaterialTheme.typography.labelMedium)
                    if (previewPay != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = formatYen(previewPay.total),
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "実働 ${formatDuration(previewPay.workMinutes)}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Text(
                            text = "基本給 ${formatYen(previewPay.basePay)} ・ 深夜割増 ${formatYen(previewPay.nightAllowance)}" +
                                "（深夜 ${formatDuration(previewPay.nightMinutes)}） ・ 交通費 ${formatYen(previewPay.transport)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = "深夜帯 22:00〜翌5:00 / 深夜割増 ${selectedWorkplace?.nightPremiumPercent ?: 0}% / 交通費は1シフトごと",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    } else {
                        Text(
                            text = "時刻と休憩を入力すると概算を表示します。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            errorMessage?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
            }

            Button(
                onClick = {
                    val wpId = workplaceId
                    val breakMinutes = if (breakText.isBlank()) 0 else breakText.trim().toIntOrNull()
                    when {
                        wpId == null || selectedWorkplace == null -> errorMessage = "職場を選択してください"
                        startMinute == endMinute -> errorMessage = "開始時刻と終了時刻が同じです"
                        breakMinutes == null || breakMinutes < 0 -> errorMessage = "休憩時間は0以上の整数で入力してください"
                        breakMinutes >= span -> errorMessage = "休憩時間は勤務時間（${formatDuration(span)}）より短くしてください"
                        else -> {
                            errorMessage = null
                            onSave(
                                ShiftEntity(
                                    id = initial?.shift?.id ?: 0L,
                                    workplaceId = wpId,
                                    dateEpochDay = dateEpochDay,
                                    startMinute = startMinute,
                                    endMinute = endMinute,
                                    breakMinutes = breakMinutes,
                                    notes = notes.trim(),
                                ),
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                Text("保存する", fontWeight = FontWeight.Bold)
            }

            if (initial != null) {
                TextButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("このシフトを削除", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (showStartPicker) {
        ShiftTimePickerDialog(
            title = "開始時刻",
            initialMinute = startMinute,
            onDismiss = { showStartPicker = false },
            onConfirm = { minute ->
                startMinute = minute
                showStartPicker = false
            },
        )
    }

    if (showEndPicker) {
        ShiftTimePickerDialog(
            title = "終了時刻",
            initialMinute = endMinute,
            onDismiss = { showEndPicker = false },
            onConfirm = { minute ->
                endMinute = minute
                showEndPicker = false
            },
        )
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = dateEpochDay * MILLIS_PER_DAY)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            dateEpochDay = Math.floorDiv(millis, MILLIS_PER_DAY)
                        }
                        showDatePicker = false
                    },
                ) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("キャンセル") }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showDeleteConfirm && initial != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("シフトを削除しますか？") },
            text = { Text("${formatDateLong(date)} のシフトを削除します。この操作は元に戻せません。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete(initial.shift)
                    },
                ) { Text("削除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("キャンセル") }
            },
        )
    }
}

@Composable
private fun ShiftTimePickerDialog(
    title: String,
    initialMinute: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    val state = rememberTimePickerState(
        initialHour = initialMinute / 60,
        initialMinute = initialMinute % 60,
        is24Hour = true,
    )
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, bottom = 8.dp),
                )
                TimePicker(state = state)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) { Text("キャンセル") }
                    TextButton(onClick = { onConfirm(state.hour * 60 + state.minute) }) { Text("OK") }
                }
            }
        }
    }
}

private const val MILLIS_PER_DAY = 86_400_000L
