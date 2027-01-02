package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.CourseSelectionCourseStatus
import cn.limpu.hita.data.model.eas.CourseSelectionJobCourse
import cn.limpu.hita.data.model.eas.CourseSelectionMessageSanitizer
import cn.limpu.hita.data.model.eas.CourseSelectionSubmissionContext
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.model.eas.ShenzhenSelectionAvailability
import cn.limpu.hita.data.model.eas.TermItem
import com.google.gson.JsonParser

/** 由 EASWebSource 实现，为按批选课提供提交前开放状态/规则上下文与带上下文的单次提交。 */
interface ShenzhenSelectionContextGateway {
    fun fetchSelectionBatchContextOnce(
        token: EASToken,
        term: TermItem,
        poolCode: String,
    ): ShenzhenSelectionBatchContext?

    fun submitShenzhenCourseOnceWithContext(
        token: EASToken,
        job: cn.limpu.hita.data.model.eas.CourseSelectionJob,
        course: CourseSelectionJobCourse,
        context: CourseSelectionSubmissionContext?,
    ): cn.limpu.hita.data.model.eas.CourseSelectionCourseResult
}

data class ShenzhenSelectionBatchContext(
    val authRequired: Boolean,
    val httpOk: Boolean,
    val availability: ShenzhenSelectionAvailability?,
    val submissionContext: CourseSelectionSubmissionContext?,
    val errorMessage: String? = null,
)

/**
 * 请求起点节流器：按最小间隔为并发调用者分配递增的请求起点槽位，但不持有锁执行 HTTP 请求，
 * 因此慢请求之间仍可重叠，同时避免瞬时突发触发教务「查询请求频率过高」限流。
 */
internal class RequestStartPacer(
    private val minIntervalMillis: Long,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { millis -> if (millis > 0L) Thread.sleep(millis) },
) {
    private val lock = Any()
    private var nextSlotMillis: Long? = null

    fun awaitTurn() {
        val slot = synchronized(lock) {
            val now = nowMillis()
            val scheduled = nextSlotMillis?.let { maxOf(now, it + minIntervalMillis) } ?: now
            nextSlotMillis = scheduled
            scheduled
        }
        val wait = slot - nowMillis()
        if (wait > 0L) sleep(wait)
    }
}

/** Builds the one-course Shenzhen selection form without reading Android state or executing requests. */
internal object ShenzhenCourseSelectionForm {
    fun build(
        token: EASToken,
        term: TermItem,
        course: CourseSelectionJobCourse,
        context: CourseSelectionSubmissionContext? = null,
    ): Map<String, String> = build(
        studentType = token.getStudentType(),
        termYearCode = term.yearCode,
        termCode = term.termCode,
        poolCode = course.poolCode,
        requestId = course.requestId,
        context = context,
    )

    fun build(
        studentType: String,
        termYearCode: String,
        termCode: String,
        poolCode: String,
        requestId: String,
        context: CourseSelectionSubmissionContext? = null,
    ): Map<String, String> = linkedMapOf(
        "cxsfmt" to "0",
        "p_pylx" to studentType,
        "mxpylx" to studentType,
        "p_sfgldjr" to (context?.allowsCrossGrade ?: "0"),
        "p_sfredis" to "0",
        "p_sfsyxkgwc" to "0",
        "p_xktjz" to "rwtjzyx",
        "p_chaxunxh" to "",
        "p_gjz" to "",
        "p_skjs" to "",
        "p_xn" to termYearCode,
        "p_xq" to termCode,
        "p_xnxq" to "$termYearCode$termCode",
        "p_dqxn" to (context?.currentYearCode ?: termYearCode),
        "p_dqxq" to (context?.currentTermCode ?: termCode),
        "p_dqxnxq" to (context?.currentCombinedCode ?: "$termYearCode$termCode"),
        "p_xkfsdm" to poolCode,
        "p_xiaoqu" to "",
        "p_kkyx" to "",
        "p_kclb" to "",
        "p_xkxs" to "",
        "p_dyc" to "",
        "p_kkxnxq" to "",
        "p_id" to requestId,
        "p_sfhlctkc" to (context?.filtersConflictingCourses ?: "0"),
        "p_sfhllrlkc" to (context?.filtersCapacityLimitedCourses ?: "0"),
        "p_kxsj_xqj" to "",
        "p_kxsj_ksjc" to "",
        "p_kxsj_jsjc" to "",
        "p_kcdm_js" to "",
        "p_kcdm_cxrw" to "",
        "p_kc_gjz" to "",
        "p_xzcxtjz_nj" to "",
        "p_xzcxtjz_yx" to "",
        "p_xzcxtjz_zy" to "",
        "p_xzcxtjz_zyfx" to "",
        "p_xzcxtjz_bj" to "",
        "p_sfxsgwckb" to "1",
        "p_skyy" to "",
        "p_chaxunxkfsdm" to "",
        "pageNum" to "1",
        "pageSize" to "18"
    )
}

internal data class ShenzhenCourseSelectionResponse(
    val status: CourseSelectionCourseStatus,
    val message: String = ""
)

/** Classifies a single Shenzhen selection response; authentication always takes precedence over JSON fields. */
internal object ShenzhenCourseSelectionResponseParser {
    fun parse(statusCode: Int, responseUrl: String?, body: String): ShenzhenCourseSelectionResponse {
        if (ShenzhenWebAuthenticationClassifier.isExpired(statusCode, responseUrl, body)) {
            return ShenzhenCourseSelectionResponse(CourseSelectionCourseStatus.AUTH_REQUIRED)
        }
        if (statusCode !in 200..299) {
            return ShenzhenCourseSelectionResponse(CourseSelectionCourseStatus.UNKNOWN)
        }

        val json = runCatching { JsonParser().parse(body) }
            .getOrNull()
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?: return ShenzhenCourseSelectionResponse(CourseSelectionCourseStatus.UNKNOWN)
        val content = json.get("content")
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject

        fun field(obj: com.google.gson.JsonObject?, key: String): String? =
            obj?.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }

        val resultCode = field(content, "jg") ?: field(json, "jg")
        val resultStatus = when (resultCode) {
            "1" -> CourseSelectionCourseStatus.UNCONFIRMED
            "-1" -> CourseSelectionCourseStatus.BUSINESS_FAILURE
            else -> CourseSelectionCourseStatus.UNKNOWN
        }
        val message = field(content, "message")
            ?: field(json, "message")
            ?: field(json, "msg")
            ?: field(content, "msg")
            ?: ""
        return ShenzhenCourseSelectionResponse(
            resultStatus,
            CourseSelectionMessageSanitizer.sanitize(message)
        )
    }
}
