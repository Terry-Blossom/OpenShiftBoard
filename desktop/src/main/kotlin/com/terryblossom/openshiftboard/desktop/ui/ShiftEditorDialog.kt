package com.terryblossom.openshiftboard.desktop.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.terryblossom.openshiftboard.domain.SalaryCalculator
import com.terryblossom.openshiftboard.domain.ShiftTime
import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import com.terryblossom.openshiftboard.ui.formatDateLong
import com.terryblossom.openshiftboard.ui.formatDuration
import com.terryblossom.openshiftboard.ui.formatYen
import java.time.LocalDate

@Composable
fun ShiftEditorDialog(
    initial: ShiftRecord?,
    initialDateEpochDay: Long,
    workplaces: List<WorkplaceRecord>,
    onDismiss: () -> Unit,
    onSave: (ShiftRecord) -> Unit,
    onDelete: (ShiftRecord) -> Unit,
) {
    var workplaceId by remember { mutableStateOf<Long?>(initial?.workplaceId ?: workplaces.firstOrNull()?.id) }
    var dateText by remember {
        mutableStateOf(LocalDate.ofEpochDay(initial?.dateEpochDay ?: initialDateEpochDay).toString())
    }
    var startText by remember { mutableStateOf(ShiftTime.formatClockPadded(initial?.startMinute ?: (9 * 60))) }
    var endText by remember { mutableStateOf(ShiftTime.formatClockPadded(initial?.endMinute ?: (17 * 60))) }
    var breakText by remember { mutableStateOf((initial?.breakMinutes ?: 60).toString()) }
    var notes by remember { mutableStateOf(initial?.notes ?: "") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val selectedWorkplace = workplaces.firstOrNull { it.id == workplaceId }
    val date = runCatching { LocalDate.parse(dateText.trim()) }.getOrNull()
    val startMinute = ShiftTime.parseClock(startText)
    val endMinute = ShiftTime.parseClock(endText)
    val parsedBreak = if (breakText.isBlank()) 0 else breakText.trim().toIntOrNull()
    val span = if (startMinute != null && endMinute != null) {
        ShiftTime.spanMinutes(startMinute, endMinute)
    } else {
        null
    }
    val overnight = startMinute != null && endMinute != null && endMinute < startMinute
    val previewPay = if (
        selectedWorkplace != null &&
        startMinute != null && endMinute != null && startMinute != endMinute &&
        parsedBreak != null && parsedBreak >= 0 && span != null && parsedBreak < span
    ) {
        SalaryCalculator.calculateShift(
            ShiftRecord(
                workplaceId = selectedWorkplace.id,
                dateEpochDay = date?.toEpochDay() ?: 0L,
                startMinute = startMinute,
                endMinute = endMinute,
                breakMinutes = parsedBreak,
            ),
            selectedWorkplace,
        )
    } else {
        null
    }

    Box(Modifier.fillMaxSize()) {
        ModalOverlay(
            title = if (initial == null) "シフトを追加" else "シフトを編集",
            onDismiss = onDismiss,
            maxWidth = 600.dp,
        ) {
            if (workplaces.isEmpty()) {
                Text(
                    text = "職場が登録されていません。先に職場管理から職場を追加してください。",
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

            Row(verticalAlignment = Alignment.Top) {
                OutlinedTextField(
                    value = dateText,
                    onValueChange = { dateText = it },
                    label = { Text("日付（yyyy-MM-dd）") },
                    singleLine = true,
                    isError = date == null,
                    supportingText = {
                        Text(
                            if (date != null) formatDateLong(date) else "yyyy-MM-dd 形式で入力してください",
                        )
                    },
                    modifier = Modifier.weight(1f).testTag("shift_date"),
                )
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = { dateText = LocalDate.now().toString() },
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Text("今日")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it },
                    label = { Text("開始（HH:mm）") },
                    singleLine = true,
                    isError = startMinute == null,
                    modifier = Modifier.weight(1f).testTag("shift_start"),
                )
                OutlinedTextField(
                    value = endText,
                    onValueChange = { endText = it },
                    label = { Text("終了（HH:mm）") },
                    singleLine = true,
                    isError = endMinute == null,
                    supportingText = {
                        if (overnight) {
                            Text("翌日扱い: ${ShiftTime.formatClockPadded(endMinute)}")
                        } else {
                            Text("翌日跨ぎ可", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    modifier = Modifier.weight(1f).testTag("shift_end"),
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
                    modifier = Modifier.weight(1f).testTag("shift_break"),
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
                            text = if (previewPay != null) formatDuration(previewPay.workMinutes) else "--",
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
                modifier = Modifier.fillMaxWidth().testTag("shift_notes"),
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
                    val wp = selectedWorkplace
                    val d = date
                    val s = startMinute
                    val e = endMinute
                    val b = if (breakText.isBlank()) 0 else breakText.trim().toIntOrNull()
                    val currentSpan = if (s != null && e != null) ShiftTime.spanMinutes(s, e) else null
                    when {
                        wp == null -> errorMessage = "職場を選択してください"
                        d == null -> errorMessage = "日付は yyyy-MM-dd 形式で正しく入力してください"
                        s == null -> errorMessage = "開始時刻は HH:mm 形式で入力してください"
                        e == null -> errorMessage = "終了時刻は HH:mm 形式で入力してください"
                        s == e -> errorMessage = "開始時刻と終了時刻が同じです"
                        b == null || b < 0 -> errorMessage = "休憩時間は0以上の整数で入力してください"
                        currentSpan == null || b >= currentSpan ->
                            errorMessage = "休憩時間は勤務時間（${formatDuration(currentSpan ?: 0)}）より短くしてください"

                        else -> {
                            errorMessage = null
                            onSave(
                                ShiftRecord(
                                    id = initial?.id ?: 0L,
                                    workplaceId = wp.id,
                                    dateEpochDay = d.toEpochDay(),
                                    startMinute = s,
                                    endMinute = e,
                                    breakMinutes = b,
                                    notes = notes.trim(),
                                ),
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("shift_save"),
            ) {
                Text("保存する", fontWeight = FontWeight.Bold)
            }

            if (initial != null) {
                TextButton(
                    onClick = { showDeleteConfirm = true },
                    modifier = Modifier.fillMaxWidth().testTag("shift_delete"),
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

        if (showDeleteConfirm && initial != null) {
            ConfirmDialog(
                title = "シフトを削除しますか？",
                message = "${formatDateLong(LocalDate.ofEpochDay(initial.dateEpochDay))} のシフトを削除します。この操作は元に戻せません。",
                onConfirm = {
                    showDeleteConfirm = false
                    onDelete(initial)
                },
                onDismiss = { showDeleteConfirm = false },
            )
        }
    }
}
