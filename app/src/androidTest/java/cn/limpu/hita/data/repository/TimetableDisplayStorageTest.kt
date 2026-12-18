package cn.limpu.hita.data.repository

import android.app.Application
import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.repository.today.TodayReadState
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.model.timetable.TimetableGroupEntity
import cn.limpu.hita.data.model.timetable.TimetableSourceBaselineEntity
import cn.limpu.hita.data.model.timetable.TimetableVersionEntity
import cn.limpu.hita.data.model.timetable.TeachingVisibilityEntity
import cn.limpu.hita.data.model.timetable.EventEditHistoryEntity
import cn.limpu.hita.feature.timetable.display.DisplayScopeCoordinator
import cn.limpu.hita.feature.timetableshare.protocol.*
import cn.limpu.hita.ui.main.timeline.FragmentTimelineViewModel
import cn.limpu.hita.ui.widgets.WidgetConfigCodec
import cn.limpu.hita.ui.widgets.WidgetPrefs
import cn.limpu.hita.ui.widgets.today.TodayUtils
import com.limpu.component.data.DataState
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.sql.Timestamp
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class TimetableDisplayStorageTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val queries = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
    private lateinit var db: AppDatabase
    private lateinit var repository: TimetableRepository
    private lateinit var selectionResolver: DisplayScopeResolver
    private lateinit var coordinator: DisplayScopeCoordinator
    private val selections = CopyOnWriteArrayList<DisplayScope>()
    private val selectionTransactions = CopyOnWriteArrayList<Boolean>()
    private val refreshes = CopyOnWriteArrayList<Refresh>()
    private var onWidgetRefresh: () -> Unit = {}
    private val preferences get() = app.getSharedPreferences("timetable_display_scope", 0)
    private var previousPreferences: Map<String, *> = emptyMap<String, Any>()

    private data class Refresh(val source: String, val type: String?, val id: String?)

    @Before fun setUp() {
        previousPreferences = preferences.all
        preferences.edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .setQueryExecutor(queries)
            .build()
        selectionResolver = DisplayScopeResolver(app, db)
        coordinator = DisplayScopeCoordinator(
            persistSelection = { scope ->
                selections += scope
                selectionTransactions += db.inTransaction()
                selectionResolver.persistSelection(scope)
            },
            refreshWidgets = {
                recordRefresh("widgets")
                onWidgetRefresh()
            },
            scheduleLiveCourse = { recordRefresh("liveCourse") },
        )
        repository = TimetableRepository(app, db, coordinator)
    }

    private fun recordRefresh(source: String) {
        refreshes += Refresh(source, preferences.getString("display_scope_type", null),
            preferences.getString("display_scope_id", null))
    }

    private fun clearSelectionRecords() {
        selections.clear()
        selectionTransactions.clear()
        refreshes.clear()
    }

    @After fun tearDown() {
        try {
            flush()
            // Removing a LiveData observer does not wait for an already queued Room read.
            instrumentation.waitForIdleSync()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            do {
                val remaining = deadline - System.nanoTime()
                check(remaining > 0) { "Timetable queries did not finish before close" }
                val idle = queries.submit<Boolean> { queries.queue.isEmpty() }
            } while (!idle.get(remaining, TimeUnit.NANOSECONDS))
        } finally {
            db.close()
            queries.shutdown()
            preferences.edit().clear().apply {
                previousPreferences.forEach { (key, value) -> if (value is String) putString(key, value) }
            }.commit()
            assertTrue("Room executor did not stop", queries.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    private fun table(id: String, groupId: String? = null, start: Long = 0): Timetable = Timetable().apply {
        this.id = id
        name = id
        this.groupId = groupId
        startTime = Timestamp(start)
        endTime = Timestamp(Long.MAX_VALUE)
        db.timetableDao().saveTimetableSync(this)
    }

    private fun group(id: String) = TimetableGroupEntity().apply {
        this.id = id
        name = id
        db.timetableGroupDao().saveGroupSync(this)
    }

    @Test fun pinnedWidgetKeepsItsOwnRangeWithoutFallingBackAfterDeletion() {
        table("first")
        table("second")
        selectionResolver.persistSelection(DisplayScope.Single("first"))
        val prefs = WidgetPrefs(app)
        val pinned = Int.MIN_VALUE
        val following = pinned + 1
        try {
            prefs.write(pinned, WidgetConfigCodec.Config(
                WidgetConfigCodec.encodeScope(DisplayScope.Single("first")), WidgetConfigCodec.Background.CARD,
            ))
            prefs.write(following, WidgetConfigCodec.Config(null, WidgetConfigCodec.Background.PLAIN))
            fun ids(widget: Int) = TodayUtils.scopeIds(selectionResolver, prefs.read(widget).scopeKey)
            assertEquals(listOf("first"), ids(pinned))
            assertEquals(listOf("first"), ids(following))

            selectionResolver.persistSelection(DisplayScope.Single("second"))
            assertEquals(listOf("first"), ids(pinned))
            assertEquals(listOf("second"), ids(following))

            db.timetableDao().deleteTimetablesInIdsSync(listOf("first"))
            assertTrue(ids(pinned).isEmpty())
            assertEquals(listOf("second"), ids(following))
        } finally {
            prefs.delete(pinned)
            prefs.delete(following)
        }
    }

    private fun <T> callback(action: ((T) -> Unit) -> Unit): T {
        val done = CountDownLatch(1)
        var result: T? = null
        action { value ->
            assertEquals(Looper.getMainLooper(), Looper.myLooper())
            result = value
            done.countDown()
        }
        assertTrue("Repository callback timed out", done.await(10, TimeUnit.SECONDS))
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun flush() {
        callback<Boolean> { repository.actionRenameTimetable("missing-barrier", "barrier", it) }
    }

    private fun <T> awaitValue(data: LiveData<T>, accepts: (T) -> Boolean): T {
        val done = CountDownLatch(1)
        var result: T? = null
        val observer = Observer<T> { value ->
            if (accepts(value)) {
                result = value
                done.countDown()
            }
        }
        instrumentation.runOnMainSync { data.observeForever(observer) }
        try {
            assertTrue("LiveData timed out", done.await(10, TimeUnit.SECONDS))
            @Suppress("UNCHECKED_CAST")
            return result as T
        } finally { instrumentation.runOnMainSync { data.removeObserver(observer) } }
    }

    @Test fun movingLastMemberDeletesOldGroupAndRejectsMissingDestination() {
        group("old"); group("new")
        table("member", "old"); table("other", "new")
        assertTrue(callback<Boolean> { repository.actionAddToGroup("member", "new", it) })
        assertNull(db.timetableGroupDao().getGroupByIdSync("old"))
        assertEquals("new", db.timetableDao().getTimetableByIdSync("member")!!.groupId)
        assertFalse(callback<Boolean> { repository.actionAddToGroup("member", "gone", it) })
        assertEquals("new", db.timetableDao().getTimetableByIdSync("member")!!.groupId)
    }

    @Test fun creatingGroupValidatesAllMembersAndCleansPreviousGroups() {
        group("old")
        table("a", "old"); table("b")
        assertNull(callback<String?> { repository.actionCreateGroupWithMembers(emptyList(), it) })
        assertNull(callback<String?> { repository.actionCreateGroupWithMembers(listOf("a", "gone"), it) })
        assertEquals(listOf("old"), db.timetableGroupDao().getGroupsSync().map { it.id })
        assertEquals("old", db.timetableDao().getTimetableByIdSync("a")!!.groupId)
        val newId = callback<String?> { repository.actionCreateGroupWithMembers(listOf("a", "b", "a"), it) }!!
        assertNull(db.timetableGroupDao().getGroupByIdSync("old"))
        assertEquals(setOf("a", "b"), db.timetableGroupDao().getMembersSync(newId).map { it.id }.toSet())
    }

    @Test fun failedSecondMemberWriteRollsBackGroupAndEarlierMove() {
        group("old")
        table("a", "old"); table("b")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_member BEFORE UPDATE OF groupId ON timetable WHEN NEW.id = 'b' BEGIN SELECT RAISE(ABORT, 'injected member write failure'); END")
        assertNull(callback<String?> { repository.actionCreateGroupWithMembers(listOf("a", "b"), it) })
        assertEquals(listOf("old"), db.timetableGroupDao().getGroupsSync().map { it.id })
        assertEquals("old", db.timetableDao().getTimetableByIdSync("a")!!.groupId)
        assertNull(db.timetableDao().getTimetableByIdSync("b")!!.groupId)
    }

    private fun importedTable(id: String, owner: String, group: String? = null): Timetable {
        val item = table(id, group).apply { code = "SHENZHEN:2026-2027-1" }
        db.timetableDao().saveTimetableSync(item)
        db.timetableVersionDao().saveSource(TimetableSourceBaselineEntity(owner, id, "{}"))
        db.timetableVersionDao().insert(TimetableVersionEntity(
            "version-$id", owner, id, 1, null, 1L, "SOURCE", null, "test", "{}"
        ))
        db.teachingVisibilityDao().save(TeachingVisibilityEntity("row-$id", id, "pref-$id", 1))
        db.eventEditHistoryDao().insert(EventEditHistoryEntity(
            "history-$id", id, "event-$id", "DELETE", "{}", null, 1L
        ))
        db.subjectDao().saveSubjectSync(TermSubject().apply { timetableId = item.id })
        db.eventItemDao().insertEventSync(EventItem().apply { timetableId = item.id })
        return item
    }

    private fun removeLocal(
        tables: List<Timetable>, confirmation: TimetableRepository.ConfirmLocalRemoval? = null,
    ) = callback<Result<Unit>> { repository.actionDeleteTimetables(tables, confirmation, it) }

    @Test fun sameStudentWithAdditionalWebIdCanConfirmLocalRemovalWithoutGainingEditAccess() {
        val sessions = EasPreferenceSource(app)
        val original = sessions.getEasToken()
        try {
            val api = EASToken().apply { username = "student"; stuId = "student"; accessToken = "mock" }
            val owner = FollowedTeachingSectionStore.ownerKey(api)
            group("last")
            val item = importedTable("sz", owner, "last")
            api.id = "web-id"
            api.webCookies["SESSION"] = "local-web"
            sessions.saveEasToken(api)
            val denied = removeLocal(listOf(item))
            val confirm = denied.exceptionOrNull() as TimetableRepository.ConfirmLocalRemoval
            assertTrue(runCatching { repository.personalDeletionHistorySync(item.id) }.isFailure)
            assertNotNull(db.timetableVersionDao().source(owner, item.id))
            assertEquals(1, db.eventItemDao().getEventsOfTimetableSync(item.id).size)
            assertTrue(removeLocal(listOf(item), confirm).isSuccess)
            assertTrue(db.timetableDao().getTimetablesSync().isEmpty())
            assertNull(db.timetableGroupDao().getGroupByIdSync("last"))
            assertTrue(db.eventItemDao().getEventsOfTimetableSync(item.id).isEmpty())
            assertTrue(db.subjectDao().getSubjectsSync(item.id).isEmpty())
            assertTrue(db.timetableVersionDao().summaries(owner, item.id).isEmpty())
            assertNull(db.timetableVersionDao().source(owner, item.id))
            assertTrue(db.teachingVisibilityDao().all(item.id).isEmpty())
            assertTrue(db.eventEditHistoryDao().historyOfTimetableSync(item.id).isEmpty())
            assertEquals("mock", sessions.getEasToken().accessToken)
        } finally { sessions.saveEasToken(original) }
    }

    @Test fun localRemovalRejectsStaleConfirmationsAndReadOnlyProjectionsAtomically() {
        val sessions = EasPreferenceSource(app)
        val original = sessions.getEasToken()
        try {
            sessions.saveEasToken(EASToken())
            val item = importedTable("sz", "prior-account")
            val local = table("personal")
            val selection = listOf(item, local)
            val confirm = removeLocal(selection).exceptionOrNull() as TimetableRepository.ConfirmLocalRemoval
            assertTrue(removeLocal(listOf(item), confirm).isFailure)
            sessions.saveEasToken(EASToken().apply { username = "other"; sessionGeneration = 7L })
            assertTrue(removeLocal(selection, confirm).isFailure)
            val again = removeLocal(selection).exceptionOrNull() as TimetableRepository.ConfirmLocalRemoval
            db.timetableVersionDao().saveSource(TimetableSourceBaselineEntity("another", item.id, "{}"))
            assertTrue(removeLocal(selection, again).isFailure)
            val fresh = removeLocal(selection).exceptionOrNull() as TimetableRepository.ConfirmLocalRemoval
            db.timetableDao().saveTimetableSync(item.apply { code = "COURSE_PLAN:active" })
            assertTrue(removeLocal(selection, fresh).isFailure)
            assertTrue(removeLocal(selection).isFailure)
            assertEquals(setOf("sz", "personal"), db.timetableDao().getTimetablesSync().map { it.id }.toSet())
            assertEquals(1, db.eventItemDao().getEventsOfTimetableSync(item.id).size)
        } finally { sessions.saveEasToken(original) }
    }

    @Test fun legacyTeachingTableWithOnlyVersionsRequiresLocalConfirmation() {
        val item = importedTable("legacy", "prior-account")
        db.timetableVersionDao().deleteSourcesForTables(listOf(item.id))
        val confirmation = removeLocal(listOf(item)).exceptionOrNull() as TimetableRepository.ConfirmLocalRemoval
        assertEquals(1, db.timetableVersionDao().summaries("prior-account", item.id).size)
        assertTrue(removeLocal(listOf(item), confirmation).isSuccess)
        assertTrue(db.timetableVersionDao().summaries("prior-account", item.id).isEmpty())
    }

    @Test fun matchedOwnerDeletesOnlySelectedTablesAndFailedCleanupRollsBackEverything() {
        val owner = FollowedTeachingSectionStore.ownerKey(EasPreferenceSource(app).getEasToken())
        val target = importedTable("target", owner)
        val other = importedTable("keep", "another")
        val local = table("manual")
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER stop_cleanup BEFORE DELETE ON timetable_source_baseline " +
                "BEGIN SELECT RAISE(ABORT, 'injected failure'); END"
        )
        assertTrue(removeLocal(listOf(target, local)).isFailure)
        assertEquals(3, db.timetableDao().getTimetablesSync().size)
        assertEquals(1, db.timetableVersionDao().summaries(owner, target.id).size)
        assertEquals(1, db.eventItemDao().getEventsOfTimetableSync(target.id).size)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER stop_cleanup")
        assertTrue(removeLocal(listOf(target, local)).isSuccess)
        assertEquals(other.id, db.timetableDao().getTimetablesSync().single().id)
        assertEquals(1, db.timetableVersionDao().summaries("another", other.id).size)
        assertEquals(1, db.teachingVisibilityDao().all(other.id).size)
        assertEquals(1, db.eventEditHistoryDao().historyOfTimetableSync(other.id).size)
        assertNotNull(db.timetableVersionDao().source("another", other.id))
    }

    @Test fun deletingWithStaleCallerMembershipStillDeletesEmptyGroup() {
        val stale = table("a")
        group("g")
        db.timetableGroupDao().setTimetableGroupSync("a", "g")
        db.eventItemDao().insertEventSync(EventItem().apply { timetableId = "a"; name = "course" })
        repository.actionDeleteTimetables(listOf(stale))
        flush()
        assertNull(db.timetableDao().getTimetableByIdSync("a"))
        assertNull(db.timetableGroupDao().getGroupByIdSync("g"))
        assertTrue(db.eventItemDao().getEventsOfTimetableSync("a").isEmpty())
    }

    @Test fun renameCallbacksAreMainThreadAndReflectMissingRows() {
        table("a"); group("g")
        assertTrue(callback<Boolean> { repository.actionRenameTimetable("a", "renamed", it) })
        assertEquals("renamed", db.timetableDao().getTimetableByIdSync("a")!!.name)
        assertFalse(callback<Boolean> { repository.actionRenameTimetable("gone", "valid", it) })
        assertFalse(callback<Boolean> { repository.actionRenameGroup("gone", "valid", it) })
        assertFalse(callback<Boolean> { repository.actionRenameGroup("g", "   ", it) })
        assertTrue(callback<Boolean> { repository.actionRenameGroup("g", "renamed group", it) })
        assertEquals("renamed group", db.timetableGroupDao().getGroupByIdSync("g")!!.name)
    }

    @Test fun legacyDuplicateCleanupAlsoDeletesEmptyGroups() {
        group("g")
        table("default", "g").apply {
            name = app.getString(cn.limpu.hita.R.string.default_timetable_name)
            db.timetableDao().saveTimetableSync(this)
        }
        table("eas").apply {
            code = "BENBU:2026-2027-1"
            db.timetableDao().saveTimetableSync(this)
        }
        repository.cleanupDefaultDuplicateTimetablesSync()
        assertNull(db.timetableDao().getTimetableByIdSync("default"))
        assertNull(db.timetableGroupDao().getGroupByIdSync("g"))
        assertNotNull(db.timetableDao().getTimetableByIdSync("eas"))
    }

    private fun snapshot(): SharedTimetable {
        val start = 1767225600000L
        return SharedTimetable("5fb93366-071b-4bd6-a658-ff402a25311b", "朋友", ShareMode.FULL,
            SharedTerm("课表", "春季", start, start + 86400000L * 100),
            listOf(SharedPeriod(480, 540)), listOf("数学", "操作系统"),
            listOf(SharedOccurrence(start + 28800000, start + 32400000, 0, null),
                SharedOccurrence(start + 115200000, start + 118800000, 1, null)))
    }

    @Test fun eventWriteFailureRollsBackEntirePersonalSnapshotImport() {
        table("existing")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_import BEFORE INSERT ON events WHEN NEW.name = '操作系统' BEGIN SELECT RAISE(ABORT, 'injected event write failure'); END")
        val result = awaitValue(repository.importShareSnapshotAsTimetable(snapshot())) {
            it.state == DataState.STATE.FETCH_FAILED
        }
        assertEquals(DataState.STATE.FETCH_FAILED, result.state)
        assertTrue(result.message.orEmpty().contains("injected event write failure"))
        assertEquals(listOf("existing"), db.timetableDao().getTimetablesSync().map { it.id })
        db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM subject").use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        }
        db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM events").use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        }
    }

    @Test fun eventWriteFailureRollsBackNewIcsTimetable() {
        table("existing")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_ics BEFORE INSERT ON events BEGIN SELECT RAISE(ABORT, 'injected ICS write failure'); END")
        val ics = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//HITA//Test//EN",
            "BEGIN:VEVENT", "UID:atomic-import", "DTSTAMP:20260101T000000Z",
            "DTSTART:20260101T080000Z", "DTEND:20260101T090000Z", "SUMMARY:Math",
            "END:VEVENT", "END:VCALENDAR", "",
        ).joinToString("\r\n")
        val result = awaitValue(repository.importFromICSAsNewTimetable(ics.byteInputStream(), "test.ics")) {
            it.state == DataState.STATE.FETCH_FAILED
        }
        assertTrue(result.message.orEmpty().contains("injected ICS write failure"))
        assertEquals(listOf("existing"), db.timetableDao().getTimetablesSync().map { it.id })
        db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM subject").use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        }
        db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM events").use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        }
    }

    @Test fun newEasTableGroupsWithPreviousDefaultInsteadOfSelectingItself() {
        table("old", start = 1000)
        table("new", start = 0)
        var visibleAtRefresh: ResolvedDisplayScope? = null
        onWidgetRefresh = { visibleAtRefresh = selectionResolver.currentSync() }
        repository.autoGroupAfterEasImportSync("new")
        val resolver = DisplayScopeResolver(app, db)
        val scope = resolver.currentSync()!!
        assertTrue(scope.scope is DisplayScope.Group)
        assertEquals(setOf("old", "new"), scope.timetableIds.toSet())
        assertEquals(1, db.timetableGroupDao().getGroupsSync().size)
        assertEquals(listOf(scope.scope), selections)
        assertEquals("Selection must follow the grouping transaction", listOf(false), selectionTransactions)
        assertEquals(scope.scope, visibleAtRefresh!!.scope)
        assertEquals(setOf("old", "new"), visibleAtRefresh!!.timetableIds.toSet())
        assertEquals(listOf(Refresh("widgets", "group", scope.scope.id),
            Refresh("liveCourse", "group", scope.scope.id)), refreshes)
    }

    @Test fun addingEasTableToExistingGroupDoesNotSelectOrRefreshAgain() {
        group("g")
        table("old", "g"); table("other", "g"); table("new")
        coordinator.select(DisplayScope.Group("g"))
        clearSelectionRecords()

        repository.autoGroupAfterEasImportSync("new")

        assertEquals(setOf("old", "other", "new"), db.timetableGroupDao().getMembersSync("g").map { it.id }.toSet())
        assertEquals("g", preferences.getString("display_scope_id", null))
        assertTrue(selections.isEmpty())
        assertTrue(refreshes.isEmpty())
    }

    @Test fun automaticGroupingNoOpsDoNotSelectOrRefresh() {
        table("only")
        // No other display target, and no imported row, respectively.
        repository.autoGroupAfterEasImportSync("only")
        repository.autoGroupAfterEasImportSync("missing")
        assertTrue(selections.isEmpty())
        assertTrue(refreshes.isEmpty())

        coordinator.select(DisplayScope.Single("only"))
        clearSelectionRecords()
        repository.autoGroupAfterEasImportSync("only")
        group("g")
        table("already-grouped", "g")
        repository.autoGroupAfterEasImportSync("already-grouped")

        assertEquals(listOf("already-grouped"), db.timetableGroupDao().getMembersSync("g").map { it.id })
        assertNull(db.timetableDao().getTimetableByIdSync("only")!!.groupId)
        assertTrue(selections.isEmpty())
        assertTrue(refreshes.isEmpty())
    }

    @Test fun failedAutomaticGroupingRollsBackBeforeAnySelectionOrRefresh() {
        table("old"); table("new")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_auto_group BEFORE UPDATE OF groupId ON timetable WHEN NEW.id = 'new' BEGIN SELECT RAISE(ABORT, 'injected auto group failure'); END")

        try {
            repository.autoGroupAfterEasImportSync("new")
            fail("Automatic grouping must propagate its transaction failure")
        } catch (failure: android.database.sqlite.SQLiteException) {
            assertTrue(failure.message.orEmpty().contains("injected auto group failure"))
        }

        assertTrue(db.timetableGroupDao().getGroupsSync().isEmpty())
        assertTrue(db.timetableDao().getTimetablesSync().all { it.groupId == null })
        assertFalse(preferences.contains("display_scope_id"))
        assertTrue(selections.isEmpty())
        assertTrue(refreshes.isEmpty())
    }

    @Test fun selectionIsVisibleDuringRefreshAndEventuallyToBothResolvers() {
        table("a"); table("b", start = 1000)
        val otherResolver = DisplayScopeResolver(app, db)
        val initial = List(2) { CountDownLatch(1) }
        val updated = List(2) { CountDownLatch(1) }
        val observers = listOf(selectionResolver, otherResolver).mapIndexed { index, resolver ->
            val observer = Observer<ResolvedDisplayScope?> { scope ->
                when (scope?.scope) {
                    DisplayScope.Single("a") -> initial[index].countDown()
                    DisplayScope.Single("b") -> updated[index].countDown()
                    else -> Unit
                }
            }
            resolver to observer
        }
        instrumentation.runOnMainSync {
            observers.forEach { (resolver, observer) -> resolver.resolved.observeForever(observer) }
        }
        try {
            initial.forEach { assertTrue("Both readers must first observe the default", it.await(10, TimeUnit.SECONDS)) }

            coordinator.select(DisplayScope.Single("b"))

            assertEquals(listOf(Refresh("widgets", "single", "b"),
                Refresh("liveCourse", "single", "b")), refreshes)
            assertEquals(DisplayScope.Single("b"), selectionResolver.currentSync()!!.scope)
            assertEquals(DisplayScope.Single("b"), otherResolver.currentSync()!!.scope)
            updated.forEach { assertTrue("Both readers must observe the new preference", it.await(10, TimeUnit.SECONDS)) }
        } finally {
            instrumentation.runOnMainSync {
                observers.forEach { (resolver, observer) -> resolver.resolved.removeObserver(observer) }
            }
        }
    }

    @Test fun liveDataFallbackClearsInvalidSelectionWithoutPlatformRefresh() {
        table("a")
        val selected = table("b", start = 1000)
        coordinator.select(DisplayScope.Single("b"))
        clearSelectionRecords()
        val initial = CountDownLatch(1)
        val fallback = CountDownLatch(1)
        val preferenceCleared = CountDownLatch(1)
        val observer = Observer<ResolvedDisplayScope?> { scope ->
            if (scope?.scope == DisplayScope.Single("b")) initial.countDown()
            if (scope?.scope == DisplayScope.Single("a")) fallback.countDown()
        }
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "display_scope_id" && !preferences.contains(key)) preferenceCleared.countDown()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        instrumentation.runOnMainSync { selectionResolver.resolved.observeForever(observer) }
        try {
            assertTrue(initial.await(10, TimeUnit.SECONDS))
            repository.actionDeleteTimetables(listOf(selected))
            flush()

            assertTrue("LiveData must fall back after deletion", fallback.await(10, TimeUnit.SECONDS))
            assertTrue("The authoritative fallback must clear the preference", preferenceCleared.await(10, TimeUnit.SECONDS))
            assertEquals(DisplayScope.Single("a"), selectionResolver.currentSync()!!.scope)
            assertFalse(preferences.contains("display_scope_type"))
            assertFalse(preferences.contains("display_scope_id"))
            assertTrue(selections.isEmpty())
            assertTrue(refreshes.isEmpty())
        } finally {
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
            instrumentation.runOnMainSync { selectionResolver.resolved.removeObserver(observer) }
        }
    }

    @Test fun danglingLegacyMemberStillAppearsAsAnIndependentDisplayOption() {
        table("a", "missing-group")
        val resolver = DisplayScopeResolver(app, db)
        val options = awaitValue(resolver.options) { it.size == 1 }
        assertEquals(DisplayScope.Single("a"), options.single().scope)
        assertEquals(DisplayScope.Single("a"), resolver.currentSync()!!.scope)
    }

    @Test fun selectedSingleBecomesWholeGroupAndDissolvedGroupFallsBack() {
        group("g")
        table("a", "g"); table("b", "g"); table("unrelated", start = 1000)
        val resolver = DisplayScopeResolver(app, db)
        coordinator.select(DisplayScope.Single("a"))
        assertEquals(setOf("a", "b"), resolver.currentSync()!!.timetableIds.toSet())
        coordinator.select(DisplayScope.Group("g"))
        clearSelectionRecords()
        repository.actionDissolveGroup("g")
        flush()
        val fallback = resolver.currentSync()!!
        assertTrue(fallback.scope is DisplayScope.Single)
        assertFalse(preferences.contains("display_scope_id"))
        assertTrue(db.timetableDao().getTimetablesSync().all { it.groupId == null })
        assertTrue(selections.isEmpty())
        assertTrue(refreshes.isEmpty())
    }

    @Test fun groupSelectionBeforeRoomEmissionIsNotErasedByStaleSnapshot() {
        table("a"); table("b")
        val resolver = DisplayScopeResolver(app, db)
        val initialized = CountDownLatch(1)
        val grouped = CountDownLatch(1)
        val observer = Observer<ResolvedDisplayScope?> { value ->
            if (value != null) initialized.countDown()
            if (value?.scope == DisplayScope.Group("g") && value.timetableIds.toSet() == setOf("a", "b")) grouped.countDown()
        }
        instrumentation.runOnMainSync { resolver.resolved.observeForever(observer) }
        val writer = Executors.newSingleThreadExecutor()
        try {
            assertTrue(initialized.await(10, TimeUnit.SECONDS))
            // Keep the main thread busy so the transaction commits before its Room delivery.
            instrumentation.runOnMainSync {
                writer.submit {
                    db.runInTransaction {
                        group("g")
                        db.timetableGroupDao().setTimetableGroupSync("a", "g")
                        db.timetableGroupDao().setTimetableGroupSync("b", "g")
                    }
                }.get(10, TimeUnit.SECONDS)
                coordinator.select(DisplayScope.Group("g"))
            }
            assertTrue(grouped.await(10, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            assertEquals("g", preferences.getString("display_scope_id", null))
        } finally {
            writer.shutdown()
            instrumentation.runOnMainSync { resolver.resolved.removeObserver(observer) }
        }
    }

    @Test fun timelineClearsWhenLastScopeIsDeleted() {
        val a = table("a")
        val now = System.currentTimeMillis()
        db.eventItemDao().insertEventSync(EventItem().apply {
            timetableId = "a"; name = "visible"
            from = Timestamp(now); to = Timestamp(now + 60000)
        })
        val resolver = DisplayScopeResolver(app, db)
        lateinit var viewModel: FragmentTimelineViewModel
        instrumentation.runOnMainSync {
            viewModel = FragmentTimelineViewModel(repository, resolver)
            viewModel.startRefresh()
        }
        try {
            assertEquals(1, awaitValue(viewModel.todayEventsLiveData) { it.size == 1 }.size)
            repository.actionDeleteTimetables(listOf(a))
            flush()
            assertTrue(awaitValue(viewModel.todayEventsLiveData) { it.isEmpty() }.isEmpty())
        } finally {
            // This ViewModel is created without an Activity owning its lifecycle.
            runBlocking { withTimeout(10_000) { viewModel.viewModelScope.coroutineContext[Job]!!.cancelAndJoin() } }
        }
    }

    @Test fun widgetReminderAndAgentQueriesExcludeUnrelatedTablesAndHandleEmptyScope() {
        group("g")
        table("a", "g"); table("b", "g"); table("unrelated", start = 1000)
        val now = System.currentTimeMillis()
        val ids = DisplayScopeResolver(app, db).currentSync()!!.timetableIds
        for (tableId in listOf("a", "b", "unrelated")) {
            for (type in listOf(EventItem.TYPE.CLASS, EventItem.TYPE.EXAM)) {
                db.eventItemDao().insertEventSync(EventItem().apply {
                    timetableId = tableId; this.type = type; name = "match $tableId $type"
                    from = Timestamp(now + 60000); to = Timestamp(now + 120000)
                })
            }
        }
        fun assertScoped(events: List<EventItem>, count: Int) {
            assertEquals(count, events.size)
            assertEquals(setOf("a", "b"), events.map { it.timetableId }.toSet())
        }
        assertScoped(repository.getUpcomingEventsSync(now, now + 180000, ids), 4)
        assertScoped(repository.getEventsOfTimetablesSync(ids, now, now + 180000), 4)
        assertScoped(repository.searchEventsByKeywordSync("match", ids), 4)
        assertScoped(repository.getUpcomingExamsWithinReminderWindowSync(now, ids), 2)
        assertScoped(awaitValue(repository.getEventsDuring(now, now + 180000, ids)) { it.size == 4 }, 4)
        assertTrue(repository.getUpcomingEventsSync(now, now + 180000, emptyList()).isEmpty())
        assertTrue(repository.searchEventsByKeywordSync("match", emptyList()).isEmpty())
        assertTrue(repository.getEventsOfTimetablesSync(emptyList(), now, now + 180000).isEmpty())
        assertTrue(repository.getUpcomingExamsWithinReminderWindowSync(now, emptyList()).isEmpty())
        assertTrue(repository.getTodayEventsSync(emptyList()).isEmpty())
    }
    @Test fun todayReadStateDistinguishesLoadingFromAuthoritativeEmptyTarget() {
        val resolver = DisplayScopeResolver(app, db)
        instrumentation.runOnMainSync {
            assertEquals(TodayReadState.Loading, resolver.readState.value)
        }
        val ready = awaitValue(resolver.readState) { it is TodayReadState.Ready }
        assertNull((ready as TodayReadState.Ready).value)
        table("new-table")
        val withTable = awaitValue(resolver.readState) {
            it is TodayReadState.Ready && it.value?.timetableIds == listOf("new-table")
        }
        assertEquals(listOf("new-table"), (withTable as TodayReadState.Ready).value!!.timetableIds)
    }

    @Test fun todayReadStateTracksGroupMemberChangesFromSameResolver() {
        group("today-group")
        table("a", "today-group")
        val resolver = DisplayScopeResolver(app, db)
        val initial = awaitValue(resolver.readState) {
            it is TodayReadState.Ready && it.value?.timetableIds == listOf("a")
        }
        assertEquals(DisplayScope.Group("today-group"), (initial as TodayReadState.Ready).value!!.scope)
        table("b", "today-group")
        val updated = awaitValue(resolver.readState) {
            it is TodayReadState.Ready && it.value?.timetableIds?.toSet() == setOf("a", "b")
        }
        assertEquals(setOf("a", "b"), (updated as TodayReadState.Ready).value!!.timetableIds.toSet())
    }

    @Test fun shenzhenShowsBothParallelCoursesAndKeepsDistinctLegacyTable() = runBlocking {
        table("sz").apply {
            code = "SHENZHEN:2026-2027-1"
            db.timetableDao().saveTimetableSync(this)
        }
        table("legacy").apply {
            name = app.getString(cn.limpu.hita.R.string.default_timetable_name)
            db.timetableDao().saveTimetableSync(this)
        }
        val start = 1_800_000_000_000L
        fun insert(tableId: String, courseCode: String) {
            val subject = TermSubject().apply {
                code = courseCode
                name = "Parallel"
                timetableId = tableId
                id = "$tableId-$courseCode"
            }
            db.subjectDao().saveSubjectSync(subject)
            db.eventItemDao().insertEventSync(EventItem().apply {
                timetableId = tableId
                subjectId = subject.id
                name = subject.name
                from = Timestamp(start)
                to = Timestamp(start + 1000)
            })
        }
        insert("sz", "CS1001")
        insert("sz", "CS1002")
        insert("legacy", "CS1003")
        val ids = listOf("sz")
        assertEquals(2, repository.getUpcomingEventsSync(start, start + 1000, ids).size)
        val timeline = withTimeout(10_000) {
            repository.observeTimelineWindow(start, start + 1000, ids, includeAllExams = true)
                .first { it is TodayReadState.Ready } as TodayReadState.Ready
        }
        assertEquals(2, timeline.value.size)
        assertEquals(2, withTimeout(10_000) { repository.observeLocalTimetableEvents(ids, "test").first() }.size)
        repository.cleanupDefaultDuplicateTimetablesSync()
        assertNotNull(db.timetableDao().getTimetableByIdSync("legacy"))
    }

    @Test fun todayWindowFlowRespectsOverlapHiddenScopeAndExistingDisplayDedupe() = runBlocking {
        table("a"); table("b"); table("unrelated")
        val start = 1_800_000_000_000L
        val day = 86_400_000L
        fun row(id: String, table: String, from: Long, to: Long, hidden: Int = 0) = EventItem().apply {
            this.id = id; timetableId = table; name = "same teaching occurrence"
            this.from = Timestamp(from); this.to = Timestamp(to); this.hidden = hidden
        }
        db.eventItemDao().saveEvents(listOf(
            row("a-class", "a", start + 1000, start + 2000),
            row("b-duplicate", "b", start + 1000, start + 2000),
            row("overnight", "a", start + day - 1000, start + day + 1000),
            row("tomorrow", "b", start + day + 2000, start + day + 3000),
            row("previous-edge", "a", start - 1000, start),
            row("next-edge", "a", start + 2 * day, start + 2 * day + 1000),
            row("hidden", "a", start + 4000, start + 5000, hidden = 1),
            row("unrelated", "unrelated", start + 6000, start + 7000),
        ))
        suspend fun read() = withTimeout(10_000) {
            repository.observeTimelineWindow(start, start + 2 * day, listOf("a", "b"))
                .first { it is TodayReadState.Ready } as TodayReadState.Ready
        }
        val first = read().value
        assertEquals(3, first.size)
        assertTrue(first.any { it.id == "overnight" })
        assertTrue(first.any { it.id == "tomorrow" })
        assertEquals(1, first.count { it.id in setOf("a-class", "b-duplicate") })
        assertEquals(first.map { it.id }.toSet(), read().value.map { it.id }.toSet())
        val empty = withTimeout(10_000) {
            repository.observeTimelineWindow(start, start + 2 * day, emptyList())
                .first { it is TodayReadState.Ready } as TodayReadState.Ready
        }
        assertTrue(empty.value.isEmpty())
    }

    @Test fun todayOverviewIncludesAllScopeExamsWithoutExpandingCourseWindowAndReactsToChanges() = runBlocking {
        table("a"); table("b"); table("other")
        val start = 1_800_000_000_000L
        val day = 86_400_000L
        fun row(id: String, table: String, time: Long, exam: Boolean = true) = EventItem().apply {
            this.id = id; name = id; timetableId = table
            type = if (exam) EventItem.TYPE.EXAM else EventItem.TYPE.CLASS
            from = Timestamp(time); to = Timestamp(time + 1000)
        }
        val future = row("future-exam", "b", start + 20 * day)
        db.eventItemDao().saveEvents(listOf(
            row("past-exam", "a", start - 20 * day), future,
            row("today-course", "a", start + 1000, false),
            row("outside-course", "a", start + 5 * day, false),
            row("hidden-exam", "a", start + 10 * day).apply { hidden = 1 },
            row("other-exam", "other", start + 10 * day),
        ))
        val output = Channel<TodayReadState<List<EventItem>>>(Channel.UNLIMITED)
        val operation = launch {
            repository.observeTimelineWindow(start, start + 2 * day, listOf("a", "b"), includeAllExams = true)
                .collect { output.send(it) }
        }
        suspend fun ids() = withTimeout(10_000) {
            var state = output.receive()
            while (state == TodayReadState.Loading) state = output.receive()
            check(state is TodayReadState.Ready)
            state.value.map { it.id }.toSet()
        }
        try {
            assertEquals(setOf("past-exam", "future-exam", "today-course"), ids())
            future.hidden = 1
            db.eventItemDao().saveEvents(listOf(future))
            assertEquals(setOf("past-exam", "today-course"), ids())
        } finally {
            operation.cancelAndJoin(); output.close()
        }
    }

    @Test fun todayWindowReprojectsAccountCoursesWithoutDatabaseMutation() = runBlocking {
        table("a")
        val sessions = EasPreferenceSource(app)
        val original = sessions.getEasToken()
        val first = EASToken().apply { username = "today-synthetic-owner-a" }
        val second = EASToken().apply { username = "today-synthetic-owner-b" }
        val start = 1_800_000_000_000L
        fun row(id: String, owner: EASToken?) = EventItem().apply {
            this.id = id; name = id; timetableId = "a"
            source = if (owner == null) EventItem.SOURCE_MANUAL
                else "${EventItem.SOURCE_FOLLOWED_SCHOOL}:section:${FollowedTeachingSectionStore.ownerKey(owner)}"
            from = Timestamp(start + 1000); to = Timestamp(start + 2000)
        }
        val output = Channel<TodayReadState<List<EventItem>>>(Channel.UNLIMITED)
        sessions.saveEasToken(first)
        db.eventItemDao().saveEvents(listOf(row("a-course", first), row("b-course", second), row("personal", null)))
        val operation = launch {
            repository.observeTimelineWindow(start, start + 3000, listOf("a")).collect { output.send(it) }
        }
        suspend fun ids() = withTimeout(10_000) {
            var state = output.receive()
            while (state == TodayReadState.Loading) state = output.receive()
            check(state is TodayReadState.Ready) { "Expected successful local read" }
            state.value.map { it.id }.toSet()
        }
        try {
            assertEquals(setOf("a-course", "personal"), ids())
            sessions.saveEasToken(second)
            assertEquals(setOf("b-course", "personal"), ids())
            sessions.clearEasToken()
            assertEquals(setOf("personal"), ids())
            assertEquals(3, db.eventItemDao().allEventsIncludingHidden("a").size)
        } finally {
            operation.cancelAndJoin()
            output.close()
            sessions.saveEasToken(original)
        }
    }

}
