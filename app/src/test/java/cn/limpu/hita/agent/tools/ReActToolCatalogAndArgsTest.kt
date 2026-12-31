package cn.limpu.hita.agent.tools

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ReActToolCatalogAndArgsTest {

    @Test
    fun `default registry registers exactly the 21 catalog specs with unique non-empty metadata`() {
        val registry = ReActToolRegistry.createDefault()
        val names = registry.names()
        assertEquals(21, names.size)
        assertEquals("registry must not register duplicate names", names.size, names.toSet().size)

        val catalogNames = ReActToolCatalog.defaultSpecs.map { it.name }
        assertEquals(catalogNames.toSet(), names.toSet())
        assertEquals(catalogNames.size, catalogNames.toSet().size)

        val specs = registry.descriptors()
        assertEquals(names.toSet(), specs.map { it.name }.toSet())
        specs.forEach { spec ->
            assertTrue("displayName blank for ${spec.name}", spec.displayName.isNotBlank())
            assertTrue("description too thin for ${spec.name}", spec.description.length >= 30)
            assertTrue("signature blank for ${spec.name}", spec.signature.isNotBlank())
            assertNotNull("inputExample must be valid JSON for ${spec.name}: ${spec.inputExample}", ReActToolArgs.parseObject(spec.inputExample))
            assertTrue("domain blank for ${spec.name}", spec.domain.isNotBlank())
            assertEquals(spec.name, ReActToolRegistry.normalizeName(spec.signature.substringBefore("(")))
        }
    }

    @Test
    fun `write tools remain only the two existing confirmation-gated outcome tools and new tools are read-only`() {
        val registry = ReActToolRegistry.createDefault()
        val writeSpecs = registry.descriptors().filter { it.isWrite }.map { it.name }.toSet()
        assertEquals(setOf("add_activity", "submit_review"), writeSpecs)
        assertTrue(registry.declaresOutcome("add_activity"))
        assertTrue(registry.declaresOutcome("submit_review"))

        val newTools = listOf(
            "get_app_context", "list_timetables_and_groups", "query_scores", "query_exams",
            "query_friend_timetables", "search_campus_contacts", "query_app_guide",
        )
        newTools.forEach { name ->
            assertNotNull(registry.get(name))
            assertFalse(ReActToolCatalog.byName[name]!!.isWrite)
            assertFalse(registry.declaresOutcome(name))
        }
    }

    @Test
    fun `prompt section lists every spec once with explicit login and confirmation tags`() {
        val section = ReActToolCatalog.buildPromptSection(ReActToolCatalog.defaultSpecs)
        val lines = section.lines().filter { Regex("""^\d+\.\s+""").containsMatchIn(it) }
        assertEquals(21, lines.size)
        lines.forEachIndexed { idx, line ->
            assertTrue(line.startsWith("${idx + 1}. "))
        }
        assertTrue(section.contains("【需登录】"))
        assertTrue(section.contains("【写操作·需确认】"))
    }

    @Test
    fun `JSON argument parser handles code fences quotes newlines and rejects malformed JSON braces`() {
        val raw = """
            参数如下：
            ```json
            {"query":"含\"引号\"与\n换行的内容","week":"12","online":"false","nil":null}
            ```
        """.trimIndent()
        val obj = ReActToolArgs.parseObject(raw)
        assertNotNull(obj)
        assertEquals("含\"引号\"与\n换行的内容", ReActToolArgs.optString(obj, "query"))
        assertEquals(12, ReActToolArgs.optInt(obj, "week"))
        assertEquals(false, ReActToolArgs.optBoolean(obj, "online"))
        assertEquals("", ReActToolArgs.optString(obj, "nil"))
        assertEquals(null, ReActToolArgs.optInt(obj, "nil"))

        // 含引号的 query 在旧的 [^"]+ 正则下会被截断
        val quoted = """{"query":"他说\"你好\"之后怎么办"}"""
        assertEquals("他说\"你好\"之后怎么办", ReActToolArgs.stringParam(quoted, listOf("query")))

        // 旧 WebSearchTool 只认 param，导致把 {"query":...} 整串发给搜索；新解析优先 query
        assertEquals("OpenAI 最新模型", ReActToolArgs.stringParam("{\"query\":\"OpenAI 最新模型\"}", listOf("query", "keyword", "param")))

        // 损坏 JSON 绝不退化成把 { 残片当关键词
        assertEquals("", ReActToolArgs.stringParam("{broken query", listOf("query")))
        assertEquals("纯文本教师名", ReActToolArgs.stringParam("纯文本教师名", listOf("name")))
    }

    @Test
    fun `get_timetable argument resolution honors explicit date_offset and date over user message words`() {
        // 固定一个本地零点便于验证：以当前日期零点为基础
        val now = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 30)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val explicit = TimetableQueryArgs.resolve("{\"date_offset\":5}", userMessage = "今天有什么课", nowMs = now)
        val expectedOffset5 = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_MONTH, 5)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertEquals(expectedOffset5, explicit.fromMs)

        val explicitDate = TimetableQueryArgs.resolve("{\"date\":\"2026-06-15\",\"days\":3}", userMessage = "昨天", nowMs = now)
        val expectedDate = expectedDateMs("2026-06-15")
        assertEquals(expectedDate, explicitDate.fromMs)
        assertEquals(3, explicitDate.days)
        val calEnd = Calendar.getInstance().apply { timeInMillis = expectedDate; add(Calendar.DAY_OF_MONTH, 3) }
        assertEquals(calEnd.timeInMillis, explicitDate.toMs)

        // 自然语言回退仍可用（模型未传参数时）
        val fallbackTomorrow = TimetableQueryArgs.resolve("", userMessage = "明天有什么课", nowMs = now)
        val expectedTomorrow = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertEquals(expectedTomorrow, fallbackTomorrow.fromMs)
    }

    private fun expectedDateMs(date: String): Long =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).apply { isLenient = false }
            .parse(date)!!.let { parsed ->
                Calendar.getInstance().apply {
                    timeInMillis = parsed.time
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }

    @Test
    fun `central authorization blocks every requiresLogin tool and cross campus contacts probes`() {
        for (spec in ReActToolCatalog.defaultSpecs) {
            val denial = AgentToolAccess.authorize(spec.name, false, cn.limpu.hita.data.model.eas.EASToken.Campus.SHENZHEN, "{}")
            if (spec.requiresLogin) {
                assertNotNull("expected central login gate for ${spec.name}", denial)
                val json = JSONObject(denial)
                assertEquals("login_required", json.getString("error"))
                assertFalse(json.getBoolean("ok"))
            } else {
                assertNull("public tool ${spec.name} must not be centrally blocked when logged out", denial)
            }
        }

        // 跨校区请求：即使登录深圳，传 campus=weihai/benbu/mars 都拦截
        for (target in listOf("weihai", "benbu", "harbin", "mars")) {
            val d = AgentToolAccess.authorize(
                "search_campus_contacts",
                true,
                cn.limpu.hita.data.model.eas.EASToken.Campus.SHENZHEN,
                "{\"query\":\"校医院\",\"campus\":\"$target\"}",
            )
            assertEquals("campus_mismatch", JSONObject(d!!).getString("error"))
        }
        assertNull(
            AgentToolAccess.authorize(
                "search_campus_contacts",
                true,
                cn.limpu.hita.data.model.eas.EASToken.Campus.BENBU,
                "{\"query\":\"校医院\",\"campus\":\"harbin\"}",
            ),
        )

        // 成绩/考试拒绝外部 owner_key / 学号覆盖参数
        for (tool in listOf("query_scores", "query_exams")) {
            val d = AgentToolAccess.authorize(
                tool,
                true,
                cn.limpu.hita.data.model.eas.EASToken.Campus.SHENZHEN,
                "{\"owner_key\":\"BENBU:someone-else\"}",
            )
            assertEquals("forbidden_scope_param", JSONObject(d!!).getString("error"))
        }
    }
}
