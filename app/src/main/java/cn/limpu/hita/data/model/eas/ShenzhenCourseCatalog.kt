package cn.limpu.hita.data.model.eas

/** 选课候选浏览筛选条件（与官方网页「忽略冲突」「忽略零余量」「课程类别」控件一一对应）。 */
data class ShenzhenCourseQueryFilters(
    val ignoreConflicting: Boolean = false,
    val ignoreZeroCapacity: Boolean = false,
    val courseCategoryCode: String = "",
) {
    /** 透传给 addGouwuche 表单的 p_sfhlctkc / p_sfhllrlkc 开关值（官方真值为字符串 "1"/"0"）。 */
    fun submissionFlagOverrides(): Map<String, String> = mapOf(
        "p_sfhlctkc" to if (ignoreConflicting) "1" else "0",
        "p_sfhllrlkc" to if (ignoreZeroCapacity) "1" else "0",
    )

    val cacheKeyFragment: String
        get() = "${if (ignoreConflicting) 1 else 0}${if (ignoreZeroCapacity) 1 else 0}:$courseCategoryCode"
}

enum class ShenzhenCourseCatalogSource {
    AVAILABLE,
    SCHOOL
}

data class ShenzhenCourseCatalogItem(
    val id: String,
    val taskId: String = "",
    val selectionRequestId: String = "",
    val courseId: String = "",
    val taskNumber: String = "",
    val courseCode: String,
    val courseName: String,
    val teacher: String = "",
    val credits: String = "",
    val totalHours: String = "",
    val courseNature: String = "",
    val courseCategory: String = "",
    val offeringCollege: String = "",
    val campus: String = "",
    val schedule: String = "",
    val selectionRequirement: String = "",
    val teachingLanguage: String = "",
    val trainingLevel: String = "",
    val capacity: Int? = null,
    val selectedCount: Int? = null,
    val hasConflict: Boolean = false,
    val conflictDescription: String = "",
    val selectionPoolName: String = "",
    val classNumber: String = "",
    val meetings: List<ShenzhenCourseMeeting> = emptyList(),
    val source: ShenzhenCourseCatalogSource,
    val selectionAvailability: ShenzhenSelectionAvailability? = null,
) {
    val remainingSeats: Int?
        get() = if (capacity != null && selectedCount != null) capacity - selectedCount else null

    val isFollowable: Boolean
        get() = source == ShenzhenCourseCatalogSource.SCHOOL &&
            meetings.isNotEmpty() && meetings.all(ShenzhenCourseMeeting::isStructurallyComplete)
}

data class ShenzhenCourseMeeting(
    val weeks: List<Int>,
    val weekday: Int,
    val beginPeriod: Int,
    val endPeriod: Int,
    val teacher: String = "",
    val location: String = ""
) {
    fun isStructurallyComplete(): Boolean =
        weeks.isNotEmpty() && weekday in 1..7 && beginPeriod > 0 && endPeriod >= beginPeriod
}

/**
 * 教务选课开放窗口与开关状态。
 *
 * 真实教务行内「选课」按钮以服务端当前时间 `dqsj` 是否落在窗口 `[ksrq, jsrq]` 内判定禁用
 * （窗口字段在部分返回中镜像为 `ktxkkssj`/`ktxkjssj`）。`sfkt` 只表示池功能开关，未开放窗口内也可能为 "1"，
 * 因此窗口存在时优先看窗口，窗口缺失时才回退开关，窗口残缺时按「教务未确认开放」只浏览处理。
 */
data class ShenzhenSelectionAvailability(
    val allowsSelection: Boolean? = null,
    val isGloballyOpen: Boolean? = null,
    val isRepeatSelectionOpen: Boolean? = null,
    val startsAt: String? = null,
    val endsAt: String? = null,
    val serverExplanation: String? = null,
    val serverTime: String? = null,
    val isCrossGradeBypass: Boolean? = null,
) {
    val isOpenForSelection: Boolean?
        get() = isOpenAt(System.currentTimeMillis())

    /**
     * 在给定当前时间（epoch 毫秒）下判断能否提交选课；[serverTime]（服务端 `dqsj`）可解析时优先作为参考时间，避免设备时钟偏差。
     * 返回 `true` 表示明确开放，`false` 表示明确未开放或窗口无法确认，`null` 表示响应未携带任何开放线索。
     */
    fun isOpenAt(nowMillis: Long): Boolean? {
        val startText = startsAt?.trim().orEmpty()
        val endText = endsAt?.trim().orEmpty()
        val referenceTime = parseShanghaiWallTime(serverTime) ?: nowMillis
        if (isCrossGradeBypass == true) {
            // 官方对 p_sfgldjr == '1' 的特殊代选账号不套窗口时间禁用。
            if (startText.isNotEmpty() && endText.isNotEmpty() &&
                (parseShanghaiWallTime(startText) == null || parseShanghaiWallTime(endText) == null)
            ) return false
            return allowsSelection ?: true
        }
        when {
            startText.isEmpty() && endText.isEmpty() -> return allowsSelection ?: isGloballyOpen
            startText.isNotEmpty() && endText.isNotEmpty() -> {
                val startMs = parseShanghaiWallTime(startText)
                val endMs = parseShanghaiWallTime(endText)
                if (startMs == null || endMs == null) return false
                if (referenceTime < startMs || referenceTime > endMs) return false
                return allowsSelection ?: isGloballyOpen ?: true
            }
            else -> return false
        }
    }

    /** 自身非空字段优先，缺省字段回退到 [fallback]。 */
    fun mergedWithFallback(fallback: ShenzhenSelectionAvailability?): ShenzhenSelectionAvailability {
        if (fallback == null) return this
        return ShenzhenSelectionAvailability(
            allowsSelection = allowsSelection ?: fallback.allowsSelection,
            isGloballyOpen = isGloballyOpen ?: fallback.isGloballyOpen,
            isRepeatSelectionOpen = isRepeatSelectionOpen ?: fallback.isRepeatSelectionOpen,
            startsAt = startsAt ?: fallback.startsAt,
            endsAt = endsAt ?: fallback.endsAt,
            serverExplanation = serverExplanation ?: fallback.serverExplanation,
            serverTime = serverTime ?: fallback.serverTime,
            isCrossGradeBypass = isCrossGradeBypass ?: fallback.isCrossGradeBypass,
        )
    }
}

private val shanghaiZoneId: java.time.ZoneId = java.time.ZoneId.of("Asia/Shanghai")
private val wallTimeFormatters = listOf(
    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT),
    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT),
)

/** 解析教务 `yyyy-MM-dd HH:mm:ss` / `yyyy-MM-dd HH:mm` / ISO `T` 分隔时间字符串为 epoch 毫秒（固定按 Asia/Shanghai 解释）。 */
private fun parseShanghaiWallTime(raw: String?): Long? {
    if (raw.isNullOrBlank()) return null
    val normalized = raw.trim().replace('T', ' ').replace('/', '-').substringBefore('.').trim()
    for ((index, formatter) in wallTimeFormatters.withIndex()) {
        if (index == 0 && normalized.length < 19) continue
        val candidate = if (index == 0) normalized.take(19) else normalized.take(16)
        runCatching {
            java.time.LocalDateTime.parse(candidate, formatter)
                .atZone(shanghaiZoneId)
                .toInstant()
                .toEpochMilli()
        }.getOrNull()?.let { return it }
    }
    return null
}

data class ShenzhenCourseCatalogPage(
    val items: List<ShenzhenCourseCatalogItem>,
    val total: Int,
    val page: Int,
    val pageSize: Int,
    val selectionAvailability: ShenzhenSelectionAvailability? = null,
    val availablePools: List<ShenzhenSelectionPool> = emptyList(),
) {
    val hasNextPage: Boolean
        get() = items.isNotEmpty() && page * pageSize < total
}

data class ShenzhenSelectionPool(
    val code: String,
    val name: String
)

object ShenzhenSelectionPools {
    /** 与教务 `xkgzszList` 返回顺序和名称对齐的兜底列表；联网查询成功后会优先使用服务端动态池列表。 */
    val all = listOf(
        ShenzhenSelectionPool("bx-b-b", "必修"),
        ShenzhenSelectionPool("xx-b-b", "限选"),
        ShenzhenSelectionPool("ty-b-b", "体育"),
        ShenzhenSelectionPool("xzygt-b-b", "写作与沟通"),
        ShenzhenSelectionPool("xx2-b-b", "限选研究生课程"),
        ShenzhenSelectionPool("cxcytx-b-b", "创新创业通选课"),
        ShenzhenSelectionPool("shsj-b-b", "社会实践课"),
        ShenzhenSelectionPool("jsrw-b-b", "竞赛指导类课程"),
        ShenzhenSelectionPool("cxyx-b-b", "创新研修"),
        ShenzhenSelectionPool("cxsy-b-b", "创新实验"),
        ShenzhenSelectionPool("xmz-b-b", "项目制课程"),
        ShenzhenSelectionPool("cx-b-b", "重修"),
        ShenzhenSelectionPool("buxiu-bcyxfj-b-b", "补修"),
        ShenzhenSelectionPool("sx-b-b", "跨专业课程体系"),
        ShenzhenSelectionPool("tsk-b-b", "文理通识")
    )
}

enum class ShenzhenCourseAttachmentKind {
    COURSE_DESCRIPTION,
    CHINESE_SYLLABUS,
    ENGLISH_SYLLABUS
}

data class ShenzhenCourseAttachment(
    val name: String,
    val serverPath: String = "",
    val kind: ShenzhenCourseAttachmentKind,
    val courseId: String,
    val sizeBytes: Long? = null
)
