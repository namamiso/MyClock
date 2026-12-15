package org.fossify.clock.helpers

import android.content.Context
import org.fossify.clock.extensions.alarmController
import org.fossify.clock.extensions.createNewAlarm
import org.fossify.clock.extensions.dbHelper
import org.fossify.clock.extensions.updateWidgets
import org.fossify.clock.models.Alarm
import org.fossify.clock.models.AlarmEvent
import org.greenrobot.eventbus.EventBus

/**
 * The one place where alarms are created, changed and deleted on behalf of other apps.
 * Both the content provider (morrowa) and the command receiver (Tasker) go through here,
 * so they accept the same fields and apply the same checks.
 *
 * Every value arrives as text; [Fields] hides whether it came from ContentValues or Intent extras.
 */
object ExternalAlarms {
    // identity
    const val ID = "id"
    const val UUID = "uuid"
    const val SOURCE = "source"
    const val EXTERNAL_ID = "external_id"

    // when it rings
    const val TIME_IN_MINUTES = "time_in_minutes"   // 0..1439
    const val TIME = "time"                         // "HH:mm", alternative to time_in_minutes
    const val DAYS = "days"                         // weekday bitmask, Monday = 1 ... Sunday = 64
    const val WEEKDAYS = "weekdays"                 // "1,3,5" with 1 = Monday ... 7 = Sunday, alternative to days
    const val MONTH_DAYS = "month_days"             // bitmask, bit (day - 1)
    const val MONTH_DAY_LIST = "month_day_list"     // "1,15", alternative to month_days
    const val DATE = "date"                         // "yyyy-MM-dd"
    const val START_DATE = "start_date"
    const val END_DATE = "end_date"
    const val SKIP_UNTIL = "skip_until"             // epoch millis, 0 = not skipping
    const val SKIP_TODAY = "skip_today"             // true = silent for the rest of today, false = stop skipping

    // how it rings
    const val IS_ENABLED = "is_enabled"
    const val LABEL = "label"
    const val VIBRATE = "vibrate"
    const val RING_MODE = "ring_mode"               // 0 / "fullscreen", 1 / "notification"
    const val AUTO_REENABLE = "auto_reenable"
    const val SOUND_URI = "sound_uri"
    const val SOUND_TITLE = "sound_title"

    // read-only
    const val UPDATED_AT = "updated_at"
    const val NEXT_TRIGGER = "next_trigger"         // epoch millis of the next ring, 0 = none

    private const val MINUTES_IN_DAY = 24 * 60
    private const val ALL_WEEKDAYS = 0b1111111
    private const val MAX_TEXT_LENGTH = 500

    fun interface Fields {
        /** The value for [key] as text, or null when the caller did not send it. */
        fun get(key: String): String?
    }

    class InvalidAlarmException(message: String) : IllegalArgumentException(message)

    fun find(context: Context, id: Int?, source: String?, externalId: String?): Alarm? {
        val db = context.dbHelper
        return when {
            id != null -> db.getAlarmWithId(id)
            !source.isNullOrEmpty() && !externalId.isNullOrEmpty() -> db.getAlarmFromSource(source, externalId)
            else -> null
        }
    }

    /**
     * Creates the alarm, or changes it if [source] + external_id already names one.
     * @return the stored alarm
     * @throws InvalidAlarmException when a field cannot be understood
     */
    fun upsert(context: Context, fields: Fields, source: String): Alarm {
        val externalId = fields.get(EXTERNAL_ID).orEmpty()
        val existing = find(context, fields.get(ID)?.toIntOrNull(), source, externalId)
        return if (existing != null) {
            update(context, existing, fields)
        } else {
            val alarm = context.createNewAlarm(DEFAULT_ALARM_MINUTES, 0).apply {
                isEnabled = true
                this.source = source
                this.externalId = externalId
            }
            applyFields(alarm, fields)
            alarm.id = context.dbHelper.insertAlarm(alarm)
            if (alarm.id == -1) {
                throw InvalidAlarmException("The alarm could not be stored")
            }
            onChanged(context, alarm)
            alarm
        }
    }

    fun update(context: Context, alarm: Alarm, fields: Fields): Alarm {
        applyFields(alarm, fields)
        if (!context.dbHelper.updateAlarm(alarm)) {
            throw InvalidAlarmException("The alarm could not be stored")
        }
        onChanged(context, alarm)
        return alarm
    }

    fun delete(context: Context, alarms: List<Alarm>): Int {
        if (alarms.isEmpty()) return 0
        context.dbHelper.deleteAlarms(ArrayList(alarms))
        context.updateWidgets()
        EventBus.getDefault().post(AlarmEvent.Refresh)
        return alarms.size
    }

    private fun onChanged(context: Context, alarm: Alarm) {
        // Schedules or cancels in the system and refreshes the list and widgets.
        context.alarmController.syncAlarm(alarm)
    }

    private fun applyFields(alarm: Alarm, fields: Fields) {
        fields.get(TIME_IN_MINUTES)?.let {
            alarm.timeInMinutes = it.toIntOrNull()?.takeIf { minutes -> minutes in 0 until MINUTES_IN_DAY }
                ?: invalid(TIME_IN_MINUTES, it)
        }
        fields.get(TIME)?.let { alarm.timeInMinutes = parseTime(it) }

        fields.get(DAYS)?.let {
            alarm.days = it.toIntOrNull()?.takeIf { days -> days in 0..ALL_WEEKDAYS } ?: invalid(DAYS, it)
        }
        fields.get(WEEKDAYS)?.let { alarm.days = parseNumberList(WEEKDAYS, it, 1..7) }

        fields.get(MONTH_DAYS)?.let {
            alarm.monthDays = it.toIntOrNull()?.takeIf { days -> days >= 0 } ?: invalid(MONTH_DAYS, it)
        }
        fields.get(MONTH_DAY_LIST)?.let { alarm.monthDays = parseNumberList(MONTH_DAY_LIST, it, 1..31) }

        fields.get(DATE)?.let { alarm.date = parseDate(DATE, it) }
        fields.get(START_DATE)?.let { alarm.startDate = parseDate(START_DATE, it) }
        fields.get(END_DATE)?.let { alarm.endDate = parseDate(END_DATE, it) }

        fields.get(IS_ENABLED)?.let {
            alarm.isEnabled = parseBoolean(IS_ENABLED, it)
            if (alarm.isEnabled) {
                alarm.skipUntil = 0
            }
        }
        fields.get(SKIP_UNTIL)?.let {
            alarm.skipUntil = it.toLongOrNull()?.takeIf { millis -> millis >= 0 } ?: invalid(SKIP_UNTIL, it)
        }
        fields.get(SKIP_TODAY)?.let {
            alarm.skipUntil = if (parseBoolean(SKIP_TODAY, it)) getEndOfDayMillis() else 0
        }

        fields.get(LABEL)?.let { alarm.label = it.take(MAX_TEXT_LENGTH) }
        fields.get(VIBRATE)?.let { alarm.vibrate = parseBoolean(VIBRATE, it) }
        fields.get(AUTO_REENABLE)?.let { alarm.autoReenable = parseBoolean(AUTO_REENABLE, it) }
        fields.get(RING_MODE)?.let { alarm.ringMode = parseRingMode(it) }
        fields.get(SOUND_URI)?.let { alarm.soundUri = it.take(MAX_TEXT_LENGTH) }
        fields.get(SOUND_TITLE)?.let { alarm.soundTitle = it.take(MAX_TEXT_LENGTH) }

        normalizeRepetition(alarm)
    }

    /** An alarm repeats in one way only: a date beats days of the month, which beat weekdays. */
    private fun normalizeRepetition(alarm: Alarm) {
        when {
            alarm.date.isNotEmpty() -> {
                alarm.days = 0
                alarm.monthDays = 0
            }

            alarm.monthDays != 0 -> alarm.days = 0
            alarm.days > 0 -> Unit
            else -> updateNonRecurringAlarmDay(alarm)
        }
    }

    private fun parseTime(value: String): Int {
        val match = Regex("""^(\d{1,2}):(\d{2})$""").find(value.trim()) ?: invalid(TIME, value)
        val (hours, minutes) = match.destructured.toList().map { it.toInt() }
        if (hours > 23 || minutes > 59) invalid(TIME, value)
        return hours * 60 + minutes
    }

    private fun parseNumberList(key: String, value: String, range: IntRange): Int {
        if (value.isBlank()) return 0
        return value.split(",").fold(0) { bits, part ->
            val number = part.trim().toIntOrNull()?.takeIf { it in range } ?: invalid(key, value)
            bits or (1 shl (number - 1))
        }
    }

    private fun parseDate(key: String, value: String): String {
        val date = value.trim()
        if (date.isEmpty()) return ""
        parseDateKey(date) ?: invalid(key, value)
        return date
    }

    private fun parseBoolean(key: String, value: String): Boolean {
        return when (value.trim().lowercase()) {
            "1", "true", "on", "yes" -> true
            "0", "false", "off", "no" -> false
            else -> invalid(key, value)
        }
    }

    private fun parseRingMode(value: String): Int {
        return when (value.trim().lowercase()) {
            "0", "fullscreen", "full_screen" -> RING_MODE_FULL_SCREEN
            "1", "notification" -> RING_MODE_NOTIFICATION
            else -> invalid(RING_MODE, value)
        }
    }

    private fun invalid(key: String, value: String): Nothing {
        throw InvalidAlarmException("Invalid $key: ${value.take(50)}")
    }
}
