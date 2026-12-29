package com.terryblossom.openshiftboard.domain

import com.terryblossom.openshiftboard.model.ShiftRecord
import com.terryblossom.openshiftboard.model.WorkplaceRecord
import org.junit.Assert.assertEquals
import org.junit.Test

class SalaryCalculatorTest {
    private val cafe = WorkplaceRecord(
        id = 1L,
        name = "カフェ",
        colorArgb = 0xFF2563EB.toInt(),
        baseHourlyRate = 1200,
        nightPremiumPercent = 25,
        transportAllowance = 500,
        payPeriodCloseDay = 31,
    )

    private fun shift(
        start: String,
        end: String,
        breakMinutes: Int = 0,
        dateEpochDay: Long = 20_000L,
        workplaceId: Long = 1L,
    ): ShiftRecord = ShiftRecord(
        workplaceId = workplaceId,
        dateEpochDay = dateEpochDay,
        startMinute = requireNotNull(ShiftTime.parseClock(start)),
        endMinute = requireNotNull(ShiftTime.parseClock(end)),
        breakMinutes = breakMinutes,
    )

    @Test
    fun dayShift_calculatesBasePayAndTransport() {
        val pay = SalaryCalculator.calculateShift(shift("9:00", "17:00", breakMinutes = 60), cafe)

        assertEquals(480, pay.spanMinutes)
        assertEquals(420, pay.workMinutes)
        assertEquals(0, pay.nightMinutes)
        assertEquals(8400, pay.basePay)
        assertEquals(0, pay.nightAllowance)
        assertEquals(500, pay.transport)
        assertEquals(8900, pay.total)
    }

    @Test
    fun nightShift_allHoursAreNightAndPremiumIsAdded() {
        val pay = SalaryCalculator.calculateShift(shift("22:00", "5:00"), cafe)

        assertEquals(420, pay.spanMinutes)
        assertEquals(420, pay.workMinutes)
        assertEquals(420, pay.nightMinutes)
        assertEquals(8400, pay.basePay)
        assertEquals(2100, pay.nightAllowance)
        assertEquals(500, pay.transport)
        assertEquals(11000, pay.total)
    }

    @Test
    fun eveningShift_onlyHoursAfter22AreNight() {
        val pay = SalaryCalculator.calculateShift(shift("18:00", "23:00"), cafe)

        assertEquals(300, pay.workMinutes)
        assertEquals(60, pay.nightMinutes)
        assertEquals(6000, pay.basePay)
        assertEquals(300, pay.nightAllowance)
        assertEquals(6800, pay.total)
    }

    @Test
    fun earlyMorningShift_isTreatedAsNight() {
        val pay = SalaryCalculator.calculateShift(shift("0:00", "5:00"), cafe)

        assertEquals(300, pay.workMinutes)
        assertEquals(300, pay.nightMinutes)
        assertEquals(6000, pay.basePay)
        assertEquals(1500, pay.nightAllowance)
        assertEquals(8000, pay.total)
    }

    @Test
    fun breakIsDeductedFromDaytimeBeforeNight() {
        // 20:00-05:00 = 9h (night 22:00-05:00 = 7h), break 60 min -> work 8h, night 7h
        val pay = SalaryCalculator.calculateShift(shift("20:00", "5:00", breakMinutes = 60), cafe)

        assertEquals(480, pay.workMinutes)
        assertEquals(420, pay.nightMinutes)
        assertEquals(9600, pay.basePay)
        assertEquals(2100, pay.nightAllowance)
        assertEquals(12200, pay.total)
    }

    @Test
    fun breakReducesNightWhenBreakExceedsNonNightHours() {
        // 22:00-05:00 = 7h all night, break 60 min -> work 6h, night 6h
        val pay = SalaryCalculator.calculateShift(shift("22:00", "5:00", breakMinutes = 60), cafe)

        assertEquals(360, pay.workMinutes)
        assertEquals(360, pay.nightMinutes)
        assertEquals(7200, pay.basePay)
        assertEquals(1800, pay.nightAllowance)
        assertEquals(9500, pay.total)
    }

    @Test
    fun zeroNightPremiumRate_producesNoNightAllowance() {
        val workplace = cafe.copy(nightPremiumPercent = 0)
        val pay = SalaryCalculator.calculateShift(shift("22:00", "5:00"), workplace)

        assertEquals(420, pay.nightMinutes)
        assertEquals(0, pay.nightAllowance)
        assertEquals(8900, pay.total)
    }

    @Test
    fun customNightPremiumRate_isApplied() {
        val workplace = cafe.copy(nightPremiumPercent = 35)
        val pay = SalaryCalculator.calculateShift(shift("22:00", "5:00"), workplace)

        assertEquals(2940, pay.nightAllowance)
        assertEquals(8400 + 2940 + 500, pay.total)
    }

    @Test
    fun amountsAreRoundedToNearestYen() {
        val workplace = cafe.copy(baseHourlyRate = 1000, transportAllowance = 0)

        val dayPay = SalaryCalculator.calculateShift(shift("9:00", "9:10"), workplace)
        assertEquals(167, dayPay.basePay) // 10/60 * 1000 = 166.67
        assertEquals(167, dayPay.total)

        val nightPay = SalaryCalculator.calculateShift(shift("22:00", "22:10"), workplace)
        assertEquals(167, nightPay.basePay)
        assertEquals(42, nightPay.nightAllowance) // 10/60 * 1000 * 25% = 41.67
        assertEquals(209, nightPay.total)
    }

    @Test
    fun transportAllowanceIsAddedPerShift() {
        val shifts = listOf(
            shift("9:00", "17:00", breakMinutes = 60),
            shift("17:00", "21:00"),
        )
        val summary = SalaryCalculator.summarize(shifts, mapOf(cafe.id to cafe))

        assertEquals(2, summary.shiftCount)
        assertEquals(1, summary.workDays)
        assertEquals(1000, summary.transport)
        assertEquals(14200, summary.estimatedTotal)
    }

    @Test
    fun summarize_aggregatesMonthlyTotalsAndWorkplaceBreakdown() {
        val konbini = WorkplaceRecord(
            id = 2L,
            name = "コンビニ",
            colorArgb = 0xFF0D9488.toInt(),
            baseHourlyRate = 1500,
            nightPremiumPercent = 30,
            transportAllowance = 0,
        )
        val shifts = listOf(
            shift("9:00", "17:00", breakMinutes = 60, dateEpochDay = 20_365L, workplaceId = 1L),
            shift("18:00", "23:00", dateEpochDay = 20_365L, workplaceId = 1L),
            shift("22:00", "5:00", dateEpochDay = 20_366L, workplaceId = 2L),
        )
        val workplaces = mapOf(cafe.id to cafe, konbini.id to konbini)

        val summary = SalaryCalculator.summarize(shifts, workplaces)

        assertEquals(3, summary.shiftCount)
        assertEquals(2, summary.workDays)
        assertEquals(1140, summary.totalWorkMinutes)
        assertEquals(480, summary.totalNightMinutes)
        assertEquals(24900, summary.basePay)
        assertEquals(3450, summary.nightAllowance)
        assertEquals(1000, summary.transport)
        assertEquals(29350, summary.estimatedTotal)

        assertEquals(2, summary.byWorkplace.size)
        val cafeSummary = summary.byWorkplace.first { it.workplaceId == 1L }
        assertEquals("カフェ", cafeSummary.workplaceName)
        assertEquals(2, cafeSummary.shiftCount)
        assertEquals(720, cafeSummary.workMinutes)
        assertEquals(60, cafeSummary.nightMinutes)
        assertEquals(14400, cafeSummary.basePay)
        assertEquals(300, cafeSummary.nightAllowance)
        assertEquals(1000, cafeSummary.transport)
        assertEquals(15700, cafeSummary.total)

        val konbiniSummary = summary.byWorkplace.first { it.workplaceId == 2L }
        assertEquals("コンビニ", konbiniSummary.workplaceName)
        assertEquals(1, konbiniSummary.shiftCount)
        assertEquals(420, konbiniSummary.workMinutes)
        assertEquals(420, konbiniSummary.nightMinutes)
        assertEquals(10500, konbiniSummary.basePay)
        assertEquals(3150, konbiniSummary.nightAllowance)
        assertEquals(0, konbiniSummary.transport)
        assertEquals(13650, konbiniSummary.total)
    }

    @Test
    fun summarize_ignoresShiftsWhoseWorkplaceIsMissing() {
        val shifts = listOf(
            shift("9:00", "17:00", breakMinutes = 60, workplaceId = 999L),
            shift("9:00", "13:00", workplaceId = 1L),
        )
        val summary = SalaryCalculator.summarize(shifts, mapOf(cafe.id to cafe))

        assertEquals(1, summary.shiftCount)
        assertEquals(1, summary.byWorkplace.size)
        assertEquals(4 * 1200 + 500, summary.estimatedTotal)
    }

    @Test
    fun summarize_emptyListReturnsZeros() {
        val summary = SalaryCalculator.summarize(emptyList(), emptyMap())

        assertEquals(0, summary.shiftCount)
        assertEquals(0, summary.workDays)
        assertEquals(0, summary.totalWorkMinutes)
        assertEquals(0, summary.totalNightMinutes)
        assertEquals(0, summary.basePay)
        assertEquals(0, summary.nightAllowance)
        assertEquals(0, summary.transport)
        assertEquals(0, summary.estimatedTotal)
        assertEquals(0, summary.byWorkplace.size)
    }
}
