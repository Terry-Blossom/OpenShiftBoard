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
import com.terryblossom.openshiftboard.desktop.mcp.McpCli
import com.terryblossom.openshiftboard.desktop.ui.DesktopApp
import com.terryblossom.openshiftboard.desktop.ui.OpenShiftBoardTheme
import java.awt.Dimension
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val options = try {
        McpCli.parseArgs(args)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        System.err.println(McpCli.usage())
        exitProcess(2)
    }
    if (options.help) {
        println(McpCli.usage())
        return
    }
    if (options.showVersion) {
        println("${BuildInfo.APP_NAME} ${BuildInfo.VERSION}")
        return
    }
    if (options.mcp) {
        exitProcess(McpCli.runServer(options.dataDir))
    }
    runGui(options.dataDir)
}

private fun runGui(dataDir: String?) = application {
    val repository = remember { DesktopRepository(DesktopPaths.defaultDataFile(dataDir)) }
    val windowState = rememberWindowState(
        size = DpSize(1180.dp, 840.dp),
        position = WindowPosition(Alignment.Center),
    )
    Window(
        onCloseRequest = ::exitApplication,
        state = windowState,
        title = BuildInfo.APP_NAME,
    ) {
        window.minimumSize = Dimension(960, 680)
        OpenShiftBoardTheme {
            DesktopApp(repository)
        }
    }
}
