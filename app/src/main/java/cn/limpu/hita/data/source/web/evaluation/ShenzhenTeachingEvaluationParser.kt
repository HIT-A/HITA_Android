package cn.limpu.hita.data.source.web.evaluation

import cn.limpu.hita.data.model.evaluation.EvaluationAnswerDraft
import cn.limpu.hita.data.model.evaluation.EvaluationChoiceOption
import cn.limpu.hita.data.model.evaluation.EvaluationLogicRule
import cn.limpu.hita.data.model.evaluation.EvaluationQuestion
import cn.limpu.hita.data.model.evaluation.EvaluationQuestionKind
import cn.limpu.hita.data.model.evaluation.EvaluationQuestionnaire
import cn.limpu.hita.data.model.evaluation.EvaluationReasonSetting
import cn.limpu.hita.data.model.evaluation.EvaluationTagGroup
import cn.limpu.hita.data.model.evaluation.EvaluationTagItem
import cn.limpu.hita.data.model.evaluation.EvaluationTagMode
import cn.limpu.hita.data.model.evaluation.EvaluationTask
import cn.limpu.hita.data.model.evaluation.EvaluationTaskConfig
import cn.limpu.hita.data.model.evaluation.EvaluationTaskCourseItem
import cn.limpu.hita.data.model.evaluation.EvaluationTeacherTarget
import cn.limpu.hita.data.model.evaluation.EvaluationUserContext
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import kotlin.math.roundToInt

internal data class ParsedEvaluationHeader(
    val courseCode: String,
    val courseName: String,
    val teachers: List<EvaluationTeacherTarget>,
    val version: Int,
    val maxScore: Int,
    val reasonSetting: EvaluationReasonSetting?,
)

/** 麦可思评教回包 `Value` 解析（Gson，纯 JVM）。 */
internal object ShenzhenTeachingEvaluationParser {

    fun parseUserContext(value: JsonElement?): Triple<EvaluationUserContext, String, Boolean>? {
        val obj = value?.objOrNull() ?: return null
        val code = obj.str("Code")
        val token = obj.str("Token")
        if (code.isEmpty() || token.isEmpty()) return null
        val user = EvaluationUserContext(
            userCode = code,
            userName = obj.str("Name"),
            roleId = obj.int("RoleID") ?: 8,
            roleName = obj.str("RoleName").ifEmpty { "学生" },
            departmentName = obj.str("DepartmentName"),
            majorName = obj.str("MajorName"),
            currentSemester = obj.str("CurrentSemester"),
            universityCode = obj.str("UniversityCode").ifEmpty { "40039" },
        )
        return Triple(user, token, true)
    }

    fun parseShowIgnoreOnFinal(value: JsonElement?): Boolean? {
        if (value == null || value.isJsonNull) return null
        if (value.isJsonPrimitive && value.asJsonPrimitive.isString) {
            val nested = runCatching { JsonParser().parse(value.asString) }.getOrNull() ?: return null
            return parseShowIgnoreOnFinal(nested)
        }
        val obj = value.objOrNull() ?: return null
        obj.optBool("ShowIgnoreOnFinal")?.let { return it }
        val additionalEl = obj.get("AddtionalParams") ?: obj.get("AdditionalParams")
        if (additionalEl != null && additionalEl.isJsonObject) {
            additionalEl.asJsonObject.optBool("ShowIgnoreOnFinal")?.let { return it }
        }
        val additionalText = obj.optStr("AddtionalParams") ?: obj.optStr("AdditionalParams") ?: return null
        val additionalObj = runCatching { JsonParser().parse(additionalText) }.getOrNull()?.objOrNull() ?: return null
        return additionalObj.optBool("ShowIgnoreOnFinal")
    }

    fun parseTasks(value: JsonElement?, defaultStatusNew: Int = 1): List<EvaluationTask> {
        val obj = value?.objOrNull() ?: return emptyList()
        return obj.arr("Items").mapNotNull { el ->
            val row = el.objOrNull() ?: return@mapNotNull null
            val id = row.int("TaskId") ?: return@mapNotNull null
            EvaluationTask(
                id = id,
                name = row.optStr("QuestionnaireName") ?: "教学评价任务",
                semester = row.str("Semester"),
                evaType = row.int("EvaType") ?: 1,
                evaCode = row.optStr("EvaCode") ?: "Final",
                evaTypeName = row.optStr("EvaTypeName") ?: "期末评价",
                answeredCount = row.int("AnsweredCount") ?: 0,
                totalAnswerCount = row.int("TotalAnswerCount") ?: 0,
                startTime = row.str("StartTime"),
                endTime = row.str("EndTime"),
                taskStatus = row.int("TaskStatus") ?: 1,
                isAnonymous = (row.int("IsAnonymous") ?: 0) == 1,
                isCanModify = row.bool("IsCanModify") ?: false,
                questionnaireId = row.int("QuestionnaireId"),
                ownerName = row.str("OwnerName"),
                statusNew = defaultStatusNew,
            )
        }
    }

    fun parseTaskConfig(value: JsonElement?): EvaluationTaskConfig {
        val obj = value?.objOrNull() ?: return EvaluationTaskConfig.DEFAULT
        val submitText = obj.optStr("SubmitConfirmText") ?: EvaluationTaskConfig.DEFAULT_SUBMIT_CONFIRM_TEXT
        return EvaluationTaskConfig(
            enterConfirmText = obj.str("EnterConfirmText"),
            enterConfirmDuration = obj.int("EnterConfirmDuration") ?: 5,
            hasEnterConfirmText = obj.bool("HasEnterConfirmText") ?: false,
            submitConfirmText = submitText.ifEmpty { EvaluationTaskConfig.DEFAULT_SUBMIT_CONFIRM_TEXT },
            submitConfirmDuration = obj.int("SubmitConfirmDuration") ?: 5,
            hasSubmitConfirmText = obj.bool("HasSubmitConfirmText") ?: false,
            isAllowStudentModifyAnswer = obj.bool("IsAllowStudentModifyAnswer") ?: false,
        )
    }

    fun parseCourseItems(value: JsonElement?, taskId: Int, defaultAnswerStatus: Int): List<EvaluationTaskCourseItem> {
        val obj = value?.objOrNull() ?: return emptyList()
        return obj.arr("Items").mapNotNull { el ->
            val row = el.objOrNull() ?: return@mapNotNull null
            val courseCode = row.str("CourseCode")
            if (courseCode.isEmpty()) return@mapNotNull null
            val courseName = row.optStr("CourseName") ?: courseCode
            val classCode = row.optStr("ClassCode") ?: courseCode
            val rawStatus = row.int("Status") ?: defaultAnswerStatus
            val effectiveStatus = if (defaultAnswerStatus == 2) maxOf(rawStatus, 2) else rawStatus
            EvaluationTaskCourseItem(
                id = "$taskId-$courseCode-$classCode",
                taskId = taskId,
                semester = row.str("Semester"),
                classCode = classCode,
                courseCode = courseCode,
                courseName = courseName,
                classNo = row.optStr("ClassNo") ?: courseName,
                teacherNames = row.str("TeacherNames"),
                teachingAssistantNames = row.str("TeachingAssistantNames"),
                taskStatus = row.int("TaskStatus") ?: 1,
                evaType = row.int("EvaType") ?: 1,
                questionnaireId = row.int("QuestionnaireId") ?: 0,
                questionnaireName = row.str("QuestionnaireName"),
                answerStatus = effectiveStatus,
                startTime = row.str("StartTime"),
                endTime = row.str("EndTime"),
            )
        }
    }

    fun mergeCourseItems(
        pending: List<EvaluationTaskCourseItem>,
        answered: List<EvaluationTaskCourseItem>,
    ): List<EvaluationTaskCourseItem> {
        val byKey = LinkedHashMap<String, EvaluationTaskCourseItem>()
        for (item in pending) byKey[item.id] = item
        for (item in answered) byKey[item.id] = item
        return byKey.values.toList()
    }

    fun parseFallbackCourseItemsFromHeader(
        value: JsonElement?,
        task: EvaluationTask,
        questionnaireId: Int,
    ): List<EvaluationTaskCourseItem> {
        val obj = value?.objOrNull() ?: return emptyList()
        return obj.arr("CourseList").mapNotNull { el ->
            val entry = el.objOrNull() ?: return@mapNotNull null
            val courseCode = entry.str("CourseCode")
            if (courseCode.isEmpty()) return@mapNotNull null
            val courseName = entry.optStr("CourseName") ?: courseCode
            val teachers = entry.arr("TeacherList").mapNotNull { it.objOrNull() }
            val names = teachers.map { it.str("TeacherName") }.filter { it.isNotEmpty() }.joinToString("、")
            val first = teachers.firstOrNull()
            val classCode = first?.optStr("ClassCode") ?: courseCode
            EvaluationTaskCourseItem(
                id = "${task.id}-$courseCode-$classCode",
                taskId = task.id,
                semester = task.semester,
                classCode = classCode,
                courseCode = courseCode,
                courseName = courseName,
                classNo = courseName,
                teacherNames = names,
                teachingAssistantNames = "",
                taskStatus = task.taskStatus,
                evaType = task.evaType,
                questionnaireId = questionnaireId,
                questionnaireName = task.name,
                answerStatus = first?.int("AnswerStatus") ?: 0,
                startTime = first?.optStr("StartTime") ?: task.startTime,
                endTime = first?.optStr("EndTime") ?: task.endTime,
                preloadedDetailId = first?.int("DetailId"),
                preloadedTeacherCode = first?.optStr("TeacherCode"),
            )
        }
    }

    fun parseHeader(value: JsonElement?, fallbackCourse: EvaluationTaskCourseItem, defaultTypeCode: String): ParsedEvaluationHeader {
        val obj = value?.objOrNull()
            ?: return ParsedEvaluationHeader(fallbackCourse.courseCode, fallbackCourse.courseName, emptyList(), 1, 100, null)
        val version = obj.int("Version") ?: 1
        val maxScore = (obj.double("MaxScore") ?: 100.0).roundToInt()
        val reasonSetting = parseReasonSetting(obj.get("ReasonSetting"))
        val courses = obj.arr("CourseList").mapNotNull { it.objOrNull() }
        val matched = courses.firstOrNull { it.optStr("CourseCode") == fallbackCourse.courseCode } ?: courses.firstOrNull()

        var teachers = mutableListOf<EvaluationTeacherTarget>()
        matched?.let { m ->
            teachers = m.arr("TeacherList").mapNotNull { t ->
                val row = t.objOrNull() ?: return@mapNotNull null
                val detailId = row.int("DetailId") ?: return@mapNotNull null
                EvaluationTeacherTarget(
                    detailId = detailId,
                    classCode = row.optStr("ClassCode") ?: fallbackCourse.classCode,
                    teacherCode = row.str("TeacherCode"),
                    teacherName = row.optStr("TeacherName") ?: fallbackCourse.teacherNames,
                    answerStatus = row.int("AnswerStatus") ?: fallbackCourse.answerStatus,
                    startTime = row.optStr("StartTime") ?: fallbackCourse.startTime,
                    endTime = row.optStr("EndTime") ?: fallbackCourse.endTime,
                    questionnaireId = row.int("Id") ?: fallbackCourse.questionnaireId,
                    typeCode = row.optStr("TypeCode") ?: defaultTypeCode,
                )
            }.toMutableList()
        }
        if (teachers.isEmpty() && fallbackCourse.preloadedDetailId != null) {
            teachers = mutableListOf(
                EvaluationTeacherTarget(
                    detailId = fallbackCourse.preloadedDetailId,
                    classCode = fallbackCourse.classCode,
                    teacherCode = fallbackCourse.preloadedTeacherCode.orEmpty(),
                    teacherName = fallbackCourse.teacherNames,
                    answerStatus = fallbackCourse.answerStatus,
                    startTime = fallbackCourse.startTime,
                    endTime = fallbackCourse.endTime,
                    questionnaireId = fallbackCourse.questionnaireId,
                    typeCode = defaultTypeCode,
                ),
            )
        }
        return ParsedEvaluationHeader(
            courseCode = matched?.optStr("CourseCode") ?: fallbackCourse.courseCode,
            courseName = matched?.optStr("CourseName") ?: fallbackCourse.courseName,
            teachers = teachers,
            version = version,
            maxScore = maxScore,
            reasonSetting = reasonSetting,
        )
    }

    fun parseQuestionnaire(
        value: JsonElement?,
        fallbackId: Int,
        fallbackName: String,
        fallbackTypeCode: String,
        headerFallbackVersion: Int,
        headerFallbackReasonSetting: EvaluationReasonSetting?,
        headerFallbackMaxScore: Int,
    ): EvaluationQuestionnaire {
        val obj = value?.objOrNull()
        if (obj == null) {
            return EvaluationQuestionnaire(
                id = fallbackId, name = fallbackName, typeCode = fallbackTypeCode, version = headerFallbackVersion,
                topDesc = "", finishDesc = "感谢您参与本调查，您的意见对我们很重要。",
                maxScore = headerFallbackMaxScore, isScore = true, isFullMarkAllowed = true,
                isSameOptionIndexAllowed = true, reasonSetting = headerFallbackReasonSetting, questions = emptyList(),
            )
        }
        val props = obj.obj("Props")
        val topDesc = TeachingEvaluationCrypto.stripHTML(props?.str("TopDesc").orEmpty())
        val finishDesc = TeachingEvaluationCrypto.stripHTML(
            props?.optStr("FinishDesc") ?: "感谢您参与本调查，您的意见对我们很重要。",
        )
        val positionOrder = obj.arr("PositionOrder").mapNotNull { it.intValue() }
        val orderIndex = HashMap<Int, Int>()
        positionOrder.forEachIndexed { index, id -> orderIndex[id] = index }

        data class RawRow(
            val id: Int,
            val sequenceId: String,
            val sortNumber: Int,
            val title: String,
            val pointTypeName: String?,
            val subjectType: Int,
            val score: Double,
            val minValue: Int,
            val maxValue: Int,
            val minTextNumber: Int,
            val minAnswerNumber: Int,
            val maxAnswerNumber: Int,
            val tagMode: EvaluationTagMode,
            val isAllowNull: Boolean,
            val isSetScore: Boolean,
            val options: List<EvaluationChoiceOption>,
            val logics: List<EvaluationLogicRule>,
        )

        val rawRows = ArrayList<RawRow>()
        for (el in obj.arr("Items")) {
            val row = el.objOrNull() ?: continue
            val id = row.int("Id") ?: continue
            if (row.bool("IsNotShow") == true) continue

            val itemProps = row.obj("Props")
            val customAttr = itemProps?.obj("CustomAttr")
            val dataOptions = customAttr?.obj("DataOptions")
            val innerItems = itemProps?.obj("Items")

            val options = innerItems?.arr("Options").orEmpty().mapNotNull { optEl ->
                val opt = optEl.objOrNull() ?: return@mapNotNull null
                val optId = opt.int("Id") ?: return@mapNotNull null
                if (opt.bool("IsHide") == true) return@mapNotNull null
                EvaluationChoiceOption(
                    id = optId,
                    title = TeachingEvaluationCrypto.stripHTML(opt.str("Title")),
                    sortNumber = opt.int("SortNumber") ?: optId,
                    bandScore = opt.double("BandScore") ?: 0.0,
                    isExclusive = opt.bool("IsExclusive") ?: false,
                )
            }.sortedBy { it.sortNumber }

            val logics = innerItems?.arr("Logics").orEmpty().mapNotNull { lEl ->
                val l = lEl.objOrNull() ?: return@mapNotNull null
                val source = l.int("SourceItemId") ?: return@mapNotNull null
                val target = l.int("TargetSubjectId") ?: return@mapNotNull null
                EvaluationLogicRule(sourceOptionId = source, targetQuestionId = target)
            }

            val hasPositiveTag = dataOptions?.bool("HasPositiveTag") ?: false
            val hasNegativeTag = dataOptions?.bool("HasNegativeTag") ?: false
            val tagMode = when {
                hasPositiveTag -> EvaluationTagMode.POSITIVE
                hasNegativeTag -> EvaluationTagMode.NEGATIVE
                else -> EvaluationTagMode.NONE
            }
            val score = row.double("Score") ?: 0.0
            rawRows.add(
                RawRow(
                    id = id,
                    sequenceId = row.str("SequenceId"),
                    sortNumber = orderIndex[id] ?: (row.int("SortNumber") ?: 0),
                    title = TeachingEvaluationCrypto.stripHTML(row.str("Title")),
                    pointTypeName = row.optStr("PointTypeName")?.takeIf { it.isNotEmpty() },
                    subjectType = row.int("SubjectType") ?: 1,
                    score = score,
                    minValue = dataOptions?.int("MinValue") ?: 0,
                    maxValue = dataOptions?.int("MaxValue") ?: score.roundToInt(),
                    minTextNumber = dataOptions?.int("MinTextNumber") ?: 0,
                    minAnswerNumber = dataOptions?.int("MinAnswerNumber") ?: 0,
                    maxAnswerNumber = dataOptions?.int("MaxAnswerNumber") ?: 0,
                    tagMode = tagMode,
                    isAllowNull = customAttr?.bool("IsAllowNull") ?: false,
                    isSetScore = customAttr?.bool("IsSetScore") ?: (score > 0),
                    options = options,
                    logics = logics,
                ),
            )
        }

        val allVetoTargets = rawRows.flatMap { it.logics }.map { it.targetQuestionId }.toSet()
        val sortedQuestions = rawRows.sortedBy { it.sortNumber }.map { r ->
            val defaultOptionId = r.options.firstOrNull()?.id ?: 1
            val kind: EvaluationQuestionKind = when (r.subjectType) {
                1 -> EvaluationQuestionKind.SingleChoice(r.options, r.logics)
                2 -> EvaluationQuestionKind.MultiChoice(r.options, r.minAnswerNumber, r.maxAnswerNumber)
                3 -> EvaluationQuestionKind.FillBlank(r.options)
                7, 17 -> EvaluationQuestionKind.ScoreInput(r.minValue, maxOf(r.maxValue, 1), defaultOptionId)
                9 -> EvaluationQuestionKind.StaticInfo
                else -> {
                    val isVeto = r.id in allVetoTargets
                    val placeholder = when {
                        isVeto -> "请具体描述情况"
                        r.tagMode != EvaluationTagMode.NONE -> "选填，可点击下方标签快速补充"
                        r.isAllowNull -> "选填"
                        else -> "请输入内容"
                    }
                    EvaluationQuestionKind.TextInput(
                        placeholder = placeholder,
                        minTextLength = r.minTextNumber,
                        tagMode = r.tagMode,
                        isVetoFollowUp = isVeto,
                        defaultOptionId = defaultOptionId,
                    )
                }
            }
            EvaluationQuestion(
                id = r.id,
                sequenceId = r.sequenceId,
                sortNumber = r.sortNumber,
                title = r.title,
                pointTypeName = r.pointTypeName,
                isRequired = r.subjectType != 9 && !r.isAllowNull,
                isScored = r.isSetScore,
                kind = kind,
            )
        }

        var computedMaxScore = 0
        for (r in rawRows) {
            if (!r.isSetScore) continue
            computedMaxScore += if (r.subjectType == 7 || r.subjectType == 17) {
                maxOf(r.maxValue, r.score.roundToInt())
            } else {
                (r.options.maxOfOrNull { it.bandScore } ?: r.score).roundToInt()
            }
        }

        return EvaluationQuestionnaire(
            id = obj.int("Id") ?: fallbackId,
            name = obj.optStr("Name") ?: fallbackName,
            typeCode = obj.optStr("Type") ?: fallbackTypeCode,
            version = obj.int("Version") ?: headerFallbackVersion,
            topDesc = topDesc,
            finishDesc = finishDesc,
            maxScore = if (computedMaxScore > 0) computedMaxScore else headerFallbackMaxScore,
            isScore = (obj.int("IsScore") ?: 1) == 1,
            isFullMarkAllowed = (obj.int("IsFullMark") ?: 1) == 1,
            isSameOptionIndexAllowed = (obj.int("IsChoosableSameIndex") ?: 1) == 1,
            reasonSetting = parseReasonSetting(obj.get("ReasonSetting")) ?: headerFallbackReasonSetting,
            questions = sortedQuestions,
        )
    }

    fun parseTagGroups(value: JsonElement?): List<EvaluationTagGroup> {
        if (value == null || !value.isJsonArray) return emptyList()
        return value.asJsonArray.mapNotNull { el ->
            val group = el.objOrNull() ?: return@mapNotNull null
            val name = group.str("SubTypeName")
            val data = group.obj("Data") ?: return@mapNotNull null
            if (name.isEmpty()) return@mapNotNull null

            fun parseList(arr: JsonArray?): List<EvaluationTagItem> = arr?.toList().orEmpty().mapNotNull { itemEl ->
                val item = itemEl.objOrNull() ?: return@mapNotNull null
                val tagName = item.str("TextTagName")
                if (tagName.isEmpty()) return@mapNotNull null
                val restricted = item.str("RestrictTagName")
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
                EvaluationTagItem(tagName, item.int("TextTagSort") ?: 0, restricted)
            }.sortedBy { it.sort }

            EvaluationTagGroup(
                name = name,
                sort = group.int("SubTypeSort") ?: 0,
                positiveTags = parseList(data.getAsJsonArray("PositiveTagList")),
                negativeTags = parseList(data.getAsJsonArray("NegativeTagList")),
            )
        }.sortedBy { it.sort }
    }

    fun parseSavedDraft(
        value: JsonElement?,
        detailId: Int,
        defaultStatus: Int,
        questionnaire: EvaluationQuestionnaire,
        tagGroups: List<EvaluationTagGroup>,
        nowMillis: Long = System.currentTimeMillis(),
    ): Pair<EvaluationAnswerDraft, Int>? {
        val obj = value?.objOrNull() ?: return null
        val answerStatus = obj.int("AnswerStatus") ?: defaultStatus
        var reason = ""
        val qtResult = obj.optStr("QTResultValue")
        if (!qtResult.isNullOrEmpty()) {
            val parsed = runCatching { JsonParser().parse(qtResult) }.getOrNull()?.objOrNull()
            reason = parsed?.str("EvaluateReason").orEmpty()
        }

        val itemsByQuestion = HashMap<Int, List<JsonObject>>()
        for (itemEl in obj.arr("Items")) {
            val item = itemEl.objOrNull() ?: continue
            val subjectId = item.int("Id") ?: continue
            val rawAnswers = item.arr("ItemAnswers")
            if (rawAnswers.isEmpty()) continue
            itemsByQuestion[subjectId] = rawAnswers.mapNotNull { it.objOrNull() }
        }

        var selectedOptions = emptyMap<Int, Int>()
        var multiSelected = emptyMap<Int, Set<Int>>()
        var fillBlanks = emptyMap<Int, Map<Int, String>>()
        var scores = emptyMap<Int, Int>()
        var texts = emptyMap<Int, String>()
        var posTags = emptySet<String>()
        var negTags = emptySet<String>()
        val allPosNames = tagGroups.flatMap { g -> g.positiveTags.map { it.name } }.toSet()
        val allNegNames = tagGroups.flatMap { g -> g.negativeTags.map { it.name } }.toSet()

        for (q in questionnaire.questions) {
            val items = itemsByQuestion[q.id].orEmpty()
            if (items.isEmpty()) continue
            when (q.kind) {
                is EvaluationQuestionKind.SingleChoice -> {
                    items.firstOrNull()?.let { ans -> ans.int("OptionId")?.let { selectedOptions = selectedOptions + (q.id to it) } }
                }
                is EvaluationQuestionKind.MultiChoice -> {
                    val ids = items.mapNotNull { it.int("OptionId") }.toSet()
                    if (ids.isNotEmpty()) multiSelected = multiSelected + (q.id to ids)
                }
                is EvaluationQuestionKind.FillBlank -> {
                    val map = mutableMapOf<Int, String>()
                    for (it in items) {
                        val opt = it.int("OptionId") ?: continue
                        val valueText = it.optStr("ItemValue") ?: continue
                        map[opt] = valueText
                    }
                    if (map.isNotEmpty()) fillBlanks = fillBlanks + (q.id to map)
                }
                is EvaluationQuestionKind.ScoreInput -> {
                    items.firstOrNull()?.double("ItemScore")?.let { scores = scores + (q.id to it.roundToInt()) }
                }
                is EvaluationQuestionKind.TextInput -> {
                    val text = items.firstOrNull()?.optStr("ItemValue").orEmpty()
                    if (text.isNotEmpty()) {
                        texts = texts + (q.id to text)
                        if (q.kind.tagMode == EvaluationTagMode.POSITIVE) {
                            posTags = posTags + allPosNames.filter { text.contains(it) }
                        } else if (q.kind.tagMode == EvaluationTagMode.NEGATIVE) {
                            negTags = negTags + allNegNames.filter { text.contains(it) }
                        }
                    }
                }
                EvaluationQuestionKind.StaticInfo -> Unit
            }
        }

        return EvaluationAnswerDraft(
            selectedOptions = selectedOptions,
            multiSelectedOptions = multiSelected,
            fillBlankTexts = fillBlanks,
            scores = scores,
            texts = texts,
            selectedPositiveTags = posTags,
            selectedNegativeTags = negTags,
            lowScoreReason = reason,
            updatedAtMillis = nowMillis,
            submittedAtMillis = if (answerStatus == 2) nowMillis else null,
        ) to answerStatus
    }

    private fun parseReasonSetting(raw: JsonElement?): EvaluationReasonSetting? {
        if (raw == null || raw.isJsonNull) return null
        val obj = when {
            raw.isJsonObject -> raw.asJsonObject
            raw.isJsonPrimitive && raw.asJsonPrimitive.isString -> {
                runCatching { JsonParser().parse(raw.asString) }.getOrNull()?.objOrNull()
            }
            else -> null
        } ?: return null
        return EvaluationReasonSetting(
            minScore = obj.double("MinScore") ?: 0.0,
            minInclude = obj.bool("MinInclude") ?: false,
            maxScore = obj.double("MaxScore") ?: 0.0,
            maxInclude = obj.bool("MaxInclude") ?: false,
            maxTxtNum = obj.int("MaxTxtNum") ?: 0,
            isSetTxtNum = obj.bool("IsSetTxtNum") ?: false,
        )
    }

    fun extractSSOToken(url: String?): String? {
        val uri = runCatching { URI(url ?: return null) }.getOrNull() ?: return null
        if (!uri.host.equals("hitsz.mycospxk.com", ignoreCase = true)) return null
        val candidates = listOfNotNull(uri.rawFragment, uri.rawQuery).filter { it.isNotEmpty() }
        for (candidate in candidates) {
            val queryPart = if ("?" in candidate) candidate.substringAfter("?") else candidate
            for (pair in queryPart.split("&")) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                if (pair.substring(0, idx) == "token") {
                    val value = pair.substring(idx + 1)
                    if (value.isNotEmpty()) return value
                }
            }
        }
        return null
    }

    fun matchesAuthenticatedUrl(url: String?): Boolean {
        val uri = runCatching { URI(url ?: return false) }.getOrNull() ?: return false
        if (!uri.host.equals("hitsz.mycospxk.com", ignoreCase = true)) return false
        val path = uri.path.orEmpty().lowercase()
        if ("dealsso.ashx" in path) return false
        return "index.html" in path || extractSSOToken(url) != null
    }

    // --- Gson helpers ---

    private fun JsonElement.objOrNull(): JsonObject? = takeIf { isJsonObject }?.asJsonObject
    private fun JsonObject.obj(key: String): JsonObject? = get(key)?.objOrNull()
    private fun JsonObject.arr(key: String): List<JsonElement> =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.toList() ?: emptyList()

    private fun JsonObject.optStr(key: String): String? {
        val el = get(key) ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        val prim = el.asJsonPrimitive
        return when {
            prim.isString -> prim.asString
            prim.isNumber -> prim.asString
            else -> null
        }
    }

    private fun JsonObject.str(key: String): String = optStr(key).orEmpty()

    private fun JsonObject.int(key: String): Int? = optStr(key)?.trim()?.toDoubleOrNull()?.toInt()
    private fun JsonObject.double(key: String): Double? = optStr(key)?.trim()?.toDoubleOrNull()

    private fun JsonElement.intValue(): Int? = when {
        !isJsonPrimitive -> null
        asJsonPrimitive.isNumber -> asInt
        asJsonPrimitive.isString -> asString.trim().toIntOrNull()
        else -> null
    }

    private fun JsonObject.bool(key: String): Boolean? {
        val el = get(key) ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        val prim = el.asJsonPrimitive
        return when {
            prim.isBoolean -> prim.asBoolean
            prim.isNumber -> prim.asDouble != 0.0
            prim.isString -> when (prim.asString.trim().lowercase()) {
                "true", "1" -> true
                "false", "0" -> false
                else -> null
            }
            else -> null
        }
    }

    private fun JsonObject.optBool(key: String): Boolean? = bool(key)
}
