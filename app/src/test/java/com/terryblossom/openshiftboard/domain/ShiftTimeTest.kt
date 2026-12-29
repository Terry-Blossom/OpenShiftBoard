package com.terryblossom.openshiftboard.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShiftTimeTest {
    @Test
    fun endAbsoluteMinute_crossesMidnightWhenEndIsBeforeStart() {
        assertEquals(29 * 60, ShiftTime.endAbsoluteMinute(22 * 60, 5 * 60))
        assertEquals(17 * 60, ShiftTime.endAbsoluteMinute(9 * 60, 17 * 60))
        assertEquals(17 * 60, ShiftTime.endAbsoluteMinute(16 * 60, 17 * 60))
    }

    @Test
    fun spanMinutes_handlesOvernightAndEqualTimes() {
        assertEquals(420, ShiftTime.spanMinutes(22 * 60, 5 * 60))
        assertEquals(480, ShiftTime.spanMinutes(9 * 60, 17 * 60))
        assertEquals(0, ShiftTime.spanMinutes(9 * 60, 9 * 60))
    }

    @Test
    fun formatHelpers_produceExpectedLabels() {
        assertEquals("00:00", ShiftTime.formatClockPadded(0))
        assertEquals("09:05", ShiftTime.formatClockPadded(9 * 60 + 5))
        assertEquals("9:05", ShiftTime.formatClockShort(9 * 60 + 5))
        assertEquals("翌05:00", ShiftTime.formatEndLabel(22 * 60, 5 * 60))
        assertEquals("17:00", ShiftTime.formatEndLabel(9 * 60, 17 * 60))
        assertEquals("9-17", ShiftTime.compactRange(9 * 60, 17 * 60))
        assertEquals("22-翌5", ShiftTime.compactRange(22 * 60, 5 * 60))
        assertEquals("17:30-22", ShiftTime.compactRange(17 * 60 + 30, 22 * 60))
    }

    @Test
    fun parseClock_acceptsValidAndRejectsInvalid() {
        assertEquals(9 * 60 + 5, ShiftTime.parseClock("9:05"))
        assertEquals(9 * 60 + 5, ShiftTime.parseClock("09:05"))
        assertEquals(23 * 60 + 59, ShiftTime.parseClock("23:59"))
        assertNull(ShiftTime.parseClock("24:00"))
        assertNull(ShiftTime.parseClock("12:60"))
        assertNull(ShiftTime.parseClock("9:5"))
        assertNull(ShiftTime.parseClock("abc"))
        assertNull(ShiftTime.parseClock(""))
    }
}
