package io.tafdev.prdok.data.export

import io.tafdev.prdok.data.model.PragueTime
import io.tafdev.prdok.data.model.ShiftKind
import io.tafdev.prdok.data.shifts.ShiftRepository
import java.time.Clock
import java.time.Instant
import java.time.YearMonth
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the export sheet learns before offering a button: how much is there to do. */
data class ExportInspection(val plannedShifts: Int, val alreadyExported: Int) {
    /** Once the calendar holds our events, the sensible action is a sync, not a second add. */
    val shouldOfferSync: Boolean get() = alreadyExported > 0
}

/**
 * Exports a month's planned shifts into a device calendar. Orchestrates the repository
 * (which shifts), [ExportPlanner] (which operations) and the [CalendarStore] (doing them).
 * Every export is recorded, and [syncExportedMonths] keeps the recorded months current.
 */
class ShiftCalendarExporter(
    private val shifts: ShiftRepository,
    private val store: CalendarStore,
    private val records: ExportRecordStore,
    private val clock: Clock = Clock.systemUTC(),
) {
    // Two writers reading the calendar at once would both create the same missing event.
    private val writing = Mutex()

    suspend fun writableCalendars(): List<DeviceCalendar> = store.writableCalendars()

    suspend fun inspect(month: YearMonth, calendarId: Long): ExportInspection {
        val planned = plannedShifts(month)
        val existing = exportedEvents(month, calendarId)
        return ExportInspection(plannedShifts = planned.size, alreadyExported = existing.size)
    }

    suspend fun export(
        month: YearMonth,
        calendarId: Long,
        title: String,
        alarmMinutesBefore: Int?,
        mode: ExportMode,
    ): ExportSummary = writing.withLock {
        val planned = plannedShifts(month)
        val existing = exportedEvents(month, calendarId)
        val operations = ExportPlanner.plan(planned, existing, mode)

        apply(operations, calendarId, title, alarmMinutesBefore)
        val eventCount = exportedEvents(month, calendarId).size
        records.save(ExportRecord(month, calendarId, title, alarmMinutesBefore, eventCount))
        ExportPlanner.summarize(planned, operations)
    }

    /**
     * Brings every recorded month from the current one on up to date, so shifts taken over or
     * given away show up in the calendar. Safe to call on every open: it never asks for
     * permission, and a month that cannot be synced now is simply tried again next time.
     */
    suspend fun syncExportedMonths() = writing.withLock {
        val currentMonth = YearMonth.from(clock.instant().atZone(PragueTime.ZONE))
        for (record in records.all()) {
            // Finished months are history; stop tracking them.
            if (record.month < currentMonth) {
                records.remove(record)
                continue
            }
            try {
                sync(record)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline, a server error, or calendar access withdrawn: leave the calendar as it is.
            }
        }
    }

    private suspend fun sync(recorded: ExportRecord) {
        // Checked first, so nothing is fetched for a calendar that cannot be written.
        if (store.writableCalendars().none { it.id == recorded.calendarId }) return

        // Always from the server: a cached month may predate the change being synced.
        val planned = plannedShifts(recorded.month, forceRefresh = true)

        // Read again: an unpair may have happened during the request.
        val record = records.all().firstOrNull { it.isSameExport(recorded) } ?: return
        val existing = exportedEvents(record.month, record.calendarId)
        if (existing.isEmpty() && record.eventCount > 0) {
            records.remove(record)
            return
        }

        val operations = ExportPlanner.planAutomatic(planned, existing, clock.instant())
        // Once writing starts it finishes: a half-applied sync could look like deleted events.
        withContext(NonCancellable) {
            apply(operations, record.calendarId, record.title, record.alarmMinutesBefore)
            val eventCount = exportedEvents(record.month, record.calendarId).size
            records.update(record.copy(eventCount = eventCount))
        }
    }

    private suspend fun apply(
        operations: List<ExportOperation>,
        calendarId: Long,
        title: String,
        alarmMinutesBefore: Int?,
    ) {
        for (operation in operations) {
            when (operation) {
                is ExportOperation.Create ->
                    store.insert(calendarId, EventDraft(operation.shift, title, alarmMinutesBefore))
                is ExportOperation.Update ->
                    store.update(operation.eventId, EventDraft(operation.shift, title, alarmMinutesBefore))
                is ExportOperation.Reschedule -> store.reschedule(operation.eventId, operation.shift)
                is ExportOperation.Delete -> store.delete(operation.eventId)
            }
        }
    }

    private suspend fun plannedShifts(month: YearMonth, forceRefresh: Boolean = false) =
        shifts.shiftsForMonth(month, forceRefresh).filter { it.kind == ShiftKind.PLANNED }

    /** Our events start on a shift's start, so "starts inside the month" finds them all. */
    private suspend fun exportedEvents(month: YearMonth, calendarId: Long): List<ExportedEvent> {
        val from: Instant = month.atDay(1).atStartOfDay(PragueTime.ZONE).toInstant()
        val to: Instant = month.plusMonths(1).atDay(1).atStartOfDay(PragueTime.ZONE).toInstant()
        return store.exportedEvents(calendarId, from, to)
    }
}
