package cn.limpu.hita.data.model.campus

import cn.limpu.hita.data.model.eas.EASToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 图书馆校区配置与 OPAC URL 编码测试（纯配置与字符串函数，无网络 Mock）。 */
class CampusLibraryConfigTest {

    @Test
    fun `site config exists only for benbu and weihai with distinct endpoints`() {
        val benbu = CampusLibrarySiteConfig.forCampus(EASToken.Campus.BENBU)
        val weihai = CampusLibrarySiteConfig.forCampus(EASToken.Campus.WEIHAI)
        assertNotNull(benbu)
        assertNotNull(weihai)
        assertNull(CampusLibrarySiteConfig.forCampus(EASToken.Campus.SHENZHEN))
        assertEquals("c14793a", benbu!!.noticeArticlePrefix)
        assertEquals("c3547a", weihai!!.noticeArticlePrefix)
        assertTrue(benbu.hoursUrl.startsWith("https://lib.hit.edu.cn/"))
        assertTrue(weihai.hoursUrl.startsWith("https://lib.hitwh.edu.cn/"))
    }

    @Test
    fun `opac search url percent encodes reserved characters to prevent parameter injection`() {
        val benbu = CampusLibrarySiteConfig.BENBU
        val url = benbu.searchUrl("a&b=1 #测试")!!
        assertTrue(url.startsWith("https://opac.lib.hit.edu.cn/space/searchList?"))
        val query = url.substringAfter("?")
        val params = query.split("&")
        assertEquals(listOf("strSearchType=keyword", "strText=a%26b%3D1%20%23%E6%B5%8B%E8%AF%95"), params)
        assertEquals("a%26b%3D1%20%23%E6%B5%8B%E8%AF%95", params[1].substringAfter("="))

        val whUrl = CampusLibrarySiteConfig.WEIHAI.searchUrl("数据结构")!!
        assertTrue(whUrl.startsWith("http://libopac.hitwh.edu.cn:8080/opac/search_adv.php?q0="))
        assertTrue(whUrl.contains("&sType0=any&pageSize=50&sort=score&desc=true"))
        val q0 = whUrl.substringAfter("q0=").substringBefore("&")
        assertEquals("%E6%95%B0%E6%8D%AE%E7%BB%93%E6%9E%84", q0)

        assertNull(benbu.searchUrl("   "))
    }
}
