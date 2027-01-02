package com.terryblossom.openshiftboard.domain

import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

class CalendarSyncPlannerTest {
    private val day = LocalDate.of(2027, 1, 10)
    private val workplace = WorkplaceRecord(
        id = 1L,
        name = " カフェ ",
        colorArgb = 0xFF1565C0.toInt(),
        baseHourlyRate = 1200,
    )
    private val otherWorkplace = WorkplaceRecord(
        id = 2L,
        name = "居酒屋",
        colorArgb = 0xFF00796B.toInt(),
        baseHourlyRate = 1300,
    )

    private fun shift(
        id: Long = 1L,
        workplaceId: Long = 1L,
        date: LocalDate = day,
        startMinute: Int = 9 * 60,
        endMinute: Int = 17 * 60,
        notes: String = "",
    ) = ShiftRecord(
        id = id,
        workplaceId = workplaceId,
        dateEpochDay = date.toEpochDay(),
        startMinute = startMinute,
        endMinute = endMinute,
        breakMinutes = 0,
        notes = notes,
    )

    private fun instantOf(dateTime: String): Instant = OffsetDateTime.parse(dateTime).toInstant()

    private fun existingFrom(draft: CalendarEventDraft, id: String = "evt") = ExistingCalendarEvent(
        id = id,
        summary = draft.summary,
        startInstant = instantOf(draft.startDateTime),
        endInstant = instantOf(draft.endDateTime),
        privateProperties = draft.privateProperties,
    )

    private fun event(
        id: String,
        start: String,
        end: String,
        summary: String = "カフェ",
        isAllDay: Boolean = false,
        isCancelled: Boolean = false,
        privateProperties: Map<String, String> = CalendarSyncPlanner.OSB_PRIVATE_PROPERTIES,
    ) = ExistingCalendarEvent(
        id = id,
        summary = summary,
        startInstant = instantOf(start),
        endInstant = instantOf(end),
        isAllDay = isAllDay,
        isCancelled = isCancelled,
        privateProperties = privateProperties,
    )

    @Test
    fun normalShift_buildsTimedEventDraftWithWorkplaceNameAndNotes() {
        val drafts = CalendarSyncPlanner.buildDrafts(
            listOf(shift(notes = "通常シフト")),
            listOf(workplace),
        )
        assertEquals(1, drafts.size)
        val draft = drafts.single()
        assertEquals("カフェ", draft.summary)
        assertEquals("カフェ", draft.location)
        assertEquals("通常シフト", draft.description)
        assertEquals("2027-01-10T09:00:00+09:00", draft.startDateTime)
        assertEquals("2027-01-10T17:00:00+09:00", draft.endDateTime)
        assertEquals("Asia/Tokyo", draft.timeZone)
    }

    @Test
    fun emptyNotes_leavesDescriptionEmpty() {
        val drafts = CalendarSyncPlanner.buildDrafts(listOf(shift(notes = "   ")), listOf(workplace))
        assertEquals("", drafts.single().description)
    }

    @Test
    fun overnightShift_endsOnNextDay() {
        val drafts = CalendarSyncPlanner.buildDrafts(
            listOf(shift(startMinute = 22 * 60, endMinute = 5 * 60, notes = "夜勤")),
            listOf(workplace),
        )
        val draft = drafts.single()
        assertEquals("2027-01-10T22:00:00+09:00", draft.startDateTime)
        assertEquals("2027-01-11T05:00:00+09:00", draft.endDateTime)
        assertEquals(7L * 3600L, instantOf(draft.endDateTime).epochSecond - instantOf(draft.startDateTime).epochSecond)
    }

    @Test
    fun deletedWorkplace_isExcludedAndReturnsNullRange() {
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift(workplaceId = 99L)),
            workplaces = listOf(workplace),
            existingEvents = emptyList(),
        )
        assertTrue(plan.toCreate.isEmpty())
        assertEquals(0, plan.skippedCount)
        assertNull(plan.timeMin)
        assertNull(plan.timeMax)
    }

    @Test
    fun zeroShifts_returnsEmptyPlanWithNullRange() {
        val plan = CalendarSyncPlanner.plan(emptyList(), listOf(workplace), emptyList())
        assertTrue(plan.toCreate.isEmpty())
        assertEquals(0, plan.skippedCount)
        assertNull(plan.timeMin)
        assertNull(plan.timeMax)
    }

    @Test
    fun normalizeSummary_appliesNfkcAndTrim() {
        assertEquals("CAFE カフェ", CalendarSyncPlanner.normalizeSummary("　ＣＡＦＥ　カフェ "))
        assertEquals("カフェ", CalendarSyncPlanner.normalizeSummary("  カフェ\t"))
        assertEquals("カフェ", CalendarSyncPlanner.normalizeSummary("ｶﾌｪ"))
    }

    @Test
    fun existingWithFullWidthOrWhitespaceTitle_isTreatedAsDuplicate() {
        val draft = CalendarSyncPlanner.buildDrafts(
            listOf(shift(notes = "早番")),
            listOf(WorkplaceRecord(id = 1L, name = "CAFE カフェ", colorArgb = 0, baseHourlyRate = 0)),
        ).single()
        val existing = existingFrom(draft).copy(summary = "　ＣＡＦＥ　カフェ ")
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift(notes = "早番")),
            workplaces = listOf(WorkplaceRecord(id = 1L, name = "CAFE カフェ", colorArgb = 0, baseHourlyRate = 0)),
            existingEvents = listOf(existing),
        )
        assertTrue(plan.toCreate.isEmpty())
        assertEquals(1, plan.skippedCount)
    }

    @Test
    fun sameInstantWithDifferentOffset_isTreatedAsDuplicate() {
        // 2027-01-10 09:00 Asia/Tokyo = 2027-01-10T00:00:00Z
        val existing = ExistingCalendarEvent(
            id = "utc-event",
            summary = "カフェ",
            startInstant = Instant.parse("2027-01-10T00:00:00Z"),
            endInstant = Instant.parse("2027-01-10T08:00:00Z"),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift()),
            workplaces = listOf(workplace),
            existingEvents = listOf(existing),
        )
        assertTrue(plan.toCreate.isEmpty())
        assertEquals(1, plan.skippedCount)
    }

    @Test
    fun allDayAndCancelledEvents_areIgnoredForMatching() {
        val shifts = listOf(shift())
        val workplaces = listOf(workplace)
        val draft = CalendarSyncPlanner.buildDrafts(shifts, workplaces).single()
        val base = existingFrom(draft)
        val plan = CalendarSyncPlanner.plan(
            shifts = shifts,
            workplaces = workplaces,
            existingEvents = listOf(
                base.copy(id = "all-day", isAllDay = true),
                base.copy(id = "cancelled", isCancelled = true),
            ),
        )
        assertEquals(1, plan.toCreate.size)
        assertEquals(0, plan.skippedCount)
    }

    @Test
    fun duplicateShiftsWithinSameBatch_areSkipped() {
        val shifts = listOf(
            shift(id = 1L, notes = "早番"),
            shift(id = 2L, notes = "別メモ"),
        )
        val plan = CalendarSyncPlanner.plan(shifts, listOf(workplace), emptyList())
        assertEquals(1, plan.toCreate.size)
        assertEquals(1, plan.skippedCount)
        // 先に並ぶ方（id=1）を採用する
        assertEquals("早番", plan.toCreate.single().description)
    }

    @Test
    fun secondRunAfterCreatingAll_isIdempotent() {
        val shifts = listOf(
            shift(id = 1L, startMinute = 9 * 60, endMinute = 17 * 60, notes = "早番"),
            shift(id = 2L, startMinute = 18 * 60, endMinute = 22 * 60, notes = "遅番"),
            shift(id = 3L, workplaceId = 2L, date = day.plusDays(1), startMinute = 22 * 60, endMinute = 5 * 60),
        )
        val workplaces = listOf(workplace, otherWorkplace)
        val first = CalendarSyncPlanner.plan(shifts, workplaces, emptyList())
        assertEquals(3, first.toCreate.size)
        assertEquals(0, first.skippedCount)

        val existing = first.toCreate.mapIndexed { index, draft -> existingFrom(draft, "created-${index + 1}") }
        val second = CalendarSyncPlanner.plan(shifts, workplaces, existing)
        assertTrue(second.toCreate.isEmpty())
        assertEquals(3, second.skippedCount)
        assertTrue(second.toUpdate.isEmpty())
        assertTrue(second.toDeleteIds.isEmpty())
    }

    @Test
    fun timeRange_coversOneDayBeforeToTwoDaysAfterInTokyo() {
        val shifts = listOf(
            shift(id = 1L, date = LocalDate.of(2027, 1, 10)),
            shift(id = 2L, date = LocalDate.of(2027, 1, 12)),
        )
        val plan = CalendarSyncPlanner.plan(shifts, listOf(workplace), emptyList())
        // 2027-01-09 00:00 +09:00 = 2027-01-08T15:00:00Z
        assertEquals(Instant.parse("2027-01-08T15:00:00Z"), plan.timeMin)
        // 2027-01-14 00:00 +09:00 = 2027-01-13T15:00:00Z
        assertEquals(Instant.parse("2027-01-13T15:00:00Z"), plan.timeMax)
    }

    @Test
    fun differentTimeOrDifferentWorkplace_isNotSkipped() {
        val shifts = listOf(
            shift(id = 1L, workplaceId = 1L, startMinute = 9 * 60, endMinute = 17 * 60),
            shift(id = 2L, workplaceId = 2L, startMinute = 9 * 60, endMinute = 17 * 60),
            shift(id = 3L, workplaceId = 1L, startMinute = 10 * 60, endMinute = 17 * 60),
        )
        val plan = CalendarSyncPlanner.plan(shifts, listOf(workplace, otherWorkplace), emptyList())
        assertEquals(3, plan.toCreate.size)
        assertEquals(0, plan.skippedCount)
    }

    @Test
    fun fromDate_excludesPastShiftsFromDraftsAndTimeRange() {
        val fromDate = LocalDate.of(2027, 1, 10)
        val shifts = listOf(
            shift(id = 1L, date = LocalDate.of(2027, 1, 9), notes = "前日"),
            shift(id = 2L, date = LocalDate.of(2027, 1, 10), notes = "当日"),
            shift(id = 3L, date = LocalDate.of(2027, 1, 12), notes = "後日"),
        )
        // 既存予定に前日分があっても対象外なので skippedCount には数えない
        val pastDraft = CalendarSyncPlanner.buildDrafts(listOf(shifts[0]), listOf(workplace)).single()
        val plan = CalendarSyncPlanner.plan(
            shifts = shifts,
            workplaces = listOf(workplace),
            existingEvents = listOf(existingFrom(pastDraft, "past-evt")),
            fromDate = fromDate,
        )
        assertEquals(listOf("当日", "後日"), plan.toCreate.map { it.description })
        assertEquals(0, plan.skippedCount)
        // 2027-01-09 00:00 +09:00 = 2027-01-08T15:00:00Z
        assertEquals(Instant.parse("2027-01-08T15:00:00Z"), plan.timeMin)
        // timeMax = max(fromDate + 400日, 最終シフト日 + 2日) = 2028-02-14 00:00 +09:00 = 2028-02-13T15:00:00Z
        assertEquals(Instant.parse("2028-02-13T15:00:00Z"), plan.timeMax)
    }

    @Test
    fun fromDate_allPastShiftsStillReturnsDeletionSearchRange() {
        val shifts = listOf(
            shift(id = 1L, date = LocalDate.of(2027, 1, 8)),
            shift(id = 2L, date = LocalDate.of(2027, 1, 9)),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = shifts,
            workplaces = listOf(workplace),
            existingEvents = emptyList(),
            fromDate = LocalDate.of(2027, 1, 10),
        )
        assertTrue(plan.toCreate.isEmpty())
        assertTrue(plan.toUpdate.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
        assertEquals(0, plan.skippedCount)
        // 対象シフトが 0 件でも、既存予定を拾って削除できるよう範囲を返す。
        assertEquals(Instant.parse("2027-01-08T15:00:00Z"), plan.timeMin)
        assertEquals(Instant.parse("2028-02-13T15:00:00Z"), plan.timeMax)
    }

    // ---- v0.2.3: 更新・削除・誤操作防止 ----

    @Test
    fun draftsAndUpdates_carryOsbPrivatePropertiesMarker() {
        assertEquals("osb", CalendarSyncPlanner.OSB_MARKER_KEY)
        assertEquals("1", CalendarSyncPlanner.OSB_MARKER_VALUE)
        assertEquals(mapOf("osb" to "1"), CalendarSyncPlanner.OSB_PRIVATE_PROPERTIES)

        val draft = CalendarSyncPlanner.buildDrafts(listOf(shift()), listOf(workplace)).single()
        assertEquals(mapOf("osb" to "1"), draft.privateProperties)
        assertEquals("1", draft.privateProperties["osb"])

        val existing = event(id = "e1", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T16:00:00+09:00")
        assertTrue(existing.isOsbManaged)
        assertFalse(existing.copy(privateProperties = emptyMap()).isOsbManaged)
        assertFalse(ExistingCalendarEvent("e2", "カフェ", Instant.EPOCH, Instant.EPOCH).isOsbManaged)

        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift(endMinute = 18 * 60)),
            workplaces = listOf(workplace),
            existingEvents = listOf(existing),
        )
        val update = plan.toUpdate.single()
        assertEquals(mapOf("osb" to "1"), update.privateProperties)
    }

    @Test
    fun startTimeChange_updatesExistingEventStartAndEnd() {
        // 開始のみ変更（9:00-17:00 → 10:00-17:00）
        val existing = event(id = "e-start", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00")
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift(startMinute = 10 * 60, endMinute = 17 * 60)),
            workplaces = listOf(workplace),
            existingEvents = listOf(existing),
        )
        assertTrue(plan.toCreate.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
        assertEquals(0, plan.skippedCount)
        val update = plan.toUpdate.single()
        assertEquals("e-start", update.eventId)
        assertEquals("2027-01-10T10:00:00+09:00", update.startDateTime)
        assertEquals("2027-01-10T17:00:00+09:00", update.endDateTime)
        assertEquals("Asia/Tokyo", update.timeZone)
        assertEquals(mapOf("osb" to "1"), update.privateProperties)
    }

    @Test
    fun endTimeChange_updatesExistingEvent() {
        // 終了のみ変更（9:00-17:00 → 9:00-18:00）: 開始一致を優先して対応付ける
        val existing = event(id = "e-end", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00")
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift(startMinute = 9 * 60, endMinute = 18 * 60)),
            workplaces = listOf(workplace),
            existingEvents = listOf(existing),
        )
        assertTrue(plan.toCreate.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
        assertEquals(0, plan.skippedCount)
        val update = plan.toUpdate.single()
        assertEquals("e-end", update.eventId)
        assertEquals("2027-01-10T09:00:00+09:00", update.startDateTime)
        assertEquals("2027-01-10T18:00:00+09:00", update.endDateTime)
    }

    @Test
    fun bothTimesChange_updatesExistingEvent() {
        // 開始・終了とも変更（9:00-17:00 → 10:00-18:00）
        val existing = event(id = "e-both", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00")
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift(startMinute = 10 * 60, endMinute = 18 * 60)),
            workplaces = listOf(workplace),
            existingEvents = listOf(existing),
        )
        assertTrue(plan.toCreate.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
        assertEquals(0, plan.skippedCount)
        val update = plan.toUpdate.single()
        assertEquals("e-both", update.eventId)
        assertEquals("2027-01-10T10:00:00+09:00", update.startDateTime)
        assertEquals("2027-01-10T18:00:00+09:00", update.endDateTime)
    }

    @Test
    fun overnightEndTimeChange_updatesEndOnNextDay() {
        val existing = event(id = "e-night", start = "2027-01-10T22:00:00+09:00", end = "2027-01-11T05:00:00+09:00")
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift(startMinute = 22 * 60, endMinute = 6 * 60)),
            workplaces = listOf(workplace),
            existingEvents = listOf(existing),
        )
        val update = plan.toUpdate.single()
        assertEquals("e-night", update.eventId)
        assertEquals("2027-01-10T22:00:00+09:00", update.startDateTime)
        assertEquals("2027-01-11T06:00:00+09:00", update.endDateTime)
    }

    @Test
    fun deletedShift_deletesEventWithinRangeButLeavesPastEventsUntouched() {
        val fromDate = LocalDate.of(2027, 1, 10)
        val shifts = listOf(
            // 1/12 のシフトだけ残っている（1/10 のシフトは削除された）
            shift(id = 2L, date = LocalDate.of(2027, 1, 12), startMinute = 9 * 60, endMinute = 17 * 60),
        )
        val existing = listOf(
            // 過去（fromDate より前）の管理対象予定 → 触らない
            event(id = "past", start = "2027-01-09T09:00:00+09:00", end = "2027-01-09T17:00:00+09:00"),
            // 削除されたシフトに対応する予定 → 削除
            event(id = "gone", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
            // 残っているシフトと完全一致 → スキップ
            event(id = "kept", start = "2027-01-12T09:00:00+09:00", end = "2027-01-12T17:00:00+09:00"),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = shifts,
            workplaces = listOf(workplace),
            existingEvents = existing,
            fromDate = fromDate,
        )
        assertEquals(listOf("gone"), plan.toDeleteIds)
        assertTrue(plan.toUpdate.isEmpty())
        assertTrue(plan.toCreate.isEmpty())
        assertEquals(1, plan.skippedCount)
    }

    @Test
    fun deletedShift_withNoRemainingShiftsOnSameDay_deletesItsEvent() {
        // 1/10 に別職場のシフトはあるが、カフェのシフトは無い → カフェの予定だけ削除
        val shifts = listOf(
            shift(id = 1L, workplaceId = 2L, date = day, startMinute = 9 * 60, endMinute = 17 * 60),
        )
        val existing = listOf(
            event(id = "cafe-gone", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
            event(id = "izakaya", summary = "居酒屋", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = shifts,
            workplaces = listOf(workplace, otherWorkplace),
            existingEvents = existing,
        )
        assertEquals(listOf("cafe-gone"), plan.toDeleteIds)
        assertTrue(plan.toUpdate.isEmpty())
        assertTrue(plan.toCreate.isEmpty())
        assertEquals(1, plan.skippedCount)
    }

    @Test
    fun exactMatch_isSkippedWithNoUpdateDeleteOrCreate() {
        val existing = event(id = "exact", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00")
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift()),
            workplaces = listOf(workplace),
            existingEvents = listOf(existing),
        )
        assertTrue(plan.toCreate.isEmpty())
        assertTrue(plan.toUpdate.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
        assertEquals(1, plan.skippedCount)
    }

    @Test
    fun allDayCancelledMismatchedTitleAndOtherWorkplaceEvents_areNeverTouched() {
        // 登録済み職場はカフェのみ。終日・キャンセル済み・タイトル不一致・未登録の他職場は管理対象外。
        val shifts = listOf(shift())
        val existing = listOf(
            event(id = "all-day", start = "2027-01-10T00:00:00+09:00", end = "2027-01-11T00:00:00+09:00", isAllDay = true),
            event(id = "cancelled", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00", isCancelled = true),
            event(id = "other-title", summary = "会議", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
            event(id = "other-workplace", summary = "居酒屋", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
            // タイトルは一致するが終日 → 触らない
            event(id = "all-day-cafe", start = "2027-01-12T00:00:00+09:00", end = "2027-01-13T00:00:00+09:00", isAllDay = true),
            // タイトルは一致するがキャンセル済み → 触らない
            event(id = "cancelled-cafe", start = "2027-01-12T09:00:00+09:00", end = "2027-01-12T17:00:00+09:00", isCancelled = true),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = shifts,
            workplaces = listOf(workplace),
            existingEvents = existing,
        )
        assertEquals(1, plan.toCreate.size)
        assertTrue(plan.toUpdate.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
        assertEquals(0, plan.skippedCount)
    }

    @Test
    fun unmanagedEvents_includingNonOsbManagedOtherWorkplace_areNotTouchedWhenNoShifts() {
        val existing = listOf(
            event(id = "all-day", start = "2027-01-10T00:00:00+09:00", end = "2027-01-11T00:00:00+09:00", isAllDay = true),
            event(id = "cancelled", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00", isCancelled = true),
            event(id = "other-title", summary = "会議", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
            event(id = "other-workplace", summary = "居酒屋", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
            event(
                id = "unmarked-other-title",
                summary = "病院",
                start = "2027-01-11T09:00:00+09:00",
                end = "2027-01-11T10:00:00+09:00",
                privateProperties = emptyMap(),
            ),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = emptyList(),
            workplaces = listOf(workplace),
            existingEvents = existing,
            fromDate = day,
        )
        assertTrue(plan.toCreate.isEmpty())
        assertTrue(plan.toUpdate.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
        assertEquals(0, plan.skippedCount)
    }

    @Test
    fun multipleEventsSameWorkplaceSameDay_prefersSameStartTimeAndUpdatesOneToOne() {
        // シフト: S1 9:00-17:00, S2 10:00-12:00
        // 既存: E1 10:00-13:00（S2 と開始一致）, E2 11:00-18:00（開始一致なし）
        // 開始一致を優先し、E1 は S2 の 10:00-12:00 に更新、E2 は S1 の 9:00-17:00 に更新する。
        val shifts = listOf(
            shift(id = 1L, startMinute = 9 * 60, endMinute = 17 * 60),
            shift(id = 2L, startMinute = 10 * 60, endMinute = 12 * 60),
        )
        val existing = listOf(
            event(id = "e2", start = "2027-01-10T11:00:00+09:00", end = "2027-01-10T18:00:00+09:00"),
            event(id = "e1", start = "2027-01-10T10:00:00+09:00", end = "2027-01-10T13:00:00+09:00"),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = shifts,
            workplaces = listOf(workplace),
            existingEvents = existing,
        )
        assertTrue(plan.toCreate.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
        assertEquals(0, plan.skippedCount)
        assertEquals(2, plan.toUpdate.size)
        val byId = plan.toUpdate.associateBy { it.eventId }
        assertEquals("2027-01-10T10:00:00+09:00", byId.getValue("e1").startDateTime)
        assertEquals("2027-01-10T12:00:00+09:00", byId.getValue("e1").endDateTime)
        assertEquals("2027-01-10T09:00:00+09:00", byId.getValue("e2").startDateTime)
        assertEquals("2027-01-10T17:00:00+09:00", byId.getValue("e2").endDateTime)
    }

    @Test
    fun multipleEventsSameWorkplaceSameDay_oneExactAndOneExtra_extraIsDeleted() {
        // シフト 9:00-17:00 に対し、同じ時刻の既存予定が 2 件（OSB 印付き）。
        // 1 件は完全一致でスキップ、余った 1 件は削除し、追加・更新はしない。
        val existing = listOf(
            event(id = "dup-2", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
            event(id = "dup-1", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift()),
            workplaces = listOf(workplace),
            existingEvents = existing,
        )
        assertTrue(plan.toCreate.isEmpty())
        assertTrue(plan.toUpdate.isEmpty())
        assertEquals(1, plan.skippedCount)
        // 同条件なら isOsbManaged → ID 昇順で先の dup-1 を残し、dup-2 を削除する。
        assertEquals(listOf("dup-2"), plan.toDeleteIds)
    }

    @Test
    fun multipleEventsSameWorkplaceSameDay_sameStartPrefersOsbManagedEvent() {
        // 同じ開始時刻・違う終了時刻の既存予定が 2 件（OSB 印付きと印なし）。
        // 開始一致の更新先には isOsbManaged を優先する。
        val existing = listOf(
            event(
                id = "a-unmanaged",
                start = "2027-01-10T09:00:00+09:00",
                end = "2027-01-10T16:00:00+09:00",
                privateProperties = emptyMap(),
            ),
            event(id = "z-managed", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T15:00:00+09:00"),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift(startMinute = 9 * 60, endMinute = 17 * 60)),
            workplaces = listOf(workplace),
            existingEvents = existing,
        )
        assertTrue(plan.toCreate.isEmpty())
        assertEquals(0, plan.skippedCount)
        val update = plan.toUpdate.single()
        assertEquals("z-managed", update.eventId)
        assertEquals("2027-01-10T17:00:00+09:00", update.endDateTime)
        // 余った印なし予定は削除対象。
        assertEquals(listOf("a-unmanaged"), plan.toDeleteIds)
    }

    @Test
    fun multipleShiftsSameWorkplaceSameDay_moreShiftsThanEvents_createsRemainderAndKeepsExact() {
        // S1 9:00-17:00（既存と完全一致）、S2 18:00-22:00（新規）
        val shifts = listOf(
            shift(id = 1L, startMinute = 9 * 60, endMinute = 17 * 60, notes = "早番"),
            shift(id = 2L, startMinute = 18 * 60, endMinute = 22 * 60, notes = "遅番"),
        )
        val existing = listOf(
            event(id = "morning", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = shifts,
            workplaces = listOf(workplace),
            existingEvents = existing,
        )
        assertEquals(1, plan.skippedCount)
        assertTrue(plan.toUpdate.isEmpty())
        assertTrue(plan.toDeleteIds.isEmpty())
        val created = plan.toCreate.single()
        assertEquals("遅番", created.description)
        assertEquals("2027-01-10T18:00:00+09:00", created.startDateTime)
        assertEquals("2027-01-10T22:00:00+09:00", created.endDateTime)
    }

    @Test
    fun deletedShiftAndTimeChangeSameDay_updateOneAndDeleteOther() {
        // 同じ日・同じ職場の複数シフト: 1 件は時刻変更、1 件は削除。
        val shifts = listOf(
            shift(id = 1L, startMinute = 9 * 60, endMinute = 18 * 60, notes = "早番"),
        )
        val existing = listOf(
            event(id = "morning", start = "2027-01-10T09:00:00+09:00", end = "2027-01-10T17:00:00+09:00"),
            event(id = "evening", start = "2027-01-10T18:00:00+09:00", end = "2027-01-10T22:00:00+09:00"),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = shifts,
            workplaces = listOf(workplace),
            existingEvents = existing,
        )
        assertTrue(plan.toCreate.isEmpty())
        assertEquals(0, plan.skippedCount)
        val update = plan.toUpdate.single()
        assertEquals("morning", update.eventId)
        assertEquals("2027-01-10T18:00:00+09:00", update.endDateTime)
        assertEquals(listOf("evening"), plan.toDeleteIds)
    }

    @Test
    fun zeroShiftsWithFromDate_returnsRangeAndDeletesFutureManagedEvents() {
        val fromDate = LocalDate.of(2027, 1, 10)
        val existing = listOf(
            event(id = "future", start = "2027-01-15T09:00:00+09:00", end = "2027-01-15T17:00:00+09:00"),
            event(id = "past", start = "2027-01-09T09:00:00+09:00", end = "2027-01-09T17:00:00+09:00"),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = emptyList(),
            workplaces = listOf(workplace),
            existingEvents = existing,
            fromDate = fromDate,
        )
        assertTrue(plan.toCreate.isEmpty())
        assertTrue(plan.toUpdate.isEmpty())
        assertEquals(listOf("future"), plan.toDeleteIds)
        assertEquals(0, plan.skippedCount)
        // timeMin = fromDate - 1 日 00:00 (+09:00) = 2027-01-08T15:00:00Z
        assertEquals(Instant.parse("2027-01-08T15:00:00Z"), plan.timeMin)
        // timeMax = max(fromDate + 400日, fromDate + 2日) = 2028-02-14 00:00 (+09:00) = 2028-02-13T15:00:00Z
        assertEquals(Instant.parse("2028-02-13T15:00:00Z"), plan.timeMax)
    }

    @Test
    fun fromDateWithShifts_timeMaxUsesLaterOf400DaysAfterFromDateOrTwoDaysAfterLastShift() {
        // 最終シフトが fromDate + 400 日より後なら、最終シフト + 2 日が timeMax になる。
        val fromDate = LocalDate.of(2027, 1, 10)
        val lastDay = fromDate.plusDays(450)
        val plan = CalendarSyncPlanner.plan(
            shifts = listOf(shift(date = lastDay)),
            workplaces = listOf(workplace),
            existingEvents = emptyList(),
            fromDate = fromDate,
        )
        assertEquals(lastDay.plusDays(2).atStartOfDay(java.time.ZoneId.of("Asia/Tokyo")).toInstant(), plan.timeMax)
        assertEquals(fromDate.minusDays(1).atStartOfDay(java.time.ZoneId.of("Asia/Tokyo")).toInstant(), plan.timeMin)
    }

    @Test
    fun fromDateNull_includePastAndDeleteStrayManagedEvents() {
        // includePastShifts = true 相当: 過去の管理対象予定も削除対象になる。
        val existing = listOf(
            event(id = "old", start = "2026-12-01T09:00:00+09:00", end = "2026-12-01T17:00:00+09:00"),
        )
        val plan = CalendarSyncPlanner.plan(
            shifts = emptyList(),
            workplaces = listOf(workplace),
            existingEvents = existing,
            fromDate = null,
        )
        assertEquals(listOf("old"), plan.toDeleteIds)
        assertNull(plan.timeMin)
        assertNull(plan.timeMax)
    }
}
