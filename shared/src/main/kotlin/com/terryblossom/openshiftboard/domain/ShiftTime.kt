package com.terryblossom.openshiftboard.domain

import java.util.Locale

object ShiftTime {
    const val MINUTES_PER_DAY = 24 * 60

    /** 終了時刻が開始時刻より前なら翌日跨ぎとして扱う。同一時刻は 0 分。 */
    fun endAbsoluteMinute(startMinute: Int, endMinute: Int): Int =
        if (endMinute < startMinute) endMinute + MINUTES_PER_DAY else endMinute

    fun spanMinutes(startMinute: Int, endMinute: Int): Int =
        (endAbsoluteMinute(startMinute, endMinute) - startMinute).coerceAtLeast(0)

    fun formatClockPadded(minuteOfDay: Int): String {
        val normalized = normalize(minuteOfDay)
        return String.format(Locale.US, "%02d:%02d", normalized / 60, normalized % 60)
    }

    fun formatClockShort(minuteOfDay: Int): String {
        val normalized = normalize(minuteOfDay)
        return String.format(Locale.US, "%d:%02d", normalized / 60, normalized % 60)
    }

    fun formatEndLabel(startMinute: Int, endMinute: Int): String {
        val endAbs = endAbsoluteMinute(startMinute, endMinute)
        return if (endAbs >= MINUTES_PER_DAY) {
            "翌" + formatClockPadded(endAbs - MINUTES_PER_DAY)
        } else {
            formatClockPadded(endAbs)
        }
    }

    fun formatRange(startMinute: Int, endMinute: Int): String =
        "${formatClockShort(startMinute)}–${formatEndLabel(startMinute, endMinute)}"

    /** カレンダーセル用の短い表記（例: 9-17, 17:30-22, 22-翌5）。 */
    fun compactRange(startMinute: Int, endMinute: Int): String {
        val startH = startMinute / 60
        val startM = startMinute % 60
        val endAbs = endAbsoluteMinute(startMinute, endMinute)
        val endH = (endAbs / 60) % 24
        val endM = endAbs % 60
        val startLabel = if (startM == 0) "$startH" else String.format(Locale.US, "%d:%02d", startH, startM)
        val endLabel = if (endAbs >= MINUTES_PER_DAY) {
            "翌$endH"
        } else if (endM == 0) {
            "$endH"
        } else {
            String.format(Locale.US, "%d:%02d", endH, endM)
        }
        return "$startLabel-$endLabel"
    }

    private val CLOCK_REGEX = Regex("""^(\d{1,2}):(\d{2})$""")

    fun parseClock(text: String): Int? {
        val match = CLOCK_REGEX.matchEntire(text.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    private fun normalize(minuteOfDay: Int): Int =
        ((minuteOfDay % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
}
