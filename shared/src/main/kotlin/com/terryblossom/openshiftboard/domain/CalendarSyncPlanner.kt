package com.terryblossom.openshiftboard.domain

import com.terryblossom.openshiftboard.model.ShiftLike
import com.terryblossom.openshiftboard.model.WorkplaceLike
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Google カレンダーへ追加する予定の下書き（RFC3339 の日時文字列とタイムゾーン ID を持つ）。 */
data class CalendarEventDraft(
    val summary: String,
    val location: String,
    val description: String,
    val startDateTime: String,
    val endDateTime: String,
    val timeZone: String = CalendarSyncPlanner.TIME_ZONE_ID,
)

/** Google カレンダーに既に存在する予定（照合に必要な最小限の情報）。 */
data class ExistingCalendarEvent(
    val id: String,
    val summary: String,
    val startInstant: Instant,
    val endInstant: Instant,
    val isAllDay: Boolean = false,
    val isCancelled: Boolean = false,
)

/** 差分同期の計画。`toCreate` のみを POST し、既存予定の変更・削除は行わない。 */
data class CalendarSyncPlan(
    val toCreate: List<CalendarEventDraft>,
    val skippedCount: Int,
    val timeMin: Instant?,
    val timeMax: Instant?,
)

/**
 * シフトから Google カレンダー予定の下書きを作り、既存予定と照合して追加分だけを計画する。
 *
 * - 予定のタイトル・場所は職場名（前後空白除去）、説明はシフトのメモ（空でなければ設定）。
 * - 開始・終了は `Asia/Tokyo` の RFC3339（`+09:00`）。翌日跨ぎは [ShiftTime.endAbsoluteMinute] に従う。
 * - 重複判定は「正規化タイトル（NFKC + trim）」「開始 Instant（epochSecond）」「終了 Instant（epochSecond）」の一致。
 * - 終日予定と `status == "cancelled"` の予定は照合対象外。
 * - 同じバッチ内の重複もスキップする。
 */
object CalendarSyncPlanner {
    const val TIME_ZONE_ID = "Asia/Tokyo"
    private val ZONE: ZoneId = ZoneId.of(TIME_ZONE_ID)
    private val RFC3339: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    fun normalizeSummary(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).trim()

    fun buildDrafts(
        shifts: List<ShiftLike>,
        workplaces: List<WorkplaceLike>,
    ): List<CalendarEventDraft> = buildDraftEntries(shifts, workplaces).map { it.draft }

    fun plan(
        shifts: List<ShiftLike>,
        workplaces: List<WorkplaceLike>,
        existingEvents: List<ExistingCalendarEvent>,
        fromDate: LocalDate? = null,
    ): CalendarSyncPlan {
        val targetShifts = if (fromDate == null) {
            shifts
        } else {
            val minEpochDay = fromDate.toEpochDay()
            shifts.filter { it.dateEpochDay >= minEpochDay }
        }
        val workplacesById = workplaces.associateBy { it.id }
        val entries = buildDraftEntries(targetShifts, workplaces)

        val seenKeys = HashSet<MatchKey>()
        for (event in existingEvents) {
            if (event.isAllDay || event.isCancelled) continue
            seenKeys.add(
                MatchKey(
                    summary = normalizeSummary(event.summary),
                    startEpochSecond = event.startInstant.epochSecond,
                    endEpochSecond = event.endInstant.epochSecond,
                ),
            )
        }

        val toCreate = ArrayList<CalendarEventDraft>()
        var skipped = 0
        for (entry in entries) {
            if (seenKeys.add(entry.matchKey)) {
                toCreate.add(entry.draft)
            } else {
                skipped++
            }
        }

        val targetDays = targetShifts
            .filter { workplacesById.containsKey(it.workplaceId) }
            .map { it.dateEpochDay }
        val timeMin: Instant?
        val timeMax: Instant?
        if (targetDays.isEmpty()) {
            timeMin = null
            timeMax = null
        } else {
            val minDay = LocalDate.ofEpochDay(targetDays.min())
            val maxDay = LocalDate.ofEpochDay(targetDays.max())
            timeMin = minDay.minusDays(1).atStartOfDay(ZONE).toInstant()
            timeMax = maxDay.plusDays(2).atStartOfDay(ZONE).toInstant()
        }

        return CalendarSyncPlan(
            toCreate = toCreate,
            skippedCount = skipped,
            timeMin = timeMin,
            timeMax = timeMax,
        )
    }

    private data class MatchKey(
        val summary: String,
        val startEpochSecond: Long,
        val endEpochSecond: Long,
    )

    private data class DraftEntry(
        val draft: CalendarEventDraft,
        val matchKey: MatchKey,
        val sortKeyDay: Long,
        val sortKeyStartMinute: Int,
        val sortKeyId: Long,
    )

    private fun buildDraftEntries(
        shifts: List<ShiftLike>,
        workplaces: List<WorkplaceLike>,
    ): List<DraftEntry> {
        val workplacesById = workplaces.associateBy { it.id }
        val entries = ArrayList<DraftEntry>()
        for (shift in shifts) {
            val workplace = workplacesById[shift.workplaceId] ?: continue
            val name = workplace.name.trim()
            val day = LocalDate.ofEpochDay(shift.dateEpochDay)
            val dayStart = day.atStartOfDay(ZONE)
            val startZdt: ZonedDateTime = dayStart.plusMinutes(shift.startMinute.toLong())
            val endAbsMinute = ShiftTime.endAbsoluteMinute(shift.startMinute, shift.endMinute)
            val endZdt: ZonedDateTime = dayStart.plusMinutes(endAbsMinute.toLong())
            val startInstant = startZdt.toInstant()
            val endInstant = endZdt.toInstant()
            val draft = CalendarEventDraft(
                summary = name,
                location = name,
                description = shift.notes.trim(),
                startDateTime = RFC3339.format(startZdt),
                endDateTime = RFC3339.format(endZdt),
                timeZone = TIME_ZONE_ID,
            )
            entries.add(
                DraftEntry(
                    draft = draft,
                    matchKey = MatchKey(
                        summary = normalizeSummary(name),
                        startEpochSecond = startInstant.epochSecond,
                        endEpochSecond = endInstant.epochSecond,
                    ),
                    sortKeyDay = shift.dateEpochDay,
                    sortKeyStartMinute = shift.startMinute,
                    sortKeyId = shift.id,
                ),
            )
        }
        return entries.sortedWith(
            compareBy({ it.sortKeyDay }, { it.sortKeyStartMinute }, { it.sortKeyId }),
        )
    }
}
