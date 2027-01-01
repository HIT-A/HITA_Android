package cn.limpu.hita.data.contacts

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CampusContactsSearchTest {

    private val indexCache = HashMap<ContactsCampus, ContactsSearchIndex>()
    private val dirCache = HashMap<ContactsCampus, CampusContactsDirectory>()

    private fun directory(campus: ContactsCampus): CampusContactsDirectory =
        dirCache.getOrPut(campus) {
            val relative = "src/main/assets/${campus.assetPath}"
            val file = sequenceOf(File(relative), File("app/$relative"), File("../app/$relative"))
                .firstOrNull { it.isFile } ?: error("missing asset $relative")
            CampusContactsParser.parse(file.readText(Charsets.UTF_8), campus)
        }

    private fun search(
        campus: ContactsCampus,
        query: String? = null,
        category: ContactCategory? = null,
        limit: Int? = null,
    ): ContactsSearchResult {
        val dir = directory(campus)
        val index = indexCache.getOrPut(campus) { ContactsSearchIndex.build(dir) }
        return CampusContactsSearch.search(dir, index, query, category, limit)
    }

    @Test
    fun `pinyin initials mixed hanzi latin honorific and polyphone queries match iOS expectations`() {
        fun topPerson(query: String): String? =
            search(ContactsCampus.SHENZHEN, query).people.firstOrNull()?.displayName

        fun hasPerson(query: String, name: String): Boolean =
            search(ContactsCampus.SHENZHEN, query).people.any { it.displayName == name }

        assertTrue(hasPerson("李", "李钊颖"))
        val singleL = search(ContactsCampus.SHENZHEN, "l")
        assertTrue(singleL.people.any { it.displayName == "李钊颖" })
        assertTrue(singleL.people.any { it.displayName == "李莉" })
        assertFalse(singleL.people.any { it.displayName == "王宇宁" })
        assertFalse(singleL.people.any { it.displayName == "朱宁" })
        assertTrue(singleL.hotlines.isEmpty())

        assertEquals("李钊颖", topPerson("lizhaoying"))
        assertEquals("李钊颖", topPerson("li zhao ying"))
        assertEquals("李钊颖", topPerson("lzy"))
        assertTrue(hasPerson("李z", "李钊颖"))
        assertTrue(hasPerson("李zh", "李钊颖"))
        assertEquals("李钊颖", topPerson("李zhao"))
        assertEquals("李钊颖", topPerson("李zy"))
        assertEquals("李钊颖", topPerson("李zhaoy"))
        assertEquals("李钊颖", topPerson("李钊y"))
        assertEquals("李钊颖", topPerson("l钊颖"))
        assertEquals("李钊颖", topPerson("li钊y"))
        assertEquals("李钊颖", topPerson("钊y"))
        assertTrue(hasPerson("李z老师", "李钊颖"))

        assertEquals("单文玥", topPerson("单wy"))
        assertEquals("单文玥", topPerson("swy"))
        assertEquals("单文玥", topPerson("dwy"))

        assertEquals("李莉", topPerson("李莉"))
        assertEquals("sz-due-jwc", search(ContactsCampus.SHENZHEN, "李莉").people.first().department.id)
        assertEquals("李莉", topPerson("李莉老师"))

        val surnameTeacher = search(ContactsCampus.SHENZHEN, "李老师").people
        assertTrue(surnameTeacher.size >= 10)
        assertTrue(surnameTeacher.any { it.displayName == "李莉" })
        assertTrue(surnameTeacher.any { it.displayName == "李钊颖" })

        val combined = search(ContactsCampus.SHENZHEN, "教务处 李老师").people
        assertTrue(combined.isNotEmpty())
        assertTrue(combined.all { it.department.id == "sz-due-jwc" })
        assertTrue(combined.any { it.displayName == "李莉" })
        assertTrue(combined.any { it.displayName == "李文爽" })

        val combinedPinyin = search(ContactsCampus.SHENZHEN, "教务处 lili").people.first()
        assertEquals("李莉", combinedPinyin.displayName)
        assertEquals("sz-due-jwc", combinedPinyin.department.id)

        assertEquals("朱宁", topPerson("朱处长"))
    }

    @Test
    fun `faculty and school queries resolve correct departments across three campuses`() {
        val szExpected = mapOf(
            "梁羡飞" to "sz-fac-cist",
            "田佳峻" to "sz-fac-cist",
            "吴妍睿" to "sz-fac-cist",
            "楼云江" to "sz-fac-intelligence",
            "闫佳怡" to "sz-fac-intelligence",
            "郑曦" to "sz-fac-frontier",
            "蔡淑君" to "sz-fac-frontier",
            "温珊珊" to "sz-fac-future",
        )
        szExpected.forEach { (person, deptId) ->
            assertEquals("$person in $deptId", deptId, search(ContactsCampus.SHENZHEN, person).people.firstOrNull()?.department?.id)
        }

        assertTrue(search(ContactsCampus.HARBIN, "xuping").people.any { it.displayName == "徐平" })
        assertEquals("hit-fac-cs", search(ContactsCampus.HARBIN, "韩祎楠").people.firstOrNull()?.department?.id)
        assertEquals("hit-fac-civil", search(ContactsCampus.HARBIN, "张鹏程").people.firstOrNull()?.department?.id)

        assertTrue(search(ContactsCampus.WEIHAI, "ygl").people.any { it.displayName == "袁广龙" })
        assertEquals("wh-fac-cst", search(ContactsCampus.WEIHAI, "王冠群").people.firstOrNull()?.department?.id)
        assertEquals("wh-fac-snaoe", search(ContactsCampus.WEIHAI, "耿楚惠").people.firstOrNull()?.department?.id)
    }

    @Test
    fun `scenario phone department and carrier searches match iOS expectations`() {
        val idCard = search(ContactsCampus.SHENZHEN, "补办学生证")
        assertEquals("李莉", idCard.people.firstOrNull()?.displayName)
        val topDept = idCard.matches.first()
        assertEquals("sz-due-jwc", topDept.department.id)
        val topEntry = topDept.matchedEntries.first()
        assertEquals("李莉", topEntry.person)
        assertEquals("H511", topEntry.officeLocation)
        assertTrue(topEntry.phones.contains("0755-26403724"))

        val phoneHit = search(ContactsCampus.SHENZHEN, "26403724")
        assertEquals("李莉", phoneHit.people.firstOrNull()?.displayName)
        assertEquals("李莉", phoneHit.matches.first().matchedEntries.first().person)

        val cs = search(ContactsCampus.SHENZHEN, "计算机学院")
        assertEquals(ContactCategory.FACULTIES, cs.matches.first().department.category)
        assertEquals("sz-fac-cist", cs.matches.first().department.id)

        val telecom = search(ContactsCampus.SHENZHEN, "电信宽带")
        assertEquals("sz-nic", telecom.matches.first().department.id)
        assertEquals("sz-nic-telecom", telecom.matches.first().matchedEntries.first().id)
        assertTrue(telecom.hotlines.any { it.id == "sz-hotline-nic" })

        assertEquals("sz-nic-mobile", search(ContactsCampus.SHENZHEN, "移动宽带").matches.first().matchedEntries.first().id)
        assertEquals("sz-nic-unicom", search(ContactsCampus.SHENZHEN, "联通宽带").matches.first().matchedEntries.first().id)
        assertEquals(
            "sz-nic-intl-dorm",
            search(ContactsCampus.SHENZHEN, "13428956102").matches.first().matchedEntries.first().id,
        )

        val er = search(ContactsCampus.HARBIN, "急诊")
        assertEquals("hit-hospital", er.matches.first().department.id)
        assertTrue(er.hotlines.any { it.phone == "0451-86413266" })

        val alarm = search(ContactsCampus.HARBIN, "报警")
        assertEquals("hit-bwc", alarm.matches.first().department.id)
        assertTrue(alarm.hotlines.any { it.phone == "0451-86412110" })

        val repair = search(ContactsCampus.WEIHAI, "水电暖")
        assertEquals("wh-hq", repair.matches.first().department.id)
        assertTrue(repair.hotlines.any { it.phone == "0631-5687043" })

        assertEquals("wh-nic", search(ContactsCampus.WEIHAI, "一卡通").matches.first().department.id)
    }

    @Test
    fun `overview category limit and per-campus result scoping hold`() {
        for (campus in ContactsCampus.entries) {
            val dir = directory(campus)
            val overview = search(campus, query = null)
            assertTrue(overview.people.isEmpty())
            assertEquals(dir.departments.size, overview.matches.size)
            assertEquals(dir.emergencyHotlines, overview.hotlines)

            assertTrue(search(campus, query = "   ").matches.size == dir.departments.size)

            val limited = search(campus, query = null, limit = 3)
            assertEquals(3, limited.matches.size)

            val faculties = search(campus, query = null, category = ContactCategory.FACULTIES)
            assertTrue(faculties.hotlines.isEmpty())
            assertTrue(faculties.matches.isNotEmpty())
            assertTrue(faculties.matches.all { it.department.category == ContactCategory.FACULTIES })

            val ownIds = dir.departments.map { it.id }.toSet()
            val anyResult = search(campus, query = "的")
            assertTrue(anyResult.matches.all { it.department.id in ownIds })
            assertTrue(anyResult.people.all { it.department.id in ownIds })
        }
    }

    @Test
    fun `cross campus name searches never leak other campus directory`() {
        assertFalse(search(ContactsCampus.HARBIN, "李钊颖").people.any { it.displayName == "李钊颖" })
        assertFalse(search(ContactsCampus.WEIHAI, "李钊颖").people.any { it.displayName == "李钊颖" })
        assertFalse(search(ContactsCampus.SHENZHEN, "徐平").people.any { it.displayName == "徐平" })
        assertFalse(search(ContactsCampus.SHENZHEN, "袁广龙").people.any { it.displayName == "袁广龙" })

        // 超长/纯符号/注入式输入不应崩溃或死循环
        val pathological = "a".repeat(500)
        search(ContactsCampus.SHENZHEN, pathological)
        search(ContactsCampus.SHENZHEN, "''--@@##\\n\\t  ")
        search(ContactsCampus.SHENZHEN, "zzzqqqxxx1234567890@#$%^&*()")
    }
}
