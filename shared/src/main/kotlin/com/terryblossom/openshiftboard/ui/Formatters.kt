package com.terryblossom.openshiftboard.ui

import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

fun formatYen(amount: Int): String =
    "¥" + NumberFormat.getNumberInstance(Locale.JAPAN).format(amount)

fun formatDuration(minutes: Int): String {
    val safe = minutes.coerceAtLeast(0)
    val hours = safe / 60
    val mins = safe % 60
    return if (mins == 0) "${hours}時間" else "${hours}時間${mins}分"
}

fun formatMonth(month: YearMonth): String = "${month.year}年${month.monthValue}月"

private val WEEKDAY_KANJI = listOf("月", "火", "水", "木", "金", "土", "日")

fun weekdayKanji(date: LocalDate): String = WEEKDAY_KANJI[date.dayOfWeek.value - 1]

fun formatDateLong(date: LocalDate): String =
    "${date.year}年${date.monthValue}月${date.dayOfMonth}日（${weekdayKanji(date)}）"

fun closeDayLabel(day: Int): String = if (day >= 31) "末日" else "${day}日"
