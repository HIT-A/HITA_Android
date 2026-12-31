package cn.limpu.hita.agent.gateway

import android.app.Application
import cn.limpu.hita.data.AppDatabase
import cn.limpu.hita.data.model.eas.CourseScoreItem
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ScoreQueryResult
import cn.limpu.hita.data.model.eas.ScoreTermCacheEntity
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.model.timetable.EventItem
import cn.limpu.hita.data.repository.DisplayScopeResolver
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.EasQuerySession
import cn.limpu.hita.data.repository.ResolvedDisplayScope
import cn.limpu.hita.data.repository.ScoreCacheDaoQuery
import cn.limpu.hita.data.repository.TimetableRepository
import cn.limpu.hita.data.source.preference.ExamCacheStore
import cn.limpu.hita.data.source.preference.ExamMemoCodec
import cn.limpu.hita.data.source.preference.ExamMemoStore
import cn.limpu.hita.data.source.web.service.EASService
import cn.limpu.hita.feature.timetablecompare.ComparisonPeriod
import cn.limpu.hita.feature.timetablecompare.ComparisonRequest
import cn.limpu.hita.feature.timetablecompare.ComparisonSchedule
import cn.limpu.hita.feature.timetablecompare.ComparisonSelection
import cn.limpu.hita.feature.timetablecompare.IncompatiblePeriodsException
import cn.limpu.hita.feature.timetablecompare.PeriodStructure
import cn.limpu.hita.feature.timetablecompare.TimeSpan
import cn.limpu.hita.feature.timetablecompare.TimetableComparisonEngine
import cn.limpu.hita.feature.timetableshare.protocol.ShareMode
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.limpu.component.data.DataState
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Android 上的真实只读数据网关：所有查询只使用当前会话身份与当前校区，绝不接受外部账号覆盖。 */
class AndroidAgentReadGateway(
    private val application: Application,
    private val easRepository: EASRepository,
) : AgentReadGateway {

    private val db: AppDatabase by lazy { AppDatabase.getDatabase(application) }
    private val scoreCacheDao by lazy { db.scoreCacheDao() }
    private val displayScopeResolver: DisplayScopeResolver by lazy { DisplayScopeResolver(application) }
    private val timetableRepository: TimetableRepository by lazy { TimetableRepository(application) }
    private val examCacheStore: ExamCacheStore by lazy { ExamCacheStore(application) }
    private val examMemoStore: ExamMemoStore by lazy { ExamMemoStore(application) }
    private val gson = Gson()
    private val scoreListType = object : TypeToken<List<CourseScoreItem>>() {}.type

    override fun session(): AgentSessionSnapshot {
        val token = easRepository.getEasToken()
        val scope = cn.limpu.hita.data.model.eas.EasQueryScope.from(token)
        return AgentSessionSnapshot(
            loggedIn = token.isLogin(),
            campus = token.campus,
            stutype = token.stutype,
            scopeToken = listOf(scope.campus.name, scope.sessionGeneration.toString(), scope.loggedIn, scope.ownerKey.orEmpty())
                .joinToString("|"),
        )
    }

    override suspend fun environment(): AgentEnvironmentSnapshot = withContext(Dispatchers.IO) {
        val scope = displayScopeResolver.currentSync()
        AgentEnvironmentSnapshot(
            currentWeek = currentWeekOf(scope),
            displayScope = scope?.toSummary(currentWeekOf(scope)),
            timetableCount = db.timetableDao().getTimetablesSync().size,
            groupCount = db.timetableGroupDao().getGroupsSync().size,
            friendCount = db.friendTimetableDao().observeAllFlow().first().size,
        )
    }

    override suspend fun listTimetablesAndGroups(): AgentTimetableOverview = withContext(Dispatchers.IO) {
        val scope = displayScopeResolver.currentSync()
        val week = currentWeekOf(scope)
        val groups = db.timetableGroupDao().getGroupsSync()
        val groupNames = groups.associate { it.id to it.name }
        val membersByGroup = groups.associate { group ->
            group.id to db.timetableGroupDao().getMembersSync(group.id).map { it.name.orEmpty() }
        }
        val nowMs = System.currentTimeMillis()
        val timetables = db.timetableDao().getTimetablesSync()
            .sortedBy { it.startTime.time }
            .map { table ->
                AgentTimetableEntry(
                    id = table.id,
                    name = table.name.orEmpty(),
                    startMs = table.startTime.time,
                    endMs = table.endTime.time,
                    groupId = table.groupId,
                    groupName = table.groupId?.let(groupNames::get),
                    currentWeek = table.getWeekNumber(nowMs).takeIf { it > 0 } ?: 0,
                )
            }
        AgentTimetableOverview(
            displayScope = scope?.toSummary(week),
            currentWeek = week,
            timetables = timetables,
            groups = groups.map { group ->
                AgentGroupEntry(
                    id = group.id,
                    name = group.name,
                    memberNames = membersByGroup[group.id].orEmpty(),
                )
            },
        )
    }

    override suspend fun queryScores(termQuery: String?, allTerms: Boolean, online: Boolean): AgentScoreResult =
        withContext(Dispatchers.IO) {
            val session = easRepository.captureQuerySession()
            if (!session.loggedIn) return@withContext AgentScoreResult(errorCode = "login_required", errorMessage = "请先登录")

            val cachedTermEntities = session.ownerKey?.let { owner -> scoreCacheDao.getTermsSync(owner) }.orEmpty()
            val remoteTerms = if (online) {
                val state = withTimeoutOrNull(TERMS_TIMEOUT_MS) { easRepository.queryTermsRemoteOnce(session) }
                session.ensureCurrent()
                if (state?.state == DataState.STATE.SUCCESS) state.data.orEmpty() else emptyList()
            } else {
                emptyList()
            }
            val terms = remoteTerms.ifEmpty { cachedTermEntities.map(::termFromCacheEntity) }
            if (terms.isEmpty()) {
                return@withContext AgentScoreResult(
                    errorCode = "terms_unavailable",
                    errorMessage = "暂无可用学期列表，请先在成绩页联网加载一次学期。",
                )
            }

            val selection = TermMatcher.select(terms, termQuery, allTerms)
            if (selection.notFoundQuery != null) {
                return@withContext AgentScoreResult(
                    errorCode = "term_not_found",
                    errorMessage = "未找到匹配学期「${selection.notFoundQuery}」，可选学期：" +
                        terms.joinToString("、") { "${it.name}(${it.id})" },
                )
            }

            val cacheQuery = ScoreCacheDaoQuery(scoreCacheDao, gson, scoreListType)
            val resultTerms = selection.matched.map { term ->
                readOneScoreTerm(session, term, online, cacheQuery)
            }
            AgentScoreResult(terms = resultTerms)
        }

    private suspend fun readOneScoreTerm(
        session: EasQuerySession,
        term: TermItem,
        online: Boolean,
        cacheQuery: ScoreCacheDaoQuery,
    ): AgentScoreTerm {
        val ownerKey = session.ownerKey
        val cachedPair = if (ownerKey != null) cacheQuery.readWithTime(ownerKey, term, EASService.TestType.ALL) else null

        if (!online) {
            return if (cachedPair != null) {
                toScoreTerm(
                    term = term,
                    result = cachedPair.first,
                    source = "local_cache",
                    isStale = true,
                    cachedAtMs = cachedPair.second,
                    message = null,
                )
            } else {
                emptyScoreTerm(term, message = "该学期暂无本地成绩缓存。")
            }
        }

        var firstPureCache: DataState<ScoreQueryResult>? = null
        val terminal = withTimeoutOrNull(SCORE_TIMEOUT_MS) {
            session.whileCurrent {
                easRepository.createScoreQueryRequest(
                    session = session,
                    term = term,
                    testType = EASService.TestType.ALL,
                    useCache = true,
                ).states()
                    .filter { it.state != DataState.STATE.LOADING && it.state != DataState.STATE.NOTHING }
                    .first { state ->
                        if (state.fromCache && firstPureCache == null && !state.refreshFailed) {
                            firstPureCache = state
                            false
                        } else {
                            true
                        }
                    }
            }
        }

        val chosen = terminal ?: firstPureCache
        val data = chosen?.data
        if (chosen != null && chosen.state == DataState.STATE.SUCCESS && data != null) {
            val freshRemote = !chosen.fromCache && !chosen.refreshFailed
            return toScoreTerm(
                term = term,
                result = data,
                source = if (freshRemote) "eas_online" else "local_cache",
                isStale = !freshRemote,
                cachedAtMs = if (freshRemote) System.currentTimeMillis() else (chosen.cachedAtMillis ?: cachedPair?.second),
                message = chosen.message,
            )
        }

        if (cachedPair != null) {
            return toScoreTerm(
                term = term,
                result = cachedPair.first,
                source = "local_cache",
                isStale = true,
                cachedAtMs = cachedPair.second,
                message = chosen?.message ?: "实时查询超时或失败，展示上次缓存成绩。",
            )
        }

        return emptyScoreTerm(
            term = term,
            message = chosen?.message ?: if (terminal == null) "成绩实时查询超时，且本地暂无缓存。" else "成绩查询未成功。",
        )
    }

    override suspend fun queryExams(termQuery: String?, online: Boolean): AgentExamBundle = withContext(Dispatchers.IO) {
        val session = easRepository.captureQuerySession()
        if (!session.loggedIn) {
            return@withContext AgentExamBundle(
                termLabel = null,
                officialSource = "unavailable",
                officialIsStale = false,
                officialCachedAtMs = null,
                officialMessage = "未登录",
                officialAndMemoExams = emptyList(),
                localTimetableExams = emptyList(),
            )
        }

        val ownerKey = session.ownerKey
        val cachedTerms = ownerKey?.let { owner -> scoreCacheDao.getTermsSync(owner) }.orEmpty().map(::termFromCacheEntity)
        val remoteTerms = if (online) {
            val state = withTimeoutOrNull(TERMS_TIMEOUT_MS) { easRepository.queryTermsRemoteOnce(session) }
            session.ensureCurrent()
            if (state?.state == DataState.STATE.SUCCESS) state.data.orEmpty() else emptyList()
        } else {
            emptyList()
        }
        val terms = remoteTerms.ifEmpty { cachedTerms }
        val selectedTerm: TermItem? = if (terms.isNotEmpty()) {
            TermMatcher.select(terms, termQuery, allTerms = false).matched.firstOrNull()
        } else {
            null
        }
        val memos = examMemoStore.getAll()

        var officialExams: List<cn.limpu.hita.data.model.eas.ExamItem>? = null
        var officialSource = "local_cache"
        var officialIsStale = true
        var officialCachedAtMs: Long? = null
        var officialMessage: String? = null

        if (online) {
            val remoteState = withTimeoutOrNull(EXAM_TIMEOUT_MS) {
                session.whileCurrent { easRepository.getExamInfoOnce(selectedTerm) }
            }
            session.ensureCurrent()
            if (remoteState?.state == DataState.STATE.SUCCESS && remoteState.data != null) {
                officialExams = remoteState.data.orEmpty()
                officialSource = "eas_online"
                officialIsStale = false
                officialCachedAtMs = System.currentTimeMillis()
                officialMessage = remoteState.message
                val cacheOwner = ownerKey
                val termId = selectedTerm?.id ?: officialExams.firstOrNull()?.termId
                if (cacheOwner != null && termId != null) {
                    examCacheStore.save(cacheOwner, termId, officialExams)
                }
            } else {
                officialMessage = remoteState?.message ?: "考试实时查询超时"
            }
        }

        if (officialExams == null) {
            val snapshot = ownerKey?.let { owner ->
                selectedTerm?.id?.let { termId -> examCacheStore.read(owner, termId) }
            }
            if (snapshot != null) {
                officialExams = snapshot.exams
                officialSource = "local_cache"
                officialIsStale = true
                officialCachedAtMs = snapshot.cachedAtMillis
            } else {
                officialExams = emptyList()
                officialSource = if (online) "unavailable" else "cache_only_empty"
                officialIsStale = true
            }
        }

        val mergedOfficialAndMemo = ExamMemoCodec.merge(officialExams, memos).map { exam ->
            AgentExamEntry(
                courseName = exam.courseName.orEmpty(),
                date = exam.examDate.orEmpty(),
                time = exam.examTime.orEmpty(),
                type = exam.examType.orEmpty(),
                location = exam.examLocation.orEmpty(),
                termName = exam.termName.orEmpty(),
                origin = if (exam.isMemo()) "memo" else "eas",
            )
        }

        val scope = displayScopeResolver.currentSync()
        val localExamEvents = timetableRepository.getEventsOfTimetablesSync(scope?.timetableIds.orEmpty(), null, null)
            .filter { it.type == EventItem.TYPE.EXAM }
            .sortedBy { it.from.time }
        val localEntries = localExamEvents.map { event ->
            AgentExamEntry(
                courseName = event.name.orEmpty(),
                date = formatYmd(event.from.time),
                time = "${formatHm(event.from.time)}-${formatHm(event.to.time)}",
                type = "课表考试事件",
                location = event.place.orEmpty(),
                termName = "",
                origin = "local_timetable",
            )
        }

        AgentExamBundle(
            termLabel = selectedTerm?.name ?: selectedTerm?.id,
            officialSource = officialSource,
            officialIsStale = officialIsStale,
            officialCachedAtMs = officialCachedAtMs,
            officialMessage = officialMessage,
            officialAndMemoExams = mergedOfficialAndMemo,
            localTimetableExams = localEntries,
        )
    }

    override suspend fun listFriends(): List<AgentFriendSummary> = withContext(Dispatchers.IO) {
        db.friendTimetableDao().observeAllFlow().first().map { row ->
            AgentFriendSummary(
                shareId = row.shareId,
                displayName = row.remark?.trim()?.takeIf { it.isNotEmpty() } ?: row.nickname,
                termName = row.termName,
                mode = row.mode.uppercase(Locale.ROOT),
                startMs = row.startMillis,
                endMs = row.endMillis,
                updatedAtMs = row.updatedAt,
            )
        }
    }

    override suspend fun friendWeekSchedule(shareId: String, weekStartMs: Long): AgentFriendScheduleSnapshot? =
        withContext(Dispatchers.IO) {
            val row = db.friendTimetableDao().getSync(shareId) ?: return@withContext null
            val snapshot = runCatching { friendCodecRead(row) }.getOrNull() ?: return@withContext null
            val cal = Calendar.getInstance(AgentWeekTime.campusTimeZone).apply { timeInMillis = weekStartMs }
            cal.add(Calendar.DAY_OF_MONTH, 7)
            val weekEndMs = cal.timeInMillis
            val slots = snapshot.occurrences
                .filter { it.endMillis > weekStartMs && it.startMillis < weekEndMs }
                .sortedBy { it.startMillis }
                .map { occ ->
                    // BUSY 隐私模式协议本身不含课程字典；此处再显式按 mode 限制，绝不推断或编造课名。
                    val courseName = if (snapshot.mode == ShareMode.FULL) {
                        occ.courseIndex?.let { index -> snapshot.courses.getOrNull(index) }
                    } else {
                        null
                    }
                    AgentFriendBusySlot(
                        startMs = maxOf(occ.startMillis, weekStartMs),
                        endMs = minOf(occ.endMillis, weekEndMs),
                        courseName = courseName,
                    )
                }
            AgentFriendScheduleSnapshot(
                friend = row.toFriendSummary(snapshot.mode.name),
                weekStartMs = weekStartMs,
                slots = slots,
            )
        }

    override suspend fun commonFreeTime(shareId: String, weekStartMs: Long): AgentCommonFreeResult = withContext(Dispatchers.IO) {
        val row = db.friendTimetableDao().getSync(shareId)
            ?: return@withContext AgentCommonFreeResult("", "", weekStartMs, "friend_not_found", emptyList())
        val snapshot = runCatching { friendCodecRead(row) }.getOrNull()
            ?: return@withContext AgentCommonFreeResult(row.nickname, row.mode, weekStartMs, "invalid_friend_snapshot", emptyList())
        val friendName = row.remark?.trim()?.takeIf { it.isNotEmpty() } ?: row.nickname
        val friendMode = snapshot.mode.name

        val scope = displayScopeResolver.currentSync()
        val tables = scope?.let { scopeRes ->
            scopeRes.timetableIds.mapNotNull { db.timetableDao().getTimetableByIdSync(it) }.distinctBy { it.id }
        }.orEmpty()
        if (tables.isEmpty()) {
            return@withContext AgentCommonFreeResult(friendName, friendMode, weekStartMs, "missing_own_timetable", emptyList())
        }
        val anchorPeriods = tables.first().scheduleStructure.map {
            ComparisonPeriod(it.from.hour * 60 + it.from.minute, it.to.hour * 60 + it.to.minute)
        }
        if (!PeriodStructure.isValid(anchorPeriods) ||
            tables.any { table ->
                table.scheduleStructure.map { ComparisonPeriod(it.from.hour * 60 + it.from.minute, it.to.hour * 60 + it.to.minute) } != anchorPeriods
            }
        ) {
            return@withContext AgentCommonFreeResult(friendName, friendMode, weekStartMs, "incompatible_periods", emptyList())
        }

        val friendPeriods = snapshot.periods.map { ComparisonPeriod(it.startMinute, it.endMinute) }
        if (!PeriodStructure.isCompatible(anchorPeriods, friendPeriods)) {
            return@withContext AgentCommonFreeResult(friendName, friendMode, weekStartMs, "incompatible_periods", emptyList())
        }

        val ownCourses = tables.flatMap { table ->
            db.eventItemDao().getEventsOfTimetableSync(table.id).filter { it.timetableId == table.id && it.type == EventItem.TYPE.CLASS }
        }
        val ownValidStart = tables.maxOf { it.startTime.time }
        val ownValidEnd = tables.minOf { it.endTime.time }
        val ownSchedule = ComparisonSchedule(
            valid = TimeSpan(ownValidStart, ownValidEnd),
            periods = anchorPeriods,
            occupied = ownCourses.map { TimeSpan(it.from.time, it.to.time) },
        )
        val friendSpans = ComparisonSelection.friendSpans(snapshot.mode, snapshot.occurrences, emptySet())
        val friendSchedule = ComparisonSchedule(
            valid = TimeSpan(snapshot.term.startMillis, snapshot.term.endMillis),
            periods = friendPeriods,
            occupied = friendSpans,
        )

        val result = try {
            TimetableComparisonEngine().compare(
                own = ownSchedule,
                friend = friendSchedule,
                request = ComparisonRequest(mondayMillis = weekStartMs, startMinute = 0, endMinute = 1440),
            )
        } catch (_: IncompatiblePeriodsException) {
            return@withContext AgentCommonFreeResult(friendName, friendMode, weekStartMs, "incompatible_periods", emptyList())
        }

        val windows = result.days.flatMap { day ->
            mergeTimeSpans(day.free.map { it.startMillis to it.endMillis })
                .map { (start, end) -> toFreeWindow(day.date.toString(), start, end) }
        }
        AgentCommonFreeResult(friendName, friendMode, weekStartMs, "ok", windows)
    }

    private suspend fun friendCodecRead(
        row: cn.limpu.hita.data.model.timetable.share.FriendTimetableEntity,
    ): cn.limpu.hita.feature.timetableshare.protocol.SharedTimetable {
        return cn.limpu.hita.data.repository.FriendTimetableRepository(db).readSnapshot(row)
    }

    private fun cn.limpu.hita.data.model.timetable.share.FriendTimetableEntity.toFriendSummary(modeName: String) =
        AgentFriendSummary(
            shareId = shareId,
            displayName = remark?.trim()?.takeIf { it.isNotEmpty() } ?: nickname,
            termName = termName,
            mode = modeName.uppercase(Locale.ROOT),
            startMs = startMillis,
            endMs = endMillis,
            updatedAtMs = updatedAt,
        )

    private fun toFreeWindow(date: String, startMs: Long, endMs: Long): AgentFreeWindow {
        val cal = Calendar.getInstance(AgentWeekTime.campusTimeZone)
        cal.timeInMillis = startMs
        val startMinute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        cal.timeInMillis = endMs
        val rawEndMinute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val endMinute = if (rawEndMinute == 0 && endMs > startMs) 1440 else rawEndMinute
        return AgentFreeWindow(
            date = date,
            startMinute = startMinute,
            endMinute = endMinute,
            startMs = startMs,
            endMs = endMs,
        )
    }

    private fun currentWeekOf(scope: ResolvedDisplayScope?): Int? {
        if (scope == null || scope.timetables.isEmpty()) return null
        val nowMs = System.currentTimeMillis()
        val weeks = scope.timetables.map { it.getWeekNumber(nowMs) }.filter { it > 0 }
        return weeks.minOrNull()
    }

    private fun ResolvedDisplayScope.toSummary(week: Int?): AgentScopeSummary = AgentScopeSummary(
        kind = DisplayScope.typeOf(scope),
        id = scope.id,
        name = name,
        timetableCount = timetableIds.size,
        currentWeek = week,
    )

    private fun termFromCacheEntity(entity: ScoreTermCacheEntity): TermItem =
        TermItem(entity.termYearCode, entity.yearName, entity.termTermCode, entity.termName).apply {
            isCurrent = entity.isCurrent
        }

    private fun toScoreTerm(
        term: TermItem,
        result: ScoreQueryResult,
        source: String,
        isStale: Boolean,
        cachedAtMs: Long?,
        message: String?,
    ): AgentScoreTerm {
        val summary = result.summary
        return AgentScoreTerm(
            termLabel = term.name.ifBlank { term.id },
            yearCode = term.yearCode,
            termCode = term.termCode,
            isCurrent = term.isCurrent,
            source = source,
            isStale = isStale,
            cachedAtMs = cachedAtMs,
            message = message,
            weightedAverage = summary?.weightedAverage.orEmpty(),
            gpa = summary?.gpa.orEmpty(),
            rank = summary?.rank.orEmpty(),
            earnedCredits = summary?.earnedCredits.orEmpty(),
            passedCourses = summary?.passedCourses.orEmpty(),
            courses = result.items.map { item ->
                AgentCourseScore(
                    courseName = item.courseName.orEmpty(),
                    courseCode = item.courseCode.orEmpty(),
                    scoreText = courseScoreDisplayText(item.finalScoresText, item.finalScores),
                    credits = item.credits,
                    courseProperty = item.courseProperty.orEmpty(),
                )
            },
        )
    }

    private fun emptyScoreTerm(term: TermItem, message: String): AgentScoreTerm = AgentScoreTerm(
        termLabel = term.name.ifBlank { term.id },
        yearCode = term.yearCode,
        termCode = term.termCode,
        isCurrent = term.isCurrent,
        source = "unavailable",
        isStale = true,
        cachedAtMs = null,
        message = message,
        weightedAverage = "",
        gpa = "",
        rank = "",
        earnedCredits = "",
        passedCourses = "",
        courses = emptyList(),
    )

    private fun formatYmd(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        .apply { timeZone = AgentWeekTime.campusTimeZone }.format(Date(ms))

    private fun formatHm(ms: Long): String = SimpleDateFormat("HH:mm", Locale.ROOT)
        .apply { timeZone = AgentWeekTime.campusTimeZone }.format(Date(ms))

    private companion object {
        const val TERMS_TIMEOUT_MS = 20_000L
        const val SCORE_TIMEOUT_MS = 25_000L
        const val EXAM_TIMEOUT_MS = 25_000L
    }
}
