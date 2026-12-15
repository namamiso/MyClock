package org.fossify.clock.providers

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import org.fossify.clock.extensions.dbHelper
import org.fossify.clock.helpers.ExternalAlarms
import org.fossify.clock.helpers.getTimeOfNextAlarm
import org.fossify.clock.models.Alarm

/**
 * Lets apps signed with the same key (morrowa) read and manage alarms. The manifest guards it
 * with a `signature` permission, so no other app can reach it.
 *
 * - `content://<authority>/alarms`                          all alarms, or `?source=morrowa` for one source's
 * - `content://<authority>/alarms/<id>`                     one alarm by its id
 * - `content://<authority>/alarms/external/<source>/<id>`   one alarm by the id its creator gave it
 *
 * insert() on `/alarms` needs `source`; together with `external_id` it changes the existing
 * alarm instead of adding a second one. Field names are in [ExternalAlarms].
 */
class AlarmsProvider : ContentProvider() {
    private lateinit var matcher: UriMatcher

    override fun onCreate(): Boolean {
        val authority = "${context!!.packageName}$AUTHORITY_SUFFIX"
        matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(authority, "alarms", ALARMS)
            addURI(authority, "alarms/#", ALARM_ID)
            addURI(authority, "alarms/external/*/*", ALARM_EXTERNAL)
        }
        return true
    }

    override fun getType(uri: Uri): String? {
        return when (matcher.match(uri)) {
            ALARMS -> "vnd.android.cursor.dir/vnd.morrowa.clock.alarm"
            ALARM_ID, ALARM_EXTERNAL -> "vnd.android.cursor.item/vnd.morrowa.clock.alarm"
            else -> null
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cursor = MatrixCursor(COLUMNS)
        findAlarms(uri).sortedBy { it.id }.forEach { alarm ->
            cursor.addRow(
                arrayOf<Any>(
                    alarm.id,
                    alarm.uuid,
                    alarm.source,
                    alarm.externalId,
                    alarm.timeInMinutes,
                    if (alarm.isWeekly()) alarm.days else 0,
                    alarm.monthDays,
                    alarm.date,
                    alarm.startDate,
                    alarm.endDate,
                    if (alarm.isEnabled) 1 else 0,
                    alarm.label,
                    if (alarm.vibrate) 1 else 0,
                    alarm.ringMode,
                    if (alarm.autoReenable) 1 else 0,
                    alarm.skipUntil,
                    alarm.updatedAt,
                    if (alarm.isEnabled) getTimeOfNextAlarm(alarm)?.timeInMillis ?: 0L else 0L,
                )
            )
        }
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        require(matcher.match(uri) == ALARMS) { "Insert into /alarms" }
        val fields = values.asFields()
        val source = fields.get(ExternalAlarms.SOURCE)
        require(!source.isNullOrEmpty()) { "source is required" }

        val alarm = ExternalAlarms.upsert(context!!, fields, source)
        return ContentUris.withAppendedId(uri, alarm.id.toLong())
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val alarms = findAlarms(uri)
        val fields = values.asFields()
        alarms.forEach { ExternalAlarms.update(context!!, it, fields) }
        return alarms.size
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        // Deleting everything needs an explicit source, so that one app cannot wipe
        // the alarms the user made by hand with a bare delete on /alarms.
        if (matcher.match(uri) == ALARMS && uri.getQueryParameter(ExternalAlarms.SOURCE).isNullOrEmpty()) {
            throw IllegalArgumentException("Deleting from /alarms needs ?source=")
        }
        return ExternalAlarms.delete(context!!, findAlarms(uri))
    }

    private fun findAlarms(uri: Uri): List<Alarm> {
        val db = context!!.dbHelper
        return when (matcher.match(uri)) {
            ALARMS -> {
                val source = uri.getQueryParameter(ExternalAlarms.SOURCE)
                if (source.isNullOrEmpty()) db.getAlarms() else db.getAlarmsFromSource(source)
            }

            ALARM_ID -> listOfNotNull(db.getAlarmWithId(ContentUris.parseId(uri).toInt()))
            ALARM_EXTERNAL -> {
                val (source, externalId) = uri.pathSegments.takeLast(2)
                listOfNotNull(db.getAlarmFromSource(source, externalId))
            }

            else -> throw IllegalArgumentException("Unknown uri: $uri")
        }
    }

    private fun ContentValues?.asFields() = ExternalAlarms.Fields { key -> this?.getAsString(key) }

    companion object {
        const val AUTHORITY_SUFFIX = ".alarms"

        private const val ALARMS = 1
        private const val ALARM_ID = 2
        private const val ALARM_EXTERNAL = 3

        private val COLUMNS = arrayOf(
            ExternalAlarms.ID,
            ExternalAlarms.UUID,
            ExternalAlarms.SOURCE,
            ExternalAlarms.EXTERNAL_ID,
            ExternalAlarms.TIME_IN_MINUTES,
            ExternalAlarms.DAYS,
            ExternalAlarms.MONTH_DAYS,
            ExternalAlarms.DATE,
            ExternalAlarms.START_DATE,
            ExternalAlarms.END_DATE,
            ExternalAlarms.IS_ENABLED,
            ExternalAlarms.LABEL,
            ExternalAlarms.VIBRATE,
            ExternalAlarms.RING_MODE,
            ExternalAlarms.AUTO_REENABLE,
            ExternalAlarms.SKIP_UNTIL,
            ExternalAlarms.UPDATED_AT,
            ExternalAlarms.NEXT_TRIGGER,
        )
    }
}
