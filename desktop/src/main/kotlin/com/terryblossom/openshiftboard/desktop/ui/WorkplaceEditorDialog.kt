package com.terryblossom.openshiftboard.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.terryblossom.openshiftboard.data.Palette
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import com.terryblossom.openshiftboard.ui.closeDayLabel

@Composable
fun WorkplaceEditorDialog(
    initial: WorkplaceRecord?,
    onDismiss: () -> Unit,
    onSave: (WorkplaceRecord) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var colorArgb by remember { mutableStateOf(initial?.colorArgb ?: Palette.placeColors.first()) }
    var hourlyText by remember { mutableStateOf((initial?.baseHourlyRate ?: 1200).toString()) }
    var nightText by remember { mutableStateOf((initial?.nightPremiumPercent ?: 25).toString()) }
    var transportText by remember { mutableStateOf((initial?.transportAllowance ?: 0).toString()) }
    var closeDay by remember { mutableStateOf(initial?.payPeriodCloseDay ?: 31) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    ModalOverlay(
        title = if (initial == null) "職場を追加" else "職場を編集",
        onDismiss = onDismiss,
        maxWidth = 560.dp,
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("職場名") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("workplace_name"),
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "カラー",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Palette.placeColors.chunked(6).forEach { rowColors ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    rowColors.forEach { color ->
                        val isSelected = color == colorArgb
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color(color))
                                .then(
                                    if (isSelected) {
                                        Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                    } else {
                                        Modifier
                                    },
                                )
                                .clickable { colorArgb = color },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                val checkColor = if (Color(color).luminance() > 0.55f) {
                                    Color(0xFF17202B)
                                } else {
                                    Color.White
                                }
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "選択中",
                                    tint = checkColor,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = hourlyText,
                onValueChange = { newValue ->
                    if (newValue.length <= 9 && newValue.all { it.isDigit() }) hourlyText = newValue
                },
                label = { Text("時給（円）") },
                singleLine = true,
                modifier = Modifier.weight(1f).testTag("workplace_hourly"),
            )
            OutlinedTextField(
                value = nightText,
                onValueChange = { newValue ->
                    if (newValue.length <= 3 && newValue.all { it.isDigit() }) nightText = newValue
                },
                label = { Text("深夜割増（%）") },
                singleLine = true,
                modifier = Modifier.weight(1f).testTag("workplace_night"),
            )
        }

        OutlinedTextField(
            value = transportText,
            onValueChange = { newValue ->
                if (newValue.length <= 9 && newValue.all { it.isDigit() }) transportText = newValue
            },
            label = { Text("交通費（円 / 1シフト）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("workplace_transport"),
        )

        SelectorDropdown(
            label = "給与締め日",
            selectedText = closeDayLabel(closeDay),
            options = (1..31).toList(),
            optionText = { closeDayLabel(it) },
            onSelected = { closeDay = it },
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = "時給・深夜割増率・交通費は給与の概算計算に使われます。締め日は職場情報として保存されます。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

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
                val hourly = hourlyText.trim().toIntOrNull()
                val night = nightText.trim().toIntOrNull()
                val transport = transportText.trim().toIntOrNull()
                when {
                    name.isBlank() -> errorMessage = "職場名を入力してください"
                    hourly == null || hourly < 0 -> errorMessage = "時給は0以上の整数で入力してください"
                    night == null || night !in 0..100 -> errorMessage = "深夜割増は0〜100の整数で入力してください"
                    transport == null || transport < 0 -> errorMessage = "交通費は0以上の整数で入力してください"
                    else -> {
                        errorMessage = null
                        onSave(
                            WorkplaceRecord(
                                id = initial?.id ?: 0L,
                                name = name.trim(),
                                colorArgb = colorArgb,
                                baseHourlyRate = hourly,
                                nightPremiumPercent = night,
                                transportAllowance = transport,
                                payPeriodCloseDay = closeDay,
                                sortOrder = initial?.sortOrder ?: 0,
                            ),
                        )
                    }
                }
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("workplace_save"),
        ) {
            Text("保存する", fontWeight = FontWeight.Bold)
        }
    }
}
