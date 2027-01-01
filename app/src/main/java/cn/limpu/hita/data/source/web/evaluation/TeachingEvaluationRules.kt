package cn.limpu.hita.data.source.web.evaluation

import cn.limpu.hita.data.model.evaluation.EvaluationAnswerDraft
import cn.limpu.hita.data.model.evaluation.EvaluationCourseStatus
import cn.limpu.hita.data.model.evaluation.EvaluationQuestion
import cn.limpu.hita.data.model.evaluation.EvaluationQuestionKind
import cn.limpu.hita.data.model.evaluation.EvaluationQuestionnaire
import cn.limpu.hita.data.model.evaluation.EvaluationSubmissionPayload
import cn.limpu.hita.data.model.evaluation.EvaluationSubmitItem
import cn.limpu.hita.data.model.evaluation.EvaluationSubmitSubject
import cn.limpu.hita.data.model.evaluation.EvaluationTagGroup
import cn.limpu.hita.data.model.evaluation.EvaluationTagMode
import cn.limpu.hita.data.model.evaluation.EvaluationTask
import kotlin.math.roundToInt

/** 评教问卷显示逻辑、计分、必填/提交校验、标签互斥与提交参数组装（纯函数，与 iOS 规则对齐）。 */
internal object TeachingEvaluationRules {

    fun usesPublicQuestionnaireEndpoints(typeCode: String): Boolean =
        typeCode in setOf("Student", "Lesson", "StudentReporter", "Other")

    fun visibleQuestions(questionnaire: EvaluationQuestionnaire, draft: EvaluationAnswerDraft): List<EvaluationQuestion> {
        val controlledTargets = HashSet<Int>()
        val revealedTargets = HashSet<Int>()
        for (q in questionnaire.questions) {
            val kind = q.kind as? EvaluationQuestionKind.SingleChoice ?: continue
            for (rule in kind.logics) {
                controlledTargets.add(rule.targetQuestionId)
                if (draft.selectedOptions[q.id] == rule.sourceOptionId) {
                    revealedTargets.add(rule.targetQuestionId)
                }
            }
        }
        val hidden = controlledTargets - revealedTargets
        return questionnaire.questions.filter { it.id !in hidden }.sortedBy { it.sortNumber }
    }

    fun totalScore(questionnaire: EvaluationQuestionnaire, draft: EvaluationAnswerDraft): Int =
        visibleQuestions(questionnaire, draft).sumOf { q ->
            if (!q.isScored) 0 else when (val kind = q.kind) {
                is EvaluationQuestionKind.ScoreInput -> draft.scores[q.id] ?: 0
                is EvaluationQuestionKind.SingleChoice -> {
                    val selected = draft.selectedOptions[q.id]
                    (kind.options.firstOrNull { it.id == selected }?.bandScore ?: 0.0).roundToInt()
                }
                is EvaluationQuestionKind.MultiChoice -> {
                    val selected = draft.multiSelectedOptions[q.id].orEmpty()
                    kind.options.filter { it.id in selected }.sumOf { it.bandScore }.roundToInt()
                }
                else -> 0
            }
        }

    fun missingRequiredQuestionIds(
        questionnaire: EvaluationQuestionnaire,
        draft: EvaluationAnswerDraft,
    ): List<Int> = buildList {
        for (q in visibleQuestions(questionnaire, draft)) {
            if (!q.isRequired) continue
            val missing = when (val kind = q.kind) {
                is EvaluationQuestionKind.SingleChoice -> draft.selectedOptions[q.id] == null
                is EvaluationQuestionKind.MultiChoice ->
                    draft.multiSelectedOptions[q.id].orEmpty().size < maxOf(1, kind.minSelections)
                is EvaluationQuestionKind.FillBlank -> {
                    val blanks = draft.fillBlankTexts[q.id].orEmpty()
                    !kind.options.all { (blanks[it.id] ?: "").trim().isNotEmpty() }
                }
                is EvaluationQuestionKind.ScoreInput -> draft.scores[q.id] == null
                is EvaluationQuestionKind.TextInput ->
                    (draft.texts[q.id] ?: "").trim().length < maxOf(1, kind.minTextLength)
                EvaluationQuestionKind.StaticInfo -> false
            }
            if (missing) add(q.id)
        }
    }

    /** @return Pair(已完成必答数, 总必答数) */
    fun requiredProgress(questionnaire: EvaluationQuestionnaire, draft: EvaluationAnswerDraft): Pair<Int, Int> {
        val required = visibleQuestions(questionnaire, draft).count { it.isRequired }
        val missing = missingRequiredQuestionIds(questionnaire, draft).size
        return (required - missing) to required
    }

    /** 多选切换：互斥项清空其他，非互斥项移除互斥项并受 maxSelections 限制。 */
    fun toggleMultiOption(
        kind: EvaluationQuestionKind.MultiChoice,
        optionId: Int,
        current: Set<Int>,
    ): Pair<Set<Int>, String?> {
        val updated = LinkedHashSet(current)
        if (optionId in updated) {
            updated.remove(optionId)
            return updated to null
        }
        val option = kind.options.firstOrNull { it.id == optionId } ?: return updated to null
        if (option.isExclusive) {
            return setOf(option.id) to null
        }
        val exclusiveIds = kind.options.filter { it.isExclusive }.map { it.id }.toSet()
        updated.removeAll(exclusiveIds)
        if (kind.maxSelections > 0 && updated.size >= kind.maxSelections) {
            return current to "本题最多选择 ${kind.maxSelections} 项。"
        }
        updated.add(optionId)
        return updated to null
    }

    fun tagConflictMessage(
        tagName: String,
        mode: EvaluationTagMode,
        draft: EvaluationAnswerDraft,
        tagGroups: List<EvaluationTagGroup>,
    ): String? {
        return when (mode) {
        EvaluationTagMode.NEGATIVE -> {
            for (group in tagGroups) {
                for (pos in group.positiveTags) {
                    if (pos.name in draft.selectedPositiveTags && tagName in pos.restrictedNames) {
                        return "与已选优点标签「${pos.name}」互斥"
                    }
                }
            }
            null
        }
        EvaluationTagMode.POSITIVE -> {
            val posItem = tagGroups.asSequence().flatMap { it.positiveTags }.firstOrNull { it.name == tagName }
                ?: return null
            for (negName in draft.selectedNegativeTags) {
                if (negName in posItem.restrictedNames) {
                    return "与已选建议标签「${negName}」互斥"
                }
            }
            null
        }
            EvaluationTagMode.NONE -> null
        }
    }

    /** 切换快捷标签并同步增删题干文本（与 iOS `toggleTag` 一致），互斥时不修改并返回原因。 */
    fun toggleTagInDraft(
        draft: EvaluationAnswerDraft,
        questionId: Int,
        tagName: String,
        mode: EvaluationTagMode,
        tagGroups: List<EvaluationTagGroup>,
    ): Pair<EvaluationAnswerDraft, String?> {
        tagConflictMessage(tagName, mode, draft, tagGroups)?.let { return draft to it }

        val currentText = draft.texts[questionId] ?: ""
        return when (mode) {
            EvaluationTagMode.POSITIVE -> {
                val selected = tagName in draft.selectedPositiveTags
                val newSelected = if (selected) draft.selectedPositiveTags - tagName else draft.selectedPositiveTags + tagName
                val newText = mergeTagText(currentText, tagName, adding = !selected)
                draft.copy(
                    texts = draft.texts + (questionId to newText),
                    selectedPositiveTags = newSelected,
                    updatedAtMillis = System.currentTimeMillis(),
                ) to null
            }
            EvaluationTagMode.NEGATIVE -> {
                val selected = tagName in draft.selectedNegativeTags
                val newSelected = if (selected) draft.selectedNegativeTags - tagName else draft.selectedNegativeTags + tagName
                val newText = mergeTagText(currentText, tagName, adding = !selected)
                draft.copy(
                    texts = draft.texts + (questionId to newText),
                    selectedNegativeTags = newSelected,
                    updatedAtMillis = System.currentTimeMillis(),
                ) to null
            }
            EvaluationTagMode.NONE -> draft to null
        }
    }

    private fun mergeTagText(currentText: String, tagName: String, adding: Boolean): String {
        if (adding) {
            if (currentText.contains(tagName)) return currentText
            val trimmed = currentText.trim()
            return if (trimmed.isEmpty()) tagName else "$trimmed，$tagName"
        }
        return currentText.replace("，$tagName", "")
            .replace("$tagName，", "")
            .replace(tagName, "")
            .trim()
    }

    sealed interface ValidationResult {
        data class Invalid(val firstQuestionId: Int, val message: String) : ValidationResult
        data class NeedsReason(
            val totalScore: Int,
            val minRequiredChars: Int,
            val thresholdSummary: String,
        ) : ValidationResult
        data class Ready(val totalScore: Int) : ValidationResult
    }

    fun reasonThresholdSummary(questionnaire: EvaluationQuestionnaire): String {
        val rs = questionnaire.reasonSetting
        val bound = (rs?.minScore ?: 70.0).toInt()
        return if (rs == null || rs.minInclude) "$bound 分及以下" else "低于 $bound 分"
    }

    fun requiresReason(questionnaire: EvaluationQuestionnaire, score: Int): Boolean {
        val rs = questionnaire.reasonSetting ?: return false
        val low = if (rs.minScore > 0) {
            if (rs.minInclude) score <= rs.minScore else score < rs.minScore
        } else false
        val high = if (rs.maxScore > 0) {
            if (rs.maxInclude) score >= rs.maxScore else score > rs.maxScore
        } else false
        return low || high
    }

    fun validateForSubmit(questionnaire: EvaluationQuestionnaire, draft: EvaluationAnswerDraft): ValidationResult {
        val missing = missingRequiredQuestionIds(questionnaire, draft)
        if (missing.isNotEmpty()) {
            return ValidationResult.Invalid(
                missing.first(),
                "还有 ${missing.size} 道必答题未完成，已定位到首道待填题目。",
            )
        }

        if (!questionnaire.isSameOptionIndexAllowed) {
            val singleQuestions = visibleQuestions(questionnaire, draft).filter {
                it.kind is EvaluationQuestionKind.SingleChoice
            }
            if (singleQuestions.size >= 2) {
                val indices = singleQuestions.mapNotNull { q ->
                    val kind = q.kind as EvaluationQuestionKind.SingleChoice
                    val selected = draft.selectedOptions[q.id]
                    kind.options.indexOfFirst { it.id == selected }.takeIf { it >= 0 }
                }
                if (indices.size == singleQuestions.size && indices.toSet().size <= 1) {
                    return ValidationResult.Invalid(
                        singleQuestions.first().id,
                        "您全部选择的相同选项，请认真作答。",
                    )
                }
            }
        }

        val score = totalScore(questionnaire, draft)
        if (questionnaire.isScore && !questionnaire.isFullMarkAllowed && score >= questionnaire.maxScore) {
            val firstScoreId = questionnaire.questions.firstOrNull { it.isScored }?.id ?: 0
            return ValidationResult.Invalid(firstScoreId, "不允许提交满分评价，请认真作答！")
        }
        if (questionnaire.isScore && requiresReason(questionnaire, score)) {
            val rs = questionnaire.reasonSetting
            val minChars = if (rs?.isSetTxtNum == true) rs.maxTxtNum else 1
            return ValidationResult.NeedsReason(score, maxOf(1, minChars), reasonThresholdSummary(questionnaire))
        }
        return ValidationResult.Ready(score)
    }

    fun buildSubmissionPayload(
        draft: EvaluationAnswerDraft,
        detailId: Int,
        task: EvaluationTask,
        questionnaire: EvaluationQuestionnaire,
        elapsedSeconds: Int,
        isChange: Boolean,
    ): EvaluationSubmissionPayload {
        val subjects = ArrayList<EvaluationSubmitSubject>()
        for (q in visibleQuestions(questionnaire, draft)) {
            when (val kind = q.kind) {
                is EvaluationQuestionKind.SingleChoice -> {
                    draft.selectedOptions[q.id]?.let { optionId ->
                        subjects.add(EvaluationSubmitSubject(q.id, listOf(EvaluationSubmitItem(optionId = optionId))))
                    }
                }
                is EvaluationQuestionKind.MultiChoice -> {
                    val ids = draft.multiSelectedOptions[q.id].orEmpty().sorted()
                    if (ids.isNotEmpty()) {
                        subjects.add(EvaluationSubmitSubject(q.id, ids.map { EvaluationSubmitItem(optionId = it) }))
                    }
                }
                is EvaluationQuestionKind.FillBlank -> {
                    val blanks = draft.fillBlankTexts[q.id].orEmpty()
                    if (blanks.isNotEmpty()) {
                        val items = blanks.keys.sorted().mapNotNull { key ->
                            val text = blanks[key] ?: return@mapNotNull null
                            EvaluationSubmitItem(optionId = key, itemValue = text)
                        }
                        if (items.isNotEmpty()) subjects.add(EvaluationSubmitSubject(q.id, items))
                    }
                }
                is EvaluationQuestionKind.ScoreInput -> {
                    draft.scores[q.id]?.let { score ->
                        subjects.add(
                            EvaluationSubmitSubject(
                                q.id,
                                listOf(EvaluationSubmitItem(optionId = kind.defaultOptionId, itemScore = score)),
                            ),
                        )
                    }
                }
                is EvaluationQuestionKind.TextInput -> {
                    val trimmed = (draft.texts[q.id] ?: "").trim()
                    if (trimmed.isNotEmpty()) {
                        subjects.add(
                            EvaluationSubmitSubject(
                                q.id,
                                listOf(EvaluationSubmitItem(optionId = kind.defaultOptionId, itemValue = trimmed)),
                            ),
                        )
                    }
                }
                EvaluationQuestionKind.StaticInfo -> Unit
            }
        }

        return EvaluationSubmissionPayload(
            detailId = detailId,
            questionnaireId = questionnaire.id,
            taskId = task.id,
            questionnaireType = questionnaire.typeCode.ifEmpty { task.evaCode },
            version = questionnaire.version,
            semester = task.semester,
            totalAnsweredSecond = maxOf(1, elapsedSeconds),
            isChange = isChange,
            evaluateReason = draft.lowScoreReason.trim().ifEmpty { null },
            subjects = subjects,
        )
    }

    fun targetStatus(
        detailId: Int,
        remoteAnswerStatus: Int,
        isExpired: Boolean,
        ignoredDetailIds: Set<Int>,
        draft: EvaluationAnswerDraft?,
    ): EvaluationCourseStatus {
        // 已完成/已忽略是既成事实，即使任务已结束也不能回退成「已结束」掩盖已评结果。
        if (detailId in ignoredDetailIds || remoteAnswerStatus == 3) return EvaluationCourseStatus.IGNORED
        if (draft?.isSubmitted == true || remoteAnswerStatus == 2) return EvaluationCourseStatus.SUBMITTED
        if (isExpired) return EvaluationCourseStatus.EXPIRED
        if (draft != null && draft.hasAnyInput) return EvaluationCourseStatus.DRAFT
        return EvaluationCourseStatus.PENDING
    }

    fun aggregateCourseStatus(
        teacherStatuses: List<EvaluationCourseStatus>,
        fallbackRemoteStatus: Int,
        isExpired: Boolean,
    ): EvaluationCourseStatus {
        if (teacherStatuses.isNotEmpty()) {
            if (teacherStatuses.all { it == EvaluationCourseStatus.SUBMITTED || it == EvaluationCourseStatus.IGNORED }) {
                return if (EvaluationCourseStatus.SUBMITTED in teacherStatuses) {
                    EvaluationCourseStatus.SUBMITTED
                } else EvaluationCourseStatus.IGNORED
            }
            if (teacherStatuses.all { it == EvaluationCourseStatus.IGNORED || it == EvaluationCourseStatus.EXPIRED } &&
                EvaluationCourseStatus.IGNORED in teacherStatuses
            ) {
                return EvaluationCourseStatus.IGNORED
            }
            if (isExpired) return EvaluationCourseStatus.EXPIRED
            if (EvaluationCourseStatus.DRAFT in teacherStatuses || EvaluationCourseStatus.SUBMITTED in teacherStatuses) {
                return EvaluationCourseStatus.DRAFT
            }
            return EvaluationCourseStatus.PENDING
        }
        when (fallbackRemoteStatus) {
            2 -> return EvaluationCourseStatus.SUBMITTED
            3 -> return EvaluationCourseStatus.IGNORED
        }
        if (isExpired) return EvaluationCourseStatus.EXPIRED
        return EvaluationCourseStatus.PENDING
    }

    fun categoryLabel(questionnaireName: String): String = when {
        "实验" in questionnaireName || "实践" in questionnaireName -> "实验实践"
        "慕课" in questionnaireName || "mooc" in questionnaireName.lowercase() -> "慕课MOOC"
        "通识" in questionnaireName -> "文理通识"
        "体育" in questionnaireName -> "体育课"
        else -> "理论课"
    }
}
