package com.terryblossom.openshiftboard.domain

import com.terryblossom.openshiftboard.data.ShiftEntity
import com.terryblossom.openshiftboard.data.WorkplaceEntity
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 給与の概算計算。
 *
 * ルール:
 * - 実働分 = シフト時間 − 休憩分
 * - 深夜帯 = 22:00〜翌 05:00
 * - 深夜分 = min(深夜帯との重複分, 実働分)（休憩はまず非深夜側から差し引く）
 * - 基本給 = round(実働時間(h) × 時給)
 * - 深夜割増 = round(深夜時間(h) × 時給 × 深夜割増率(%)) / 100
 * - 交通費 = シフト 1 件ごとに加算
 * - 概算合計 = 基本給 + 深夜割増 + 交通費
 */
object SalaryCalculator {
    const val MINUTES_PER_DAY = 24 * 60
    const val NIGHT_START_MINUTE = 22 * 60
    const val NIGHT_END_MINUTE = 5 * 60

    private val NIGHT_WINDOWS = listOf(
        0 to NIGHT_END_MINUTE,
        NIGHT_START_MINUTE to MINUTES_PER_DAY,
        MINUTES_PER_DAY to MINUTES_PER_DAY + NIGHT_END_MINUTE,
    )

    data class ShiftPay(
        val spanMinutes: Int,
        val workMinutes: Int,
        val nightMinutes: Int,
        val basePay: Int,
        val nightAllowance: Int,
        val transport: Int,
        val total: Int,
    )

    data class WorkplaceSummary(
        val workplaceId: Long,
        val workplaceName: String,
        val colorArgb: Int,
        val shiftCount: Int,
        val workMinutes: Int,
        val nightMinutes: Int,
        val basePay: Int,
        val nightAllowance: Int,
        val transport: Int,
        val total: Int,
    )

    data class SalarySummary(
        val shiftCount: Int,
        val workDays: Int,
        val totalWorkMinutes: Int,
        val totalNightMinutes: Int,
        val basePay: Int,
        val nightAllowance: Int,
        val transport: Int,
        val estimatedTotal: Int,
        val byWorkplace: List<WorkplaceSummary>,
    )

    fun nightOverlapMinutes(startMinute: Int, endMinute: Int): Int {
        val endAbs = ShiftTime.endAbsoluteMinute(startMinute, endMinute)
        return NIGHT_WINDOWS.sumOf { (windowStart, windowEnd) ->
            overlap(startMinute, endAbs, windowStart, windowEnd)
        }
    }

    fun calculateShift(shift: ShiftEntity, workplace: WorkplaceEntity): ShiftPay {
        val endAbs = ShiftTime.endAbsoluteMinute(shift.startMinute, shift.endMinute)
        val span = max(0, endAbs - shift.startMinute)
        val workMinutes = (span - shift.breakMinutes).coerceIn(0, span)
        val nightMinutes = min(nightOverlapMinutes(shift.startMinute, shift.endMinute), workMinutes)

        val hourlyRate = workplace.baseHourlyRate.coerceAtLeast(0)
        val nightPercent = workplace.nightPremiumPercent.coerceIn(0, 100)
        val basePay = (workMinutes / 60.0 * hourlyRate).roundToInt()
        val nightAllowance = (nightMinutes / 60.0 * hourlyRate * nightPercent / 100.0).roundToInt()
        val transport = workplace.transportAllowance.coerceAtLeast(0)

        return ShiftPay(
            spanMinutes = span,
            workMinutes = workMinutes,
            nightMinutes = nightMinutes,
            basePay = basePay,
            nightAllowance = nightAllowance,
            transport = transport,
            total = basePay + nightAllowance + transport,
        )
    }

    fun summarize(
        shifts: List<ShiftEntity>,
        workplaces: Map<Long, WorkplaceEntity>,
    ): SalarySummary {
        var shiftCount = 0
        val workDays = mutableSetOf<Long>()
        var totalWork = 0
        var totalNight = 0
        var basePay = 0
        var nightAllowance = 0
        var transport = 0
        val byWorkplace = linkedMapOf<Long, WorkplaceSummary>()

        for (shift in shifts) {
            val workplace = workplaces[shift.workplaceId] ?: continue
            val pay = calculateShift(shift, workplace)
            shiftCount++
            workDays.add(shift.dateEpochDay)
            totalWork += pay.workMinutes
            totalNight += pay.nightMinutes
            basePay += pay.basePay
            nightAllowance += pay.nightAllowance
            transport += pay.transport

            val existing = byWorkplace[workplace.id]
            byWorkplace[workplace.id] = WorkplaceSummary(
                workplaceId = workplace.id,
                workplaceName = workplace.name,
                colorArgb = workplace.colorArgb,
                shiftCount = (existing?.shiftCount ?: 0) + 1,
                workMinutes = (existing?.workMinutes ?: 0) + pay.workMinutes,
                nightMinutes = (existing?.nightMinutes ?: 0) + pay.nightMinutes,
                basePay = (existing?.basePay ?: 0) + pay.basePay,
                nightAllowance = (existing?.nightAllowance ?: 0) + pay.nightAllowance,
                transport = (existing?.transport ?: 0) + pay.transport,
                total = (existing?.total ?: 0) + pay.total,
            )
        }

        return SalarySummary(
            shiftCount = shiftCount,
            workDays = workDays.size,
            totalWorkMinutes = totalWork,
            totalNightMinutes = totalNight,
            basePay = basePay,
            nightAllowance = nightAllowance,
            transport = transport,
            estimatedTotal = basePay + nightAllowance + transport,
            byWorkplace = byWorkplace.values.toList(),
        )
    }

    private fun overlap(start: Int, end: Int, windowStart: Int, windowEnd: Int): Int =
        max(0, min(end, windowEnd) - max(start, windowStart))
}
