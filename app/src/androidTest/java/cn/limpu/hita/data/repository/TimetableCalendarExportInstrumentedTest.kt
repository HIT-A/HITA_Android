package cn.limpu.hita.data.repository

import android.Manifest
import android.app.Application
import android.content.ContentUris
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.Timetable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.sql.Timestamp
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TimetableCalendarExportInstrumentedTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun exportsOnlyVisibleEventsFromTheConfirmedTables() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        try {
            db.timetableDao().saveTimetablesSync(
                listOf("member-a", "member-b", "unselected", "empty").map { key ->
                    Timetable().apply { id = key; name = key }
                }
            )
            val first = event("class", "member-a")
            val exam = event("exam", "member-b").apply { type = EventItem.TYPE.EXAM }
            val hidden = event("hidden", "member-a").apply { this.hidden = 1 }
            val tag = event("tag", "member-a").apply { type = EventItem.TYPE.TAG }
            db.eventItemDao().saveEvents(listOf(first, exam, hidden, tag, event("other", "unselected")))

            val repository = TimetableExportRepository(db, app)
            val entries = repository.calendarEntries(setOf("member-a", "member-b", "empty")).associateBy { it.eventId }
            assertEquals(setOf(first.id, exam.id), entries.keys)
            val actual = entries.getValue(first.id)
            assertEquals(first.teacher, actual.description)
            assertEquals(first.place, actual.location)
            assertEquals(first.from.time, actual.startMillis)
            assertEquals(first.to.time, actual.endMillis)
            assertTrue(repository.calendarEntries(setOf("empty")).isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun missingPermissionReturnsBeforeAccessingTheCalendarProvider() = runBlocking {
        val denied = object : ContextWrapper(app) {
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int = PackageManager.PERMISSION_DENIED
            override fun getContentResolver() = error("Calendar provider must not be queried")
        }
        assertEquals(CalendarSyncRepository.Result.PermissionDenied, CalendarSyncRepository(denied).sync(emptyList()))
    }

    @Test
    fun repeatSyncUpdatesTheSameAndroidCalendarEventWithATeacherNote() = runBlocking {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 28)
        val resolver = app.contentResolver
        val permissions = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        permissions.forEach { ui.grantRuntimePermission(app.packageName, it) }
        val writable = resolver.query(
            Calendars.CONTENT_URI, arrayOf(Calendars._ID),
            "${Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
            arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()), null,
        )
        assumeTrue("Requires a calendar provider and an isolated calendar without existing writable accounts",
            writable?.use { !it.moveToFirst() } == true)
        val repo = CalendarSyncRepository(app)
        val entry = CalendarSyncEntry(
            "course", "Calendar fixture", "A101", "王老师",
            1_800_000_000_000L, 1_800_003_600_000L,
            CalendarSyncPlanner.idempotencyKey(UUID.randomUUID().toString(), "course", 1_800_000_000_000L),
        )
        assertEquals(CalendarSyncRepository.Result.NoWritableCalendar, repo.sync(listOf(entry)))
        val account = UUID.randomUUID().toString()
        val adapterUri = Calendars.CONTENT_URI.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(Calendars.ACCOUNT_NAME, account)
            .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            .build()
        val calendarId = ContentUris.parseId(checkNotNull(resolver.insert(adapterUri, ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, account)
            put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(Calendars.NAME, "HITA fixture")
            put(Calendars.CALENDAR_DISPLAY_NAME, "HITA fixture")
            put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER)
            put(Calendars.OWNER_ACCOUNT, account)
            put(Calendars.CALENDAR_TIME_ZONE, "Asia/Shanghai")
            put(Calendars.CALENDAR_COLOR, 0xff336699.toInt())
            put(Calendars.VISIBLE, 1)
            put(Calendars.SYNC_EVENTS, 1)
        })))
        try {
            fun savedEvents(): List<Pair<Long, String>> = checkNotNull(resolver.query(
                Events.CONTENT_URI, arrayOf(Events._ID, Events.EVENT_LOCATION),
                "${Events.CALENDAR_ID} = ? AND ${Events.DELETED} = 0", arrayOf(calendarId.toString()), null,
            )).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1)) }
            }

            val invalid = entry.copy(endMillis = entry.startMillis)
            assertEquals(CalendarSyncRepository.Result.Success(1, 0, 1), repo.sync(listOf(entry, invalid)))
            val original = savedEvents().single()
            assertEquals("A101", original.second)
            assertEquals(CalendarSyncRepository.Result.Success(0, 1, 0), repo.sync(listOf(entry.copy(location = "B202"))))
            assertEquals(listOf(original.first to "B202"), savedEvents())
        } finally {
            resolver.delete(ContentUris.withAppendedId(adapterUri, calendarId), null, null)
        }
    }

    private fun event(key: String, owner: String) = EventItem().apply {
        id = key
        timetableId = owner
        name = key
        place = "A101"
        teacher = "王老师"
        from = Timestamp(1_800_000_000_000L)
        to = Timestamp(1_800_003_600_000L)
    }
}
