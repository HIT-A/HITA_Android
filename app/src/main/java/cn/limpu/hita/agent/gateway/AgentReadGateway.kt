package cn.limpu.hita.agent.gateway

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.TermItem
import java.util.Calendar
import java.util.TimeZone

data class AgentSessionSnapshot(
    val loggedIn: Boolean,
    val campus: EASToken.Campus,
    val stutype: EASToken.TYPE,
    /** 仅用于进程内相等性判断的不透明会话标识（绝不写入 prompt 或工具返回文本）。 */
    val scopeToken: String,
)

object AgentSessionGuard {
    fun sameAuthenticatedSession(before: AgentSessionSnapshot, after: AgentSessionSnapshot): Boolean =
        before.loggedIn && after.loggedIn && before.scopeToken == after.scopeToken
}

data class AgentScopeSummary(
    val kind: String,
    val id: String,
    val name: String,
    val timetableCount: Int,
    val currentWeek: Int?,
)

data class AgentEnvironmentSnapshot(
    val currentWeek: Int?,
    val displayScope: AgentScopeSummary?,
    val timetableCount: Int,
    val groupCount: Int,
    val friendCount: Int,
)

data class AgentTimetableEntry(
    val id: String,
    val name: String,
    val startMs: Long,
    val endMs: Long,
    val groupId: String?,
    val groupName: String?,
    val currentWeek: Int,
)

data class AgentGroupEntry(
    val id: String,
    val name: String,
    val memberNames: List<String>,
)

data class AgentTimetableOverview(
    val displayScope: AgentScopeSummary?,
    val currentWeek: Int?,
    val timetables: List<AgentTimetableEntry>,
    val groups: List<AgentGroupEntry>,
)

data class AgentCourseScore(
    val courseName: String,
    val courseCode: String,
    val scoreText: String,
    val credits: Float,
    val courseProperty: String,
)

data class AgentScoreTerm(
    val termLabel: String,
    val yearCode: String,
    val termCode: String,
    val isCurrent: Boolean,
    val source: String,
    val isStale: Boolean,
    val cachedAtMs: Long?,
    val message: String?,
    val weightedAverage: String,
    val gpa: String,
    val rank: String,
    val earnedCredits: String,
    val passedCourses: String,
    val courses: List<AgentCourseScore>,
)

data class AgentScoreResult(
    val terms: List<AgentScoreTerm> = emptyList(),
    val errorCode: String? = null,
    val errorMessage: String? = null,
)

data class AgentExamEntry(
    val courseName: String,
    val date: String,
    val time: String,
    val type: String,
    val location: String,
    val termName: String,
    val origin: String,
)

data class AgentExamBundle(
    val termLabel: String?,
    val officialSource: String,
    val officialIsStale: Boolean,
    val officialCachedAtMs: Long?,
    val officialMessage: String?,
    val officialAndMemoExams: List<AgentExamEntry>,
    val localTimetableExams: List<AgentExamEntry>,
)

data class AgentFriendSummary(
    val shareId: String,
    val displayName: String,
    val termName: String,
    val mode: String,
    val startMs: Long,
    val endMs: Long,
    val updatedAtMs: Long,
)

data class AgentFriendBusySlot(
    val startMs: Long,
    val endMs: Long,
    val courseName: String?,
)

data class AgentFriendScheduleSnapshot(
    val friend: AgentFriendSummary,
    val weekStartMs: Long,
    val slots: List<AgentFriendBusySlot>,
)

data class AgentFreeWindow(
    val date: String,
    val startMinute: Int,
    val endMinute: Int,
    val startMs: Long,
    val endMs: Long,
)

data class AgentCommonFreeResult(
    val friendName: String,
    val mode: String,
    val weekStartMs: Long,
    val status: String,
    val freeWindows: List<AgentFreeWindow>,
)

interface AgentReadGateway {
    fun session(): AgentSessionSnapshot

    suspend fun environment(): AgentEnvironmentSnapshot

    suspend fun listTimetablesAndGroups(): AgentTimetableOverview

    suspend fun queryScores(termQuery: String?, allTerms: Boolean, online: Boolean): AgentScoreResult

    suspend fun queryExams(termQuery: String?, online: Boolean): AgentExamBundle

    suspend fun listFriends(): List<AgentFriendSummary>

    suspend fun friendWeekSchedule(shareId: String, weekStartMs: Long): AgentFriendScheduleSnapshot?

    suspend fun commonFreeTime(shareId: String, weekStartMs: Long): AgentCommonFreeResult
}

data class AgentToolContext(
    val gateway: AgentReadGateway,
    val contactsSearch: suspend (
        campus: cn.limpu.hita.data.contacts.ContactsCampus,
        query: String?,
        category: cn.limpu.hita.data.contacts.ContactCategory?,
        limit: Int,
    ) -> cn.limpu.hita.data.contacts.ContactsSearchResult,
    val stringText: (Int) -> String,
)

/** 成绩分数文本与界面 ScoreInquiryActivity 展示规则一致：优先 finalScoresText，其次非负 finalScores。 */
fun courseScoreDisplayText(finalScoresText: String?, finalScores: Int): String =
    finalScoresText?.trim()?.takeIf { it.isNotEmpty() } ?: finalScores.takeIf { it >= 0 }?.toString() ?: "--"

object AgentWeekTime {
    val campusTimeZone: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    /** 以校园时区 Asia/Shanghai 计算当前周周一 00:00 加上 weekOffset 周的毫秒时间戳。 */
    fun mondayStartMs(weekOffset: Int = 0, nowMs: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance(campusTimeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            val dow = get(Calendar.DAY_OF_WEEK)
            val daysSinceMonday = ((dow - Calendar.MONDAY) + 7) % 7
            add(Calendar.DAY_OF_MONTH, -daysSinceMonday)
            add(Calendar.DAY_OF_MONTH, weekOffset * 7)
        }
        return cal.timeInMillis
    }

    fun startOfDayMs(nowMs: Long = System.currentTimeMillis()): Long =
        Calendar.getInstance(campusTimeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
}

/**
 * 合并相互重叠或间隔不超过 [maxGapMs] 的时间块（参考课表对比文档：≤20 分钟课间空档并入，午休/晚休大间隔断开）。
 */
fun mergeTimeSpans(spans: List<Pair<Long, Long>>, maxGapMs: Long = 20 * 60_000L): List<Pair<Long, Long>> {
    val sorted = spans.filter { it.second > it.first }.sortedBy { it.first }
    if (sorted.isEmpty()) return emptyList()
    val merged = mutableListOf(sorted.first())
    for (next in sorted.drop(1)) {
        val last = merged.last()
        if (next.first - last.second <= maxGapMs) {
            merged[merged.lastIndex] = last.first to maxOf(last.second, next.second)
        } else {
            merged.add(next)
        }
    }
    return merged
}

object TermMatcher {
    data class Selection(
        val matched: List<TermItem>,
        val notFoundQuery: String? = null,
    )

    fun select(terms: List<TermItem>, termQuery: String?, allTerms: Boolean): Selection {
        if (terms.isEmpty()) return Selection(emptyList())
        val q = termQuery?.trim().orEmpty()
        val wantsCurrent = q.isEmpty() || q == "当前" || q == "本学期" || q.equals("current", ignoreCase = true)
        if (wantsCurrent) {
            if (allTerms) return Selection(terms.take(MAX_MULTI_TERM_SELECTION))
            val current = terms.firstOrNull { it.isCurrent } ?: terms.first()
            return Selection(listOf(current))
        }
        val matched = terms.filter { term ->
            term.id.equals(q, ignoreCase = true) ||
                term.getCode().equals(q, ignoreCase = true) ||
                term.name.contains(q, ignoreCase = true) ||
                (term.yearName + term.termName).contains(q, ignoreCase = true)
        }
        return if (matched.isEmpty()) {
            Selection(emptyList(), notFoundQuery = q)
        } else {
            Selection(matched.take(if (allTerms) MAX_MULTI_TERM_SELECTION else 1))
        }
    }

    private const val MAX_MULTI_TERM_SELECTION = 8
}
