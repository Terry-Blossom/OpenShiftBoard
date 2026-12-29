package com.terryblossom.openshiftboard.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import com.terryblossom.openshiftboard.domain.SalaryCalculator
import com.terryblossom.openshiftboard.ui.closeDayLabel
import com.terryblossom.openshiftboard.ui.formatDuration
import com.terryblossom.openshiftboard.ui.formatMonth
import com.terryblossom.openshiftboard.ui.formatYen
import java.time.YearMonth

@Composable
fun SalaryScreen(repository: DesktopRepository) {
    val data by repository.data.collectAsState()
    var month by remember { mutableStateOf(YearMonth.now()) }
    var filter by remember { mutableStateOf<Long?>(null) }

    val effectiveFilter = filter?.takeIf { id -> data.workplaces.any { it.id == id } }
    val workplacesById = remember(data.workplaces) { data.workplaces.associateBy { it.id } }
    val monthShifts = remember(data.shifts, month) {
        val start = month.atDay(1).toEpochDay()
        val end = month.plusMonths(1).atDay(1).toEpochDay()
        data.shifts.filter { it.dateEpochDay >= start && it.dateEpochDay < end }
    }
    val filteredShifts = remember(monthShifts, effectiveFilter) {
        monthShifts.filter { effectiveFilter == null || it.workplaceId == effectiveFilter }
    }
    val summary = remember(filteredShifts, data.workplaces) {
        SalaryCalculator.summarize(filteredShifts, workplacesById)
    }
    val selectedWorkplaces = if (effectiveFilter == null) {
        data.workplaces
    } else {
        data.workplaces.filter { it.id == effectiveFilter }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "給与・統計",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { month = month.minusMonths(1) }) {
                Icon(Icons.Filled.ChevronLeft, contentDescription = "前の月")
            }
            Text(
                text = formatMonth(month),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            IconButton(onClick = { month = month.plusMonths(1) }) {
                Icon(Icons.Filled.ChevronRight, contentDescription = "次の月")
            }
            TextButton(onClick = { month = YearMonth.now() }) { Text("今月") }
        }
        Spacer(Modifier.height(4.dp))

        if (data.workplaces.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = effectiveFilter == null,
                    onClick = { filter = null },
                    label = { Text("すべて") },
                )
                data.workplaces.forEach { workplace ->
                    FilterChip(
                        selected = effectiveFilter == workplace.id,
                        onClick = { filter = workplace.id },
                        label = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ColorDot(Color(workplace.colorArgb), 8.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(workplace.name)
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(20.dp)) {
                Text(
                    text = "概算合計（${formatMonth(month)}）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = formatYen(summary.estimatedTotal),
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "${summary.workDays}日勤務 ・ ${formatDuration(summary.totalWorkMinutes)} ・ ${summary.shiftCount}シフト",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f),
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "内訳",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                BreakdownRow(label = "合計実働時間", value = formatDuration(summary.totalWorkMinutes))
                BreakdownRow(label = "うち深夜時間（22:00〜翌5:00）", value = formatDuration(summary.totalNightMinutes))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                BreakdownRow(label = "基本給", value = formatYen(summary.basePay))
                BreakdownRow(label = "深夜割増", value = formatYen(summary.nightAllowance))
                BreakdownRow(label = "交通費", value = formatYen(summary.transport))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                BreakdownRow(label = "概算合計", value = formatYen(summary.estimatedTotal), highlight = true)
                Text(
                    text = "勤務日数 ${summary.workDays}日 / シフト ${summary.shiftCount}件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        if (summary.byWorkplace.isNotEmpty()) {
            Text(
                text = "職場別",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                summary.byWorkplace.forEach { item ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ColorDot(Color(item.colorArgb), 12.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = item.workplaceName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                val nightText = if (item.nightMinutes > 0) {
                                    " ・ 深夜 ${formatDuration(item.nightMinutes)}"
                                } else {
                                    ""
                                }
                                Text(
                                    text = "${item.shiftCount}シフト ・ ${formatDuration(item.workMinutes)}$nightText",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = formatYen(item.total),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        } else {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                EmptyState(
                    icon = Icons.Filled.Payments,
                    title = "この月のシフトはありません",
                    message = "カレンダーからシフトを追加すると、ここに給与の概算と統計が表示されます。",
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        if (selectedWorkplaces.isNotEmpty()) {
            val closeDays = selectedWorkplaces.joinToString(" / ") {
                "${it.name}: ${closeDayLabel(it.payPeriodCloseDay)}"
            }
            Text(
                text = "締め日（参考）: $closeDays",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = "給与は暦月（1日〜月末）で集計した概算です。実際の支給額は勤務先の規定により異なります。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun BreakdownRow(
    label: String,
    value: String,
    highlight: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = if (highlight) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
            color = if (highlight) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontWeight = if (highlight) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = if (highlight) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
