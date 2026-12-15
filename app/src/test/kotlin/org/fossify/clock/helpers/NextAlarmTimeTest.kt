package org.fossify.clock.helpers

import org.fossify.clock.models.Alarm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class NextAlarmTimeTest {
    // 2026-12-15 is a Tuesday. Weekday bits: Monday = bit 0 ... Sunday = bit 6.
    private val monday = 1 shl 0
    private val tuesday = 1 shl 1
    private val friday = 1 shl 4

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Calendar {
        return Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, minute)
        }
    }

    private fun alarm(
        hour: Int,
        minute: Int = 0,
        days: Int = 0,
        monthDays: Int = 0,
        date: String = "",
        startDate: String = "",
        endDate: String = "",
        skipUntil: Long = 0,
    ) = Alarm(
        id = 1,
        timeInMinutes = hour * 60 + minute,
        days = days,
        isEnabled = true,
        vibrate = false,
        soundTitle = "",
        soundUri = "",
        label = "",
        date = date,
        monthDays = monthDays,
        startDate = startDate,
        endDate = endDate,
        skipUntil = skipUntil,
    )

    private fun monthDayBits(vararg days: Int) = days.fold(0) { bits, day -> bits or (1 shl (day - 1)) }

    private fun assertRingsAt(expected: Calendar, alarm: Alarm, now: Calendar) {
        assertEquals(expected.time, getTimeOfNextAlarm(alarm, now)?.time)
    }

    private val now = at(2026, 12, 15, 12, 0)

    @Test
    fun weeklyAlarmLaterTodayRingsToday() {
        assertRingsAt(at(2026, 12, 15, 18, 0), alarm(18, days = tuesday), now)
    }

    @Test
    fun weeklyAlarmEarlierTodayWaitsAWeek() {
        assertRingsAt(at(2026, 12, 22, 7, 0), alarm(7, days = tuesday), now)
    }

    @Test
    fun weeklyAlarmPicksTheNearestSelectedDay() {
        assertRingsAt(at(2026, 12, 18, 7, 0), alarm(7, days = monday or friday), now)
    }

    @Test
    fun monthlyAlarmRingsOnTheNextSelectedDay() {
        assertRingsAt(at(2026, 12, 20, 7, 0), alarm(7, monthDays = monthDayBits(1, 20)), now)
        assertRingsAt(at(2027, 1, 1, 7, 0), alarm(7, monthDays = monthDayBits(1, 15)), now)
    }

    @Test
    fun monthlyAlarmSkipsMonthsWithoutThatDay() {
        // After January 31 comes March 31: February has no 31st.
        val afterJanuary = at(2027, 1, 31, 12, 0)
        assertRingsAt(at(2027, 3, 31, 7, 0), alarm(7, monthDays = monthDayBits(31)), afterJanuary)
    }

    @Test
    fun monthlyDaysWinOverWeekdays() {
        val both = alarm(18, days = tuesday, monthDays = monthDayBits(20))
        assertRingsAt(at(2026, 12, 20, 18, 0), both, now)
    }

    @Test
    fun datedAlarmRingsOnItsDayOnly() {
        assertRingsAt(at(2026, 12, 24, 9, 30), alarm(9, 30, date = "2026-12-24"), now)
        assertRingsAt(at(2026, 12, 15, 18, 0), alarm(18, date = "2026-12-15"), now)
        assertNull(getTimeOfNextAlarm(alarm(7, date = "2026-12-15"), now))
        assertNull(getTimeOfNextAlarm(alarm(7, date = "2026-12-01"), now))
        assertNull(getTimeOfNextAlarm(alarm(7, date = "2026-02-30"), now))
    }

    @Test
    fun startDateHoldsBackEarlierOccurrences() {
        val weekly = alarm(18, days = tuesday, startDate = "2026-12-20")
        assertRingsAt(at(2026, 12, 22, 18, 0), weekly, now)

        val everyDay = alarm(18, days = 0b1111111, startDate = "2027-06-01")
        assertRingsAt(at(2027, 6, 1, 18, 0), everyDay, now)
    }

    @Test
    fun endDateItselfIsNotIncluded() {
        val everyDay = 0b1111111
        assertRingsAt(at(2026, 12, 15, 18, 0), alarm(18, days = everyDay, endDate = "2026-12-16"), now)
        assertNull(getTimeOfNextAlarm(alarm(18, days = everyDay, endDate = "2026-12-15"), now))
        // 07:00 today has passed and tomorrow is the end date, so nothing is left.
        assertNull(getTimeOfNextAlarm(alarm(7, days = everyDay, endDate = "2026-12-16"), now))
        assertNull(getTimeOfNextAlarm(alarm(7, monthDays = monthDayBits(20), endDate = "2026-12-20"), now))
    }

    @Test
    fun skipUntilPassesOverOccurrencesUpToThatMoment() {
        val everyDay = 0b1111111
        val restOfToday = getEndOfDayMillis(now)
        assertRingsAt(at(2026, 12, 16, 18, 0), alarm(18, days = everyDay, skipUntil = restOfToday), now)

        val skipNext = at(2026, 12, 15, 18, 0).timeInMillis
        assertRingsAt(at(2026, 12, 16, 18, 0), alarm(18, days = everyDay, skipUntil = skipNext), now)
        assertRingsAt(at(2026, 12, 22, 18, 0), alarm(18, days = tuesday, skipUntil = skipNext), now)

        // A skip that already lies in the past changes nothing.
        val old = at(2026, 12, 1, 0, 0).timeInMillis
        assertRingsAt(at(2026, 12, 15, 18, 0), alarm(18, days = everyDay, skipUntil = old), now)
    }

    @Test
    fun oneTimeAlarmsKeepTheirOldBehaviour() {
        assertRingsAt(at(2026, 12, 15, 18, 0), alarm(18, days = TODAY_BIT), now)
        assertRingsAt(at(2026, 12, 16, 7, 0), alarm(7, days = TOMORROW_BIT), now)
        assertNull(getTimeOfNextAlarm(alarm(7, days = 0), now))
    }

    @Test
    fun dateKeysAcceptOnlyRealDates() {
        assertEquals(20261215, parseDateKey("2026-12-15"))
        assertEquals(20280229, parseDateKey("2028-02-29"))
        assertNull(parseDateKey("2027-02-29"))
        assertNull(parseDateKey("2026-13-01"))
        assertNull(parseDateKey("15/12/2026"))
        assertNull(parseDateKey(""))
    }
}
