package org.fossify.clock.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.fossify.clock.extensions.config
import org.fossify.clock.extensions.dbHelper
import org.fossify.clock.extensions.goAsync
import org.fossify.clock.helpers.ALARM_SOURCE_TASKER
import org.fossify.clock.helpers.ExternalAlarms
import org.fossify.clock.helpers.getTimeOfNextAlarm
import org.fossify.clock.models.Alarm
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Lets automation apps (Tasker) manage alarms with a broadcast. Any app can send a broadcast,
 * so every command must carry the passphrase the user chose in the settings; while no
 * passphrase is set, every command is refused.
 *
 * Send to package = this app, class = this receiver, action = [ACTION], with extras:
 * - `secret`   the passphrase
 * - `command`  `list`, `add` (also changes the alarm with the same `external_id`), `update`, `delete`
 * - `id` or `external_id` to say which alarm (`update`, `delete`)
 * - the fields named in [ExternalAlarms], e.g. `time` = "07:30", `weekdays` = "1,3,5", `label`
 * - `reply_package` (optional) the only app that may receive the answer
 *
 * The answer is a broadcast with action [ACTION_RESULT] and the extras `ok` (boolean),
 * `command`, `message` and `alarms` (JSON list of the alarms concerned).
 */
class ExternalCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val appContext = context.applicationContext
        val extras = intent.extras ?: return
        val fields = ExternalAlarms.Fields { key -> extras.get(key)?.toString() }

        goAsync {
            val command = fields.get(EXTRA_COMMAND).orEmpty().lowercase()
            val replyPackage = fields.get(EXTRA_REPLY_PACKAGE)
            if (!isSecretCorrect(appContext, fields.get(EXTRA_SECRET))) {
                // No details and no alarm data for callers that do not know the passphrase.
                Log.w(TAG, "Refused a command with a missing or wrong passphrase")
                reply(appContext, replyPackage, command, false, "refused", emptyList())
                return@goAsync
            }

            try {
                val alarms = run(appContext, command, fields)
                reply(appContext, replyPackage, command, true, "ok", alarms)
            } catch (e: IllegalArgumentException) {
                reply(appContext, replyPackage, command, false, e.message.orEmpty(), emptyList())
            }
        }
    }

    private fun run(context: Context, command: String, fields: ExternalAlarms.Fields): List<Alarm> {
        val source = fields.get(ExternalAlarms.SOURCE)?.takeIf { it.isNotEmpty() } ?: ALARM_SOURCE_TASKER
        return when (command) {
            "list" -> {
                val onlySource = fields.get(ExternalAlarms.SOURCE)
                val alarms = context.dbHelper.getAlarms()
                if (onlySource.isNullOrEmpty()) alarms else alarms.filter { it.source == onlySource }
            }

            "add" -> listOf(ExternalAlarms.upsert(context, withoutId(fields), source))
            "update" -> listOf(ExternalAlarms.update(context, target(context, fields, source), fields))
            "delete" -> {
                val alarm = target(context, fields, source)
                ExternalAlarms.delete(context, listOf(alarm))
                listOf(alarm)
            }

            else -> throw IllegalArgumentException("Unknown command: ${command.take(30)}")
        }
    }

    /** `add` never targets an alarm by its internal id; only `external_id` can make it an update. */
    private fun withoutId(fields: ExternalAlarms.Fields) = ExternalAlarms.Fields { key ->
        if (key == ExternalAlarms.ID) null else fields.get(key)
    }

    private fun target(context: Context, fields: ExternalAlarms.Fields, source: String): Alarm {
        val id = fields.get(ExternalAlarms.ID)?.toIntOrNull()
        return ExternalAlarms.find(context, id, source, fields.get(ExternalAlarms.EXTERNAL_ID))
            ?: throw IllegalArgumentException("No such alarm")
    }

    private fun isSecretCorrect(context: Context, given: String?): Boolean {
        val expected = context.config.externalCommandSecret
        if (expected.isEmpty() || given == null) return false
        // Compare in constant time so that the passphrase cannot be guessed letter by letter.
        return MessageDigest.isEqual(expected.toByteArray(), given.toByteArray())
    }

    private fun reply(
        context: Context,
        replyPackage: String?,
        command: String,
        ok: Boolean,
        message: String,
        alarms: List<Alarm>,
    ) {
        val result = Intent(ACTION_RESULT).apply {
            if (!replyPackage.isNullOrEmpty()) {
                setPackage(replyPackage)
            }
            putExtra(EXTRA_OK, ok)
            putExtra(EXTRA_COMMAND, command)
            putExtra(EXTRA_MESSAGE, message)
            putExtra(EXTRA_ALARMS, JSONArray(alarms.map { it.toJson() }).toString())
        }
        context.sendBroadcast(result)
    }

    private fun Alarm.toJson() = JSONObject().apply {
        put(ExternalAlarms.ID, id)
        put(ExternalAlarms.UUID, uuid)
        put(ExternalAlarms.SOURCE, source)
        put(ExternalAlarms.EXTERNAL_ID, externalId)
        put(ExternalAlarms.TIME, "%02d:%02d".format(timeInMinutes / 60, timeInMinutes % 60))
        put(ExternalAlarms.DAYS, if (isWeekly()) days else 0)
        put(ExternalAlarms.MONTH_DAYS, monthDays)
        put(ExternalAlarms.DATE, date)
        put(ExternalAlarms.START_DATE, startDate)
        put(ExternalAlarms.END_DATE, endDate)
        put(ExternalAlarms.IS_ENABLED, isEnabled)
        put(ExternalAlarms.LABEL, label)
        put(ExternalAlarms.RING_MODE, ringMode)
        put(ExternalAlarms.AUTO_REENABLE, autoReenable)
        put(ExternalAlarms.SKIP_UNTIL, skipUntil)
        put(ExternalAlarms.NEXT_TRIGGER, if (isEnabled) getTimeOfNextAlarm(this@toJson)?.timeInMillis ?: 0L else 0L)
    }

    companion object {
        const val ACTION = "app.morrowa.clock.action.ALARM_COMMAND"
        const val ACTION_RESULT = "app.morrowa.clock.action.ALARM_RESULT"

        const val EXTRA_SECRET = "secret"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_REPLY_PACKAGE = "reply_package"
        const val EXTRA_OK = "ok"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_ALARMS = "alarms"

        private const val TAG = "ExternalCommandReceiver"
    }
}
