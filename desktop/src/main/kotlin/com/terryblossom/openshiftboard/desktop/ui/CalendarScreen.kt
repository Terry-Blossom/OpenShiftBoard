package com.terryblossom.openshiftboard.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import com.terryblossom.openshiftboard.domain.SalaryCalculator
import com.terryblossom.openshiftboard.domain.ShiftTime
import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import com.terryblossom.openshiftboard.ui.formatDateLong
import com.terryblossom.openshiftboard.ui.formatDuration
import com.terryblossom.openshiftboard.ui.formatMonth
import com.terryblossom.openshiftboard.ui.formatYen
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth

data class ShiftEditorTarget(
    val dateEpochDay: Long,
    val initial: ShiftRecord?,
)

private data class DayShift(
    val shift: ShiftRecord,
    val workplace: WorkplaceRecord?,
)

@Composable
fun CalendarScreen(
    repository: DesktopRepository,
    onOpenWorkplaces: () -> Unit,
) {
    val data by repository.data.collectAsState()
    val saveError by repository.saveError.collectAsState()
    val scope = rememberCoroutineScope()
    val today = LocalDate.now()
    var month by remember { mutableStateOf(YearMonth.now()) }

    val shiftsByDate = remember(data.shifts) {
        data.shifts.groupBy { LocalDate.ofEpochDay(it.dateEpochDay) }
    }
    val workplacesById = remember(data.workplaces) { data.workplaces.associateBy { it.id } }
    val monthShifts = remember(data.shifts, month) {
        val start = month.atDay(1).toEpochDay()
        val end = month.plusMonths(1).atDay(1).toEpochDay()
        data.shifts.filter { it.dateEpochDay >= start && it.dateEpochDay < end }
    }
    val summary = remember(monthShifts, data.workplaces) {
        SalaryCalculator.summarize(monthShifts, workplacesById)
    }

    var editorTarget by remember { mutableStateOf<ShiftEditorTarget?>(null) }
    var dayPickerDate by remember { mutableStateOf<LocalDate?>(null) }
    var showWorkplaceEditor by remember { mutableStateOf(false) }
    var pendingDateAfterWorkplace by remember { mutableStateOf<LocalDate?>(null) }

    fun openForDate(date: LocalDate, dayShifts: List<ShiftRecord>) {
        if (data.workplaces.isEmpty()) {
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
                .padding(horizontal = 24.dp),
        ) {
            Spacer(Modifier.height(16.dp))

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
                IconButton(onClick = { month = month.minusMonths(1) }) {
                    Icon(Icons.Filled.ChevronLeft, contentDescription = "前の月")
                }
                TextButton(onClick = { month = YearMonth.now() }) {
                    Text("今月")
                }
                IconButton(onClick = { month = month.plusMonths(1) }) {
                    Icon(Icons.Filled.ChevronRight, contentDescription = "次の月")
                }
                Spacer(Modifier.width(12.dp))
                Button(
                    onClick = {
                        val date = if (month == YearMonth.from(today)) today else month.atDay(1)
                        openForDate(date, shiftsByDate[date].orEmpty())
                    },
                    modifier = Modifier.testTag("add_shift"),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("シフトを追加")
                }
            }

            Spacer(Modifier.height(10.dp))

            if (saveError != null) {
                Text(
                    text = saveError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(8.dp))
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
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

            val offset = month.atDay(1).dayOfWeek.value % 7
            val daysInMonth = month.lengthOfMonth()
            val rowCount = (offset + daysInMonth + 6) / 7

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (row in 0 until rowCount) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                                    shifts = dayShifts.map { DayShift(it, workplacesById[it.workplaceId]) },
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

            if (data.workplaces.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    data.workplaces.forEach { workplace ->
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

            Spacer(Modifier.height(24.dp))
        }

        dayPickerDate?.let { date ->
            DayShiftsDialog(
                date = date,
                shifts = shiftsByDate[date].orEmpty(),
                workplacesById = workplacesById,
                onDismiss = { dayPickerDate = null },
                onEdit = { shift ->
                    dayPickerDate = null
                    editorTarget = ShiftEditorTarget(date.toEpochDay(), shift)
                },
                onAdd = {
                    dayPickerDate = null
                    editorTarget = ShiftEditorTarget(date.toEpochDay(), null)
                },
            )
        }

        editorTarget?.let { target ->
            key(target.initial?.id, target.dateEpochDay) {
                ShiftEditorDialog(
                    initial = target.initial,
                    initialDateEpochDay = target.dateEpochDay,
                    workplaces = data.workplaces,
                    onDismiss = { editorTarget = null },
                    onSave = { shift ->
                        scope.launch {
                            runCatching {
                                if (target.initial == null) repository.addShift(shift) else repository.updateShift(shift)
                            }
                        }
                        editorTarget = null
                    },
                    onDelete = { shift ->
                        scope.launch { runCatching { repository.deleteShift(shift.id) } }
                        editorTarget = null
                    },
                )
            }
        }

        if (showWorkplaceEditor) {
            WorkplaceEditorDialog(
                initial = null,
                onDismiss = {
                    showWorkplaceEditor = false
                    pendingDateAfterWorkplace = null
                },
                onSave = { workplace ->
                    scope.launch { runCatching { repository.addWorkplace(workplace) } }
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
    shifts: List<DayShift>,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val sorted = remember(shifts) { shifts.sortedBy { it.shift.startMinute } }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isToday) colors.primaryContainer.copy(alpha = 0.6f) else colors.surface,
        border = BorderStroke(
            width = if (isToday) 1.5.dp else 1.dp,
            color = if (isToday) colors.primary else colors.outlineVariant,
        ),
        modifier = modifier
            .height(100.dp)
            .testTag("day_$date")
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (isToday) colors.primary else Color.Transparent),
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
            Spacer(Modifier.height(3.dp))
            sorted.take(2).forEach { item ->
                val badgeColor = item.workplace?.let { Color(it.colorArgb) } ?: Color(0xFF64748B)
                val textColor = if (badgeColor.luminance() > 0.55f) Color(0xFF17202B) else Color.White
                Box(
                    modifier = Modifier
                        .padding(vertical = 1.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(badgeColor)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = (item.workplace?.name?.let { "$it " } ?: "") +
                            ShiftTime.compactRange(item.shift.startMinute, item.shift.endMinute),
                        color = textColor,
                        fontSize = 9.5.sp,
                        lineHeight = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (sorted.size > 2) {
                Text(
                    text = "+${sorted.size - 2}",
                    fontSize = 9.sp,
                    lineHeight = 10.sp,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DayShiftsDialog(
    date: LocalDate,
    shifts: List<ShiftRecord>,
    workplacesById: Map<Long, WorkplaceRecord>,
    onDismiss: () -> Unit,
    onEdit: (ShiftRecord) -> Unit,
    onAdd: () -> Unit,
) {
    ModalOverlay(
        title = formatDateLong(date),
        onDismiss = onDismiss,
        maxWidth = 480.dp,
    ) {
        shifts.sortedBy { it.startMinute }.forEach { shift ->
            val workplace = workplacesById[shift.workplaceId]
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onEdit(shift) },
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ColorDot(Color(workplace?.colorArgb ?: 0xFF64748B.toInt()), 10.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = workplace?.name ?: "不明な職場",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Text(
                            text = "${ShiftTime.formatRange(shift.startMinute, shift.endMinute)} ・ 休憩${shift.breakMinutes}分",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (shift.notes.isNotBlank()) {
                            Text(
                                text = shift.notes,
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
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onAdd) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("この日に追加")
            }
        }
    }
}
