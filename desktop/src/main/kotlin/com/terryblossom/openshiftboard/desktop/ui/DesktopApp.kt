package com.terryblossom.openshiftboard.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Store
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.terryblossom.openshiftboard.desktop.calendar.CalendarSyncService
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository

private enum class DesktopTab(val label: String, val icon: ImageVector) {
    CALENDAR("カレンダー", Icons.Filled.CalendarMonth),
    SALARY("給与", Icons.Filled.Payments),
    WORKPLACES("職場", Icons.Filled.Store),
    SETTINGS("設定", Icons.Filled.Settings),
}

@Composable
fun DesktopApp(
    repository: DesktopRepository,
    calendarService: CalendarSyncService? = null,
) {
    val service = remember(repository, calendarService) {
        calendarService ?: CalendarSyncService.createDefault(repository)
    }
    val calendarSettings by service.settings.collectAsState()

    // 起動時 1 回・定期の自動反映。既定はオフで、無効のあいだはスケジューラ自体を開始しない（通信ゼロ）。
    LaunchedEffect(
        service,
        calendarSettings.enabled,
        calendarSettings.autoSyncOnStartup,
        calendarSettings.autoSyncIntervalMinutes,
    ) {
        service.startScheduler()
    }
    // シフト・職場の保存（commit）直後にカレンダーへのデバウンス自動同期を予約する。
    // 画面を離れるときはフックを外してからサービスを止める。
    DisposableEffect(repository, service) {
        repository.onLocalChange = { service.scheduleSyncAfterChange() }
        onDispose {
            repository.onLocalChange = null
            service.stop()
        }
    }

    var tab by remember { mutableStateOf(DesktopTab.CALENDAR) }

    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        NavigationRail(
            modifier = Modifier.width(96.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            header = {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(top = 8.dp, bottom = 8.dp),
                ) {
                    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.CalendarMonth, contentDescription = null)
                    }
                }
            },
        ) {
            DesktopTab.entries.forEach { item ->
                NavigationRailItem(
                    selected = tab == item,
                    onClick = { tab = item },
                    icon = { Icon(item.icon, contentDescription = item.label) },
                    label = { Text(item.label) },
                )
            }
        }
        Box(
            Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
        Box(Modifier.weight(1f).fillMaxHeight()) {
            when (tab) {
                DesktopTab.CALENDAR -> CalendarScreen(
                    repository = repository,
                    onOpenWorkplaces = { tab = DesktopTab.WORKPLACES },
                )

                DesktopTab.SALARY -> SalaryScreen(repository = repository)
                DesktopTab.WORKPLACES -> WorkplacesScreen(repository = repository)
                DesktopTab.SETTINGS -> SettingsScreen(
                    repository = repository,
                    calendarService = service,
                    onOpenWorkplaces = { tab = DesktopTab.WORKPLACES },
                )
            }
        }
    }
}
