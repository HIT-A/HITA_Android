package cn.limpu.hita.data.repository

import android.app.Application
import android.os.SystemClock
import androidx.annotation.WorkerThread
import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.*
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.model.timetable.TermSubject
import cn.limpu.hita.data.model.timetable.TimePeriodInDay
import cn.limpu.hita.data.model.timetable.Timetable
import cn.limpu.hita.data.source.dao.EventItemDao
import cn.limpu.hita.data.source.dao.SubjectDao
import cn.limpu.hita.data.source.dao.TimetableDao
import cn.limpu.hita.data.source.dao.TimetableGroupDao
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.data.source.preference.TimetablePreferenceSource
import cn.limpu.hita.data.source.preference.isUnverifiedTeachingOwner
import cn.limpu.hita.data.source.preference.signedOutTeachingKey
import cn.limpu.hita.data.source.web.eas.CampusDefaultSchedule
import cn.limpu.hita.utils.ColorTools
import cn.limpu.hita.utils.CourseCodeUtils
import cn.limpu.hita.utils.CourseNameUtils
import cn.limpu.hita.utils.LogUtils
import cn.limpu.hita.utils.TermNameFormatter
import com.limpu.component.data.DataState
import java.sql.Timestamp
import java.util.*
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 自动刷新课表的结果：会话失效单独上报，供上层引导重登而不是静默吞掉。 */
enum class AutoImportResult {
    SUCCESS,
    FAILED,
    NOT_LOGGED_IN,
    /** 已有自动导入在跑，本次请求被去重跳过。 */
    SKIPPED_IN_PROGRESS,
}

internal class ActiveTimetableImport(val scope: EasQueryScope, val job: Job)

internal class EASTimetableImportRepository(
    private val easPreferenceSource: EasPreferenceSource,
    private val eventItemDao: EventItemDao,
    private val timetableDao: TimetableDao,
    private val subjectDao: SubjectDao,
    private val timetableSnapshotStore: TimetableSnapshotStore,
    private val timetableMutationLock: TimetableMutationLock,
    private val timetableChangeStore: TimetableChangeStore,
    private val timetablePreferenceSource: TimetablePreferenceSource,
    private val appContext: Application,
    private val authEpoch: AtomicLong,
    private val tokenStateLock: Any,
    private val autoImportInProgress: AtomicReference<ActiveTimetableImport?>,
    private val captureSession: () -> EasQuerySession,
    private val queryTerms: suspend (EasQuerySession) -> DataState<List<TermItem>>,
    private val applicationScope: CoroutineScope,
    private val database: cn.limpu.hita.data.AppDatabase,
    private val timetableGroupDao: TimetableGroupDao,
    private val examImportRepository: ExamImportRepository,
    private val autoGroupImportedTimetable: (String) -> Unit,
    private val examReads: ExamReadStateStore? = null,
    private val manualImports: MutableMap<EasTimetableImportGuard, EasQueryScope> = mutableMapOf(),
) {
    private companion object {
        /** 研究生课表链路一次导入要串行访问学期、校历、总课表、已选与作息多个页面。 */
        private const val GRADUATE_REMOTE_TIMEOUT_MILLIS = 45_000L
        private const val GRADUATE_META_TIMEOUT_MILLIS = 30_000L
        private const val GRADUATE_IMPORT_BUDGET_MILLIS = 75_000L
        private const val DEFAULT_REMOTE_TIMEOUT_MILLIS = 6_000L
        private const val DEFAULT_EXAM_TIMEOUT_MILLIS = 8_000L
        private const val DEFAULT_IMPORT_BUDGET_MILLIS = 25_000L
        private const val SHENZHEN_META_TIMEOUT_MILLIS = 8_000L
    }

    private val changeRecovery = TimetableChangeRecovery(
        appContext, database, timetableChangeStore, timetableSnapshotStore, timetableMutationLock
    )

    /** 威海研究生的课表/作息/学期全部走独立 yjsgl 会话，作息以教务 `kbjclist` 为准。 */
    private fun isWeihaiGraduate(session: EasQuerySession): Boolean =
        session.campus == EASToken.Campus.WEIHAI && session.studentType == EASToken.TYPE.GRAD

    private class AmbiguousSourceOwner(val needsConfirmation: Boolean = false) : IllegalStateException("课表来源归属不明确，已保留原课表，请核对教务账号")

    /** Remote work is cancellable; after the Room transaction owns commit, it finishes atomically. */
    suspend fun importTimetableOfTerm(
        session: EasQuerySession,
        requestedTerm: TermItem,
        requestedDate: Calendar,
        requestedSchedule: List<TimePeriodInDay>,
        importMode: TimetableImportMode = TimetableImportMode.REPLACE,
        importOperation: EasTimetableImportGuard? = null,
        timeoutMillis: Long = 90_000L,
        checkRequest: TimetableCheck? = null,
    ): DataState<Boolean> {
        require(timeoutMillis > 0)
        require(checkRequest == null || (importOperation != null && importMode == TimetableImportMode.MERGE))
        val term = requestedTerm.copyForQuery()
        val startDate = (requestedDate.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            firstDayOfWeek = Calendar.MONDAY
            set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val schedule = requestedSchedule.map { it.clone() }
        if (!session.loggedIn) return DataState(DataState.STATE.NOT_LOGGED_IN)
        session.ensureCurrent()
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        val operation = importOperation ?: synchronized(tokenStateLock) {
            session.ensureCurrent()
            cancelAutomaticImport()
            EasTimetableImportGuard(session.token, authEpoch.get(), deadline).also { manualImports[it] = session.scope }
        }
        val graduate = isWeihaiGraduate(session)
        return try {
            session.whileCurrent {
                withContext(Dispatchers.IO) {
                    val prepared = withTimeoutOrNull(timeoutMillis) {
                        // 研究生课表需要串行访问已选与校历，单次取数明显慢于老教务；
                        // 其余校区的超时语义仍由外层 timeoutMillis 独占。
                        val timetableState = if (graduate) {
                            withTimeoutOrNull(GRADUATE_REMOTE_TIMEOUT_MILLIS) {
                                session.service.getTimetableOfTermOnce(term, session.token)
                            } ?: return@withTimeoutOrNull PreparedResult.Failed(
                                DataState(DataState.STATE.FETCH_FAILED, "获取课表超时，请重试")
                            )
                        } else {
                            session.service.getTimetableOfTermOnce(term, session.token)
                        }
                        currentCoroutineContext().ensureActive()
                        session.ensureCurrent()
                        if (timetableState.state != DataState.STATE.SUCCESS) {
                            return@withTimeoutOrNull PreparedResult.Failed(
                                DataState(timetableState.state, timetableState.message)
                            )
                        }
                        val courses = timetableState.data
                        if (courses.isNullOrEmpty()) {
                            return@withTimeoutOrNull PreparedResult.Failed(DataState(DataState.STATE.FETCH_FAILED, "empty timetable"))
                        }
                        check(operation.tryStartProcessing()) { "Import operation already completed" }
                        // 研究生已选课程响应同时提供 `kbjclist` 作息与学分/性质/类别元数据，
                        // 失败只降级为无元数据，不阻断课表导入。
                        val meta = when {
                            graduate -> withTimeoutOrNull(GRADUATE_META_TIMEOUT_MILLIS) {
                                fetchSelectedSubjectMeta(term, session)
                            } ?: SelectedSubjectMeta()
                            session.campus == EASToken.Campus.SHENZHEN -> withTimeoutOrNull(
                                SHENZHEN_META_TIMEOUT_MILLIS
                            ) { fetchSelectedSubjectMeta(term, session) } ?: SelectedSubjectMeta()
                            else -> SelectedSubjectMeta()
                        }
                        currentCoroutineContext().ensureActive()
                        session.ensureCurrent()
                        PreparedResult.Ready(courses, meta, timetableState.message.takeIf {
                            session.campus == EASToken.Campus.SHENZHEN
                        })
                    } ?: return@withContext DataState(DataState.STATE.FETCH_FAILED, "导入超时，请重试")
                    if (prepared is PreparedResult.Failed) return@withContext prepared.state
                    val remote = prepared as PreparedResult.Ready
                    val coroutine = currentCoroutineContext()
                    // Keep token -> shared timetable -> SQLite acquisition order. Cancellation is
                    // checked inside Room too, because acquiring its connection can block.
                    synchronized(tokenStateLock) {
                        timetableMutationLock.exclusive {
                            coroutine.ensureActive()
                            session.ensureCurrent()
                            var committed: PreparedImport? = null
                            var recoveredOwner: String? = null
                            var previousOwner: String? = null
                            var emptyEvents = false
                            changeRecovery.commitWithStaging {
                                coroutine.ensureActive()
                                session.ensureCurrent()
                                // Preparation reads the latest local subjects/timetable under the same
                                // serialization boundary as the write, including concurrent first imports.
                                val data = prepareImport(term, session.token, startDate, schedule, remote.courses, remote.meta)
                                if (data.events.isEmpty()) { emptyEvents = true; return@commitWithStaging }
                                coroutine.ensureActive()
                                if (SystemClock.elapsedRealtime() >= deadline ||
                                    !operation.tryBeginCommit(authEpoch.get(), easPreferenceSource.getEasToken(), SystemClock.elapsedRealtime())) {
                                    return@commitWithStaging
                                }
                                val timetable = data.timetable
                                if (checkRequest != null && !checkRequest.accepts(timetable.id, data.isNewTimetable)) {
                                    return@commitWithStaging
                                }
                                val owner = easPreferenceSource.teachingOwner
                                val explicitReplace = importOperation == null && importMode == TimetableImportMode.REPLACE
                                if (owner.current.isUnverifiedTeachingOwner() && !(data.isNewTimetable && explicitReplace)) {
                                    checkRequest?.ownerMismatch(TimetableCheckResult.IDENTITY_INCOMPLETE)
                                    throw AmbiguousSourceOwner()
                                }
                                val snapshotOwnerKey = when {
                                    checkRequest != null -> {
                                        recoveredOwner = verifyCheckOwner(checkRequest, session, timetable, term)
                                        recoveredOwner ?: owner.current
                                    }
                                    !data.isNewTimetable ->
                                        importOwner(timetable.id, explicitReplace) {
                                            previousOwner = it
                                        }
                                    else -> owner.current
                                }
                                val versions = TimetableVersionStore(database, snapshotOwnerKey, changes = timetableChangeStore)
                                // 全库快照会迁移旧个人课关联。只检查已有关联的表时不动任何本地课程。
                                val beforeVersions = if (checkRequest == null) versions.allContent() else null
                                if (importMode == TimetableImportMode.MERGE) {
                                    applyMergedTimetable(
                                        term, snapshotOwnerKey, timetable, data.pendingSubjects, data.events,
                                        data.maxTs, data.timetableCode, buildTimetableName(term, session.campus),
                                        startDate.timeInMillis, data.schedule, data.isNewTimetable, checkRequest,
                                        session.campus.takeIf { session.studentType == EASToken.TYPE.UNDERGRAD },
                                    )
                                    // 若另一张表已有整批变更，本轮比对未完成，不提交暂存的来源选择。
                                    if (checkRequest?.result == TimetableCheckResult.OTHER_BATCH) throw AmbiguousSourceOwner()
                                } else {
                                    eventItemDao.deleteCourseFromTimetable(timetable.id)
                                    subjectDao.saveSubjectsSync(data.pendingSubjects.values.toList())
                                    eventItemDao.saveEvents(data.events)
                                    val current = timetableDao.getTimetableByIdSync(timetable.id)
                                    timetable.name = current?.name ?: buildTimetableName(term, session.campus)
                                    timetable.groupId = current?.groupId
                                    timetable.startTime = Timestamp(startDate.timeInMillis)
                                    timetable.endTime = Timestamp(data.maxTs)
                                    timetable.code = data.timetableCode
                                    timetable.scheduleStructure = data.schedule
                                    timetableDao.saveTimetableSync(timetable)
                                    val courses = data.events.groupBy { it.subjectId }.mapNotNull { (id, events) ->
                                        data.pendingSubjects[id]?.let { subject -> MergeCourse(id, subject.name, subject.code,
                                            events.map { it.toMergeLesson(startDate.timeInMillis) }) }
                                    }
                                    SourceTimetableStore(database).save(snapshotOwnerKey, timetable.id,
                                        SourceTimetableState(accepted = courses, observed = courses))
                                    // 只作废本次实际写入的账号和课表。随数据库事务提交，失败可重放。
                                    timetableChangeStore.discardReplacedSource(snapshotOwnerKey, timetable.id)
                                }
                                if (beforeVersions != null) {
                                    cleanupDefaultDuplicateTimetablesAfterImport(timetable.id)
                                    versions.recordChanges(beforeVersions, "SOURCE")
                                }
                                committed = data
                            }
                            val data = committed
                            if (data == null) {
                                DataState(DataState.STATE.FETCH_FAILED, if (emptyEvents) "empty events" else "导入超时，请重试")
                            } else {
                                // 比对事务成功后才发布关联。这里仍持有账号和课表锁，不能清理本次比对出的变更。
                                previousOwner?.let { easPreferenceSource.teachingOwner.confirmPreviousOwner(it) }
                                if (checkRequest?.result?.compared == true) recoveredOwner?.let {
                                    easPreferenceSource.teachingOwner.recoverConfirmed(easPreferenceSource.getEasToken(), it)
                                }
                                // Post-commit bookkeeping must not report an already persisted import as failed.
                                if (data.isNewTimetable) {
                                    runCatching { autoGroupImportedTimetable(data.timetable.id) }
                                        .onFailure { LogUtils.e("import: auto-group failed", it) }
                                }
                                DataState(true, DataState.STATE.SUCCESS).apply { message = remote.notice }
                            }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // 自动任务无法确认归属时，连同后续的考试写入一起停止。
            if (error is AmbiguousSourceOwner) {
                if (importOperation != null) throw error
                val message = when {
                    easPreferenceSource.teachingOwner.current.isUnverifiedTeachingOwner() -> R.string.timetable_identity_incomplete
                    error.needsConfirmation -> R.string.timetable_identity_confirm_first
                    else -> R.string.timetable_check_owner
                }
                return DataState(DataState.STATE.FETCH_FAILED, appContext.getString(message))
            }
            LogUtils.e("import: failed for term=${term.getCode()}", error)
            DataState(DataState.STATE.FETCH_FAILED, error.message)
        } finally {
            operation.finishProcessing()
            if (importOperation == null) synchronized(tokenStateLock) { manualImports.remove(operation) }
        }
    }

    /** 已有教务表共用归属校验。只有可核实的深圳本科旧身份可以跨表关联。 */
    private fun importOwner(table: String, replace: Boolean, bindAfterCommit: (String) -> Unit): String {
        val owner = easPreferenceSource.teachingOwner
        val current = owner.current
        val dao = database.timetableVersionDao()
        val owners = dao.removalOwners(table)
        val selected = timetableChangeStore.selectedOwner(table)
        if (selected != null) {
            if (selected != current || dao.source(current, table) == null) throw AmbiguousSourceOwner()
            if (timetableChangeStore.confirmedSource(table, owners) == current) return current
            // 来源集合变化后，旧选择失效。仅原来选定且仍有导入记录的本人可显式重新确认。
            if (!replace) throw AmbiguousSourceOwner()
            timetableChangeStore.confirmSource(table, current, owners)
            return current
        }
        if (replace) {
            // 只恢复本次会话明确导入的临时来源，或核对没有基线的旧表历史。
            val token = easPreferenceSource.getEasToken()
            val sources = dao.sourceOwners(table)
            val singleSource = sources.singleOrNull()
            if (sources.isEmpty() || (singleSource != null && owner.canCompleteIdentity(token, singleSource))) {
                val canRebuild = owners.all { key ->
                    key == current || key in sources ||
                        key == signedOutTeachingKey && dao.summaries(key, table).all { it.reason == "INITIAL" }
                }
                if (!canRebuild) throw AmbiguousSourceOwner()
                val rebuilt = (owners + current).distinct()
                // 在快照前让当前表可读，旧课程的隐藏状态和个人科目才能在覆盖前得到保护。
                if (singleSource != null) {
                    val baseline = dao.source(singleSource, table) ?: throw AmbiguousSourceOwner()
                    dao.saveSource(baseline.copy(ownerKey = current))
                    timetableChangeStore.discardReplacedSource(singleSource, table)
                }
                if (rebuilt.size > 1) timetableChangeStore.confirmSource(table, current, rebuilt)
                return current
            }
            if (singleSource != null && owners.singleOrNull() == singleSource &&
                owner.mayConfirmMissingIdentity(token, singleSource)) {
                throw AmbiguousSourceOwner(needsConfirmation = true)
            }
        }
        if (owners.size > 1) {
            if (dao.source(current, table) == null) throw AmbiguousSourceOwner()
            // 仅历史版本（包括 INITIAL）不证明归属。显式覆盖也不能接管其他账号的表。
            if (!replace) throw AmbiguousSourceOwner()
            owners.singleOrNull { it != current }?.let { old ->
                if (owner.canRecover(easPreferenceSource.getEasToken(), old)) {
                    timetableChangeStore.discardReplacedSource(old, table)
                }
            }
            timetableChangeStore.confirmSource(table, current, owners)
            return current
        }
        val old = owners.singleOrNull() ?: throw AmbiguousSourceOwner()
        if (old == current && (replace || dao.source(old, table) != null)) return current
        if (!owner.matchesPreviousOwner(old) || dao.source(old, table) == null) throw AmbiguousSourceOwner()
        if (hasConflictingTerm(table, old, current)) {
            if (!replace) throw AmbiguousSourceOwner()
        } else bindAfterCommit(old)
        return old
    }

    // 归属映射会跨学期生效，不得让其他学期已有的关联失效。
    private fun hasConflictingTerm(tableId: String, old: String, current: String): Boolean {
        val dao = database.timetableVersionDao()
        return timetableDao.getTimetablesSync().any { other ->
            other.id != tableId && dao.removalOwners(other.id).let {
                current in it || (old in it && it.size > 1)
            }
        }
    }

    /** 仅用于手动检查，返回经用户确认的旧键。账号锁、课表锁和 Room 事务内调用。 */
    private fun verifyCheckOwner(
        request: TimetableCheck, session: EasQuerySession, table: Timetable, term: TermItem,
    ): String? {
        fun reject(reason: TimetableCheckResult): Nothing {
            request.ownerMismatch(reason)
            throw AmbiguousSourceOwner()
        }
        val owner = easPreferenceSource.teachingOwner
        val dao = database.timetableVersionDao()
        val owners = dao.removalOwners(table.id)
        val mixed = owners.size > 1
        val selected = timetableChangeStore.selectedOwner(table.id)
        if (selected != null) {
            if (selected != owner.current) reject(TimetableCheckResult.OWNER_MISMATCH)
            if (timetableChangeStore.confirmedSource(table.id, owners) != selected) {
                reject(TimetableCheckResult.OWNER_CONFLICT)
            }
        }
        if (request.verifiedOwner(owners, owner.current) || selected == owner.current) {
            if (request.approved != null) reject(TimetableCheckResult.OWNER_CHANGED)
            if (owner.current !in dao.sourceOwners(table.id)) reject(TimetableCheckResult.OWNER_MISSING)
            return null
        }
        if (owners.isEmpty() || owners.singleOrNull()?.isBlank() == true) reject(TimetableCheckResult.OWNER_MISSING)
        val old = if (mixed) {
            // 只允许当前键和同一深圳本科账号可精确重算的旧键。第三个键不能参与自动恢复。
            if (owners.size != 2 || owner.current !in owners) reject(TimetableCheckResult.OWNER_CONFLICT)
            owners.single { it != owner.current }
        } else owners.single()
        val token = easPreferenceSource.getEasToken()
        val missingIdentity = !mixed && owner.mayConfirmMissingIdentity(token, old)
        if (!missingIdentity && !owner.canRecover(token, old)) {
            reject(if (mixed) TimetableCheckResult.OWNER_CONFLICT else TimetableCheckResult.OWNER_MISMATCH)
        }
        // 版本和旧文件快照可能只是本地内容，只有原始导入基线可用于恢复后比对。
        val previous = dao.source(old, table.id)
        val current = if (mixed) dao.source(owner.current, table.id) else null
        val source = current ?: previous ?: reject(TimetableCheckResult.OWNER_MISSING)
        val store = SourceTimetableStore(database)
        val baseline = store.decode(source)
        if (baseline.accepted.isEmpty()) reject(TimetableCheckResult.OWNER_MISSING)
        if (!mixed && !missingIdentity && hasConflictingTerm(table.id, old, owner.current)) {
            reject(TimetableCheckResult.OWNER_CONFLICT)
        }
        // 确认期间若任一来源增加、消失或变化，旧确认都必须作废。
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        digest.update(if (mixed) 1.toByte() else 0.toByte())
        previous?.let { digest.update(it.payload.toByteArray()) }
        digest.update(0.toByte())
        current?.let { digest.update(it.payload.toByteArray()) }
        val evidence = TimetableRecovery(table.id, table.name.orEmpty(), table.code.orEmpty(), term.id,
            old, owner.current, session.scope.sessionGeneration, authEpoch.get(),
            session.scope.hasWebSession, session.scope.hasBearer, Base64.getEncoder().encodeToString(digest.digest()),
            missingIdentity = missingIdentity)
        if (!request.acceptsRecovery(evidence)) {
            if (request.offer != null && !missingIdentity) owner.requireConfirmation(old)
            throw AmbiguousSourceOwner()
        }
        if (mixed || missingIdentity) {
            // 不全局重绑，不影响其他学期。只有旧键有基线时沿用它，避免吞掉尚未比对的调课。
            if (current == null) store.save(owner.current, table.id, baseline)
            timetableChangeStore.discardReplacedSource(old, table.id)
            timetableChangeStore.confirmSource(table.id, owner.current, dao.removalOwners(table.id))
            return null
        }
        return old
    }

    private sealed interface PreparedResult {
        data class Ready(val courses: List<CourseItem>, val meta: SelectedSubjectMeta, val notice: String?) : PreparedResult
        data class Failed(val state: DataState<Boolean>) : PreparedResult
    }

    private data class PreparedImport(
        val timetable: Timetable,
        val isNewTimetable: Boolean,
        val timetableCode: String,
        val pendingSubjects: Map<String, TermSubject>,
        val events: List<EventItem>,
        val maxTs: Long,
        val schedule: List<TimePeriodInDay>,
    )

    private fun prepareImport(
        term: TermItem,
        easToken: EASToken,
        startDate: Calendar,
        schedule: List<TimePeriodInDay>,
        courseItems: List<CourseItem>,
        meta: SelectedSubjectMeta,
    ): PreparedImport {
        val timetableCode = EASTimetableCode.of(easToken.campus, term, easToken.stutype)
        val legacyTimetableCode = term.getCode()
        val teacherMap = meta.teacherMap
        val creditMap = meta.creditMap
        val maxPeriod = courseItems.maxOfOrNull { item ->
            (item.begin + item.last - 1).coerceAtLeast(item.begin)
        } ?: 0
        val complete = if (easToken.stutype == EASToken.TYPE.UNDERGRAD) {
            CampusDefaultSchedule.completeDefaultPrefix(easToken.campus, schedule)
        } else null
        val safeSchedule = buildSafeSchedule(complete ?: schedule, maxPeriod)
        LogUtils.d(
            "import: processing term=${term.getCode()} campus=${easToken.campus} code=$timetableCode courseCount=${courseItems.size} maxPeriod=$maxPeriod schedule=${describeSchedule(safeSchedule)}"
        )
        //更新timetable信息
        var timetable = timetableDao.getTimetableByEASCodeCandidatesSync(
            EASTimetableCode.candidates(term, easToken.campus, easToken.stutype),
            timetableCode,
            legacyTimetableCode
        )
        val isNewTimetable = timetable == null
        if (timetable == null) {
            timetable = Timetable()
        }
        //记录最后的时间戳，作为学期结束的标志
        var maxTs: Long = 0
        //添加时间表
        val events = mutableListOf<EventItem>()
        val pendingSubjects = linkedMapOf<String, TermSubject>()
        val subjectsByKey = mutableMapOf<String, TermSubject>()
        val existingRows = eventItemDao.allEventsIncludingHidden(timetable.id)
        val teachingSubjects = existingRows.filter { it.isTeachingCourse() }.mapTo(hashSetOf()) { it.subjectId }
        val personalSubjects = existingRows.filter { it.source != EventItem.SOURCE_EAS_IMPORT }.mapTo(hashSetOf()) { it.subjectId }
        subjectDao.getSubjectsSync(timetable.id).filterNot {
            it.id.startsWith("personal:") || (it.id in personalSubjects && it.id !in teachingSubjects)
        }.forEach { subject ->
            EasImportIdentity.registerSubject(
                subjectsByKey,
                subject,
                CourseNameUtils.normalize(subject.name) ?: subject.name,
                subject.name,
            )
        }
        val generatedClassKeys = EasImportIdentity.Occurrences()

        // Count free time courses before processing
        val freeTimeCount = courseItems.count { item ->
            !item.startTime.isNullOrBlank() && !item.endTime.isNullOrBlank() && item.begin == -1 && item.last == -1
        }
        LogUtils.d("import: courses=${courseItems.size} freeTime=$freeTimeCount period=${courseItems.size - freeTimeCount}")

        for (item in courseItems) {
            // Check if this is a free time course (has startTime/EndTime)
            val isFreeTimeCourse = !item.startTime.isNullOrBlank() && !item.endTime.isNullOrBlank() && item.begin == -1 && item.last == -1

            // Debug log for experiment courses
            // Skip period-based courses with invalid indices
            if (!isFreeTimeCourse) {
                val startIndex = item.begin - 1
                val endIndex = item.begin + item.last - 2
                if (startIndex !in safeSchedule.indices || endIndex !in safeSchedule.indices) {
                    continue
                }
            }

            val rawName = item.name?.toString().orEmpty().trim()
            if (rawName.isBlank()) {
                continue
            }
            val normalizedName = CourseNameUtils.normalize(rawName) ?: rawName
            val code = (
                CourseCodeUtils.normalize(item.code)
                    ?: item.code?.trim().orEmpty()
                ).ifBlank {
                meta.codeMap[rawName]
                    ?: meta.codeMap[normalizedName]
                    ?: ""
            }

            //添加科目
            var subject = EasImportIdentity.findReusableSubject(
                subjectsByKey,
                code,
                normalizedName,
                rawName,
            )
            if (subject == null) {//不存在，新建
                subject = TermSubject()
                // 优先保存完整的原始名称
                subject.name = rawName
                subject.timetableId = timetable.id
                subject.id = UUID.randomUUID().toString()
                subject.color = ColorTools.colorForName(normalizedName)
            } else {
                // 科目已存在，总是尝试更新为更完整的名称
                // 优先选择包含更多信息（括号、方括号）的名称
                val oldHasBrackets = subject.name.contains("（") || subject.name.contains("(") ||
                                               subject.name.contains("[") || subject.name.contains("【")
                val newHasBrackets = rawName.contains("（") || rawName.contains("(") ||
                                               rawName.contains("[") || rawName.contains("【")

                // 如果新名称包含括号信息（通常更完整），或者新名称明显更长，则更新
                if (newHasBrackets && !oldHasBrackets) {
                    subject.name = rawName
                } else if (rawName.length > subject.name.length + 2) {
                    // 只有新名称明显更长时才更新（避免因细微差异反复更新）
                    subject.name = rawName
                }
            }
            if (code.isNotBlank() && subject.code.isNullOrBlank()) {
                subject.code = code
            }
            if (subject.credit <= 0f) {
                val mappedCredit = creditMap[code]
                    ?: creditMap[rawName]
                    ?: creditMap[normalizedName]
                if (mappedCredit != null && mappedCredit > 0f) {
                    subject.credit = mappedCredit
                }
            }
            if (subject.field.isNullOrBlank()) {
                val mappedField = meta.fieldMap[code]
                    ?: meta.fieldMap[rawName]
                    ?: meta.fieldMap[normalizedName]
                if (!mappedField.isNullOrBlank()) {
                    subject.field = mappedField
                }
            }
            if (subject.selectCategory.isNullOrBlank()) {
                val mappedSelect = meta.selectCategoryMap[code]
                    ?: meta.selectCategoryMap[rawName]
                    ?: meta.selectCategoryMap[normalizedName]
                if (!mappedSelect.isNullOrBlank()) {
                    subject.selectCategory = mappedSelect
                }
            }
            if (subject.nature.isNullOrBlank()) {
                val mappedNature = meta.natureMap[code]
                    ?: meta.natureMap[rawName]
                    ?: meta.natureMap[normalizedName]
                if (!mappedNature.isNullOrBlank()) {
                    subject.nature = mappedNature
                }
            }
            EasImportIdentity.registerSubject(
                subjectsByKey,
                subject,
                normalizedName,
                subject.name,
            )
            var itemHasEvent = false

            for (date in resolveEasCourseDates(item, startDate)) {
                val from = date.clone() as Calendar
                val to = date.clone() as Calendar

                // Handle free time courses (experiment courses with custom times)
                if (isFreeTimeCourse) {
                    val startTime = item.startTime
                    val endTime = item.endTime
                    if (startTime != null && endTime != null) {
                        // Parse "HH:MM" format
                        val startParts = startTime.split(":")
                        val endParts = endTime.split(":")
                        from.set(Calendar.HOUR_OF_DAY, startParts[0].toInt())
                        from.set(Calendar.MINUTE, startParts[1].toInt())
                        to.set(Calendar.HOUR_OF_DAY, endParts[0].toInt())
                        to.set(Calendar.MINUTE, endParts[1].toInt())
                    }
                } else {
                    // Period-based courses
                    val spStart = safeSchedule[item.begin - 1]
                    val spEnd = safeSchedule[item.begin + item.last - 2]
                    from.set(Calendar.HOUR_OF_DAY, spStart.from.hour)
                    from.set(Calendar.MINUTE, spStart.from.minute)
                    to.set(Calendar.HOUR_OF_DAY, spEnd.to.hour)
                    to.set(Calendar.MINUTE, spEnd.to.minute)
                }

                val e = EventItem()
                e.source = EventItem.SOURCE_EAS_IMPORT
                // 使用原始完整名称而不是normalized
                e.name = rawName
                e.from.time = from.timeInMillis
                e.fromNumber = if (isFreeTimeCourse) 0 else item.begin
                e.subjectId = subject.id
                e.lastNumber = if (isFreeTimeCourse) 0 else item.last
                e.to.time = to.timeInMillis
                val itemTeacher = sanitizeImportedTeacher(rawName, item.teacher)
                val mappedTeacher = itemTeacher
                    ?: code.takeIf { it.isNotBlank() }?.let { teacherMap[it] }
                    ?: teacherMap[rawName]
                    ?: teacherMap[normalizedName]
                val teacherSource = when {
                    !itemTeacher.isNullOrBlank() -> "item"
                    !code.isNullOrBlank() && !teacherMap[code].isNullOrBlank() -> "meta_by_code"
                    !teacherMap[rawName].isNullOrBlank() -> "meta_by_name_raw"
                    !teacherMap[normalizedName].isNullOrBlank() -> "meta_by_name_normalized"
                    else -> "none"
                }
                e.teacher = mappedTeacher
                e.place = item.classroom
                e.timetableId = timetable.id
                val courseCode = subject.code.takeIf { easToken.campus == EASToken.Campus.SHENZHEN }
                if (!generatedClassKeys.add(EasImportIdentity.classEventIdentityKey(e), courseCode)) {
                    continue
                }
                if (e.to.time > maxTs) maxTs = e.to.time
                events.add(e)
                itemHasEvent = true
            }
            if (itemHasEvent) {
                pendingSubjects[subject.id] = subject
            }
        }
        return PreparedImport(timetable, isNewTimetable, timetableCode, pendingSubjects, events, maxTs, safeSchedule)
    }

    /**
     * 打开应用时的自动刷新：按 [TimetableRefreshMergePolicy] 逐门合并，而不是整表替换。
     *
     * 与手动导入（REPLACE）的差别：
     * - 课表源漏课或课次减少的课保留本地，不被错误源覆盖；
     * - 时间/地点/教师变更与新增课挂起，等用户多选确认后才覆盖；
     * - 持续缺失（3 次且 48 小时）升级为待用户确认；
     * - 源端与本地匹配率过低时整批挂起，等用户决策。
     *
     * 必须在工作线程调用。
     */
    @WorkerThread
    private fun applyMergedTimetable(
        term: TermItem,
        snapshotOwnerKey: String,
        timetable: Timetable,
        pendingSubjects: Map<String, TermSubject>,
        events: List<EventItem>,
        maxTs: Long,
        timetableCode: String,
        timetableName: String,
        startMillis: Long,
        schedule: List<TimePeriodInDay>,
        isNewTimetable: Boolean,
        checkRequest: TimetableCheck?,
        undergraduateCampus: EASToken.Campus?,
    ) = timetableMutationLock.exclusive {
        val existingSourceState = SourceTimetableStore(database).state(snapshotOwnerKey, timetable.id)
        val localEvents = eventItemDao.versionClasses(timetable.id).filter { it.isTeachingCourse() }
        val localSubjectsById = subjectDao.getSubjectsSync(timetable.id).associateBy { it.id }

        // 字段级信息保护：教师/地点「有→无」视为课表源字段抖动（信息减少不可信），
        // 沿用本地「同周次+同槽位」课次的值。在比对与落库前就地修正源端事件，
        // 使纯字段抖动不产生变更提示，课程因其他变更被采纳时也不清空本地字段。
        val localLessonsBySubject = existingSourceState?.observed?.associate { it.subjectId to it.lessons }
            ?: localEvents.groupBy { it.subjectId }
                .mapValues { (_, subjectEvents) -> subjectEvents.map { it.toMergeLesson(startMillis) } }
        events.groupBy { it.subjectId }.forEach { (subjectId, courseEvents) ->
            val localLessons = localLessonsBySubject[subjectId] ?: return@forEach
            val protectedLessons = TimetableRefreshMergePolicy.inheritBlankLocalFields(
                local = localLessons,
                incoming = courseEvents.map { it.toMergeLesson(startMillis) }
            )
            courseEvents.forEachIndexed { index, event ->
                if (event.teacher.isNullOrBlank()) {
                    event.teacher = protectedLessons[index].teacher.ifBlank { null }
                }
                if (event.place.isNullOrBlank()) {
                    event.place = protectedLessons[index].place.ifBlank { null }
                }
            }
        }
        val localCourses = localEvents.groupBy { it.subjectId }.mapNotNull { (subjectId, lessons) ->
            val subject = localSubjectsById[subjectId] ?: return@mapNotNull null
            MergeCourse(subjectId, subject.name, subject.code, lessons.map { it.toMergeLesson(startMillis) })
        }
        val incomingCourses = events.groupBy { it.subjectId }.mapNotNull { (subjectId, lessons) ->
            val subject = pendingSubjects[subjectId] ?: return@mapNotNull null
            MergeCourse(subjectId, subject.name, subject.code, lessons.map { it.toMergeLesson(startMillis) })
        }

        // 已有课表可能被用户主动清空；只有新建课表才允许自动填入全部课程。
        val firstImport = isNewTimetable

        val plan = TimetableRefreshMergePolicy.plan(
            local = existingSourceState?.observed ?: localCourses,
            incoming = incomingCourses,
            vetoes = timetableChangeStore.getVetoes(term.id),
            nowMillis = System.currentTimeMillis(),
            allowInitialImport = firstImport
        )
        if (checkRequest == null) timetableChangeStore.putVetoes(term.id, plan.vetoes)

        if (plan.holdBatch) {
            // 只在同表已核实新来源时，允许新整批替换不再能处理的旧批次。
            // 其他课表仍保留原批次，避免用户丢失决定权。
            val state = timetableChangeStore.currentState()
            val previous = state.heldBatch?.takeUnless {
                it.timetableId == timetable.id && state.syncOwners[timetable.id] == snapshotOwnerKey
            }
            if (checkRequest != null) {
                if (!checkRequest.canHoldBatch(previous, snapshotOwnerKey, timetable.id)) return
            } else if (previous != null && (previous.timetableId != timetable.id || previous.ownerKey != snapshotOwnerKey)) {
                throw AmbiguousSourceOwner()
            }
            checkRequest?.compared(existingSourceState != null, hasPending = true, missing = false)
            timetableChangeStore.recordPendingUpdatesForTable(emptyList(), snapshotOwnerKey, timetable.id)
            LogUtils.w(
                "merge: hold batch term=${term.id} " +
                    "local=${plan.holdLocalCount} incoming=${plan.holdIncomingCount} " +
                    "matched=${plan.holdMatchedCount}"
            )
            if (checkRequest == null) timetableChangeStore.pruneResolvedDecisions(
                term.id,
                incomingCourses.map {
                    TimetableRefreshMergePolicy.courseKey(it.name, it.code)
                }.toSet()
            )
            timetableChangeStore.recordHeldBatch(
                TimetableHeldBatch(
                    createdAtMillis = System.currentTimeMillis(),
                    termId = term.id,
                    timetableId = timetable.id,
                    timetableName = timetableName,
                    timetableCode = timetableCode,
                    startMillis = startMillis,
                    schedule = schedule,
                    localCount = plan.holdLocalCount,
                    incomingCount = plan.holdIncomingCount,
                    matchedCount = plan.holdMatchedCount,
                    courses = incomingCourses,
                    unmatchedLocal = plan.holdUnmatchedLocal,
                    ownerKey = snapshotOwnerKey,
                )
            )
            return
        }

        // 本次刷新匹配正常：源端已恢复，丢弃此前挂起的过期异常批
        timetableChangeStore.currentState().heldBatch?.takeIf {
            it.timetableId == timetable.id && (it.ownerKey.isNullOrBlank() || it.ownerKey == snapshotOwnerKey)
        }?.let { timetableChangeStore.clearHeldBatch() }
        // 课重新在源端出现后，清理它的过期待确认项（否则"采用课表源"会误删已回归的课）
        if (checkRequest == null) timetableChangeStore.pruneResolvedDecisions(term.id, plan.matchedCourseKeys)

        val sourceStore = SourceTimetableStore(database)
        val sourceEvaluation = SourceTimetableDiff.compareForImport(
            existingSourceState, incomingCourses, System.currentTimeMillis(),
            snapshotOwnerKey, timetable.id, term.id, localCourses, timetableChangeStore.ignoredFingerprints(),
            hidden = localEvents.filter { it.hidden != 0 }.groupBy({ it.subjectId }, { it.toMergeLesson(startMillis) }),
        )
        sourceStore.save(snapshotOwnerKey, timetable.id, sourceEvaluation.state)
        // 课次按已处理的教务记录去重。旧忽略指纹不能永久拦住撤回后再次发生的相同调课。
        val pending = sourceEvaluation.updates
        timetableChangeStore.recordPendingUpdatesForTable(pending, snapshotOwnerKey, timetable.id)
        if (checkRequest != null) {
            // 只在已核验归属、完整比对成功后补齐旧表。即使没有课程变动也要能选晚课。
            if (existingSourceState != null && undergraduateCampus != null && timetable.code == timetableCode) {
                val full = CampusDefaultSchedule.completeDefaultPrefix(undergraduateCampus, timetable.scheduleStructure)
                if (full != null && schedule == full) {
                    timetable.scheduleStructure = full
                    timetableDao.saveTimetableSync(timetable)
                }
            }
            checkRequest.compared(existingSourceState != null, pending.isNotEmpty(), sourceEvaluation.state.missing.isNotEmpty())
            return
        }

        database.runInTransaction {
            val replacedSubjectIds = plan.replacedLocal.mapTo(HashSet()) { it.subjectId }
            if (replacedSubjectIds.isNotEmpty()) {
                eventItemDao.deleteImportedClassesFromSubjectsSync(timetable.id, replacedSubjectIds.toList())
            }
            if (plan.adopt.isNotEmpty()) {
                val adoptSubjectIds = plan.adopt.mapTo(HashSet()) { it.subjectId }
                subjectDao.saveSubjectsSync(plan.adopt.mapNotNull { pendingSubjects[it.subjectId] })
                val adoptEvents = events.filter { it.subjectId in adoptSubjectIds }
                val keptEvents = mutableListOf<EventItem>()
                plan.partialMerges.forEach { partial ->
                    localEvents
                        .filter { it.subjectId == partial.subjectId }
                        .filterTo(keptEvents) {
                            TimetableRefreshMergePolicy.slotKeyOf(it) !in partial.incomingSlotKeys
                        }
                }
                eventItemDao.saveEvents(adoptEvents + keptEvents)

                val current = timetableDao.getTimetableByIdSync(timetable.id)
                timetable.name = current?.name ?: timetableName
                timetable.groupId = current?.groupId
                timetable.startTime = Timestamp(startMillis)
                timetable.code = timetableCode
                timetable.scheduleStructure = schedule
                val keptMax = localEvents
                    .filterNot { it.subjectId in replacedSubjectIds }
                    .maxOfOrNull { it.to.time }
                    ?: 0L
                timetable.endTime = Timestamp(maxOf(maxTs, keptMax))
                timetableDao.saveTimetableSync(timetable)
            }
        }
        if ((plan.hasChanges || pending.isNotEmpty()) && !firstImport) {
            timetableChangeStore.recordApplied(
                TimetableChangeInfo(
                    updatedAtMillis = System.currentTimeMillis(),
                    updated = emptyList(),
                    added = emptyList(),
                    keptCourses = plan.kept
                ),
                emptyList()
            )
        }
        LogUtils.d(
            "merge: term=${term.id} adopt=${plan.adopt.size} " +
                "updated=${plan.updated.size} added=${plan.added.size} " +
                "kept=${plan.kept.size} decisions=${plan.decisions.size}"
        )
    }

    /**
     * 清理历史遗留的“默认课表”重复数据。
     *
     * 早期版本可能把 EAS 导入课程放入默认课表，升级后同一学期会同时存在：
     * - 带 EAS code 的正式学期课表；
     * - code 为空、名字像“默认课表”的历史表。
     *
     * 只清理纯 EAS 课程且内容完全被正式课表覆盖的默认表；
     * 如果里面有手动活动、考试、ICS 或 AI 创建内容，一律保留。
     */
    private fun cleanupDefaultDuplicateTimetablesAfterImport(importedTimetableId: String) {
        val defaultPrefix = appContext.getString(R.string.default_timetable_name)
        val defaults = timetableDao.getDefaultNamedCustomTimetablesSync("$defaultPrefix%")
        if (defaults.isEmpty()) return

        val importedKeys = eventItemDao.importedClassRows(importedTimetableId).mapTo(mutableSetOf()) { it.cleanupKey() }
        if (importedKeys.isEmpty()) return

        val deleteIds = defaults.mapNotNull { timetable ->
            val eventCount = eventItemDao.countEventsOfTimetableSync(timetable.id)
            if (eventCount == 0) return@mapNotNull timetable.id

            val nonImportedClassCount = eventItemDao.countNonImportedClassEventsOfTimetableSync(timetable.id)
            if (nonImportedClassCount > 0) return@mapNotNull null

            val defaultKeys = eventItemDao.importedClassRows(timetable.id).mapTo(mutableSetOf()) { it.cleanupKey() }
            if (defaultKeys.isNotEmpty() && importedKeys.containsAll(defaultKeys)) {
                timetable.id
            } else {
                null
            }
        }
        if (deleteIds.isEmpty()) return

        LogUtils.d("import: cleanup duplicate default timetables=$deleteIds")
        database.runInTransaction {
            val groups = timetableDao.getTimetablesInIdsSync(deleteIds).mapNotNull { it.groupId }.distinct()
            eventItemDao.deleteEventsFromTimetablesSync(deleteIds)
            subjectDao.deleteSubjectsFromTimetablesSync(deleteIds)
            timetableDao.deleteTimetablesInIdsSync(deleteIds)
            groups.forEach { id ->
                if (timetableGroupDao.countMembersSync(id) == 0) timetableGroupDao.deleteGroupByIdSync(id)
            }
        }
    }


    private fun sanitizeImportedTeacher(courseName: String?, teacherRaw: String?): String? {
        val source = teacherRaw?.trim().orEmpty()
        if (source.isBlank()) return null

        val name = courseName?.trim().orEmpty()
        val normalized = source.replace(" ", "")
        val looksLikeCoursePayload = normalized.startsWith("【") ||
            (name.isNotBlank() && (source.startsWith(name) || normalized.contains(name.replace(" ", ""))))
        if (looksLikeCoursePayload) return null

        val cleaned = source
            .replace(Regex("^第[一二三四五六七八九十0-9]+批"), "")
            .trimStart('/', '／', ' ', '\t')
            .trim()
        return cleaned.ifBlank { null }
    }

    private fun buildSafeSchedule(
        schedule: List<TimePeriodInDay>,
        requiredMaxPeriod: Int
    ): List<TimePeriodInDay> {
        if (requiredMaxPeriod <= 0) return schedule
        if (schedule.size >= requiredMaxPeriod) return schedule
        val defaults = Timetable().getDefaultTimeStructure()
        val size = maxOf(requiredMaxPeriod, defaults.size, schedule.size)
        return List(size) { idx ->
            schedule.getOrNull(idx) ?: defaults.getOrNull(idx) ?: defaults.last()
        }
    }

    private fun describeSchedule(schedule: List<TimePeriodInDay>): String {
        if (schedule.isEmpty()) return "empty"
        return "size=${schedule.size}, first=${schedule.first()}, last=${schedule.last()}"
    }

    private fun buildTimetableName(term: TermItem, campus: EASToken.Campus): String {
        val campusName = when (campus) {
            EASToken.Campus.SHENZHEN -> appContext.getString(R.string.eas_campus_shenzhen)
            EASToken.Campus.BENBU -> appContext.getString(R.string.eas_campus_benbu)
            EASToken.Campus.WEIHAI -> appContext.getString(R.string.eas_campus_weihai)
        }
        return "$campusName ${TermNameFormatter.shortTermName(term.termName, term.name)}"
    }

    private data class SelectedSubjectMeta(
        val codeMap: Map<String, String> = emptyMap(),
        val teacherMap: Map<String, String> = emptyMap(),
        val creditMap: Map<String, Float> = emptyMap(),
        val fieldMap: Map<String, String> = emptyMap(),
        val selectCategoryMap: Map<String, String> = emptyMap(),
        val natureMap: Map<String, String> = emptyMap(),
    )

    private suspend fun fetchSelectedSubjectMeta(term: TermItem, session: EasQuerySession): SelectedSubjectMeta {
        val codeMap = mutableMapOf<String, String>()
        val teacherMap = mutableMapOf<String, String>()
        val creditMap = mutableMapOf<String, Float>()
        val fieldMap = mutableMapOf<String, String>()
        val selectCategoryMap = mutableMapOf<String, String>()
        val natureMap = mutableMapOf<String, String>()
        val state = session.service.getSubjectsOfTermOnce(session.token, term)
        currentCoroutineContext().ensureActive()
        session.ensureCurrent()
        state.data?.forEach { subject ->
            val code = CourseCodeUtils.normalize(subject.code)
                ?: subject.code?.trim().orEmpty()
            val nameKeys = listOfNotNull(
                subject.name.trim().takeIf { it.isNotEmpty() },
                CourseNameUtils.normalize(subject.name)?.trim()?.takeIf { it.isNotEmpty() }
            ).distinct()
            if (code.isNotBlank()) {
                nameKeys.forEach { name -> codeMap[name] = code }
            }
            val teacher = subject.teacher?.trim()
            if (!teacher.isNullOrEmpty()) {
                if (code.isNotBlank()) teacherMap[code] = teacher
                nameKeys.forEach { name -> teacherMap[name] = teacher }
            }
            val credit = subject.credit
            if (credit > 0f) {
                if (code.isNotBlank()) creditMap[code] = credit
                nameKeys.forEach { name -> creditMap[name] = credit }
            }
            subject.field?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
                if (code.isNotBlank()) fieldMap[code] = value
                nameKeys.forEach { name -> fieldMap[name] = value }
            }
            subject.selectCategory?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
                if (code.isNotBlank()) selectCategoryMap[code] = value
                nameKeys.forEach { name -> selectCategoryMap[name] = value }
            }
            subject.nature?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
                if (code.isNotBlank()) natureMap[code] = value
                nameKeys.forEach { name -> natureMap[name] = value }
            }
        }
        return SelectedSubjectMeta(codeMap, teacherMap, creditMap, fieldMap, selectCategoryMap, natureMap)
    }

    fun cancelAutomaticImport() {
        synchronized(tokenStateLock) {
            autoImportInProgress.getAndSet(null)?.job?.cancel()
        }
    }

    fun startAutoImportCurrentTimetable(
        isUndergraduate: Boolean,
        onResult: ((AutoImportResult) -> Unit)? = null,
    ): Job? = startCurrentTimetable(isUndergraduate, null, onResult)

    fun checkCurrentTimetable(check: TimetableCheck, onResult: (TimetableCheckResult) -> Unit): Job? =
        startCurrentTimetable(null, check) { onResult(check.finish(it)) }

    private fun startCurrentTimetable(
        undergraduate: Boolean?,
        checkRequest: TimetableCheck?,
        onResult: ((AutoImportResult) -> Unit)?,
    ): Job? = synchronized(tokenStateLock) {
        val session = captureSession()
        val isUndergraduate = undergraduate ?: (session.studentType == EASToken.TYPE.UNDERGRAD)
        val token = session.token
        // 后台只能使用已取得的票据，不能在用户不知情时提交本研账号密码。
        token.allowShenzhenApiRelogin = false
        val graduate = isWeihaiGraduate(session)
        val remoteTimeout = if (graduate) GRADUATE_REMOTE_TIMEOUT_MILLIS else DEFAULT_REMOTE_TIMEOUT_MILLIS
        val importBudget = if (graduate) GRADUATE_IMPORT_BUDGET_MILLIS else DEFAULT_IMPORT_BUDGET_MILLIS
        val expectedEpoch = authEpoch.get()
        // 研究生链路串行访问多个教务页，总体墙钟上限必须覆盖各阶段超时之和。
        val guardWindow = if (graduate) 300_000L else 90_000L
        val operation = EasTimetableImportGuard(token, expectedEpoch, SystemClock.elapsedRealtime() + guardWindow)
        if (!session.loggedIn) {
            onResult?.invoke(AutoImportResult.NOT_LOGGED_IN)
            return null
        }
        val previous = autoImportInProgress.get()
        if (previous?.scope == session.scope || session.scope in manualImports.values) {
            onResult?.invoke(AutoImportResult.SKIPPED_IN_PROGRESS)
            return null
        }
        var result = AutoImportResult.FAILED
        val job = applicationScope.launch(start = CoroutineStart.LAZY) {
            try {
                session.whileCurrent {
                    val termsState = withTimeoutOrNull(remoteTimeout) { queryTerms(session) }
                        ?: return@whileCurrent
                    if (termsState.state in setOf(DataState.STATE.NOT_LOGGED_IN, DataState.STATE.TOKEN_INVALID)) {
                        result = AutoImportResult.NOT_LOGGED_IN
                        return@whileCurrent
                    }
                    if (termsState.state != DataState.STATE.SUCCESS) {
                        checkRequest?.failed(termsState.message)
                        return@whileCurrent
                    }
                    val term = (termsState.data?.firstOrNull { it.isCurrent }
                        ?: termsState.data?.firstOrNull())?.copyForQuery() ?: return@whileCurrent
                    val startState = withTimeoutOrNull(remoteTimeout) {
                        session.service.getStartDateOnce(token, term)
                    } ?: DataState(DataState.STATE.FETCH_FAILED)
                    session.ensureCurrent()
                    if (startState.state in setOf(DataState.STATE.NOT_LOGGED_IN, DataState.STATE.TOKEN_INVALID)) {
                        result = AutoImportResult.NOT_LOGGED_IN
                        return@whileCurrent
                    }
                    if (startState.state != DataState.STATE.SUCCESS) {
                        checkRequest?.failed(startState.message)
                        return@whileCurrent
                    }
                    val startDate = (startState.data?.clone() as? Calendar) ?: return@whileCurrent
                    if (session.campus == EASToken.Campus.BENBU) {
                        cn.limpu.hita.data.source.preference.BenbuStartDatePreferenceSource(appContext)
                            .getStartDateMillis(term.getCode())?.let { startDate.timeInMillis = it }
                    }
                    val scheduleState = withTimeoutOrNull(remoteTimeout) {
                        session.service.getScheduleStructureOnce(term, isUndergraduate, token)
                    } ?: DataState(DataState.STATE.FETCH_FAILED)
                    session.ensureCurrent()
                    if (scheduleState.state in setOf(DataState.STATE.NOT_LOGGED_IN, DataState.STATE.TOKEN_INVALID)) {
                        result = AutoImportResult.NOT_LOGGED_IN
                        return@whileCurrent
                    }
                    val schedule = if (graduate) {
                        // 研究生作息必须来自教务 `kbjclist`：本科/研究生 SP 兜底表会把课次写成错误钟点。
                        if (scheduleState.state != DataState.STATE.SUCCESS) return@whileCurrent
                        scheduleState.data.orEmpty().takeIf { it.isNotEmpty() } ?: return@whileCurrent
                    } else if (timetablePreferenceSource.hasSavedSchedule()) {
                        timetablePreferenceSource.getSchedule(isUndergraduate)
                    } else scheduleState.takeIf { it.state == DataState.STATE.SUCCESS }
                        ?.data?.takeIf { it.isNotEmpty() } ?: timetablePreferenceSource.getSchedule(isUndergraduate)
                    val importState = importTimetableOfTerm(
                        session, term, startDate, schedule, TimetableImportMode.MERGE, operation, importBudget, checkRequest
                    )
                    session.ensureCurrent()
                    if (importState.state in setOf(DataState.STATE.NOT_LOGGED_IN, DataState.STATE.TOKEN_INVALID)) {
                        result = AutoImportResult.NOT_LOGGED_IN
                        return@whileCurrent
                    }
                    // The timetable has already committed; an optional exam request must not
                    // turn that successful write into a generic import failure.
                    if (importState.state == DataState.STATE.SUCCESS) result = AutoImportResult.SUCCESS
                    // 手动检查只处理课程。考试同步有独立的写入与认证状态。
                    if (checkRequest != null) {
                        if (result != AutoImportResult.SUCCESS) checkRequest.failed(importState.message)
                        return@whileCurrent
                    }
                    val examTicket = examReads?.begin(session.scope, term.id, background = true)
                    if (examReads != null && examTicket == null) return@whileCurrent
                    try {
                        val examTimeout = if (graduate) remoteTimeout else DEFAULT_EXAM_TIMEOUT_MILLIS
                        val examState = withTimeoutOrNull(examTimeout) { session.service.getExamItemsOnce(token, term) }
                            ?: DataState(DataState.STATE.FETCH_FAILED)
                        session.ensureCurrent()
                        // 前台可能在后台等待网络期间开始查询，旧结果不能再触发登录或写入考试。
                        if (examReads?.accepts(examTicket) == false) return@whileCurrent
                        if (examState.state != DataState.STATE.SUCCESS) examReads?.finish(examTicket, examState)
                        if (examState.state in setOf(DataState.STATE.NOT_LOGGED_IN, DataState.STATE.TOKEN_INVALID)) {
                            // 课程自身的认证失败已在上面返回。深圳本科考试可走独立会话，
                            // 不能把课程的可重试失败升级为整次登录失效。
                            val independentExam = session.campus == EASToken.Campus.SHENZHEN &&
                                (session.studentType == EASToken.TYPE.UNDERGRAD || result == AutoImportResult.SUCCESS)
                            if (!independentExam) {
                                result = AutoImportResult.NOT_LOGGED_IN
                            }
                            return@whileCurrent
                        }
                        if (examState.state != DataState.STATE.SUCCESS) return@whileCurrent
                        // A failed local exam transaction must report failure even after courses committed.
                        result = AutoImportResult.FAILED
                        val coroutine = currentCoroutineContext()
                        val timetableCode = EASTimetableCode.of(session.campus, term, session.token.stutype)
                        var committedExamTarget: String? = null
                        synchronized(tokenStateLock) {
                            timetableMutationLock.exclusive {
                                coroutine.ensureActive()
                                session.ensureCurrent()
                                database.runInTransaction<Int> {
                                    // A request may have been cancelled while SQLite's writer was held.
                                    // Once this guard passes, the complete exam batch commits atomically.
                                    coroutine.ensureActive()
                                    session.ensureCurrent()
                                    if (examReads?.accepts(examTicket) == false ||
                                        !operation.isCurrentSession(authEpoch.get(), easPreferenceSource.getEasToken())
                                    ) {
                                        return@runInTransaction 0
                                    }
                                    val timetable = timetableDao.getTimetableByEASCodeCandidatesSync(
                                        EASTimetableCode.candidates(term, session.campus, session.token.stutype), timetableCode, term.getCode()
                                    ) ?: return@runInTransaction 0
                                    // 课程请求失败时也可能走到这里。按实际写入目标重新核验，
                                    // 不能只依赖课程导入结果、校区学期或发起请求时的登录状态。
                                    if (!timetableChangeStore.permitsSource(
                                            database.timetableVersionDao(), timetable.id, easPreferenceSource.teachingOwner.current,
                                        )) throw AmbiguousSourceOwner()
                                    examImportRepository.importAutomatically(examState.data.orEmpty(), timetable).importedCount.also {
                                        committedExamTarget = timetable.id
                                    }
                                }
                            }
                        }
                        synchronized(tokenStateLock) {
                            session.ensureCurrent()
                            // Binding is published only after the complete local transaction succeeded,
                            // and the target is still present under the shared mutation lock.
                            timetableMutationLock.exclusive {
                                val target = committedExamTarget?.takeIf { timetableDao.getTimetableByIdSync(it) != null }
                                examReads?.finish(examTicket, examState, target)
                            }
                        }
                        // 新增考试不能代替课表成功，避免压制下次课表检查。
                        if (importState.state == DataState.STATE.SUCCESS) result = AutoImportResult.SUCCESS
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        examReads?.finish(examTicket, DataState(DataState.STATE.FETCH_FAILED))
                        throw failure
                    } finally {
                        examReads?.cancel(examTicket)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (error !is AmbiguousSourceOwner || checkRequest == null) LogUtils.e("autoImport: failed", error)
            }
        }
        // 与提交课表共用同一把锁。先换占位再取消旧任务，旧任务结束时不能放开新任务的占位。
        val active = ActiveTimetableImport(session.scope, job)
        autoImportInProgress.set(active)
        previous?.job?.cancel()
        job.invokeOnCompletion { failure ->
            operation.finishWaiting()
            val ownsSlot = autoImportInProgress.compareAndSet(active, null)
            onResult?.invoke(if (ownsSlot && failure == null && session.isCurrent()) result else AutoImportResult.FAILED)
        }
        job.start()
        job
    }

    /** 显式登出或切换账号后调用：清空「记住忽略」指纹，让上游现状重新提示一次。同一账号续期不清。 */
    fun clearIgnoredTimetableChangeFingerprints() {
        timetableChangeStore.clearIgnoredFingerprints()
    }

    suspend fun getTimetableSnapshots(
        session: EasQuerySession,
        term: TermItem,
    ): DataState<List<TimetableVersionSnapshot>> = session.whileCurrent {
        val termId = term.id
        val ownerKey = FollowedTeachingSectionStore.ownerKey(session.token)
        withContext(Dispatchers.IO) {
            try {
                currentCoroutineContext().ensureActive()
                DataState(timetableSnapshotStore.snapshots(ownerKey, termId), DataState.STATE.SUCCESS)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DataState(DataState.STATE.FETCH_FAILED, error.message)
            }
        }
    }

    /** 备注 / 删除 / 保留上限只动快照文件，不需要访问教务，因此不要求会话新鲜度。 */
    suspend fun setTimetableSnapshotNote(
        session: EasQuerySession,
        term: TermItem,
        snapshotId: String,
        note: String,
    ): DataState<Boolean> = withContext(Dispatchers.IO) {
        try {
            val ownerKey = FollowedTeachingSectionStore.ownerKey(session.token)
            DataState(
                timetableSnapshotStore.setNote(ownerKey, term.id, snapshotId, note),
                DataState.STATE.SUCCESS,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DataState(DataState.STATE.FETCH_FAILED, error.message)
        }
    }

    suspend fun deleteTimetableSnapshot(
        session: EasQuerySession,
        term: TermItem,
        snapshotId: String,
    ): DataState<Boolean> = withContext(Dispatchers.IO) {
        try {
            val ownerKey = FollowedTeachingSectionStore.ownerKey(session.token)
            DataState(
                timetableSnapshotStore.delete(ownerKey, term.id, snapshotId),
                DataState.STATE.SUCCESS,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DataState(DataState.STATE.FETCH_FAILED, error.message)
        }
    }

    /** @return 被裁掉的条数 */
    suspend fun trimTimetableSnapshots(
        session: EasQuerySession,
        term: TermItem,
        limit: Int,
    ): DataState<Int> = withContext(Dispatchers.IO) {
        try {
            val ownerKey = FollowedTeachingSectionStore.ownerKey(session.token)
            // 记住用户选的上限：否则下一次写快照又会按默认值裁回去，选择等于没生效。
            timetableSnapshotStore.setRetentionLimit(limit)
            DataState(
                timetableSnapshotStore.trim(ownerKey, term.id, limit),
                DataState.STATE.SUCCESS,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DataState(DataState.STATE.FETCH_FAILED, error.message)
        }
    }

    suspend fun restoreTimetableSnapshot(
        session: EasQuerySession,
        snapshotId: String,
    ): DataState<TimetableVersionSnapshot> = session.whileCurrent {
        val ownerKey = FollowedTeachingSectionStore.ownerKey(session.token)
        withContext(Dispatchers.IO) {
            try {
                val coroutine = currentCoroutineContext()
                val restored = synchronized(tokenStateLock) {
                    timetableMutationLock.exclusive {
                        coroutine.ensureActive()
                        session.ensureCurrent()
                        val snapshot = timetableSnapshotStore.restore(ownerKey, snapshotId) {
                            coroutine.ensureActive()
                            session.ensureCurrent()
                        }
                        runCatching {
                            timetableChangeStore.pruneResolvedDecisions(
                                snapshot.termId,
                                snapshot.subjects.map { TimetableRefreshMergePolicy.courseKey(it.name, it.code) }.toSet(),
                            )
                        }.onFailure { LogUtils.e("restore: decision cleanup after commit failed", it) }
                        snapshot
                    }
                }
                DataState(restored, DataState.STATE.SUCCESS)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DataState(DataState.STATE.FETCH_FAILED, error.message)
            }
        }
    }
}
