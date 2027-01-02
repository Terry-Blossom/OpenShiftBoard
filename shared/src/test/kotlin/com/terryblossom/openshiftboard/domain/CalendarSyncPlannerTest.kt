package com.terryblossom.openshiftboard.domain

import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import org.junit.Assert.assertEquals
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
        // 2027-01-14 00:00 +09:00 = 2027-01-13T15:00:00Z
        assertEquals(Instant.parse("2027-01-13T15:00:00Z"), plan.timeMax)
    }

    @Test
    fun fromDate_allPastShiftsReturnsEmptyPlanWithNullRange() {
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
        assertEquals(0, plan.skippedCount)
        assertNull(plan.timeMin)
        assertNull(plan.timeMax)
    }
}
