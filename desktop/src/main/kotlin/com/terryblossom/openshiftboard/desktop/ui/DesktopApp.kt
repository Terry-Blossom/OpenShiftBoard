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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private enum class DesktopTab(val label: String, val icon: ImageVector) {
    CALENDAR("カレンダー", Icons.Filled.CalendarMonth),
    SALARY("給与", Icons.Filled.Payments),
    WORKPLACES("職場", Icons.Filled.Store),
    SETTINGS("設定", Icons.Filled.Settings),
}

@Composable
fun DesktopApp(repository: DesktopRepository) {
    ObserveDataFile(repository)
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
                    onOpenWorkplaces = { tab = DesktopTab.WORKPLACES },
                )
            }
        }
    }
}

/**
 * 外部プロセス（MCP サーバーなど）が data.json を更新したら UI に反映する。
 * WatchService はデーモンスレッドで待機し、コンポジション終了時に閉じてスレッドを止める。
 * （Compose のテストクロックやフレームには一切依存しない。）
 */
@Composable
private fun ObserveDataFile(repository: DesktopRepository) {
    DisposableEffect(repository) {
        val stop = AtomicBoolean(false)
        val serviceRef = AtomicReference<WatchService?>()
        val thread = Thread(
            { watchDataFile(repository, stop, serviceRef) },
            "openshiftboard-data-watch",
        ).apply { isDaemon = true }
        thread.start()
        onDispose {
            stop.set(true)
            runCatching { serviceRef.get()?.close() }
            thread.interrupt()
        }
    }
}

private const val WATCH_POLL_MILLIS = 500L
private const val WATCH_RETRY_MILLIS = 500L

private fun watchDataFile(
    repository: DesktopRepository,
    stop: AtomicBoolean,
    serviceRef: AtomicReference<WatchService?>,
) {
    val dataFile = repository.dataFilePath.toAbsolutePath().normalize()
    val fileName = dataFile.fileName?.toString() ?: return
    val parent = dataFile.parent ?: return
    var service: WatchService? = null
    var registered = false
    try {
        // 起動直後に外部変更があっていれば取り込む。
        runCatching { repository.syncFromDisk() }
        while (!stop.get()) {
            if (!registered) {
                if (!Files.isDirectory(parent)) {
                    // データフォルダは初回保存まで存在しないことがある。現れるまで待つ。
                    try {
                        Thread.sleep(WATCH_RETRY_MILLIS)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }
                val created = FileSystems.getDefault().newWatchService()
                try {
                    parent.register(
                        created,
                        StandardWatchEventKinds.ENTRY_CREATE,
                        StandardWatchEventKinds.ENTRY_MODIFY,
                        StandardWatchEventKinds.ENTRY_DELETE,
                    )
                } catch (_: Exception) {
                    runCatching { created.close() }
                    if (stop.get()) break
                    try {
                        Thread.sleep(WATCH_RETRY_MILLIS)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }
                service = created
                serviceRef.set(created)
                registered = true
            }
            val key = try {
                service!!.poll(WATCH_POLL_MILLIS, TimeUnit.MILLISECONDS)
            } catch (_: ClosedWatchServiceException) {
                break
            } catch (_: InterruptedException) {
                break
            }
            if (key == null) continue
            var relevant = false
            for (event in key.pollEvents()) {
                if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                    relevant = true
                    continue
                }
                val changed = event.context() as? Path ?: continue
                if (changed.fileName.toString().equals(fileName, ignoreCase = true)) relevant = true
            }
            val valid = key.reset()
            if (relevant && !stop.get()) {
                runCatching { repository.syncFromDisk() }
            }
            if (!valid) {
                runCatching { service?.close() }
                service = null
                serviceRef.set(null)
                registered = false
            }
        }
    } catch (_: ClosedWatchServiceException) {
        // onDispose で閉じられた。
    } finally {
        runCatching { service?.close() }
        serviceRef.set(null)
    }
}
