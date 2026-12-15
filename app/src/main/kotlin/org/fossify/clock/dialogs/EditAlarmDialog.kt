package org.fossify.clock.dialogs

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.media.RingtoneManager
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import org.fossify.clock.R
import org.fossify.clock.activities.SimpleActivity
import org.fossify.clock.databinding.DialogEditAlarmBinding
import org.fossify.clock.extensions.checkAlarmsWithDeletedSoundUri
import org.fossify.clock.extensions.colorCompoundDrawable
import org.fossify.clock.extensions.config
import org.fossify.clock.extensions.dbHelper
import org.fossify.clock.extensions.getFormattedTime
import org.fossify.clock.extensions.handleFullScreenNotificationsPermission
import org.fossify.clock.extensions.isBitSet
import org.fossify.clock.extensions.rotateWeekdays
import org.fossify.clock.helpers.PICK_AUDIO_FILE_INTENT_ID
import org.fossify.clock.helpers.RING_MODE_FULL_SCREEN
import org.fossify.clock.helpers.RING_MODE_NOTIFICATION
import org.fossify.clock.helpers.formatDateKey
import org.fossify.clock.helpers.getCurrentDayMinutes
import org.fossify.clock.helpers.parseDateKey
import org.fossify.clock.helpers.updateNonRecurringAlarmDay
import org.fossify.clock.models.Alarm
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.dialogs.SelectAlarmSoundDialog
import org.fossify.commons.extensions.addBit
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getDatePickerDialogTheme
import org.fossify.commons.extensions.getDefaultAlarmSound
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.getTimePickerDialogTheme
import org.fossify.commons.extensions.isDynamicTheme
import org.fossify.commons.extensions.removeBit
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.value
import org.fossify.commons.models.AlarmSound
import java.util.Calendar

class EditAlarmDialog(
    val activity: SimpleActivity,
    val alarm: Alarm,
    val onDismiss: () -> Unit = {},
    val callback: (alarmId: Int) -> Unit,
) {
    private val binding = DialogEditAlarmBinding.inflate(activity.layoutInflater)
    private val textColor = activity.getProperTextColor()
    private val dayViews = ArrayList<Pair<Int, TextView>>()

    init {
        restoreLastAlarm()
        updateAlarmTime()

        binding.apply {
            editAlarmTime.setOnClickListener {
                if (activity.isDynamicTheme()) {
                    val timeFormat = if (activity.config.use24HourFormat) {
                        TimeFormat.CLOCK_24H
                    } else {
                        TimeFormat.CLOCK_12H
                    }

                    val timePicker = MaterialTimePicker.Builder()
                        .setTimeFormat(timeFormat)
                        .setHour(alarm.timeInMinutes / 60)
                        .setMinute(alarm.timeInMinutes % 60)
                        .setInputMode(MaterialTimePicker.INPUT_MODE_CLOCK)
                        .build()

                    timePicker.addOnPositiveButtonClickListener {
                        timePicked(timePicker.hour, timePicker.minute)
                    }

                    timePicker.show(activity.supportFragmentManager, "")
                } else {
                    TimePickerDialog(
                        root.context,
                        root.context.getTimePickerDialogTheme(),
                        timeSetListener,
                        alarm.timeInMinutes / 60,
                        alarm.timeInMinutes % 60,
                        activity.config.use24HourFormat
                    ).show()
                }
            }

            editAlarmSound.colorCompoundDrawable(textColor)
            editAlarmSound.text = alarm.soundTitle
            editAlarmSound.setOnClickListener {
                SelectAlarmSoundDialog(
                    activity = activity,
                    currentUri = alarm.soundUri,
                    audioStream = AudioManager.STREAM_ALARM,
                    pickAudioIntentId = PICK_AUDIO_FILE_INTENT_ID,
                    type = RingtoneManager.TYPE_ALARM,
                    loopAudio = true,
                    onAlarmPicked = {
                        if (it != null) {
                            updateSelectedAlarmSound(it)
                        }
                    },
                    onAlarmSoundDeleted = {
                        if (alarm.soundUri == it.uri) {
                            val defaultAlarm =
                                root.context.getDefaultAlarmSound(RingtoneManager.TYPE_ALARM)
                            updateSelectedAlarmSound(defaultAlarm)
                        }
                        activity.checkAlarmsWithDeletedSoundUri(it.uri)
                    })
            }

            editAlarmVibrateIcon.setColorFilter(textColor)
            editAlarmVibrate.isChecked = alarm.vibrate
            editAlarmVibrateHolder.setOnClickListener {
                editAlarmVibrate.toggle()
                alarm.vibrate = editAlarmVibrate.isChecked
            }

            editAlarmLabelImage.applyColorFilter(textColor)
            editAlarm.setText(alarm.label)

            val dayLetters =activity.resources.getStringArray(org.fossify.commons.R.array.week_day_letters)
            val dayIndexes = activity.rotateWeekdays(arrayListOf(0, 1, 2, 3, 4, 5, 6))

            dayIndexes.forEach {
                val bitmask = 1 shl it
                val day = activity.layoutInflater.inflate(
                    R.layout.alarm_day, editAlarmDaysHolder, false
                ) as TextView
                day.text = dayLetters[it]

                dayViews.add(bitmask to day)
                day.setOnClickListener {
                    // Weekdays replace any other kind of repetition.
                    if (!alarm.isWeekly()) {
                        alarm.days = 0
                    }
                    alarm.date = ""
                    alarm.monthDays = 0

                    val selectDay = alarm.days and bitmask == 0
                    if (selectDay) {
                        alarm.days = alarm.days.addBit(bitmask)
                    } else {
                        alarm.days = alarm.days.removeBit(bitmask)
                    }
                    updateRepetitionViews()
                }

                editAlarmDaysHolder.addView(day)
            }

            editAlarmMonthDays.setOnClickListener { pickMonthDays() }
            editAlarmDate.setOnClickListener {
                pickDate(alarm.date) {
                    alarm.date = it
                    if (it.isNotEmpty()) {
                        alarm.days = 0
                        alarm.monthDays = 0
                    }
                    updateRepetitionViews()
                }
            }
            editAlarmStartDate.setOnClickListener {
                pickDate(alarm.startDate) {
                    alarm.startDate = it
                    updateRepetitionViews()
                }
            }
            editAlarmEndDate.setOnClickListener {
                pickDate(alarm.endDate) {
                    alarm.endDate = it
                    updateRepetitionViews()
                }
            }

            editAlarmAutoReenable.isChecked = alarm.autoReenable
            editAlarmAutoReenable.setOnCheckedChangeListener { _, isChecked -> alarm.autoReenable = isChecked }
            editAlarmNotificationOnly.isChecked = alarm.ringMode == RING_MODE_NOTIFICATION
            editAlarmNotificationOnly.setOnCheckedChangeListener { _, isChecked ->
                alarm.ringMode = if (isChecked) RING_MODE_NOTIFICATION else RING_MODE_FULL_SCREEN
            }
            updateRepetitionViews()
        }

        activity.getAlertDialogBuilder()
            .setOnDismissListener { onDismiss() }
            .setPositiveButton(org.fossify.commons.R.string.ok, null)
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(binding.root, this) { alertDialog ->
                    alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        if (!activity.config.wasAlarmWarningShown) {
                            ConfirmationDialog(
                                activity = activity,
                                messageId = org.fossify.commons.R.string.alarm_warning,
                                positive = org.fossify.commons.R.string.ok,
                                negative = 0
                            ) {
                                activity.config.wasAlarmWarningShown = true
                                it.performClick()
                            }

                            return@setOnClickListener
                        }

                        updateNonRecurringAlarmDay(alarm)

                        alarm.label = binding.editAlarm.value
                        alarm.isEnabled = true
                        alarm.skipUntil = 0
                        alarm.oneShot = false
                        if (!alarm.isRecurring()) {
                            // These only make sense for alarms that repeat.
                            alarm.startDate = ""
                            alarm.endDate = ""
                            alarm.autoReenable = false
                        }

                        var alarmId = alarm.id
                        activity.handleFullScreenNotificationsPermission { granted ->
                            if (granted) {
                                if (alarm.id == 0) {
                                    alarmId = activity.dbHelper.insertAlarm(alarm)
                                    if (alarmId == -1) {
                                        activity.toast(org.fossify.commons.R.string.unknown_error_occurred)
                                    }
                                } else {
                                    if (!activity.dbHelper.updateAlarm(alarm)) {
                                        activity.toast(org.fossify.commons.R.string.unknown_error_occurred)
                                    }
                                }

                                activity.config.alarmLastConfig = alarm
                                callback(alarmId)
                                alertDialog.dismiss()
                            }
                        }
                    }
                }
            }
    }

    private fun restoreLastAlarm() {
        if (alarm.id == 0) {
            activity.config.alarmLastConfig?.let { lastConfig ->
                alarm.label = lastConfig.label
                alarm.days = lastConfig.days
                alarm.soundTitle = lastConfig.soundTitle
                alarm.soundUri = lastConfig.soundUri
                alarm.timeInMinutes = lastConfig.timeInMinutes
                alarm.vibrate = lastConfig.vibrate
            }
        }
    }

    private val timeSetListener = TimePickerDialog.OnTimeSetListener { _, hourOfDay, minute ->
        timePicked(hourOfDay, minute)
    }

    private fun timePicked(hours: Int, minutes: Int) {
        alarm.timeInMinutes = hours * 60 + minutes
        updateAlarmTime()
    }

    private fun updateAlarmTime() {
        binding.editAlarmTime.text = activity.getFormattedTime(
            passedSeconds = alarm.timeInMinutes * 60,
            showSeconds = false,
            makeAmPmSmaller = true
        )
        checkDaylessAlarm()
    }

    private fun checkDaylessAlarm() {
        if (!alarm.isRecurring()) {
            val textId = if (alarm.timeInMinutes > getCurrentDayMinutes()) {
                org.fossify.commons.R.string.today
            } else {
                org.fossify.commons.R.string.tomorrow
            }

            binding.editAlarmDaylessLabel.text = "(${activity.getString(textId)})"
        }
        binding.editAlarmDaylessLabel.beVisibleIf(!alarm.isRecurring() && !alarm.isDated())
    }

    /** Redraws everything that says when the alarm repeats, after any of it changed. */
    private fun updateRepetitionViews() {
        dayViews.forEach { (bitmask, day) ->
            val isDayChecked = alarm.isWeekly() && alarm.days and bitmask != 0
            day.background = getProperDayDrawable(isDayChecked)
            day.setTextColor(if (isDayChecked) activity.getProperBackgroundColor() else textColor)
        }

        binding.apply {
            editAlarmMonthDays.text = if (alarm.isMonthly()) {
                activity.getString(R.string.alarm_monthly, getMonthDaysString(alarm.monthDays))
            } else {
                activity.getString(R.string.alarm_monthly_none)
            }

            editAlarmDate.text = if (alarm.isDated()) {
                activity.getString(R.string.alarm_on_date, alarm.date)
            } else {
                activity.getString(R.string.alarm_on_date_none)
            }

            editAlarmStartDate.text = if (alarm.startDate.isNotEmpty()) {
                activity.getString(R.string.alarm_starts, alarm.startDate)
            } else {
                activity.getString(R.string.alarm_starts_none)
            }

            editAlarmEndDate.text = if (alarm.endDate.isNotEmpty()) {
                activity.getString(R.string.alarm_ends, alarm.endDate)
            } else {
                activity.getString(R.string.alarm_ends_none)
            }

            val isRecurring = alarm.isRecurring()
            editAlarmStartDate.beVisibleIf(isRecurring)
            editAlarmEndDate.beVisibleIf(isRecurring)
            editAlarmAutoReenable.beVisibleIf(isRecurring)
        }

        checkDaylessAlarm()
    }

    private fun pickMonthDays() {
        val days = (1..MAX_MONTH_DAY).toList()
        val checked = BooleanArray(days.size) { alarm.isMonthly() && alarm.monthDays.isBitSet(it) }
        activity.getAlertDialogBuilder()
            .setTitle(R.string.alarm_pick_month_days)
            .setMultiChoiceItems(days.map { it.toString() }.toTypedArray(), checked) { _, index, isChecked ->
                checked[index] = isChecked
            }
            .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ ->
                val monthDays = checked.foldIndexed(0) { index, bits, isChecked ->
                    if (isChecked) bits or (1 shl index) else bits
                }
                alarm.monthDays = monthDays
                if (monthDays != 0) {
                    // Days of the month replace any other kind of repetition.
                    alarm.days = 0
                    alarm.date = ""
                }
                updateRepetitionViews()
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    /** Shows a date picker; [onPicked] receives "yyyy-MM-dd", or "" when the date was cleared. */
    private fun pickDate(current: String, onPicked: (String) -> Unit) {
        val calendar = Calendar.getInstance()
        parseDateKey(current)?.let { calendar.set(it / 10000, it / 100 % 100 - 1, it % 100) }
        DatePickerDialog(
            activity,
            activity.getDatePickerDialogTheme(),
            { _, year, month, day -> onPicked(formatDateKey(year, month + 1, day)) },
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH),
            calendar.get(Calendar.DAY_OF_MONTH)
        ).apply {
            setButton(DatePickerDialog.BUTTON_NEUTRAL, activity.getString(R.string.alarm_clear)) { _, _ ->
                onPicked("")
            }
            show()
        }
    }

    private fun getProperDayDrawable(selected: Boolean): Drawable {
        val drawableId = if (selected) {
            R.drawable.circle_background_filled
        } else {
            R.drawable.circle_background_stroke
        }

        val drawable = activity.resources.getDrawable(drawableId)
        drawable.applyColorFilter(textColor)
        return drawable
    }

    companion object {
        private const val MAX_MONTH_DAY = 31

        /** Bit (day - 1) for each day -> "1, 15". */
        fun getMonthDaysString(monthDays: Int): String {
            return (1..MAX_MONTH_DAY).filter { monthDays.isBitSet(it - 1) }.joinToString()
        }
    }

    fun updateSelectedAlarmSound(alarmSound: AlarmSound) {
        alarm.soundTitle = alarmSound.title
        alarm.soundUri = alarmSound.uri
        binding.editAlarmSound.text = alarmSound.title
    }
}
