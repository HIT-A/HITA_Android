package cn.limpu.hita.agent.tools

import cn.limpu.hita.R
import cn.limpu.hita.agent.gateway.AgentCommonFreeResult
import cn.limpu.hita.agent.gateway.AgentEnvironmentSnapshot
import cn.limpu.hita.agent.gateway.AgentExamBundle
import cn.limpu.hita.agent.gateway.AgentExamEntry
import cn.limpu.hita.agent.gateway.AgentFriendScheduleSnapshot
import cn.limpu.hita.agent.gateway.AgentFriendSummary
import cn.limpu.hita.agent.gateway.AgentGroupEntry
import cn.limpu.hita.agent.gateway.AgentReadGateway
import cn.limpu.hita.agent.gateway.AgentScopeSummary
import cn.limpu.hita.agent.gateway.AgentScoreResult
import cn.limpu.hita.agent.gateway.AgentSessionSnapshot
import cn.limpu.hita.agent.gateway.AgentTimetableEntry
import cn.limpu.hita.agent.gateway.AgentTimetableOverview
import cn.limpu.hita.agent.gateway.AgentToolContext
import cn.limpu.hita.data.contacts.CampusContactsParser
import cn.limpu.hita.data.contacts.CampusContactsSearch
import cn.limpu.hita.data.contacts.ContactCategory
import cn.limpu.hita.data.contacts.ContactsCampus
import cn.limpu.hita.data.contacts.ContactsSearchIndex
import cn.limpu.hita.data.model.eas.EASToken
import java.io.File

internal class FakeAgentReadGateway(
    var currentSession: AgentSessionSnapshot = AgentSessionSnapshot(
        loggedIn = true,
        campus = EASToken.Campus.SHENZHEN,
        stutype = EASToken.TYPE.UNDERGRAD,
        scopeToken = "session-A",
    ),
) : AgentReadGateway {

    var environmentValue = AgentEnvironmentSnapshot(
        currentWeek = 12,
        displayScope = AgentScopeSummary("group", "group-1", "SECRET_DISPLAY_SCOPE_NAME", 2, 12),
        timetableCount = 4,
        groupCount = 1,
        friendCount = 2,
    )
    var timetablesOverview = AgentTimetableOverview(
        displayScope = environmentValue.displayScope,
        currentWeek = 12,
        timetables = listOf(
            AgentTimetableEntry("tt-1", "SECRET_TIMETABLE_NAME_1", 1_760_000_000_000L, 1_770_000_000_000L, "g-1", "我的组合", 12),
            AgentTimetableEntry("tt-2", "SECRET_TIMETABLE_NAME_2", 1_760_000_000_000L, 1_770_000_000_000L, "g-1", "我的组合", 12),
        ),
        groups = listOf(AgentGroupEntry("g-1", "我的组合", listOf("SECRET_TIMETABLE_NAME_1", "SECRET_TIMETABLE_NAME_2"))),
    )
    var scoreResult = AgentScoreResult(
        terms = listOf(
            cn.limpu.hita.agent.gateway.AgentScoreTerm(
                termLabel = "2025-2026春季",
                yearCode = "2025-2026",
                termCode = "2",
                isCurrent = true,
                source = "eas_online",
                isStale = false,
                cachedAtMs = 1_765_000_000_000L,
                message = null,
                weightedAverage = "88.5",
                gpa = "3.85",
                rank = "12/120",
                earnedCredits = "72",
                passedCourses = "28",
                courses = listOf(
                    cn.limpu.hita.agent.gateway.AgentCourseScore(
                        courseName = "SECRET_COURSE_NAME",
                        courseCode = "CS101",
                        scoreText = "95",
                        credits = 3.0f,
                        courseProperty = "必修",
                    ),
                ),
            ),
        ),
    )
    var examBundle = AgentExamBundle(
        termLabel = "2025-2026春季",
        officialSource = "eas_online",
        officialIsStale = false,
        officialCachedAtMs = 1_765_000_000_000L,
        officialMessage = null,
        officialAndMemoExams = listOf(
            AgentExamEntry("SECRET_EXAM_EAS", "2026-06-20", "09:00-11:00", "期末", "T5101", "2025-2026春季", "eas"),
            AgentExamEntry("SECRET_EXAM_MEMO", "2026-06-21", "14:00-16:00", "备忘录", "H501", "2025-2026春季", "memo"),
        ),
        localTimetableExams = listOf(
            AgentExamEntry("SECRET_LOCAL_TIMETABLE_EXAM", "2026-06-20", "09:00-11:00", "课表考试事件", "T5101", "", "local_timetable"),
        ),
    )
    var friends = listOf(
        AgentFriendSummary("share-A", "SECRET_FRIEND_A", "2025-2026春季", "FULL", 1_760_000_000_000L, 1_770_000_000_000L, 1_765_000_000_000L),
        AgentFriendSummary("share-B", "SECRET_FRIEND_B", "2025-2026春季", "BUSY", 1_760_000_000_000L, 1_770_000_000_000L, 1_765_000_000_000L),
    )
    var friendSchedules = mutableMapOf<String, AgentFriendScheduleSnapshot>()
    var commonFreeResults = mutableMapOf<String, AgentCommonFreeResult>()

    var onMethodCompleted: (suspend (String) -> Unit)? = null

    var environmentCalls = 0
    var timetablesCalls = 0
    var scoresCalls = 0
    var examsCalls = 0
    var listFriendsCalls = 0
    var friendScheduleCalls = 0
    var commonFreeCalls = 0

    val scoreRequests = mutableListOf<Triple<String?, Boolean, Boolean>>()

    override fun session(): AgentSessionSnapshot = currentSession

    override suspend fun environment(): AgentEnvironmentSnapshot {
        environmentCalls++
        val result = environmentValue
        onMethodCompleted?.invoke("environment")
        return result
    }

    override suspend fun listTimetablesAndGroups(): AgentTimetableOverview {
        timetablesCalls++
        val result = timetablesOverview
        onMethodCompleted?.invoke("listTimetablesAndGroups")
        return result
    }

    override suspend fun queryScores(termQuery: String?, allTerms: Boolean, online: Boolean): AgentScoreResult {
        scoresCalls++
        scoreRequests.add(Triple(termQuery, allTerms, online))
        val result = scoreResult
        onMethodCompleted?.invoke("queryScores")
        return result
    }

    override suspend fun queryExams(termQuery: String?, online: Boolean): AgentExamBundle {
        examsCalls++
        val result = examBundle
        onMethodCompleted?.invoke("queryExams")
        return result
    }

    override suspend fun listFriends(): List<AgentFriendSummary> {
        listFriendsCalls++
        val result = friends
        onMethodCompleted?.invoke("listFriends")
        return result
    }

    override suspend fun friendWeekSchedule(shareId: String, weekStartMs: Long): AgentFriendScheduleSnapshot? {
        friendScheduleCalls++
        val result = friendSchedules[shareId]
        onMethodCompleted?.invoke("friendWeekSchedule")
        return result
    }

    override suspend fun commonFreeTime(shareId: String, weekStartMs: Long): AgentCommonFreeResult {
        commonFreeCalls++
        val result = commonFreeResults[shareId] ?: AgentCommonFreeResult("", "", weekStartMs, "friend_not_found", emptyList())
        onMethodCompleted?.invoke("commonFreeTime")
        return result
    }
}

internal object BundledContactsFixture {
    private val directories = HashMap<ContactsCampus, cn.limpu.hita.data.contacts.CampusContactsDirectory>()
    private val indexes = HashMap<ContactsCampus, ContactsSearchIndex>()

    private fun assetFile(campus: ContactsCampus): File {
        val relative = "src/main/assets/${campus.assetPath}"
        return sequenceOf(File(relative), File("app/$relative"), File("../app/$relative"))
            .firstOrNull { it.isFile } ?: error("Missing bundled asset $relative")
    }

    @Synchronized
    fun search(
        campus: ContactsCampus,
        query: String?,
        category: ContactCategory?,
        limit: Int?,
    ): cn.limpu.hita.data.contacts.ContactsSearchResult {
        val dir = directories.getOrPut(campus) {
            CampusContactsParser.parse(assetFile(campus).readText(Charsets.UTF_8), campus)
        }
        val index = indexes.getOrPut(campus) { ContactsSearchIndex.build(dir) }
        return CampusContactsSearch.search(dir, index, query, category, limit)
    }
}

private val stringsXmlById: Map<Int, String> by lazy {
    val relative = "src/main/res/values/strings.xml"
    val file = sequenceOf(File(relative), File("app/$relative"), File("../app/$relative"))
        .firstOrNull { it.isFile } ?: error("Missing strings.xml")
    val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = false
        isIgnoringComments = true
    }.newDocumentBuilder().parse(file)
    val nodes = doc.getElementsByTagName("string")
    val byName = HashMap<String, String>()
    for (i in 0 until nodes.length) {
        val el = nodes.item(i) as org.w3c.dom.Element
        byName[el.getAttribute("name")] = el.textContent.orEmpty()
    }
    val map = HashMap<Int, String>()
    R.string::class.java.declaredFields.forEach { field ->
        if (java.lang.reflect.Modifier.isStatic(field.modifiers) && field.type == Int::class.javaPrimitiveType) {
            byName[field.name]?.let { value -> map[field.getInt(null)] = value }
        }
    }
    map
}

internal fun makeToolContext(
    gateway: FakeAgentReadGateway,
    contactsCalls: MutableList<ContactsCampus> = mutableListOf(),
    onContactsBeforeReturn: (suspend (ContactsCampus) -> Unit)? = null,
): AgentToolContext {
    return AgentToolContext(
        gateway = gateway,
        contactsSearch = { campus, query, category, limit ->
            contactsCalls.add(campus)
            onContactsBeforeReturn?.invoke(campus)
            BundledContactsFixture.search(campus, query, category, limit)
        },
        stringText = { resId -> stringsXmlById[resId] ?: error("Unknown string res $resId") },
    )
}
