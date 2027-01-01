package com.terryblossom.openshiftboard.desktop.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.terryblossom.openshiftboard.data.CsvFormat
import com.terryblossom.openshiftboard.data.CsvRowError
import com.terryblossom.openshiftboard.data.ImportResult
import com.terryblossom.openshiftboard.data.Palette
import com.terryblossom.openshiftboard.desktop.data.DesktopRepository
import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

@OptIn(ExperimentalTestApi::class)
class DesktopAppUiTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun repository(name: String) =
        DesktopRepository(tempFolder.root.toPath().resolve(name))

    private fun seededRepository(name: String): Pair<DesktopRepository, LocalDate> {
        val repository = repository(name)
        val today = LocalDate.now()
        val workplaceId = repository.addWorkplace(
            WorkplaceRecord(
                name = "カフェ",
                colorArgb = Palette.placeColors.first(),
                baseHourlyRate = 1200,
            ),
        )
        repository.addShift(
            ShiftRecord(
                workplaceId = workplaceId,
                dateEpochDay = today.toEpochDay(),
                startMinute = 9 * 60,
                endMinute = 17 * 60,
                breakMinutes = 60,
                notes = "旧メモ",
            ),
        )
        return repository to today
    }

    @Test
    fun workplaceShiftAndSalaryFlow() = runDesktopComposeUiTest(width = 1180, height = 840) {
        val repository = repository("ui-flow.json")
        setContent {
            OpenShiftBoardTheme(darkTheme = false) {
                DesktopApp(repository)
            }
        }
        waitForIdle()

        onNodeWithTag("add_shift").performClick()
        waitForIdle()
        onNodeWithTag("workplace_name").performTextInput("カフェ")
        onNodeWithTag("workplace_transport").performTextClearance()
        onNodeWithTag("workplace_transport").performTextInput("500")
        onNodeWithTag("workplace_save").performClick()
        waitForIdle()

        onNodeWithTag("shift_save").assertExists()
        onNodeWithTag("shift_save").performClick()
        waitForIdle()

        onNodeWithText("7時間 ・ 1シフト").assertExists()
        onNodeWithText("¥8,900").assertExists()
        assertEquals(1, repository.data.value.shifts.size)

        val today = LocalDate.now()
        val otherDay = if (today.dayOfMonth == 1) today.plusDays(1) else today.minusDays(1)
        onNodeWithTag("day_$otherDay").performClick()
        waitForIdle()
        onNodeWithTag("shift_start").performTextClearance()
        onNodeWithTag("shift_start").performTextInput("22:00")
        onNodeWithTag("shift_end").performTextClearance()
        onNodeWithTag("shift_end").performTextInput("05:00")
        onNodeWithTag("shift_break").performTextClearance()
        onNodeWithTag("shift_break").performTextInput("0")
        onNodeWithTag("shift_notes").performTextInput("夜勤")
        waitForIdle()
        onNodeWithText("¥11,000").assertExists()
        onNodeWithTag("shift_save").performScrollTo().performClick()
        waitForIdle()

        onNodeWithText("14時間 ・ 2シフト").assertExists()
        onNodeWithText("¥19,900").assertExists()
        assertEquals(2, repository.data.value.shifts.size)

        onNodeWithText("給与").performClick()
        waitForIdle()
        onNodeWithText("給与・統計").assertExists()
        assertTrue(onAllNodesWithText("¥19,900").fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("¥16,800").fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("¥2,100").fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("¥1,000").fetchSemanticsNodes().isNotEmpty())

        onNodeWithText("職場").performClick()
        waitForIdle()
        onNodeWithText("職場管理").assertExists()
        onNodeWithText("¥1,200/時").assertExists()
        onNodeWithText("25%").assertExists()
        onNodeWithText("¥500/シフト").assertExists()

        onNodeWithText("設定").performClick()
        waitForIdle()
        onNodeWithText("CSVエクスポート").assertExists()
        onNodeWithText("CSVインポート").assertExists()
        onNodeWithText("v0.2.0").assertExists()
        onNodeWithText("AI連携（MCP）").assertExists()
        onNodeWithText("OpenShiftBoard.exe --mcp").assertExists()
        onNodeWithText("同期設計（docs/shiftboard-sync.md）").performClick()
        waitForIdle()
        onNodeWithText("1. 現状（MVP スコープ）").assertExists()
    }

    @Test
    fun editAndDeleteFlows() = runDesktopComposeUiTest(width = 1180, height = 840) {
        val (repository, today) = seededRepository("ui-edit.json")
        setContent {
            OpenShiftBoardTheme(darkTheme = false) {
                DesktopApp(repository)
            }
        }
        waitForIdle()

        onNodeWithTag("day_$today").performClick()
        waitForIdle()
        onNodeWithTag("shift_notes").performTextClearance()
        onNodeWithTag("shift_notes").performTextInput("新しいメモ")
        onNodeWithTag("shift_save").performScrollTo().performClick()
        waitForIdle()
        assertEquals("新しいメモ", repository.data.value.shifts.single().notes)

        onNodeWithTag("day_$today").performClick()
        waitForIdle()
        onNodeWithTag("shift_delete").performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag("confirm_action").performClick()
        waitForIdle()
        assertTrue(repository.data.value.shifts.isEmpty())
        onNodeWithText("0時間 ・ 0シフト").assertExists()

        onNodeWithText("職場").performClick()
        waitForIdle()
        onNodeWithContentDescription("削除").performClick()
        waitForIdle()
        onNodeWithTag("confirm_action").performClick()
        waitForIdle()
        assertTrue(repository.data.value.workplaces.isEmpty())
        onNodeWithText("職場がまだありません").assertExists()
    }

    @Test
    fun importResultDialog_showsWorkplaceSummaryAndErrors() = runDesktopComposeUiTest(width = 900, height = 700) {
        setContent {
            OpenShiftBoardTheme(darkTheme = false) {
                ImportResultDialog(
                    result = ImportResult(
                        importedCount = 0,
                        createdWorkplaces = 2,
                        errors = listOf(CsvRowError(5, "職場名が空です")),
                        updatedWorkplaces = 1,
                        format = CsvFormat.SHIFTBOARD_WORKPLACES,
                    ),
                    onDismiss = {},
                )
            }
        }
        waitForIdle()

        onNodeWithText("勤務先CSVインポート完了（一部スキップ）").assertExists()
        onNodeWithText("取り込み形式: シフトボード 勤務先CSV").assertExists()
        onNodeWithText("作成した職場: 2件").assertExists()
        onNodeWithText("更新した職場: 1件").assertExists()
        onNodeWithText("スキップした行: 1件").assertExists()
        onNodeWithText("5行目: 職場名が空です").assertExists()
    }

    @Test
    fun importResultDialog_showsShiftSummaryAndCreatedWorkplaces() = runDesktopComposeUiTest(width = 900, height = 700) {
        setContent {
            OpenShiftBoardTheme(darkTheme = false) {
                ImportResultDialog(
                    result = ImportResult(
                        importedCount = 3,
                        createdWorkplaces = 1,
                        errors = emptyList(),
                        format = CsvFormat.SHIFTBOARD_SHIFTS_14COL,
                    ),
                    onDismiss = {},
                )
            }
        }
        waitForIdle()

        onNodeWithText("インポート完了").assertExists()
        onNodeWithText("取り込み形式: シフトボード シフトCSV（14列）").assertExists()
        onNodeWithText("3件のシフトを読み込みました。").assertExists()
        onNodeWithText("未登録の職場を1件作成しました。時給・深夜割増率・交通費は職場管理から設定してください。").assertExists()
    }

    @Test
    fun invalidInput_showsErrorsWithoutSaving() = runDesktopComposeUiTest(width = 1180, height = 840) {
        val repository = repository("ui-invalid.json")
        val today = LocalDate.now()
        val workplaceId = repository.addWorkplace(
            WorkplaceRecord(
                name = "カフェ",
                colorArgb = Palette.placeColors.first(),
                baseHourlyRate = 1200,
            ),
        )
        assertTrue(workplaceId > 0)
        setContent {
            OpenShiftBoardTheme(darkTheme = false) {
                DesktopApp(repository)
            }
        }
        waitForIdle()

        onNodeWithTag("day_$today").performClick()
        waitForIdle()
        onNodeWithTag("shift_start").performTextClearance()
        onNodeWithTag("shift_start").performTextInput("25:00")
        onNodeWithTag("shift_save").performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("開始時刻は HH:mm 形式で入力してください").assertExists()
        assertTrue(repository.data.value.shifts.isEmpty())

        onNodeWithTag("shift_start").performTextClearance()
        onNodeWithTag("shift_start").performTextInput("09:00")
        onNodeWithTag("shift_break").performTextClearance()
        onNodeWithTag("shift_break").performTextInput("480")
        onNodeWithTag("shift_save").performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("休憩時間は勤務時間（8時間）より短くしてください").assertExists()
        assertTrue(repository.data.value.shifts.isEmpty())
    }

    // ---- Issue #2: 外部プロセス（MCP 相当）の data.json 更新を WatchService で UI に反映する ----

    private fun watchThreadsAlive(): List<Thread> =
        Thread.getAllStackTraces().keys.filter { it.name == "openshiftboard-data-watch" && it.isAlive }

    @Test
    fun externalDataFileChangeIsReflectedInUi() = runDesktopComposeUiTest(width = 1180, height = 840) {
        val file = tempFolder.root.toPath().resolve("ui-external.json")
        val repository = DesktopRepository(file)
        setContent {
            OpenShiftBoardTheme(darkTheme = false) {
                DesktopApp(repository)
            }
        }
        waitForIdle()
        onNodeWithText("0時間 ・ 0シフト").assertExists()

        // 別インスタンス（MCP サーバーと GUI の同時起動相当）が data.json を更新する
        val external = DesktopRepository(file)
        val today = LocalDate.now()
        val workplaceId = external.addWorkplace(
            WorkplaceRecord(
                name = "カフェ",
                colorArgb = Palette.placeColors.first(),
                baseHourlyRate = 1200,
                transportAllowance = 500,
            ),
        )
        external.addShift(
            ShiftRecord(
                workplaceId = workplaceId,
                dateEpochDay = today.toEpochDay(),
                startMinute = 9 * 60,
                endMinute = 17 * 60,
                breakMinutes = 60,
                notes = "外部更新",
            ),
        )

        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithText("7時間 ・ 1シフト").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("¥8,900").assertExists()
        assertEquals(1, repository.data.value.shifts.size)
        assertEquals("外部更新", repository.data.value.shifts.single().notes)
    }

    @Test
    fun dataFileWatcher_stopsWhenUiIsDisposed() {
        runDesktopComposeUiTest(width = 800, height = 600) {
            val repository = repository("ui-watch-dispose.json")
            setContent {
                OpenShiftBoardTheme(darkTheme = false) {
                    DesktopApp(repository)
                }
            }
            waitForIdle()
            assertTrue("watch thread should be running while UI is mounted", watchThreadsAlive().isNotEmpty())
        }
        val deadline = System.currentTimeMillis() + 5_000L
        while (watchThreadsAlive().isNotEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50L)
        }
        assertTrue("watch thread should stop after dispose", watchThreadsAlive().isEmpty())
        assertFalse(watchThreadsAlive().any { it.isAlive })
    }
}
