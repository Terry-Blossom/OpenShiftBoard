package com.terryblossom.openshiftboard.desktop

import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.terryblossom.openshiftboard.desktop.data.DesktopPaths
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import com.terryblossom.openshiftboard.desktop.ui.DesktopApp
import com.terryblossom.openshiftboard.desktop.ui.OpenShiftBoardTheme
import java.awt.Dimension

fun main() = application {
    val repository = remember { DesktopRepository(DesktopPaths.defaultDataFile()) }
    val windowState = rememberWindowState(
        size = DpSize(1180.dp, 840.dp),
        position = WindowPosition(Alignment.Center),
    )
    Window(
        onCloseRequest = ::exitApplication,
        state = windowState,
        title = "OpenShiftBoard",
    ) {
        window.minimumSize = Dimension(960, 680)
        OpenShiftBoardTheme {
            DesktopApp(repository)
        }
    }
}
