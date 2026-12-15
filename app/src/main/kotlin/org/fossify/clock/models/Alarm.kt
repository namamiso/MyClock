package org.fossify.clock.models

import androidx.annotation.Keep
import org.fossify.clock.helpers.RING_MODE_FULL_SCREEN
import org.fossify.clock.helpers.TODAY_BIT
import org.fossify.clock.helpers.TOMORROW_BIT

/**
 * An alarm repeats in exactly one of these ways:
 * - on a single calendar day ([date], "yyyy-MM-dd"),
 * - on days of the month ([monthDays], bit `day - 1` for each day 1..31),
 * - on weekdays ([days] > 0, a weekday bitmask),
 * - once, today or tomorrow ([days] is [TODAY_BIT] or [TOMORROW_BIT]).
 *
 * [startDate] and [endDate] ("yyyy-MM-dd", empty = unbounded) limit weekday and monthly repetition:
 * occurrences before [startDate] or on/after [endDate] never ring.
 *
 * [skipUntil] (epoch millis) suppresses every occurrence at or before that moment. It is how
 * "skip the next one", "off for the rest of today" and external "done for today" requests are stored.
 */
@Keep
@kotlinx.serialization.Serializable
data class Alarm(
    var id: Int,
    var timeInMinutes: Int,
    var days: Int,
    var isEnabled: Boolean,
    var vibrate: Boolean,
    var soundTitle: String,
    var soundUri: String,
    var label: String,
    var oneShot: Boolean = false,
    var date: String = "",
    var monthDays: Int = 0,
    var startDate: String = "",
    var endDate: String = "",
    var source: String = "",
    var externalId: String = "",
    var uuid: String = "",
    var updatedAt: Long = 0,
    var ringMode: Int = RING_MODE_FULL_SCREEN,
    var autoReenable: Boolean = false,
    var skipUntil: Long = 0,
) {
    fun isDated() = date.isNotEmpty()

    fun isMonthly() = !isDated() && monthDays != 0

    fun isWeekly() = !isDated() && monthDays == 0 && days > 0

    fun isRecurring() = isMonthly() || isWeekly()

    fun isToday() = !isDated() && monthDays == 0 && days == TODAY_BIT

    fun isTomorrow() = !isDated() && monthDays == 0 && days == TOMORROW_BIT

    /** True while occurrences are being skipped (see [skipUntil]). */
    fun isSkipping(nowMillis: Long = System.currentTimeMillis()) = skipUntil > nowMillis

    /** What the on/off switch should show: enabled and not currently skipped. */
    fun isActive(nowMillis: Long = System.currentTimeMillis()) = isEnabled && !isSkipping(nowMillis)
}

@Keep
data class ObfuscatedAlarm(
    var a: Int,
    var b: Int,
    var c: Int,
    var d: Boolean,
    var e: Boolean,
    var f: String,
    var g: String,
    var h: String,
    var i: Boolean = false,
) {
    fun toAlarm() = Alarm(a, b, c, d, e, f, g, h, i)
}
