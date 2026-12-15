package org.fossify.clock.helpers

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.text.TextUtils
import android.util.Log
import org.fossify.clock.extensions.cancelAlarmClock
import org.fossify.clock.extensions.createNewAlarm
import org.fossify.clock.models.Alarm
import org.fossify.commons.extensions.getIntValue
import org.fossify.commons.extensions.getLongValue
import org.fossify.commons.extensions.getStringValue
import org.fossify.commons.helpers.FRIDAY_BIT
import org.fossify.commons.helpers.MONDAY_BIT
import org.fossify.commons.helpers.SATURDAY_BIT
import org.fossify.commons.helpers.SUNDAY_BIT
import org.fossify.commons.helpers.THURSDAY_BIT
import org.fossify.commons.helpers.TUESDAY_BIT
import org.fossify.commons.helpers.WEDNESDAY_BIT
import java.util.UUID

class DBHelper private constructor(
    val context: Context,
) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val ALARMS_TABLE_NAME = "contacts"  // wrong table name, ignore it
    private val COL_ID = "id"
    private val COL_TIME_IN_MINUTES = "time_in_minutes"
    private val COL_DAYS = "days"
    private val COL_IS_ENABLED = "is_enabled"
    private val COL_VIBRATE = "vibrate"
    private val COL_SOUND_TITLE = "sound_title"
    private val COL_SOUND_URI = "sound_uri"
    private val COL_LABEL = "label"
    private val COL_ONE_SHOT = "one_shot"
    private val COL_DATE = "date"
    private val COL_MONTH_DAYS = "month_days"
    private val COL_START_DATE = "start_date"
    private val COL_END_DATE = "end_date"
    private val COL_SOURCE = "source"
    private val COL_EXTERNAL_ID = "external_id"
    private val COL_UUID = "uuid"
    private val COL_UPDATED_AT = "updated_at"
    private val COL_RING_MODE = "ring_mode"
    private val COL_AUTO_REENABLE = "auto_reenable"
    private val COL_SKIP_UNTIL = "skip_until"

    // remembers deleted alarms so that a later sync can pass the deletion on
    private val DELETED_TABLE_NAME = "deleted_alarms"
    private val COL_DELETED_AT = "deleted_at"

    // columns added in version 3, with the SQL type and default each one gets
    private val V3_COLUMNS = listOf(
        COL_DATE to "TEXT NOT NULL DEFAULT ''",
        COL_MONTH_DAYS to "INTEGER NOT NULL DEFAULT 0",
        COL_START_DATE to "TEXT NOT NULL DEFAULT ''",
        COL_END_DATE to "TEXT NOT NULL DEFAULT ''",
        COL_SOURCE to "TEXT NOT NULL DEFAULT ''",
        COL_EXTERNAL_ID to "TEXT NOT NULL DEFAULT ''",
        COL_UUID to "TEXT NOT NULL DEFAULT ''",
        COL_UPDATED_AT to "INTEGER NOT NULL DEFAULT 0",
        COL_RING_MODE to "INTEGER NOT NULL DEFAULT 0",
        COL_AUTO_REENABLE to "INTEGER NOT NULL DEFAULT 0",
        COL_SKIP_UNTIL to "INTEGER NOT NULL DEFAULT 0",
    )

    private val mDb = writableDatabase

    companion object {
        private const val DB_VERSION = 3
        const val DB_NAME = "alarms.db"

        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var dbInstance: DBHelper? = null

        fun newInstance(context: Context): DBHelper {
            val appContext = context.applicationContext
            return dbInstance ?: synchronized(this) {
                dbInstance ?: DBHelper(appContext).also { dbInstance = it }
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $ALARMS_TABLE_NAME ($COL_ID INTEGER PRIMARY KEY AUTOINCREMENT, $COL_TIME_IN_MINUTES INTEGER, $COL_DAYS INTEGER, " +
                "$COL_IS_ENABLED INTEGER, $COL_VIBRATE INTEGER, $COL_SOUND_TITLE TEXT, $COL_SOUND_URI TEXT, $COL_LABEL TEXT, " +
                "$COL_ONE_SHOT INTEGER NOT NULL DEFAULT 0, " +
                V3_COLUMNS.joinToString { (name, type) -> "$name $type" } + ")"
        )
        createDeletedAlarmsTable(db)
        insertInitialAlarms(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Each step runs for every database older than it, so 1 -> 3 gets both.
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE $ALARMS_TABLE_NAME ADD COLUMN $COL_ONE_SHOT INTEGER NOT NULL DEFAULT 0")
        }

        if (oldVersion < 3) {
            V3_COLUMNS.forEach { (name, type) ->
                db.execSQL("ALTER TABLE $ALARMS_TABLE_NAME ADD COLUMN $name $type")
            }
            createDeletedAlarmsTable(db)
            assignMissingUuids(db)
        }
    }

    private fun createDeletedAlarmsTable(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $DELETED_TABLE_NAME ($COL_UUID TEXT PRIMARY KEY, $COL_DELETED_AT INTEGER NOT NULL)"
        )
    }

    private fun assignMissingUuids(db: SQLiteDatabase) {
        val ids = ArrayList<Int>()
        db.query(ALARMS_TABLE_NAME, arrayOf(COL_ID), "$COL_UUID = ''", null, null, null, null).use { cursor ->
            while (cursor.moveToNext()) {
                ids.add(cursor.getInt(0))
            }
        }

        val now = System.currentTimeMillis()
        ids.forEach { id ->
            val values = ContentValues().apply {
                put(COL_UUID, UUID.randomUUID().toString())
                put(COL_UPDATED_AT, now)
            }
            db.update(ALARMS_TABLE_NAME, values, "$COL_ID = ?", arrayOf(id.toString()))
        }
    }

    private fun insertInitialAlarms(db: SQLiteDatabase) {
        val weekDays = MONDAY_BIT or TUESDAY_BIT or WEDNESDAY_BIT or THURSDAY_BIT or FRIDAY_BIT
        val weekDaysAlarm = context.createNewAlarm(420, weekDays)
        insertAlarm(weekDaysAlarm, db)

        val weekEnd = SATURDAY_BIT or SUNDAY_BIT
        val weekEndAlarm = context.createNewAlarm(540, weekEnd)
        insertAlarm(weekEndAlarm, db)
    }

    fun insertAlarm(alarm: Alarm, db: SQLiteDatabase = mDb): Int {
        val values = fillAlarmContentValues(alarm)
        return db.insert(ALARMS_TABLE_NAME, null, values).toInt()
    }

    fun updateAlarm(alarm: Alarm): Boolean {
        val selectionArgs = arrayOf(alarm.id.toString())
        val values = fillAlarmContentValues(alarm)
        val selection = "$COL_ID = ?"
        return mDb.update(ALARMS_TABLE_NAME, values, selection, selectionArgs) == 1
    }

    /** Turning an alarm on also ends any skipping, so that "on" always means "will ring next time". */
    fun updateAlarmEnabledState(id: Int, isEnabled: Boolean): Boolean {
        val selectionArgs = arrayOf(id.toString())
        val values = ContentValues()
        values.put(COL_IS_ENABLED, isEnabled)
        values.put(COL_UPDATED_AT, System.currentTimeMillis())
        if (isEnabled) {
            values.put(COL_SKIP_UNTIL, 0L)
        }
        val selection = "$COL_ID = ?"
        return mDb.update(ALARMS_TABLE_NAME, values, selection, selectionArgs) == 1
    }

    fun updateAlarmSkipUntil(id: Int, skipUntil: Long): Boolean {
        val values = ContentValues()
        values.put(COL_SKIP_UNTIL, skipUntil)
        values.put(COL_UPDATED_AT, System.currentTimeMillis())
        return mDb.update(ALARMS_TABLE_NAME, values, "$COL_ID = ?", arrayOf(id.toString())) == 1
    }

    fun deleteAlarms(alarms: ArrayList<Alarm>) {
        alarms.filter { it.isEnabled }.forEach {
            context.cancelAlarmClock(it)
        }

        val now = System.currentTimeMillis()
        alarms.filter { it.uuid.isNotEmpty() }.forEach {
            val values = ContentValues().apply {
                put(COL_UUID, it.uuid)
                put(COL_DELETED_AT, now)
            }
            mDb.insertWithOnConflict(DELETED_TABLE_NAME, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }

        val args = TextUtils.join(", ", alarms.map { it.id.toString() })
        val selection = "$ALARMS_TABLE_NAME.$COL_ID IN ($args)"
        mDb.delete(ALARMS_TABLE_NAME, selection, null)
    }

    /** uuid -> time of deletion, for alarms deleted on this device. */
    fun getDeletedAlarms(): Map<String, Long> {
        val deleted = HashMap<String, Long>()
        mDb.query(DELETED_TABLE_NAME, arrayOf(COL_UUID, COL_DELETED_AT), null, null, null, null, null).use { cursor ->
            while (cursor.moveToNext()) {
                deleted[cursor.getString(0)] = cursor.getLong(1)
            }
        }
        return deleted
    }

    fun getAlarmWithId(id: Int) = getAlarms().firstOrNull { it.id == id }

    fun getAlarmWithUuid(uuid: String) = getAlarms().firstOrNull { it.uuid == uuid }

    fun getAlarmsFromSource(source: String) = getAlarms().filter { it.source == source }

    fun getAlarmFromSource(source: String, externalId: String): Alarm? {
        return getAlarms().firstOrNull { it.source == source && it.externalId == externalId }
    }

    fun getAlarmsWithUri(uri: String) = getAlarms().filter { it.soundUri == uri }

    /** Also stamps the alarm itself: every write gets a uuid (once) and a fresh update time. */
    private fun fillAlarmContentValues(alarm: Alarm): ContentValues {
        if (alarm.uuid.isEmpty()) {
            alarm.uuid = UUID.randomUUID().toString()
        }
        alarm.updatedAt = System.currentTimeMillis()

        return ContentValues().apply {
            put(COL_TIME_IN_MINUTES, alarm.timeInMinutes)
            put(COL_DAYS, alarm.days)
            put(COL_IS_ENABLED, alarm.isEnabled)
            put(COL_VIBRATE, alarm.vibrate)
            put(COL_SOUND_TITLE, alarm.soundTitle)
            put(COL_SOUND_URI, alarm.soundUri)
            put(COL_LABEL, alarm.label)
            put(COL_ONE_SHOT, alarm.oneShot)
            put(COL_DATE, alarm.date)
            put(COL_MONTH_DAYS, alarm.monthDays)
            put(COL_START_DATE, alarm.startDate)
            put(COL_END_DATE, alarm.endDate)
            put(COL_SOURCE, alarm.source)
            put(COL_EXTERNAL_ID, alarm.externalId)
            put(COL_UUID, alarm.uuid)
            put(COL_UPDATED_AT, alarm.updatedAt)
            put(COL_RING_MODE, alarm.ringMode)
            put(COL_AUTO_REENABLE, alarm.autoReenable)
            put(COL_SKIP_UNTIL, alarm.skipUntil)
        }
    }

    fun getEnabledAlarms() = getAlarms().filter { it.isEnabled }

    fun getAlarms(): ArrayList<Alarm> {
        val alarms = ArrayList<Alarm>()
        val cols = arrayOf(
            COL_ID,
            COL_TIME_IN_MINUTES,
            COL_DAYS,
            COL_IS_ENABLED,
            COL_VIBRATE,
            COL_SOUND_TITLE,
            COL_SOUND_URI,
            COL_LABEL,
            COL_ONE_SHOT
        ) + V3_COLUMNS.map { it.first }
        var cursor: Cursor? = null
        try {
            cursor = mDb.query(ALARMS_TABLE_NAME, cols, null, null, null, null, null)
            if (cursor?.moveToFirst() == true) {
                do {
                    try {
                        val id = cursor.getIntValue(COL_ID)
                        val timeInMinutes = cursor.getIntValue(COL_TIME_IN_MINUTES)
                        val days = cursor.getIntValue(COL_DAYS)
                        val isEnabled = cursor.getIntValue(COL_IS_ENABLED) == 1
                        val vibrate = cursor.getIntValue(COL_VIBRATE) == 1
                        val soundTitle = cursor.getStringValue(COL_SOUND_TITLE)
                        val soundUri = cursor.getStringValue(COL_SOUND_URI)
                        val label = cursor.getStringValue(COL_LABEL)
                        val oneShot = cursor.getIntValue(COL_ONE_SHOT) == 1

                        val alarm = Alarm(
                            id = id,
                            timeInMinutes = timeInMinutes,
                            days = days,
                            isEnabled = isEnabled,
                            vibrate = vibrate,
                            soundTitle = soundTitle,
                            soundUri = soundUri,
                            label = label,
                            oneShot = oneShot,
                            date = cursor.getStringValue(COL_DATE),
                            monthDays = cursor.getIntValue(COL_MONTH_DAYS),
                            startDate = cursor.getStringValue(COL_START_DATE),
                            endDate = cursor.getStringValue(COL_END_DATE),
                            source = cursor.getStringValue(COL_SOURCE),
                            externalId = cursor.getStringValue(COL_EXTERNAL_ID),
                            uuid = cursor.getStringValue(COL_UUID),
                            updatedAt = cursor.getLongValue(COL_UPDATED_AT),
                            ringMode = cursor.getIntValue(COL_RING_MODE),
                            autoReenable = cursor.getIntValue(COL_AUTO_REENABLE) == 1,
                            skipUntil = cursor.getLongValue(COL_SKIP_UNTIL),
                        )
                        alarms.add(alarm)
                    } catch (e: Exception) {
                        // A row we cannot read would otherwise vanish without a trace.
                        Log.e("DBHelper", "Could not read an alarm row", e)
                        continue
                    }
                } while (cursor.moveToNext())
            }
        } finally {
            cursor?.close()
        }

        return alarms
    }
}
