package cn.limpu.hita.data.model.evaluation

/** 深圳麦可思评教用户上下文（来自 SSO Token 换取，仅在内存/会话生命周期内保存）。 */
data class EvaluationUserContext(
    val userCode: String,
    val userName: String,
    val roleId: Int,
    val roleName: String,
    val departmentName: String,
    val majorName: String,
    val currentSemester: String,
    val universityCode: String,
)

data class EvaluationTask(
    val id: Int,
    val name: String,
    val semester: String,
    val evaType: Int,
    val evaCode: String,
    val evaTypeName: String,
    val answeredCount: Int,
    val totalAnswerCount: Int,
    val startTime: String,
    val endTime: String,
    val taskStatus: Int,
    val isAnonymous: Boolean,
    val isCanModify: Boolean,
    val questionnaireId: Int?,
    val ownerName: String,
    /** 官方详情接口 StatusNew：1=进行中分组任务，2=已结束分组任务（不能用 taskStatus 推断，已完成未截止的任务属于 1）。 */
    val statusNew: Int = 1,
)

data class EvaluationTaskConfig(
    val enterConfirmText: String = "",
    val enterConfirmDuration: Int = 5,
    val hasEnterConfirmText: Boolean = false,
    val submitConfirmText: String = DEFAULT_SUBMIT_CONFIRM_TEXT,
    val submitConfirmDuration: Int = 5,
    val hasSubmitConfirmText: Boolean = false,
    val isAllowStudentModifyAnswer: Boolean = false,
) {
    companion object {
        const val DEFAULT_SUBMIT_CONFIRM_TEXT = "感谢您参与评价。\n评价内容一经提交，无法修改，请确认是否提交。"
        val DEFAULT = EvaluationTaskConfig()
    }
}

data class EvaluationTaskCourseItem(
    val id: String,
    val taskId: Int,
    val semester: String,
    val classCode: String,
    val courseCode: String,
    val courseName: String,
    val classNo: String,
    val teacherNames: String,
    val teachingAssistantNames: String,
    val taskStatus: Int,
    val evaType: Int,
    val questionnaireId: Int,
    val questionnaireName: String,
    val answerStatus: Int,
    val startTime: String,
    val endTime: String,
    val preloadedDetailId: Int? = null,
    val preloadedTeacherCode: String? = null,
)

data class EvaluationTaskCoursesBundle(
    val taskId: Int,
    val config: EvaluationTaskConfig,
    val courses: List<EvaluationTaskCourseItem>,
    val showsIgnoreOnFinal: Boolean,
)

data class EvaluationReasonSetting(
    val minScore: Double,
    val minInclude: Boolean,
    val maxScore: Double,
    val maxInclude: Boolean,
    val maxTxtNum: Int,
    val isSetTxtNum: Boolean,
)

data class EvaluationTeacherTarget(
    val detailId: Int,
    val classCode: String,
    val teacherCode: String,
    val teacherName: String,
    val answerStatus: Int,
    val startTime: String,
    val endTime: String,
    val questionnaireId: Int,
    val typeCode: String,
)

data class EvaluationChoiceOption(
    val id: Int,
    val title: String,
    val sortNumber: Int,
    val bandScore: Double,
    val isExclusive: Boolean,
)

data class EvaluationLogicRule(
    val sourceOptionId: Int,
    val targetQuestionId: Int,
)

enum class EvaluationTagMode { NONE, POSITIVE, NEGATIVE }

sealed interface EvaluationQuestionKind {
    data class SingleChoice(
        val options: List<EvaluationChoiceOption>,
        val logics: List<EvaluationLogicRule>,
    ) : EvaluationQuestionKind

    data class MultiChoice(
        val options: List<EvaluationChoiceOption>,
        val minSelections: Int,
        val maxSelections: Int,
    ) : EvaluationQuestionKind

    data class FillBlank(val options: List<EvaluationChoiceOption>) : EvaluationQuestionKind

    data class ScoreInput(
        val minValue: Int,
        val maxValue: Int,
        val defaultOptionId: Int,
    ) : EvaluationQuestionKind

    data class TextInput(
        val placeholder: String,
        val minTextLength: Int,
        val tagMode: EvaluationTagMode,
        val isVetoFollowUp: Boolean,
        val defaultOptionId: Int,
    ) : EvaluationQuestionKind

    data object StaticInfo : EvaluationQuestionKind
}

data class EvaluationQuestion(
    val id: Int,
    val sequenceId: String,
    val sortNumber: Int,
    val title: String,
    val pointTypeName: String?,
    val isRequired: Boolean,
    val isScored: Boolean,
    val kind: EvaluationQuestionKind,
)

data class EvaluationQuestionnaire(
    val id: Int,
    val name: String,
    val typeCode: String,
    val version: Int,
    val topDesc: String,
    val finishDesc: String,
    val maxScore: Int,
    val isScore: Boolean,
    val isFullMarkAllowed: Boolean,
    val isSameOptionIndexAllowed: Boolean,
    val reasonSetting: EvaluationReasonSetting?,
    val questions: List<EvaluationQuestion>,
)

data class EvaluationTagItem(
    val name: String,
    val sort: Int,
    val restrictedNames: Set<String>,
)

data class EvaluationTagGroup(
    val name: String,
    val sort: Int,
    val positiveTags: List<EvaluationTagItem>,
    val negativeTags: List<EvaluationTagItem>,
)

data class EvaluationAnswerDraft(
    val selectedOptions: Map<Int, Int> = emptyMap(),
    val multiSelectedOptions: Map<Int, Set<Int>> = emptyMap(),
    val fillBlankTexts: Map<Int, Map<Int, String>> = emptyMap(),
    val scores: Map<Int, Int> = emptyMap(),
    val texts: Map<Int, String> = emptyMap(),
    val selectedPositiveTags: Set<String> = emptySet(),
    val selectedNegativeTags: Set<String> = emptySet(),
    val lowScoreReason: String = "",
    val updatedAtMillis: Long = 0L,
    val submittedAtMillis: Long? = null,
) {
    val isSubmitted: Boolean get() = submittedAtMillis != null

    val hasAnyInput: Boolean
        get() = selectedOptions.isNotEmpty() ||
            multiSelectedOptions.values.any { it.isNotEmpty() } ||
            fillBlankTexts.values.any { dict -> dict.values.any { it.isNotBlank() } } ||
            scores.isNotEmpty() ||
            texts.values.any { it.isNotBlank() }
}

data class EvaluationCourseBundle(
    val courseCode: String,
    val courseName: String,
    val teachers: List<EvaluationTeacherTarget>,
    val questionnaire: EvaluationQuestionnaire,
    val tagGroups: List<EvaluationTagGroup>,
    val draftsByDetailId: Map<Int, EvaluationAnswerDraft>,
)

data class EvaluationSubmitItem(
    val optionId: Int,
    val itemScore: Int? = null,
    val itemValue: String? = null,
)

data class EvaluationSubmitSubject(
    val subjectId: Int,
    val items: List<EvaluationSubmitItem>,
)

data class EvaluationSubmissionPayload(
    val detailId: Int,
    val questionnaireId: Int,
    val taskId: Int,
    val questionnaireType: String,
    val version: Int,
    val semester: String,
    val totalAnsweredSecond: Int,
    val isChange: Boolean,
    val evaluateReason: String?,
    val subjects: List<EvaluationSubmitSubject>,
)

enum class EvaluationCourseStatus {
    PENDING, DRAFT, SUBMITTED, IGNORED, EXPIRED;

    val badgeText: String
        get() = when (this) {
            PENDING -> "待评价"
            DRAFT -> "草稿"
            SUBMITTED -> "已评价"
            IGNORED -> "已忽略"
            EXPIRED -> "已结束"
        }
}

enum class EvaluationTaskStatus(val badgeText: String) {
    NOT_STARTED("未开始"),
    IN_PROGRESS("进行中"),
    COMPLETED("已完成"),
    EXPIRED("已结束");

    companion object {
        fun fromMycosStatus(status: Int): EvaluationTaskStatus = when (status) {
            0 -> NOT_STARTED
            1 -> IN_PROGRESS
            2 -> COMPLETED
            else -> EXPIRED
        }
    }
}
