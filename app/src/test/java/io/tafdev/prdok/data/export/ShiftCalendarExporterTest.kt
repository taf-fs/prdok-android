package io.tafdev.prdok.data.export

import io.tafdev.prdok.data.api.PrdokApi
import io.tafdev.prdok.data.pairing.FakePairingStore
import io.tafdev.prdok.data.pairing.Pairing
import io.tafdev.prdok.data.shifts.ShiftRepository
import io.tafdev.prdok.data.model.Shift
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** An in-memory calendar: just enough to see what the exporter asked it to do. */
private class FakeCalendarStore : CalendarStore {
    val events = mutableMapOf<Long, EventDraft>()
    private var nextId = 100L

    override suspend fun writableCalendars() = listOf(DeviceCalendar(1, "Personal", null))

    override suspend fun exportedEvents(calendarId: Long, from: Instant, to: Instant): List<ExportedEvent> =
        events.map { (id, draft) ->
            ExportedEvent(id, draft.shift.id, draft.shift.start.toInstant(), draft.shift.end.toInstant())
        }

    override suspend fun insert(calendarId: Long, draft: EventDraft): Long {
        val id = nextId++
        events[id] = draft
        return id
    }

    override suspend fun update(eventId: Long, draft: EventDraft) {
        events[eventId] = draft
    }

    override suspend fun reschedule(eventId: Long, shift: Shift) {
        events[eventId] = events.getValue(eventId).copy(shift = shift)
    }

    override suspend fun delete(eventId: Long) {
        events.remove(eventId)
    }
}

private class FakeExportRecordStore : ExportRecordStore {
    var records = listOf<ExportRecord>()

    override suspend fun all() = records
    override suspend fun save(record: ExportRecord) {
        records = records.filterNot { it.isSameExport(record) } + record
    }

    override suspend fun update(record: ExportRecord) {
        records = records.map { if (it.isSameExport(record)) record else it }
    }

    override suspend fun remove(record: ExportRecord) {
        records = records.filterNot { it.isSameExport(record) }
    }

    override suspend fun clear() {
        records = emptyList()
    }
}

class ShiftCalendarExporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var store: FakeCalendarStore
    private lateinit var records: FakeExportRecordStore
    private lateinit var exporter: ShiftCalendarExporter
    private val september = YearMonth.of(2026, 9)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = FakeCalendarStore()
        val repository = ShiftRepository(
            PrdokApi(server.url("/").toString().trimEnd('/')),
            FakePairingStore(Pairing(klic = "7abc", id = "99", ids = "s", provoz = "cp", skladnik = null)),
            File(tmp.root, "shifts"),
        )
        records = FakeExportRecordStore()
        val clock = Clock.fixed(Instant.parse("2026-09-01T00:00:00Z"), ZoneOffset.UTC)
        exporter = ShiftCalendarExporter(repository, store, records, clock)
    }

    @After
    fun tearDown() = server.shutdown()

    /** Two planned shifts and one offered one, which must not be exported. */
    private fun monthResponse() = MockResponse().setBody(
        """{"ulozsi":[],"err":[],"smeny":{"dochazka":[],
           "moznosti":[{"id":"9","kdy":"2026-09-19","od":"12:00:00","do":"20:00:00"}],
           "plan":[{"id":"1","kdy":"2026-09-05","od":"16:00:00","do":"23:00:00"},
                   {"id":"2","kdy":"2026-09-12","od":"16:00:00","do":"01:00:00"}]}}"""
    )

    @Test
    fun `exports only planned shifts with the title and alarm`() = runBlocking {
        server.enqueue(monthResponse())

        val summary = exporter.export(september, calendarId = 1, title = "Shift", alarmMinutesBefore = 30, mode = ExportMode.ADD_ONLY)

        assertEquals(ExportSummary(created = 2, updated = 0, deleted = 0, skipped = 0), summary)
        assertEquals(setOf(1, 2), store.events.values.map { it.shift.id }.toSet())
        assertEquals(setOf("Shift"), store.events.values.map { it.title }.toSet())
        assertEquals(setOf(30), store.events.values.map { it.alarmMinutesBefore }.toSet())
    }

    @Test
    fun `second add-only run skips what is already there and inspect reports it`() = runBlocking {
        server.enqueue(monthResponse())
        exporter.export(september, 1, "Shift", null, ExportMode.ADD_ONLY)

        // The month is cached now: no second network call needed.
        val inspection = exporter.inspect(september, 1)
        assertEquals(ExportInspection(plannedShifts = 2, alreadyExported = 2), inspection)
        assertEquals(true, inspection.shouldOfferSync)

        val again = exporter.export(september, 1, "Shift", null, ExportMode.ADD_ONLY)
        assertEquals(ExportSummary(created = 0, updated = 0, deleted = 0, skipped = 2), again)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `sync rewrites the title and removes events whose shift disappeared`() = runBlocking {
        server.enqueue(monthResponse())
        exporter.export(september, 1, "Old title", 30, ExportMode.ADD_ONLY)
        // Simulate an event left over from a shift the roster no longer has.
        store.insert(1, EventDraft(store.events.values.first().shift.copy(id = 555), "Old title", null))

        val summary = exporter.export(september, 1, "New title", null, ExportMode.SYNC)

        assertEquals(ExportSummary(created = 0, updated = 2, deleted = 1, skipped = 0), summary)
        assertEquals(setOf("New title"), store.events.values.map { it.title }.toSet())
        assertEquals(setOf<Int?>(null), store.events.values.map { it.alarmMinutesBefore }.toSet())
    }

    /** The month after shift 1 was given away, shift 2 moved and shift 3 was taken over. */
    private fun changedMonthResponse() = MockResponse().setBody(
        """{"ulozsi":[],"err":[],"smeny":{"dochazka":[],"moznosti":[],
           "plan":[{"id":"2","kdy":"2026-09-12","od":"18:00:00","do":"01:00:00"},
                   {"id":"3","kdy":"2026-09-25","od":"16:00:00","do":"23:00:00"}]}}"""
    )

    private fun emptyMonthResponse() = MockResponse().setBody(
        """{"ulozsi":[],"err":[],"smeny":{"dochazka":[],"moznosti":[],"plan":[]}}"""
    )

    private fun exportedShiftIds() = store.events.values.map { it.shift.id }.toSet()

    @Test
    fun `automatic sync refetches and follows the roster, keeping title and alarm`() = runBlocking {
        server.enqueue(monthResponse())
        exporter.export(september, 1, "Shift", 30, ExportMode.ADD_ONLY)
        server.enqueue(changedMonthResponse())

        exporter.syncExportedMonths()

        assertEquals(setOf(2, 3), exportedShiftIds())
        assertEquals(18, store.events.values.first { it.shift.id == 2 }.shift.start.hour)
        assertEquals(setOf("Shift"), store.events.values.map { it.title }.toSet())
        assertEquals(setOf<Int?>(30), store.events.values.map { it.alarmMinutesBefore }.toSet())
        assertEquals(2, records.records.single().eventCount)
    }

    @Test
    fun `a month that was never exported is not touched`() = runBlocking {
        exporter.syncExportedMonths()

        assertEquals(0, server.requestCount)
        assertEquals(emptySet<Int>(), exportedShiftIds())
    }

    @Test
    fun `deleting the exported events by hand stops the automatic sync`() = runBlocking {
        server.enqueue(monthResponse())
        exporter.export(september, 1, "Shift", null, ExportMode.ADD_ONLY)
        store.events.clear()
        server.enqueue(monthResponse())

        exporter.syncExportedMonths()

        assertEquals(emptySet<Int>(), exportedShiftIds())
        assertEquals(emptyList<ExportRecord>(), records.records)
    }

    @Test
    fun `a month emptied by the roster still picks up a shift taken over later`() = runBlocking {
        server.enqueue(monthResponse())
        exporter.export(september, 1, "Shift", null, ExportMode.ADD_ONLY)
        server.enqueue(emptyMonthResponse())
        exporter.syncExportedMonths()
        assertEquals(emptySet<Int>(), exportedShiftIds())
        server.enqueue(changedMonthResponse())

        exporter.syncExportedMonths()

        assertEquals(setOf(2, 3), exportedShiftIds())
    }

    @Test
    fun `a failed or shiftless response leaves the calendar alone`() = runBlocking {
        server.enqueue(monthResponse())
        exporter.export(september, 1, "Shift", null, ExportMode.ADD_ONLY)
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody("""{"ulozsi":[],"err":[]}"""))

        exporter.syncExportedMonths()
        exporter.syncExportedMonths()

        assertEquals(setOf(1, 2), exportedShiftIds())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `past months are forgotten without a request`() = runBlocking {
        records.save(ExportRecord(YearMonth.of(2026, 8), 1, "Shift", null, eventCount = 4))

        exporter.syncExportedMonths()

        assertEquals(emptyList<ExportRecord>(), records.records)
        assertEquals(0, server.requestCount)
    }
}
