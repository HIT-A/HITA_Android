package cn.limpu.hita.data.model.eas

/** 深圳教务「课程类别」字典节点（码表 T_KCK_DM_KCLBB，code 即 dm 代码，父级按编码前缀层级关联）。 */
data class ShenzhenCourseCategoryNode(
    val code: String,
    val name: String,
    val parentCode: String,
    val level: Int,
)

/**
 * 深圳教务官方「课程类别」完整多级字典（共 37 项：一级 27、二级 6、三级 4）。
 * 与官方选课页 `inco-i-dmb` 字典组件（bm=T_KCK_DM_KCLBB）dataList 顺序一致；
 * 选中任意层级节点均将节点 `code`（dm）作为 `queryform.p_kclb` 传给教务 `queryKxrw`。
 */
object ShenzhenCourseCategoryCatalog {
    private val rawOrdered: List<Triple<String, String, String>> = listOf(
        Triple("01", "其他", "-1"),
        Triple("02", "体育", "-1"),
        Triple("03", "英语", "-1"),
        Triple("04", "文理通识", "-1"),
        Triple("0401", "艺术鉴赏与创作", "04"),
        Triple("040101", "美育类", "0401"),
        Triple("040102", "艺术鉴赏与创作其他", "0401"),
        Triple("0402", "科学探索与创新", "04"),
        Triple("0403", "社会与当代中国", "04"),
        Triple("040301", "社会与当代中国其他", "0403"),
        Triple("040303", "四史类课", "0403"),
        Triple("0404", "世界文明与对话", "04"),
        Triple("0405", "哲学与道德思考", "04"),
        Triple("0406", "中国文史经典", "04"),
        Triple("14", "创新与实践类", "-1"),
        Triple("15", "科学与技术类", "-1"),
        Triple("16", "社会科学类", "-1"),
        Triple("23", "心理类", "-1"),
        Triple("24", "社科其他", "-1"),
        Triple("26", "思政类选择性必修课程", "-1"),
        Triple("17", "人文与艺术类", "-1"),
        Triple("22", "人文艺术其他", "-1"),
        Triple("06", "创新研修", "-1"),
        Triple("07", "创新实验", "-1"),
        Triple("09", "MOOC", "-1"),
        Triple("18", "培养方案内跨专业", "-1"),
        Triple("19", "创新创业实践", "-1"),
        Triple("20", "交叉课程", "-1"),
        Triple("25", "竞赛指导类", "-1"),
        Triple("27", "创新创业", "-1"),
        Triple("28", "社会实践", "-1"),
        Triple("29", "跨专业发展课程", "-1"),
        Triple("30", "创业指导课", "-1"),
        Triple("31", "创新创业通选课", "-1"),
        Triple("32", "劳动教育类", "-1"),
        Triple("33", "项目制课程", "-1"),
        Triple("34", "国际暑期学校", "-1"),
    )

    private fun levelOf(code: String): Int = when {
        code.length >= 6 -> 3
        code.length >= 4 -> 2
        else -> 1
    }

    val all: List<ShenzhenCourseCategoryNode> = rawOrdered.map { (code, name, parent) ->
        ShenzhenCourseCategoryNode(code = code, name = name, parentCode = parent, level = levelOf(code))
    }

    private val byCode: Map<String, ShenzhenCourseCategoryNode> = all.associateBy { it.code }

    val roots: List<ShenzhenCourseCategoryNode> = all.filter { it.level == 1 }

    fun nodeByCode(code: String): ShenzhenCourseCategoryNode? = byCode[code.trim()]

    fun childrenOf(parentCode: String): List<ShenzhenCourseCategoryNode> =
        all.filter { it.parentCode == parentCode.trim() }

    fun hasChildren(code: String): Boolean = childrenOf(code).isNotEmpty()

    /** 完整面包屑路径，如「文理通识 › 艺术鉴赏与创作 › 美育类」，用于类别选择入口展示完整归属。 */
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
        if (code.isBlank()) "不限类别" else nodeByCode(code)?.name ?: code

    /**
     * 平铺可见列表（支持折叠展开，纯函数便于单测与 LazyColumn key 复用）。
     * 父节点未出现在 `expandedCodes` 中的子节点不返回；搜索关键词非空时忽略折叠返回全部名称匹配的节点。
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
                // 必须沿祖先链检查所有上级均处于展开状态，避免折叠一级后孙节点因二级仍在 expandedCodes 中而残留显示。
                var parent = byCode[node.parentCode]
                var ancestorsExpanded = parent != null
                while (parent != null) {
                    if (parent.code !in expandedCodes) {
                        ancestorsExpanded = false
                        break
                    }
                    parent = byCode[parent.parentCode]
                }
                if (ancestorsExpanded) {
                    out.add(node)
                }
            }
        }
        return out
    }

    /** 默认展开「文理通识」及其含三级子分类的二级节点，让二、三级分类开箱可见。 */
    val defaultExpandedCodes: Set<String> = setOf("04", "0401", "0403")
}
