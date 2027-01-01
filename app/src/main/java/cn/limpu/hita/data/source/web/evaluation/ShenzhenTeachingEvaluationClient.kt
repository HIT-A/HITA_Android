package cn.limpu.hita.data.source.web.evaluation

import cn.limpu.hita.data.model.evaluation.EvaluationAnswerDraft
import cn.limpu.hita.data.model.evaluation.EvaluationCourseBundle
import cn.limpu.hita.data.model.evaluation.EvaluationSubmissionPayload
import cn.limpu.hita.data.model.evaluation.EvaluationTask
import cn.limpu.hita.data.model.evaluation.EvaluationTaskConfig
import cn.limpu.hita.data.model.evaluation.EvaluationTaskCourseItem
import cn.limpu.hita.data.model.evaluation.EvaluationTaskCoursesBundle
import cn.limpu.hita.data.model.evaluation.EvaluationUserContext
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

internal class TeachingEvaluationApiException(
    val kind: Kind,
    message: String,
) : Exception(message) {
    enum class Kind { SESSION_EXPIRED, NO_PERMISSION, SERVER, NETWORK, INVALID_RESPONSE }
}

/**
 * 深圳麦可思评教（hitsz.mycospxk.com）加密 HTTP 客户端。
 *
 * 请求体为 `{"SystemParams": ..., "RequestParams": ...}` 的 AES-128-ECB 加密 Base64 字符串；
 * 会话 `token` 由 `Login/GetUserContextByToken` 换取并随后续响应刷新，不写盘、不跨账号共享。
 */
internal class ShenzhenTeachingEvaluationClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val gson = Gson()
    private val tagGroupsCache = mutableMapOf<String, List<cn.limpu.hita.data.model.evaluation.EvaluationTagGroup>>()
    @Volatile private var cachedRsaKey: Pair<String, String>? = null

    class SessionState(
        @Volatile var token: String,
        val user: EvaluationUserContext,
        val clientId: String,
        val issuedAtMillis: Long,
        @Volatile var showsIgnoreOnFinal: Boolean = true,
    )

    private enum class ServiceKind(val serviceType: String?) {
        APIS_DO(null),
        API_SERVICE("apiservice"),
        QUESTIONNAIRE("questionnaire"),
    }

    private fun requestUrl(service: ServiceKind, apiName: String): String = when (service) {
        ServiceKind.APIS_DO -> {
            val encoded = URLEncoder.encode(apiName, StandardCharsets.UTF_8.toString())
            "$baseUrl/service/apis.do?ApiName=$encoded"
        }
        ServiceKind.API_SERVICE -> "$baseUrl/apiservice/$apiName"
        ServiceKind.QUESTIONNAIRE -> "$baseUrl/questionnaire/$apiName"
    }

    suspend fun exchangeSsoToken(rawToken: String): SessionState = withContext(Dispatchers.IO) {
        val encodedToken = TeachingEvaluationCrypto.encodeSSOTokenForUserContext(rawToken)
        val clientId = UUID.randomUUID().toString().replace("-", "").lowercase(Locale.ROOT)
        val bootstrap = SessionState(
            token = "",
            user = EvaluationUserContext(
                userCode = "", userName = "", roleId = 8, roleName = "",
                departmentName = "", majorName = "", currentSemester = "", universityCode = UNIVERSITY_CODE,
            ),
            clientId = clientId,
            issuedAtMillis = nowMillis(),
            showsIgnoreOnFinal = true,
        )
        val value = postEncrypted(
            service = ServiceKind.API_SERVICE,
            apiName = "Login/GetUserContextByToken",
            semester = null,
            pageContext = null,
            requestParams = gson.toJsonTree(encodedToken),
            session = bootstrap,
        )
        val triple = ShenzhenTeachingEvaluationParser.parseUserContext(value)
            ?: throw TeachingEvaluationApiException(
                TeachingEvaluationApiException.Kind.SESSION_EXPIRED,
                "评教登录凭证已失效，请重新登录",
            )
        val established = SessionState(
            token = triple.second,
            user = triple.first,
            clientId = clientId,
            issuedAtMillis = nowMillis(),
            showsIgnoreOnFinal = true,
        )
        runCatching {
            val uniValue = postEncrypted(
                service = ServiceKind.API_SERVICE,
                apiName = "University/GetCurrentUniversityInfo",
                semester = null,
                pageContext = null,
                requestParams = JsonObject(),
                session = established,
            )
            ShenzhenTeachingEvaluationParser.parseShowIgnoreOnFinal(uniValue)?.let {
                established.showsIgnoreOnFinal = it
            }
        }
        established
    }

    suspend fun fetchTasks(session: SessionState): List<EvaluationTask> = coroutineScope {
        val pageContext = JsonObject().apply {
            addProperty("PageIndex", 1)
            addProperty("PageSize", 50)
            addProperty("SortBy", "QuestionnaireName")
            addProperty("Direction", "asc")
            addProperty("IsGBKSort", false)
        }
        fun params(status: String) = JsonObject().apply {
            addProperty("Source", "pc")
            addProperty("Status", status)
            addProperty("IsIncludeHistorySemester", 1)
            add("Filters", JsonObject())
        }
        val unfinished = async(Dispatchers.IO) {
            postEncrypted(
                ServiceKind.APIS_DO, API_TASKS, session.user.currentSemester, pageContext, params("UnFinished"), session,
            )
        }
        val finished = async(Dispatchers.IO) {
            postEncrypted(
                ServiceKind.APIS_DO, API_TASKS, session.user.currentSemester, pageContext, params("Finished"), session,
            )
        }
        val merged = ShenzhenTeachingEvaluationParser.parseTasks(unfinished.await()) +
            ShenzhenTeachingEvaluationParser.parseTasks(finished.await())
        val dedup = LinkedHashMap<Int, EvaluationTask>()
        for (task in merged) {
            val existing = dedup[task.id]
            if (existing == null || (task.taskStatus == 1 && existing.taskStatus != 1)) {
                dedup[task.id] = task
            }
        }
        dedup.values.sortedWith(
            compareBy<EvaluationTask>(
                { taskRank(it.taskStatus) },
            ).thenByDescending { it.endTime }.thenByDescending { it.id },
        )
    }

    suspend fun fetchTaskCourses(session: SessionState, task: EvaluationTask): EvaluationTaskCoursesBundle = coroutineScope {
        val statusNew = if (task.taskStatus == 1) 1 else 2
        val pageContext = JsonObject().apply {
            addProperty("PageIndex", 1)
            addProperty("PageSize", 9999)
            addProperty("SortBy", "CourseName")
            addProperty("Direction", "asc")
            addProperty("IsGBKSort", false)
        }
        val detailParams = JsonObject().apply {
            addProperty("TaskId", task.id)
            addProperty("EvaType", task.evaCode)
            addProperty("EvaCode", task.evaType)
            addProperty("StatusNew", statusNew)
            add("Filters", JsonObject())
        }
        val findParams = JsonObject().apply {
            addProperty("TaskId", task.id)
            addProperty("QuestionnaireType", task.evaCode)
        }

        val configAsync = async(Dispatchers.IO) {
            runCatching {
                ShenzhenTeachingEvaluationParser.parseTaskConfig(
                    postEncrypted(ServiceKind.QUESTIONNAIRE, "FinalTaskAndQuestionnaire/FindAsync", task.semester, null, findParams, session),
                )
            }.getOrDefault(EvaluationTaskConfig.DEFAULT)
        }
        val pendingAsync = async(Dispatchers.IO) {
            runCatching {
                ShenzhenTeachingEvaluationParser.parseCourseItems(
                    postEncrypted(
                        ServiceKind.QUESTIONNAIRE, "FinalMyTask/GetMyTaskItemDetailAsync",
                        task.semester, pageContext, detailParams, session,
                    ),
                    task.id, 0,
                )
            }.getOrDefault(emptyList())
        }
        val answeredAsync = async(Dispatchers.IO) {
            runCatching {
                ShenzhenTeachingEvaluationParser.parseCourseItems(
                    postEncrypted(
                        ServiceKind.QUESTIONNAIRE, "FinalMyTask/GetMyTaskItemDetailHadAnswerAsync",
                        task.semester, pageContext, detailParams, session,
                    ),
                    task.id, 2,
                )
            }.getOrDefault(emptyList())
        }

        val config = configAsync.await()
        val pending = pendingAsync.await()
        val answered = answeredAsync.await()
        var courses = ShenzhenTeachingEvaluationParser.mergeCourseItems(pending, answered)

        if (courses.isEmpty() && task.questionnaireId != null) {
            val qid = task.questionnaireId
            val headerParams = JsonObject().apply {
                addProperty("PersonCode", session.user.userCode)
                addProperty("QuestionnaireId", qid.toString())
                addProperty("QId", qid.toString())
                addProperty("QuestionnaireType", task.evaCode)
                addProperty("TaskId", task.id)
            }
            val fallback = runCatching {
                postEncrypted(
                    ServiceKind.QUESTIONNAIRE, "FinalTaskAndQuestionnaire/GetFinalQuestionnaireHeaderAsync",
                    task.semester, null, headerParams, session,
                )
            }.getOrNull()
            courses = ShenzhenTeachingEvaluationParser.parseFallbackCourseItemsFromHeader(fallback, task, qid)
        }

        EvaluationTaskCoursesBundle(
            taskId = task.id,
            config = config,
            courses = courses,
            showsIgnoreOnFinal = session.showsIgnoreOnFinal,
        )
    }

    suspend fun fetchCourseBundle(
        session: SessionState,
        task: EvaluationTask,
        course: EvaluationTaskCourseItem,
    ): EvaluationCourseBundle = coroutineScope {
        val headerParams = JsonObject().apply {
            addProperty("PersonCode", session.user.userCode)
            addProperty("QuestionnaireId", course.questionnaireId.toString())
            addProperty("QId", course.questionnaireId.toString())
            addProperty("TaskId", task.id.toString())
            addProperty("QuestionnaireType", task.evaCode)
            addProperty("CourseCode", course.courseCode)
        }
        val questionnaireParams = JsonObject().apply {
            addProperty("Id", course.questionnaireId.toString())
            addProperty("QuestionnaireType", task.evaCode)
        }
        val headerAsync = async(Dispatchers.IO) {
            postEncrypted(ServiceKind.QUESTIONNAIRE, "FinalTaskAndQuestionnaire/GetFinalQuestionnaireHeaderAsync", course.semester, null, headerParams, session)
        }
        val questionnaireAsync = async(Dispatchers.IO) {
            postEncrypted(ServiceKind.QUESTIONNAIRE, "FinalTaskAndQuestionnaire/GetFinalQuestionnaireAsync", course.semester, null, questionnaireParams, session)
        }
        val tagsAsync = async(Dispatchers.IO) {
            fetchTextTagsIfNeeded(session, task.evaCode, course.semester)
        }

        val parsedHeader = ShenzhenTeachingEvaluationParser.parseHeader(
            headerAsync.await(), course, task.evaCode,
        )
        val questionnaire = ShenzhenTeachingEvaluationParser.parseQuestionnaire(
            value = questionnaireAsync.await(),
            fallbackId = course.questionnaireId,
            fallbackName = course.questionnaireName,
            fallbackTypeCode = task.evaCode,
            headerFallbackVersion = parsedHeader.version,
            headerFallbackReasonSetting = parsedHeader.reasonSetting,
            headerFallbackMaxScore = parsedHeader.maxScore,
        )
        val tagGroups = tagsAsync.await()

        val drafts = HashMap<Int, cn.limpu.hita.data.model.evaluation.EvaluationAnswerDraft>()
        for (teacher in parsedHeader.teachers) {
            val pair = when {
                teacher.answerStatus == 2 -> fetchSavedDraftInternal(
                    session, task.id, questionnaire.id, task.evaCode, teacher.detailId, course.semester,
                    submitted = true, questionnaire, tagGroups,
                )
                teacher.answerStatus == 0 && task.taskStatus == 1 -> fetchSavedDraftInternal(
                    session, task.id, questionnaire.id, task.evaCode, teacher.detailId, course.semester,
                    submitted = false, questionnaire, tagGroups,
                )
                else -> null
            }
            if (pair != null) drafts[teacher.detailId] = pair
        }

        EvaluationCourseBundle(
            courseCode = parsedHeader.courseCode,
            courseName = parsedHeader.courseName,
            teachers = parsedHeader.teachers,
            questionnaire = questionnaire,
            tagGroups = tagGroups,
            draftsByDetailId = drafts,
        )
    }

    private suspend fun fetchSavedDraftInternal(
        session: SessionState,
        taskId: Int,
        questionnaireId: Int,
        questionnaireType: String,
        detailId: Int,
        semester: String,
        submitted: Boolean,
        questionnaire: cn.limpu.hita.data.model.evaluation.EvaluationQuestionnaire,
        tagGroups: List<cn.limpu.hita.data.model.evaluation.EvaluationTagGroup>,
    ): cn.limpu.hita.data.model.evaluation.EvaluationAnswerDraft? {
        val usePublic = TeachingEvaluationRules.usesPublicQuestionnaireEndpoints(questionnaireType)
        val params = JsonObject().apply {
            addProperty("QuestionnaireId", questionnaireId)
            addProperty("Id", questionnaireId)
            addProperty("PersonCode", session.user.userCode)
            addProperty("QuestionnaireType", questionnaireType)
            addProperty("TaskId", taskId)
            addProperty("DetailId", detailId)
            if (submitted) {
                addProperty("IsNotEvalToMe", true)
                if (usePublic) addProperty("TypeCode", questionnaireType)
            }
        }
        val value = if (submitted) {
            runCatching {
                // 两种已答查询都走 questionnaire 服务路径。
                val api = if (usePublic) "public/GetQuestionnaireAnswerAsync" else "FinalTaskAndQuestionnaire/GetFinalQuestionnaireAnswerAsync"
                postEncrypted(ServiceKind.QUESTIONNAIRE, api, semester, null, params, session)
            }.getOrNull()
        } else {
            runCatching {
                postEncrypted(ServiceKind.APIS_DO, "Mycos.JP.Questionnaire.GetQuestionnaireDraftAnswer", semester, null, params, session)
            }.getOrNull()
        }
        val defaultStatus = if (submitted) 2 else 0
        val parsed = ShenzhenTeachingEvaluationParser.parseSavedDraft(value, detailId, defaultStatus, questionnaire, tagGroups)
            ?: return null
        if (!submitted && !parsed.first.hasAnyInput) return null
        return parsed.first
    }

    private suspend fun fetchTextTagsIfNeeded(
        session: SessionState,
        typeCode: String,
        semester: String,
    ): List<cn.limpu.hita.data.model.evaluation.EvaluationTagGroup> {
        synchronized(tagGroupsCache) { tagGroupsCache[typeCode]?.let { return it } }
        val params = JsonObject().apply {
            add("textTagTypeList", JsonArray().apply { add(1); add(2) })
            addProperty("rangeType", 1)
            addProperty("UniversityCode", session.user.universityCode)
            addProperty("TypeCode", typeCode)
        }
        val value = runCatching {
            postEncrypted(ServiceKind.QUESTIONNAIRE, "public/textTag/GetTextTagList", semester, null, params, session)
        }.getOrNull()
        val groups = ShenzhenTeachingEvaluationParser.parseTagGroups(value)
        if (groups.isNotEmpty()) synchronized(tagGroupsCache) { tagGroupsCache[typeCode] = groups }
        return groups
    }

    suspend fun saveDraft(session: SessionState, payload: EvaluationSubmissionPayload) {
        writeAnswer(session, payload, draft = true)
    }

    suspend fun submitAnswer(session: SessionState, payload: EvaluationSubmissionPayload) {
        writeAnswer(session, payload, draft = false)
    }

    private suspend fun writeAnswer(
        session: SessionState,
        payload: EvaluationSubmissionPayload,
        draft: Boolean,
    ) = withContext(Dispatchers.IO) {
        val authKey = makeAuthKey(session, payload.detailId, payload.semester)
        val usePublic = TeachingEvaluationRules.usesPublicQuestionnaireEndpoints(payload.questionnaireType)
        val params = buildSubmissionParams(payload, session.user.userCode, authKey, usePublic)
        val (service, apiName) = when {
            usePublic && draft -> ServiceKind.QUESTIONNAIRE to "public/SaveStudentDraftAnswerAsync"
            usePublic && !draft -> ServiceKind.QUESTIONNAIRE to "public/SaveAnswerAsync"
            !usePublic && draft -> ServiceKind.APIS_DO to "Mycos.JP.Questionnaire.SaveDraftAnswer"
            else -> ServiceKind.APIS_DO to "Mycos.JP.Questionnaire.SaveAnswer"
        }
        postEncrypted(service, apiName, payload.semester, null, params, session)
        Unit
    }

    suspend fun ignoreTeacher(
        session: SessionState,
        detailId: Int,
        questionnaireId: Int,
        questionnaireType: String,
        version: Int,
        semester: String,
    ) = withContext(Dispatchers.IO) {
        val params = JsonObject().apply {
            addProperty("PersonCode", session.user.userCode)
            addProperty("QuestionnaireId", questionnaireId)
            addProperty("QuestionnaireType", questionnaireType)
            addProperty("DetailId", detailId)
            addProperty("TotalAnsweredSecond", 0)
            addProperty("Version", version)
            addProperty("ClientType", 0)
        }
        postEncrypted(ServiceKind.APIS_DO, "Mycos.JP.Questionnaire.SkipFinalQuestionnaire", semester, null, params, session)
        Unit
    }

    private fun makeAuthKey(session: SessionState, detailId: Int, semester: String): String {
        val cached = cachedRsaKey
        val keyPair = if (cached != null) cached else {
            val value = postEncryptedBlocking(
                ServiceKind.API_SERVICE, "Login/GetPublicKey", semester, null, JsonObject(), session,
            )
            val obj = value?.takeIf { it.isJsonObject }?.asJsonObject
            val pubKey = obj?.get("PublicKey")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val pubValue = obj?.get("PublicValue")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            if (pubKey.isEmpty() || pubValue.isEmpty()) {
                throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.INVALID_RESPONSE, "评教签名公钥获取失败")
            }
            Pair(pubKey, pubValue).also { cachedRsaKey = it }
        }
        return try {
            TeachingEvaluationCrypto.rsaEncryptHex("$detailId&${session.user.userCode}", keyPair.first, keyPair.second)
        } catch (_: Exception) {
            throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.SERVER, "生成评教提交签名失败，请稍后重试")
        }
    }

    private fun buildSubmissionParams(
        payload: EvaluationSubmissionPayload,
        personCode: String,
        authKey: String,
        includeTypeCode: Boolean,
    ): JsonObject {
        val subjects = JsonArray()
        for (subject in payload.subjects) {
            val items = JsonArray()
            for (item in subject.items) {
                val obj = JsonObject()
                obj.addProperty("OptionId", item.optionId)
                item.itemScore?.let { obj.addProperty("ItemScore", it) }
                item.itemValue?.let { obj.addProperty("ItemValue", it) }
                items.add(obj)
            }
            subjects.add(JsonObject().apply {
                addProperty("SubjectId", subject.subjectId)
                add("SubjectItems", items)
            })
        }
        return JsonObject().apply {
            addProperty("DetailId", payload.detailId)
            addProperty("QuestionnaireId", payload.questionnaireId.toString())
            addProperty("TaskId", payload.taskId)
            addProperty("QuestionnaireType", payload.questionnaireType)
            addProperty("Version", payload.version)
            addProperty("PersonCode", personCode)
            addProperty("TotalAnsweredSecond", maxOf(1, payload.totalAnsweredSecond))
            addProperty("ClientType", 0)
            addProperty("IsChange", if (payload.isChange) 1 else 0)
            addProperty("AuthKey", authKey)
            add("Subjects", subjects)
            if (includeTypeCode) addProperty("TypeCode", payload.questionnaireType)
            val reason = payload.evaluateReason?.trim().orEmpty()
            if (reason.isNotEmpty()) {
                val qt = JsonObject().apply { addProperty("EvaluateReason", reason) }
                addProperty("QTResultValue", gson.toJson(qt))
            }
        }
    }

    private suspend fun postEncrypted(
        service: ServiceKind,
        apiName: String,
        semester: String?,
        pageContext: JsonObject?,
        requestParams: JsonElement,
        session: SessionState,
    ): JsonElement = withContext(Dispatchers.IO) {
        postEncryptedBlocking(service, apiName, semester, pageContext, requestParams, session)
    }

    private fun postEncryptedBlocking(
        service: ServiceKind,
        apiName: String,
        semester: String?,
        pageContext: JsonObject?,
        requestParams: JsonElement,
        session: SessionState,
    ): JsonElement {
        val url = requestUrl(service, apiName)
        val effectiveToken = session.token
        val systemParams = JsonObject().apply {
            addProperty("DegreeLevel", 0)
            addProperty("Token", effectiveToken)
            addProperty("UserCode", session.user.userCode)
            addProperty("UniversityCode", session.user.universityCode)
            addProperty("ApiName", apiName)
            addProperty("ClientTime", formatClientTime(nowMillis()))
            addProperty("ClientId", session.clientId)
            addProperty("ClientType", 0)
            addProperty("RequestOriginPageAddress", webIndexUrl)
            service.serviceType?.let { addProperty("SERVICE_TYPE", it) }
            if (!semester.isNullOrEmpty()) addProperty("Semester", semester.take(11))
            if (pageContext != null) add("PageContext", pageContext)
        }
        val envelope = JsonObject().apply {
            add("SystemParams", systemParams)
            add("RequestParams", requestParams)
        }
        val ciphertext = try {
            TeachingEvaluationCrypto.encryptPayload(gson.toJson(envelope))
        } catch (e: Exception) {
            throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.INVALID_RESPONSE, "评教请求加密失败")
        }

        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Origin", baseUrl)
            .header("Referer", webIndexUrl)
            .header("User-Agent", MOBILE_UA)
            .post(ciphertext.toByteArray(StandardCharsets.UTF_8).toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val bodyText: String
        val statusCode: Int
        try {
            httpClient.newCall(request).execute().use { resp ->
                statusCode = resp.code
                bodyText = resp.body?.string().orEmpty()
            }
        } catch (e: IOException) {
            throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.NETWORK, "连接评教服务器失败，请检查网络后重试")
        }

        if (statusCode == 401 || statusCode in 300..399) {
            throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.SESSION_EXPIRED, "评教登录已过期，请重新登录")
        }
        if (statusCode == 403) {
            throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.NO_PERMISSION, "当前账号没有评教接口访问权限")
        }
        if (statusCode !in 200..299) {
            throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.SERVER, "评教服务暂不可用（HTTP $statusCode）")
        }

        val obj = runCatching { JsonParser().parse(bodyText) }.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.INVALID_RESPONSE, "评教服务器返回了无法识别的数据")

        val refreshedToken = obj.get("Token")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        if (refreshedToken.isNotEmpty()) session.token = refreshedToken

        val code = intValue(obj.get("Code"))
        if (code != null && code != 0) {
            val message = obj.get("Message")?.takeIf { it.isJsonPrimitive }?.asString ?: "评教接口请求失败（错误码 $code）"
            when (code) {
                -3 -> throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.SESSION_EXPIRED, "评教登录已过期，请重新登录")
                -4 -> throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.NO_PERMISSION, "没有权限访问该评教接口")
                -6 -> throw TeachingEvaluationApiException(
                    TeachingEvaluationApiException.Kind.SERVER,
                    message.ifEmpty { "评教系统正在维护" },
                )
                else -> throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.SERVER, message.ifEmpty { "评教接口返回失败" })
            }
        }
        val success = boolValue(obj.get("Success"))
        if (success == false) {
            val message = obj.get("Message")?.takeIf { it.isJsonPrimitive }?.asString ?: "评教接口返回失败"
            throw TeachingEvaluationApiException(TeachingEvaluationApiException.Kind.SERVER, message)
        }
        return obj.get("Value") ?: JsonNull.INSTANCE
    }

    val webIndexUrl: String get() = "$baseUrl/index.html?v=4.9.0"

    companion object {
        const val DEFAULT_BASE_URL = "https://hitsz.mycospxk.com"
        const val CAS_LOGIN_URL =
            "https://ids.hit.edu.cn/authserver/login?service=https%3A%2F%2Fhitsz.mycospxk.com%2FDealSSO.ashx%2F%3Funiversitycode%3D40039_1"
        private const val UNIVERSITY_CODE = "40039"
        private const val API_TASKS = "Mycos.JP.MyTask.MyTask.GetMyTaskItemByAnswerStatus"
        private const val MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"

        private fun taskRank(status: Int): Int = when (status) {
            1 -> 0
            0 -> 1
            else -> 2
        }

        private fun formatClientTime(millis: Long): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale("en", "US")).apply {
                timeZone = TimeZone.getTimeZone("Asia/Shanghai")
            }.format(Date(millis))

        private fun intValue(el: JsonElement?): Int? {
            if (el == null || el.isJsonNull || !el.isJsonPrimitive) return null
            val p = el.asJsonPrimitive
            return when {
                p.isNumber -> p.asInt
                p.isString -> p.asString.trim().toIntOrNull()
                else -> null
            }
        }

        private fun boolValue(el: JsonElement?): Boolean? {
            if (el == null || el.isJsonNull || !el.isJsonPrimitive) return null
            val p = el.asJsonPrimitive
            return when {
                p.isBoolean -> p.asBoolean
                p.isNumber -> p.asInt != 0
                p.isString -> when (p.asString.trim().lowercase(Locale.ROOT)) {
                    "true", "1" -> true
                    "false", "0" -> false
                    else -> null
                }
                else -> null
            }
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(45, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(45, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
