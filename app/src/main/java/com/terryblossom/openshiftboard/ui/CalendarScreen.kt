@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.terryblossom.openshiftboard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.terryblossom.openshiftboard.data.ShiftWithWorkplace
import com.terryblossom.openshiftboard.data.WorkplaceEntity
import com.terryblossom.openshiftboard.domain.SalaryCalculator
import com.terryblossom.openshiftboard.domain.ShiftTime
import com.terryblossom.openshiftboard.ui.components.ColorDot
import java.time.LocalDate
import java.time.YearMonth

data class ShiftEditorTarget(
    val dateEpochDay: Long,
    val initial: ShiftWithWorkplace?,
)

@Composable
fun CalendarScreen(
    viewModel: ShiftBoardViewModel,
    onOpenWorkplaces: () -> Unit,
) {
    val month by viewModel.calendarMonth.collectAsStateWithLifecycle()
    val shifts by viewModel.calendarShifts.collectAsStateWithLifecycle()
    val workplaces by viewModel.workplaces.collectAsStateWithLifecycle()
    val today = remember { LocalDate.now() }

    val shiftsByDate = remember(shifts) {
        shifts.groupBy { LocalDate.ofEpochDay(it.shift.dateEpochDay) }
    }
    val workplacesById = remember(workplaces) { workplaces.associateBy { it.id } }
    val summary = remember(shifts, workplaces) {
        SalaryCalculator.summarize(shifts.map { it.shift }, workplaces.associateBy { it.id })
    }

    var editorTarget by remember { mutableStateOf<ShiftEditorTarget?>(null) }
    var dayPickerDate by remember { mutableStateOf<LocalDate?>(null) }
    var showWorkplaceEditor by remember { mutableStateOf(false) }
    var pendingDateAfterWorkplace by remember { mutableStateOf<LocalDate?>(null) }

    fun openForDate(date: LocalDate, dayShifts: List<ShiftWithWorkplace>) {
        if (workplaces.isEmpty()) {
            pendingDateAfterWorkplace = date
            showWorkplaceEditor = true
        } else {
            when {
                dayShifts.isEmpty() -> editorTarget = ShiftEditorTarget(date.toEpochDay(), null)
                dayShifts.size == 1 -> editorTarget = ShiftEditorTarget(date.toEpochDay(), dayShifts.first())
                else -> dayPickerDate = date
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

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "OpenShiftBoard",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = formatMonth(month),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                IconButton(onClick = { viewModel.previousCalendarMonth() }) {
                    Icon(Icons.Filled.ChevronLeft, contentDescription = "前の月")
                }
                TextButton(onClick = { viewModel.goToCurrentCalendarMonth() }) {
                    Text("今月")
                }
                IconButton(onClick = { viewModel.nextCalendarMonth() }) {
                    Icon(Icons.Filled.ChevronRight, contentDescription = "次の月")
                }
            }

            Spacer(Modifier.height(8.dp))

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("今月の合計", style = MaterialTheme.typography.labelMedium)
                        Text(
                            text = "${formatDuration(summary.totalWorkMinutes)} ・ ${summary.shiftCount}シフト",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("概算", style = MaterialTheme.typography.labelSmall)
                        Text(
                            text = formatYen(summary.estimatedTotal),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(Modifier.fillMaxWidth()) {
                listOf("日", "月", "火", "水", "木", "金", "土").forEachIndexed { index, label ->
                    Text(
                        text = label,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelMedium,
                        color = weekdayColor(index),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            val firstDay = month.atDay(1)
            val offset = firstDay.dayOfWeek.value % 7
            val daysInMonth = month.lengthOfMonth()
            val rowCount = (offset + daysInMonth + 6) / 7

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (row in 0 until rowCount) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (column in 0..6) {
                            val cellIndex = row * 7 + column
                            val dayNumber = cellIndex - offset + 1
                            if (dayNumber in 1..daysInMonth) {
                                val date = month.atDay(dayNumber)
                                val dayShifts = shiftsByDate[date].orEmpty()
                                DayCell(
                                    date = date,
                                    isToday = date == today,
                                    weekdayColumn = column,
                                    shifts = dayShifts,
                                    modifier = Modifier.weight(1f),
                                    onClick = { openForDate(date, dayShifts) },
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            if (workplaces.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    workplaces.forEach { workplace ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ColorDot(Color(workplace.colorArgb), 8.dp)
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = workplace.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                TextButton(onClick = onOpenWorkplaces) {
                    Text("職場を登録してはじめる")
                }
            }

            Spacer(Modifier.height(88.dp))
        }

        FloatingActionButton(
            onClick = {
                val date = if (month == YearMonth.from(today)) today else month.atDay(1)
                openForDate(date, shiftsByDate[date].orEmpty())
            },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        ) {
            Icon(Icons.Filled.Add, contentDescription = "シフトを追加")
        }
    }

    dayPickerDate?.let { date ->
        DayShiftsDialog(
            date = date,
            shifts = shiftsByDate[date].orEmpty(),
            onDismiss = { dayPickerDate = null },
            onEdit = { item ->
                dayPickerDate = null
                editorTarget = ShiftEditorTarget(date.toEpochDay(), item)
            },
            onAdd = {
                dayPickerDate = null
                editorTarget = ShiftEditorTarget(date.toEpochDay(), null)
            },
        )
    }

    editorTarget?.let { target ->
        key(target.initial?.shift?.id, target.dateEpochDay) {
            ShiftEditorSheet(
                initial = target.initial,
                initialDateEpochDay = target.dateEpochDay,
                workplaces = workplaces,
                onDismiss = { editorTarget = null },
                onSave = { shift ->
                    if (target.initial == null) viewModel.addShift(shift) else viewModel.updateShift(shift)
                    editorTarget = null
                },
                onDelete = { item ->
                    viewModel.deleteShift(item)
                    editorTarget = null
                },
            )
        }
    }

    if (showWorkplaceEditor) {
        WorkplaceEditorSheet(
            initial = null,
            onDismiss = {
                showWorkplaceEditor = false
                pendingDateAfterWorkplace = null
            },
            onSave = { workplace ->
                viewModel.addWorkplace(workplace)
                showWorkplaceEditor = false
                val date = pendingDateAfterWorkplace
                pendingDateAfterWorkplace = null
                if (date != null) {
                    editorTarget = ShiftEditorTarget(date.toEpochDay(), null)
                }
            },
        )
    }
}

@Composable
private fun weekdayColor(column: Int): Color = when (column) {
    0 -> Color(0xFFD32F2F)
    6 -> Color(0xFF1565C0)
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun DayCell(
    date: LocalDate,
    isToday: Boolean,
    weekdayColumn: Int,
    shifts: List<ShiftWithWorkplace>,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val sorted = remember(shifts) { shifts.sortedBy { it.shift.startMinute } }

    Surface(
        onClick = onClick,
        modifier = modifier.aspectRatio(0.72f),
        shape = RoundedCornerShape(10.dp),
        color = if (isToday) colors.primaryContainer.copy(alpha = 0.6f) else colors.surface,
        border = BorderStroke(
            width = if (isToday) 1.5.dp else 1.dp,
            color = if (isToday) colors.primary else colors.outlineVariant,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .then(
                        if (isToday) Modifier.clip(CircleShape).background(colors.primary) else Modifier,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = date.dayOfMonth.toString(),
                    fontSize = 11.sp,
                    lineHeight = 11.sp,
                    fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                    color = if (isToday) colors.onPrimary else weekdayColor(weekdayColumn),
                )
            }
            Spacer(Modifier.height(2.dp))
            sorted.take(2).forEach { item ->
                val badgeColor = Color(item.workplace.colorArgb)
                val textColor = if (badgeColor.luminance() > 0.55f) Color(0xFF17202B) else Color.White
                Box(
                    modifier = Modifier
                        .padding(vertical = 1.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(badgeColor)
                        .padding(horizontal = 2.dp, vertical = 1.5.dp),
                ) {
                    Text(
                        text = ShiftTime.compactRange(item.shift.startMinute, item.shift.endMinute),
                        color = textColor,
                        fontSize = 8.sp,
                        lineHeight = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
            if (sorted.size > 2) {
                Text(
                    text = "+${sorted.size - 2}",
                    fontSize = 8.sp,
                    lineHeight = 9.sp,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DayShiftsDialog(
    date: LocalDate,
    shifts: List<ShiftWithWorkplace>,
    onDismiss: () -> Unit,
    onEdit: (ShiftWithWorkplace) -> Unit,
    onAdd: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(formatDateLong(date)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                shifts.sortedBy { it.shift.startMinute }.forEach { item ->
                    OutlinedCard(
                        onClick = { onEdit(item) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ColorDot(Color(item.workplace.colorArgb), 10.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = item.workplace.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Text(
                                    text = "${ShiftTime.formatRange(item.shift.startMinute, item.shift.endMinute)} ・ 休憩${item.shift.breakMinutes}分",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (item.shift.notes.isNotBlank()) {
                                    Text(
                                        text = item.shift.notes,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = "編集",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onAdd) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("この日に追加")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("閉じる") }
        },
    )
}
