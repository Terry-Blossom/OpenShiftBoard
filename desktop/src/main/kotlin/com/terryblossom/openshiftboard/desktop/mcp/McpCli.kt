package com.terryblossom.openshiftboard.desktop.mcp

import com.terryblossom.openshiftboard.desktop.BuildInfo
import com.terryblossom.openshiftboard.desktop.data.DesktopPaths
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream

data class CliOptions(
    val mcp: Boolean = false,
    val dataDir: String? = null,
    val help: Boolean = false,
    val showVersion: Boolean = false,
)

object McpCli {
    fun parseArgs(args: Array<String>): CliOptions {
        var mcp = false
        var dataDir: String? = null
        var help = false
        var showVersion = false
        var index = 0
        while (index < args.size) {
            val arg = args[index]
            when {
                arg == "--mcp" -> mcp = true
                arg == "--help" || arg == "-h" -> help = true
                arg == "--version" -> showVersion = true
                arg == "--data-dir" -> {
                    val value = args.getOrNull(index + 1)
                    require(!value.isNullOrBlank()) { "--data-dir にはディレクトリを指定してください" }
                    dataDir = value
                    index++
                }

                arg.startsWith("--data-dir=") -> {
                    val value = arg.substringAfter("--data-dir=")
                    require(value.isNotBlank()) { "--data-dir にはディレクトリを指定してください" }
                    dataDir = value
                }

                else -> throw IllegalArgumentException("不明な引数です: $arg")
            }
            index++
        }
        return CliOptions(mcp = mcp, dataDir = dataDir, help = help, showVersion = showVersion)
    }

    fun usage(): String = """
        Usage:
          ${BuildInfo.APP_NAME}.exe [--data-dir <dir>]          Launch the desktop GUI
          ${BuildInfo.APP_NAME}.exe --mcp [--data-dir <dir>]    Run the MCP server over stdio

        Options:
          --mcp             Run as a Model Context Protocol server (stdio JSON-RPC)
          --data-dir <dir>  Directory containing data.json (default: %APPDATA%\OpenShiftBoard)
          --help, -h        Show this help
          --version         Show version
    """.trimIndent()

    fun runServer(
        dataDir: String? = null,
        input: InputStream = System.`in`,
        output: OutputStream = System.out,
        error: PrintStream = System.err,
    ): Int {
        val dataFile = try {
            DesktopPaths.defaultDataFile(dataDir)
        } catch (error2: Exception) {
            error.println("データ保存先を解決できません: ${error2.message ?: "不明なエラー"}")
            return 1
        }
        val repository = DesktopRepository(dataFile)
        repository.loadWarning?.let { error.println("[${BuildInfo.APP_NAME}] $it") }
        McpServer(repository).serve(input, output)
        return 0
    }
}
