package cn.limpu.hita.data.contacts

import cn.limpu.hita.data.model.eas.EASToken
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CampusContactsDataTest {

    private fun assetFile(campus: ContactsCampus): File {
        val relative = "src/main/assets/${campus.assetPath}"
        return sequenceOf(File(relative), File("app/$relative"), File("../app/$relative"))
            .firstOrNull { it.isFile }
            ?: error("Missing bundled contacts asset: $relative (cwd=${File(".").absolutePath})")
    }

    private fun load(campus: ContactsCampus): CampusContactsDirectory {
        val bytes = assetFile(campus).readBytes()
        val text = bytes.toString(Charsets.UTF_8)
        return CampusContactsParser.parse(text, campus)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `bundled assets match iOS EEB081A snapshots under LF normalization and expected scale`() {
        // git 文本归一化会把 CRLF 存为 LF：Linux CI checkout 为 LF、Windows CRLF checkout 为 CRLF，
        // 因此统一按 LF 归一化后的字节比较长度与 SHA-256（iOS 原文件 LF 化后的精确值）。
        val expected = mapOf(
            ContactsCampus.SHENZHEN to Triple("4611b2e309a54f4df5e6466752eb5b51e28a3f9f95c960ca1625fe5867d7d9bf", 166014L, 27 to 303),
            ContactsCampus.HARBIN to Triple("c5636e42ab56d6c5424b09d8bfaaca840c905c7cb65e7d4fdb21fb5a44db2ff8", 118846L, 24 to 213),
            ContactsCampus.WEIHAI to Triple("0dbe0b811d16b3a5bbf4bcb614411988b8e5f52b9da92c12518eb44e16958227", 69975L, 17 to 126),
        )
        val expectedNamed = mapOf(
            ContactsCampus.SHENZHEN to 286,
            ContactsCampus.HARBIN to 179,
            ContactsCampus.WEIHAI to 110,
        )
        for ((campus, triple) in expected) {
            val lfBytes = assetFile(campus).readText(Charsets.UTF_8).replace("\r\n", "\n").toByteArray(Charsets.UTF_8)
            assertEquals("LF byte size for $campus", triple.second, lfBytes.size.toLong())
            assertEquals("LF sha256 for $campus", triple.first, sha256(lfBytes))
            val directory = load(campus)
            assertEquals(campus, directory.campus)
            assertEquals(triple.third.first, directory.departments.size)
            assertEquals(triple.third.second, directory.totalEntryCount)
            assertEquals(expectedNamed[campus], directory.namedPersonCount)
            assertEquals(12, directory.quickScenarios.size)
            assertTrue(directory.switchboard.isNotBlank())
            assertEquals(6, directory.emergencyHotlines.size)
            assertTrue(directory.departments.size >= 15)
            assertTrue(directory.namedPersonCount >= 100)
        }
    }

    @Test
    fun `integrity invariants hold for every campus without duplicate ids or merged person names`() {
        val expectedNamed = mapOf(
            ContactsCampus.SHENZHEN to 270,
            ContactsCampus.HARBIN to 170,
            ContactsCampus.WEIHAI to 100,
        )
        for (campus in ContactsCampus.entries) {
            val directory = load(campus)
            assertEquals(campus, directory.campus)
            assertFalse(directory.switchboard.isEmpty())
            assertTrue(directory.quickScenarios.isNotEmpty())
            assertTrue(directory.emergencyHotlines.size >= 5)
            assertTrue(directory.departments.size >= 15)
            assertTrue(directory.namedPersonCount >= (expectedNamed[campus] ?: 100))
            assertTrue(directory.departments.any { it.category == ContactCategory.FACULTIES })

            val sections = CampusContactsSearch.personSections(directory)
            assertTrue(sections.isNotEmpty())
            assertEquals(directory.namedPersonCount, sections.sumOf { it.second.size })

            val seenIds = HashSet<String>()
            for (hotline in directory.emergencyHotlines) {
                assertTrue("duplicate hotline id ${hotline.id}", seenIds.add(hotline.id))
                assertNotNull(telUriForPhone(hotline.phone))
            }
            var nullPersonCount = 0
            for (dept in directory.departments) {
                assertTrue("duplicate department id ${dept.id}", seenIds.add(dept.id))
                assertTrue("empty department ${dept.id}", dept.entries.isNotEmpty())
                for (entry in dept.entries) {
                    assertTrue("duplicate entry id ${entry.id}", seenIds.add(entry.id))
                    val person = entry.person
                    if (person != null) {
                        assertFalse(person.contains("等") || person.contains("/"))
                    } else {
                        nullPersonCount++
                        assertEquals(entry.unit, entry.displayHeadline)
                    }
                    for (phone in entry.phones) {
                        assertNotNull("invalid phone $phone in ${entry.id}", telUriForPhone(phone))
                    }
                }
            }
            assertTrue("expected non-person post entries in $campus", nullPersonCount > 0)
        }
    }

    @Test
    fun `carriers and network operator options are preserved`() {
        val shenzhen = load(ContactsCampus.SHENZHEN)
        val nic = shenzhen.departments.first { it.id == "sz-nic" }
        assertEquals("http://10.248.98.2", nic.externalAction?.url)
        val nicIds = nic.entries.map { it.id }.toSet()
        assertTrue(nicIds.containsAll(listOf("sz-nic-telecom", "sz-nic-mobile", "sz-nic-unicom")))

        val nicHotline = shenzhen.emergencyHotlines.first { it.id == "sz-hotline-nic" }
        assertEquals("校园网", nicHotline.title)
        assertTrue((nicHotline.options?.size ?: 0) >= 9)
        assertEquals("http://10.248.98.2", nicHotline.options?.firstOrNull()?.externalUrl)
        assertEquals("sz-nic", nicHotline.departmentId)

        val hasCarrierOptions = nicHotline.options.orEmpty().any { opt ->
            opt.phone != null && (opt.title.contains("电信") || opt.title.contains("移动") || opt.title.contains("联通") ||
                opt.subtitle.orEmpty().contains("电信") || opt.subtitle.orEmpty().contains("移动") ||
                opt.subtitle.orEmpty().contains("联通"))
        }
        assertTrue("carrier dial options should exist in network hotline", hasCarrierOptions)
    }

    @Test
    fun `campus mapping and cross campus guard reject wrong directory assignment`() {
        assertEquals(ContactsCampus.SHENZHEN, ContactsCampus.fromEastCampus(EASToken.Campus.SHENZHEN))
        assertEquals(ContactsCampus.HARBIN, ContactsCampus.fromEastCampus(EASToken.Campus.BENBU))
        assertEquals(ContactsCampus.WEIHAI, ContactsCampus.fromEastCampus(EASToken.Campus.WEIHAI))

        val weihaiText = assetFile(ContactsCampus.WEIHAI).readText(Charsets.UTF_8)
        try {
            CampusContactsParser.parse(weihaiText, ContactsCampus.SHENZHEN)
            fail("Expected cross-campus asset assignment to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("shenzhen") || expected.message.orEmpty().contains("SHENZHEN"))
        }
    }

    @Test
    fun `uri builders clean phones and reject invalid values`() {
        assertEquals("tel:0755-26033737".replace("-", ""), telUriForPhone("0755-26033737"))
        assertEquals("tel:+8613800138000", telUriForPhone("+86 138 0013 8000"))
        assertNull(telUriForPhone("abc"))
        assertEquals("mailto:a@hit.edu.cn", mailtoUriForEmail(" a@hit.edu.cn "))
        assertNull(mailtoUriForEmail("no-at-sign"))
    }
}
