@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.terryblossom.openshiftboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.terryblossom.openshiftboard.data.Palette
import com.terryblossom.openshiftboard.data.WorkplaceEntity
import com.terryblossom.openshiftboard.ui.components.SelectorDropdown

@Composable
fun WorkplaceEditorSheet(
    initial: WorkplaceEntity?,
    onDismiss: () -> Unit,
    onSave: (WorkplaceEntity) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var name by remember { mutableStateOf(initial?.name ?: "") }
    var colorArgb by remember { mutableStateOf(initial?.colorArgb ?: Palette.placeColors.first()) }
    var hourlyText by remember { mutableStateOf((initial?.baseHourlyRate ?: 1200).toString()) }
    var nightText by remember { mutableStateOf((initial?.nightPremiumPercent ?: 25).toString()) }
    var transportText by remember { mutableStateOf((initial?.transportAllowance ?: 0).toString()) }
    var closeDay by remember { mutableStateOf(initial?.payPeriodCloseDay ?: 31) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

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
                    text = if (initial == null) "職場を追加" else "職場を編集",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "閉じる")
                }
            }

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("職場名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "カラー",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Palette.placeColors.forEach { color ->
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
                                val checkColor = if (Color(color).luminance() > 0.55f) Color(0xFF17202B) else Color.White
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = nightText,
                    onValueChange = { newValue ->
                        if (newValue.length <= 3 && newValue.all { it.isDigit() }) nightText = newValue
                    },
                    label = { Text("深夜割増（%）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }

            OutlinedTextField(
                value = transportText,
                onValueChange = { newValue ->
                    if (newValue.length <= 9 && newValue.all { it.isDigit() }) transportText = newValue
                },
                label = { Text("交通費（円 / 1シフト）") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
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
                                WorkplaceEntity(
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
                    .height(52.dp),
            ) {
                Text("保存する", fontWeight = FontWeight.Bold)
            }
        }
    }
}
