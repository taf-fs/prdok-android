package io.tafdev.prdok.data.export

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.time.YearMonth
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A month the user has put into a device calendar, with the choices made then, so the app
 * can keep it up to date on its own.
 */
data class ExportRecord(
    val month: YearMonth,
    val calendarId: Long,
    val title: String,
    /** `null` means no reminder. */
    val alarmMinutesBefore: Int?,
    /**
     * How many of our events the calendar held after the last write. Finding none where
     * there were some means the user deleted them, and the month is then left alone.
     */
    val eventCount: Int,
) {
    fun isSameExport(other: ExportRecord) = month == other.month && calendarId == other.calendarId
}

/** There is at most one record per month and calendar. */
interface ExportRecordStore {
    suspend fun all(): List<ExportRecord>

    /** Adds the record, replacing an earlier one for the same month and calendar. */
    suspend fun save(record: ExportRecord)

    /** Like [save], but does nothing if the record is gone, so a cleared one stays cleared. */
    suspend fun update(record: ExportRecord)
    suspend fun remove(record: ExportRecord)

    /** Called on unpair and re-pair: another person's shifts must never reach these calendars. */
    suspend fun clear()
}

private val Context.exportDataStore: DataStore<Preferences> by preferencesDataStore(name = "calendar_exports")

class DataStoreExportRecordStore(context: Context) : ExportRecordStore {

    private val dataStore = context.applicationContext.exportDataStore

    override suspend fun all(): List<ExportRecord> = decode(dataStore.data.first()[RECORDS])

    override suspend fun save(record: ExportRecord) = edit { records ->
        records.filterNot { it.isSameExport(record) } + record
    }

    override suspend fun update(record: ExportRecord) = edit { records ->
        records.map { if (it.isSameExport(record)) record else it }
    }

    override suspend fun remove(record: ExportRecord) = edit { records ->
        records.filterNot { it.isSameExport(record) }
    }

    override suspend fun clear() {
        dataStore.edit { it.remove(RECORDS) }
    }

    private suspend fun edit(change: (List<ExportRecord>) -> List<ExportRecord>) {
        dataStore.edit { prefs -> prefs[RECORDS] = encode(change(decode(prefs[RECORDS]))) }
    }

    private fun encode(records: List<ExportRecord>): String = buildJsonArray {
        for (record in records) {
            add(
                buildJsonObject {
                    put("month", record.month.toString())
                    put("calendarId", record.calendarId)
                    put("title", record.title)
                    record.alarmMinutesBefore?.let { put("alarmMinutesBefore", it) }
                    put("eventCount", record.eventCount)
                }
            )
        }
    }.toString()

    /** Unreadable data means nothing is tracked; the next manual export records it again. */
    private fun decode(stored: String?): List<ExportRecord> = runCatching {
        Json.parseToJsonElement(stored ?: "[]").jsonArray.map { element ->
            val row: JsonObject = element.jsonObject
            fun field(name: String): JsonPrimitive = row.getValue(name).jsonPrimitive
            ExportRecord(
                month = YearMonth.parse(field("month").content),
                calendarId = field("calendarId").content.toLong(),
                title = field("title").content,
                alarmMinutesBefore = row["alarmMinutesBefore"]?.jsonPrimitive?.content?.toInt(),
                eventCount = field("eventCount").content.toInt(),
            )
        }
    }.getOrDefault(emptyList())

    private companion object {
        val RECORDS = stringPreferencesKey("records")
    }
}
