package cn.limpu.hita.data.model.eas

/** 深圳教务「课程类别」字典节点（码表 T_KCK_DM_KCLBB，code 即 dm 代码，parentCode 为接口返回的 fdm 父代码）。 */
data class ShenzhenCourseCategoryNode(
    val code: String,
    val name: String,
    val parentCode: String,
    val level: Int,
)

/**
 * 深圳教务官方「课程类别」启用分类完整字典（`queryDmb` 条件 `cxtj="sfky='1' and pylb='1'"` 下共 **37 项**：
 * 一级 19 项、二级 10 项、三级 8 项；已经用户对照教务网页确认完整无遗漏）。
 *
 * 父子关系严格以接口 `fdm` 字段为准（不能按 dm 代码前缀猜：如 `14 创新与实践类` 的 `fdm='04'` 属于文理通识二级；
 * `23 心理类` 的 `fdm='16'` 属于社会科学类三级）。全表 `fdm != '-1'` 子记录均挂在 `04 文理通识` 这棵子树下。
 * 选中任意层级节点均将该节点 `dm` 作为 `queryform.p_kclb` 传给教务 `queryKxrw`。
 */
object ShenzhenCourseCategoryCatalog {
    private data class RawNode(val code: String, val name: String, val parentCode: String)

    // 保持官方接口返回的首次出现顺序（前序树遍历顺序，父节点先于子节点）。
    private val rawOrdered: List<RawNode> = listOf(
        RawNode("01", "其他", "-1"),
        RawNode("02", "体育", "-1"),
        RawNode("03", "英语", "-1"),
        RawNode("04", "文理通识", "-1"),
        RawNode("0401", "艺术鉴赏与创作", "04"),
        RawNode("040101", "美育类", "0401"),
        RawNode("040102", "艺术鉴赏与创作其他", "0401"),
        RawNode("0402", "科学探索与创新", "04"),
        RawNode("0403", "社会与当代中国", "04"),
        RawNode("040301", "社会与当代中国其他", "0403"),
        RawNode("040303", "四史类课", "0403"),
        RawNode("0404", "世界文明与对话", "04"),
        RawNode("0405", "哲学与道德思考", "04"),
        RawNode("0406", "中国文史经典", "04"),
        RawNode("14", "创新与实践类", "04"),
        RawNode("15", "科学与技术类", "04"),
        RawNode("16", "社会科学类", "04"),
        RawNode("23", "心理类", "16"),
        RawNode("24", "社科其他", "16"),
        RawNode("26", "思政类选择性必修课程", "16"),
        RawNode("17", "人文与艺术类", "04"),
        RawNode("22", "人文艺术其他", "17"),
        RawNode("06", "创新研修", "-1"),
        RawNode("07", "创新实验", "-1"),
        RawNode("09", "MOOC", "-1"),
        RawNode("18", "培养方案内跨专业", "-1"),
        RawNode("19", "创新创业实践", "-1"),
        RawNode("20", "交叉课程", "-1"),
        RawNode("25", "竞赛指导类", "-1"),
        RawNode("27", "创新创业", "-1"),
        RawNode("28", "社会实践", "-1"),
        RawNode("29", "跨专业发展课程", "-1"),
        RawNode("30", "创业指导课", "-1"),
        RawNode("31", "创新创业通选课", "-1"),
        RawNode("32", "劳动教育类", "-1"),
        RawNode("33", "项目制课程", "-1"),
        RawNode("34", "国际暑期学校", "-1"),
    )

    private val rawByCode: Map<String, RawNode> = rawOrdered.associateBy { it.code }

    private fun computeLevel(parentCode: String): Int {
        if (parentCode == "-1" || parentCode !in rawByCode) return 1
        return computeLevel(rawByCode.getValue(parentCode).parentCode) + 1
    }

    val all: List<ShenzhenCourseCategoryNode> = rawOrdered.map { raw ->
        ShenzhenCourseCategoryNode(
            code = raw.code,
            name = raw.name,
            parentCode = raw.parentCode,
            level = computeLevel(raw.parentCode),
        )
    }

    private val byCode: Map<String, ShenzhenCourseCategoryNode> = all.associateBy { it.code }

    /**
     * 研究生（`pylb='2'`，`sfky='1'`）官方课程类别字典，共 **52 项、全部一级无子级**（码表 `T_KCK_DM_KCLBB` 实测返回）。
     * 本科登录用本科 `all`（37 项），研究生登录用研究生 `gradAll`（52 项），按登录身份区分。
     */
    private val gradNamesOrdered: List<Pair<String, String>> = listOf(
        "101" to "公共课", "102" to "基础理论课", "103" to "专业基础课", "104" to "专业课",
        "105" to "学术活动", "106" to "开题报告", "107" to "选修课", "108" to "学科学位课",
        "109" to "通识课", "110" to "数学课", "111" to "人文选修课", "112" to "学术交流",
        "113" to "中期检查", "114" to "专题课", "115" to "无", "116" to "应用基础课",
        "117" to "应用技术课", "119" to "必修环节", "120" to "思想政治理论课", "121" to "博士英语",
        "122" to "硕士生数学基础课或基础理论课", "123" to "硕士生学科基础课", "124" to "硕士生学科专业课",
        "125" to "博士生学科学位课", "126" to "硕士生选修课", "127" to "博士生选修课", "128" to "实践教学",
        "129" to "公共学位课", "130" to "专业选修课", "131" to "学术与职业素养", "132" to "人文选修课",
        "134" to "创新实践课", "138" to "学科基础课", "139" to "学科专业课", "140" to "应用专业课",
        "141" to "应用能力课", "142" to "学科选修课", "143" to "经典文献阅读及学术交流", "145" to "专业实践",
        "146" to "学科核心课", "147" to "学科及跨学科专业课", "148" to "硕士生基础理论课", "149" to "学科前沿专题课",
        "150" to "社会实践活动", "151" to "公共课程", "152" to "核心课程", "153" to "专业方向必修课程",
        "154" to "专业方向选修课程", "155" to "素质提升课", "160" to "社会实践", "170" to "管理类课", "180" to "数理类",
    )

    val gradAll: List<ShenzhenCourseCategoryNode> = gradNamesOrdered.map { (code, name) ->
        ShenzhenCourseCategoryNode(code = code, name = name, parentCode = "-1", level = 1)
    }

    private val gradByCode: Map<String, ShenzhenCourseCategoryNode> = gradAll.associateBy { it.code }

    fun isGraduateStudentType(studentType: String): Boolean = studentType == "2"

    /** 按登录培养类别（"1" 本科 / "2" 研究生）返回对应类别全集。 */
    fun allForStudentType(studentType: String): List<ShenzhenCourseCategoryNode> =
        if (isGraduateStudentType(studentType)) gradAll else all

    fun defaultExpandedFor(studentType: String): Set<String> =
        if (isGraduateStudentType(studentType)) emptySet() else defaultExpandedCodes

    fun isValidCodeForStudentType(code: String, studentType: String): Boolean =
        code.isBlank() || nodeForStudentType(code, studentType) != null

    fun nodeForStudentType(code: String, studentType: String): ShenzhenCourseCategoryNode? =
        if (isGraduateStudentType(studentType)) gradByCode[code.trim()] else byCode[code.trim()]

    fun displayNameForStudentType(code: String, studentType: String): String =
        if (code.isBlank()) "全部类别" else nodeForStudentType(code, studentType)?.name ?: code

    fun visibleNodesForStudentType(
        studentType: String,
        expandedCodes: Set<String>,
        query: String = "",
    ): List<ShenzhenCourseCategoryNode> {
        if (isGraduateStudentType(studentType)) {
            val trimmed = query.trim()
            return if (trimmed.isEmpty()) gradAll else gradAll.filter { it.name.contains(trimmed, ignoreCase = true) }
        }
        return visibleNodes(expandedCodes, query)
    }

    val roots: List<ShenzhenCourseCategoryNode> = all.filter { it.level == 1 }

    fun nodeByCode(code: String): ShenzhenCourseCategoryNode? = byCode[code.trim()]

    fun childrenOf(parentCode: String): List<ShenzhenCourseCategoryNode> =
        all.filter { it.parentCode == parentCode.trim() }

    fun hasChildren(code: String): Boolean = childrenOf(code).isNotEmpty()

    /** 完整面包屑路径，如「文理通识 › 社会科学类 › 心理类」，用于完整归属展示。 */
    fun breadcrumb(code: String): String {
        val node = nodeByCode(code) ?: return ""
        val parts = ArrayList<String>(3)
        var current: ShenzhenCourseCategoryNode? = node
        while (current != null) {
            parts.add(current.name)
            current = current.parentCode.takeIf { it != "-1" }?.let { byCode[it] }
        }
        return parts.asReversed().joinToString(" › ")
    }

    fun displayName(code: String): String =
        if (code.isBlank()) "全部类别" else nodeByCode(code)?.name ?: code

    /**
     * 平铺可见列表（支持折叠展开；搜索关键词非空时忽略折叠返回全部匹配节点）。
     * 父链上所有祖先都在 `expandedCodes` 中才显示，避免折叠一级后孙节点残留。
     */
    fun visibleNodes(expandedCodes: Set<String>, query: String = ""): List<ShenzhenCourseCategoryNode> {
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            return all.filter { it.name.contains(trimmed, ignoreCase = true) || breadcrumb(it.code).contains(trimmed, ignoreCase = true) }
        }
        val out = ArrayList<ShenzhenCourseCategoryNode>(all.size)
        for (node in all) {
            if (node.level == 1) {
                out.add(node)
            } else {
                var parent = byCode[node.parentCode]
                var ancestorsExpanded = parent != null
                while (parent != null) {
                    if (parent.code !in expandedCodes) {
                        ancestorsExpanded = false
                        break
                    }
                    parent = byCode[parent.parentCode]
                }
                if (ancestorsExpanded) out.add(node)
            }
        }
        return out
    }

    /** 默认展开所有含子分类的一级与二级节点，让 10 个二级与 8 个三级开箱全部可见。 */
    val defaultExpandedCodes: Set<String> = all
        .filter { hasChildren(it.code) }
        .map { it.code }
        .toSet()
}
