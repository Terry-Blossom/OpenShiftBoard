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
    val privateProperties: Map<String, String> = CalendarSyncPlanner.OSB_PRIVATE_PROPERTIES,
)

/** Google カレンダーに既に存在する予定（照合に必要な最小限の情報）。 */
data class ExistingCalendarEvent(
    val id: String,
    val summary: String,
    val startInstant: Instant,
    val endInstant: Instant,
    val isAllDay: Boolean = false,
    val isCancelled: Boolean = false,
    val privateProperties: Map<String, String> = emptyMap(),
) {
    /** OpenShiftBoard が作成・管理する印（`extendedProperties.private.osb == "1"`）が付いているか。 */
    val isOsbManaged: Boolean
        get() = privateProperties[CalendarSyncPlanner.OSB_MARKER_KEY] == CalendarSyncPlanner.OSB_MARKER_VALUE
}

/** 既存予定の時刻を更新する内容。タイトル・場所・説明は送らず、OSB 管理印だけを付ける。 */
data class CalendarEventUpdate(
    val eventId: String,
    val startDateTime: String,
    val endDateTime: String,
    val timeZone: String = CalendarSyncPlanner.TIME_ZONE_ID,
    val privateProperties: Map<String, String> = CalendarSyncPlanner.OSB_PRIVATE_PROPERTIES,
)

/** 差分同期の計画。`toCreate` を POST、`toUpdate` を PATCH、`toDeleteIds` を DELETE する。 */
data class CalendarSyncPlan(
    val toCreate: List<CalendarEventDraft>,
    val skippedCount: Int,
    val timeMin: Instant?,
    val timeMax: Instant?,
    val toUpdate: List<CalendarEventUpdate> = emptyList(),
    val toDeleteIds: List<String> = emptyList(),
)

/**
 * シフトから Google カレンダー予定の下書きを作り、既存予定と照合して追加・更新・削除を計画する。
 *
 * - 予定のタイトル・場所は職場名（前後空白除去）、説明はシフトのメモ（空でなければ設定）。
 * - 開始・終了は `Asia/Tokyo` の RFC3339（`+09:00`）。翌日跨ぎは [ShiftTime.endAbsoluteMinute] に従う。
 * - 追加する予定には `extendedProperties.private.osb = "1"` を付ける。
 * - 管理対象は「時刻付き」「未キャンセル」「タイトル（NFKC + trim）が登録済み職場名と一致」の予定だけ。
 *   終日予定・キャンセル済み予定・タイトル不一致の予定・他職場の予定には一切触らない。
 * - `fromDate != null` のときは、その日以降のシフトと、その日以降に始まる既存予定だけを対象にする（過去は触らない）。
 * - 同じバッチ内の完全重複シフト（タイトル＋開始＋終了が同じ）はスキップする。
 * - 同じ日・同じ職場名のグループ内で、完全一致 → 開始一致（終了時刻変更）→ 残りを時刻順に 1 対 1 対応付け、
 *   の順で更新対象を決め、余ったシフトは追加、余った既存予定は削除とする。
 */
object CalendarSyncPlanner {
    const val TIME_ZONE_ID = "Asia/Tokyo"
    const val OSB_MARKER_KEY = "osb"
    const val OSB_MARKER_VALUE = "1"
    val OSB_PRIVATE_PROPERTIES: Map<String, String> = mapOf(OSB_MARKER_KEY to OSB_MARKER_VALUE)

    /** `fromDate` があるときに既存予定を探す最小の先読み日数（最後のシフトを削除した場合も拾えるように）。 */
    private const val FUTURE_SEARCH_DAYS = 400L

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

        // 1) 同じバッチ内の完全重複シフトを除外する（先に並ぶもの＝日付・開始・ID 順の先頭を採用）。
        val seenKeys = HashSet<MatchKey>()
        val uniqueEntries = ArrayList<DraftEntry>()
        var skipped = 0
        for (entry in entries) {
            if (seenKeys.add(entry.matchKey)) {
                uniqueEntries.add(entry)
            } else {
                skipped++
            }
        }

        // 2) 管理対象の既存予定を集める。終日・キャンセル済み・タイトル不一致・過去の予定は対象外。
        val managedNames = workplaces.map { normalizeSummary(it.name) }.toHashSet()
        val existingByGroup = LinkedHashMap<GroupKey, MutableList<ExistingCalendarEvent>>()
        for (event in existingEvents) {
            if (event.isAllDay || event.isCancelled) continue
            val summary = normalizeSummary(event.summary)
            if (summary !in managedNames) continue
            val eventDate = event.startInstant.atZone(ZONE).toLocalDate()
            if (fromDate != null && eventDate < fromDate) continue
            existingByGroup.getOrPut(GroupKey(eventDate, summary)) { ArrayList() }.add(event)
        }

        val shiftsByGroup = LinkedHashMap<GroupKey, MutableList<DraftEntry>>()
        for (entry in uniqueEntries) {
            shiftsByGroup.getOrPut(entry.groupKey) { ArrayList() }.add(entry)
        }

        val toUpdate = ArrayList<OrderedUpdate>()
        val leftovers = ArrayList<DraftEntry>()
        val toDeleteIds = ArrayList<String>()

        val groupKeys = (shiftsByGroup.keys + existingByGroup.keys).distinct()
            .sortedWith(compareBy({ it.date }, { it.summary }))
        for (key in groupKeys) {
            val groupShifts = (shiftsByGroup[key] ?: emptyList()).sortedWith(
                compareBy({ it.startInstant.epochSecond }, { it.endInstant.epochSecond }, { it.sortKeyId }),
            )
            val remainingEvents = (existingByGroup[key] ?: emptyList()).sortedWith(
                compareBy({ it.startInstant.epochSecond }, { if (it.isOsbManaged) 0 else 1 }, { it.id }),
            ).toMutableList()
            val notExact = ArrayList<DraftEntry>()

            // 2-1) 開始・終了が両方一致する組は何もせずスキップ。
            for (shiftEntry in groupShifts) {
                val index = remainingEvents.indexOfFirst { event ->
                    event.startInstant.epochSecond == shiftEntry.startInstant.epochSecond &&
                        event.endInstant.epochSecond == shiftEntry.endInstant.epochSecond
                }
                if (index >= 0) {
                    remainingEvents.removeAt(index)
                    skipped++
                } else {
                    notExact.add(shiftEntry)
                }
            }

            // 2-2) 開始が一致する組を優先して終了時刻だけを更新する。
            val unmatchedShifts = ArrayList<DraftEntry>()
            for (shiftEntry in notExact) {
                val index = remainingEvents.indexOfFirst { it.startInstant.epochSecond == shiftEntry.startInstant.epochSecond }
                if (index >= 0) {
                    val event = remainingEvents.removeAt(index)
                    toUpdate.add(OrderedUpdate.forEntry(shiftEntry, event))
                } else {
                    unmatchedShifts.add(shiftEntry)
                }
            }

            // 2-3) 残りを時刻順（開始昇順、同値なら isOsbManaged 優先、さらに ID 昇順）に 1 対 1 で対応付ける。
            val sortedShifts = unmatchedShifts.sortedWith(
                compareBy({ it.startInstant.epochSecond }, { it.sortKeyId }),
            )
            val pairCount = minOf(sortedShifts.size, remainingEvents.size)
            for (i in 0 until pairCount) {
                toUpdate.add(OrderedUpdate.forEntry(sortedShifts[i], remainingEvents[i]))
            }

            // 2-4) 余ったシフトは新規追加。
            for (i in pairCount until sortedShifts.size) {
                leftovers.add(sortedShifts[i])
            }
            // 2-5) 余った既存予定は削除（管理対象として集めた時点で fromDate 以降のみ）。
            for (i in pairCount until remainingEvents.size) {
                toDeleteIds.add(remainingEvents[i].id)
            }
        }

        val sortedLeftovers = leftovers.sortedWith(
            compareBy({ it.sortKeyDay }, { it.sortKeyStartMinute }, { it.sortKeyId }),
        )
        val sortedUpdates = toUpdate.sortedWith(
            compareBy({ it.sortKeyDay }, { it.sortKeyStartMinute }, { it.sortKeyId }, { it.eventId }),
        ).map { it.update }

        val targetDays = targetShifts
            .filter { workplacesById.containsKey(it.workplaceId) }
            .map { it.dateEpochDay }
        val timeMin: Instant?
        val timeMax: Instant?
        if (fromDate != null) {
            // 対象シフトが 0 件（最後のシフトを削除した場合など）でも既存予定を拾って削除できる範囲を返す。
            timeMin = fromDate.minusDays(1).atStartOfDay(ZONE).toInstant()
            val maxShiftDay = targetDays.maxOrNull()?.let { LocalDate.ofEpochDay(it) } ?: fromDate
            val upperDay = maxOf(fromDate.plusDays(FUTURE_SEARCH_DAYS), maxShiftDay.plusDays(2))
            timeMax = upperDay.atStartOfDay(ZONE).toInstant()
        } else if (targetDays.isEmpty()) {
            timeMin = null
            timeMax = null
        } else {
            val minDay = LocalDate.ofEpochDay(targetDays.minOrNull()!!)
            val maxDay = LocalDate.ofEpochDay(targetDays.maxOrNull()!!)
            timeMin = minDay.minusDays(1).atStartOfDay(ZONE).toInstant()
            timeMax = maxDay.plusDays(2).atStartOfDay(ZONE).toInstant()
        }

        return CalendarSyncPlan(
            toCreate = sortedLeftovers.map { it.draft },
            skippedCount = skipped,
            timeMin = timeMin,
            timeMax = timeMax,
            toUpdate = sortedUpdates,
            toDeleteIds = toDeleteIds,
        )
    }

    private data class MatchKey(
        val summary: String,
        val startEpochSecond: Long,
        val endEpochSecond: Long,
    )

    private data class GroupKey(
        val date: LocalDate,
        val summary: String,
    )

    private data class DraftEntry(
        val draft: CalendarEventDraft,
        val matchKey: MatchKey,
        val groupKey: GroupKey,
        val startInstant: Instant,
        val endInstant: Instant,
        val sortKeyDay: Long,
        val sortKeyStartMinute: Int,
        val sortKeyId: Long,
    )

    private data class OrderedUpdate(
        val sortKeyDay: Long,
        val sortKeyStartMinute: Int,
        val sortKeyId: Long,
        val eventId: String,
        val startInstant: Instant,
        val update: CalendarEventUpdate,
    ) {
        companion object {
            fun forEntry(entry: DraftEntry, event: ExistingCalendarEvent) = OrderedUpdate(
                sortKeyDay = entry.sortKeyDay,
                sortKeyStartMinute = entry.sortKeyStartMinute,
                sortKeyId = entry.sortKeyId,
                eventId = event.id,
                startInstant = entry.startInstant,
                update = CalendarEventUpdate(
                    eventId = event.id,
                    startDateTime = entry.draft.startDateTime,
                    endDateTime = entry.draft.endDateTime,
                    timeZone = entry.draft.timeZone,
                    privateProperties = OSB_PRIVATE_PROPERTIES,
                ),
            )
        }
    }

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
            val normalizedName = normalizeSummary(name)
            entries.add(
                DraftEntry(
                    draft = draft,
                    matchKey = MatchKey(
                        summary = normalizedName,
                        startEpochSecond = startInstant.epochSecond,
                        endEpochSecond = endInstant.epochSecond,
                    ),
                    groupKey = GroupKey(date = day, summary = normalizedName),
                    startInstant = startInstant,
                    endInstant = endInstant,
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
