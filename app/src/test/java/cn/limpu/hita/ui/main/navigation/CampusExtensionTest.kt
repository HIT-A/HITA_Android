package cn.limpu.hita.ui.main.navigation

import cn.limpu.hita.data.model.eas.EASToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「功能扩展」上方校区扩展组的可见性与三校区隔离规则。
 *
 * 未登录时 campus 默认深圳，因此必须同时看登录态；各校区扩展列表互不交叉。
 */
class CampusExtensionTest {

    private val shenzhenList = listOf(
        CampusExtension.CAMPUS_CARD,
        CampusExtension.SILENT_POD,
        CampusExtension.LIBRARY,
        CampusExtension.LAB_CENTER,
    )
    private val benbuList = listOf(CampusExtension.BENBU_CAMPUS_CARD, CampusExtension.BENBU_LIBRARY)
    private val weihaiList = listOf(CampusExtension.WEIHAI_CAMPUS_CARD, CampusExtension.WEIHAI_LIBRARY)

    @Test
    fun `not signed in yields no extensions for any campus even though campus defaults to shenzhen`() {
        for (campus in EASToken.Campus.entries) {
            assertTrue(CampusExtension.available(campus, loggedIn = false).isEmpty())
        }
        assertTrue(CampusExtension.available(EASToken().campus, loggedIn = false).isEmpty())
    }

    @Test
    fun `shenzhen signed in yields only original four shenzhen extensions`() {
        val entries = CampusExtension.available(EASToken.Campus.SHENZHEN, loggedIn = true)
        assertEquals(shenzhenList, entries)
        assertFalse(CampusExtension.BENBU_CAMPUS_CARD in entries)
        assertFalse(CampusExtension.WEIHAI_LIBRARY in entries)
    }

    @Test
    fun `benbu signed in yields only benbu card and library`() {
        assertEquals(benbuList, CampusExtension.available(EASToken.Campus.BENBU, loggedIn = true))
    }

    @Test
    fun `weihai signed in yields only weihai card and library`() {
        assertEquals(weihaiList, CampusExtension.available(EASToken.Campus.WEIHAI, loggedIn = true))
    }

    @Test
    fun `three campus extension lists are pairwise disjoint and cover every enum entry`() {
        val all = shenzhenList + benbuList + weihaiList
        assertEquals(CampusExtension.entries.toSet(), all.toSet())
        assertEquals(all.size, all.toSet().size)
        assertTrue(shenzhenList.intersect(benbuList).isEmpty())
        assertTrue(shenzhenList.intersect(weihaiList).isEmpty())
        assertTrue(benbuList.intersect(weihaiList).isEmpty())
    }

    @Test
    fun `null campus yields none`() {
        assertTrue(CampusExtension.available(null, loggedIn = true).isEmpty())
    }

    @Test
    fun `teaching evaluation is only visible for logged in shenzhen`() {
        assertTrue(MoreVisibilityPolicy.showTeachingEvaluation(true, EASToken.Campus.SHENZHEN))
        assertFalse(MoreVisibilityPolicy.showTeachingEvaluation(false, EASToken.Campus.SHENZHEN))
        assertFalse(MoreVisibilityPolicy.showTeachingEvaluation(true, EASToken.Campus.BENBU))
        assertFalse(MoreVisibilityPolicy.showTeachingEvaluation(true, EASToken.Campus.WEIHAI))
        assertFalse(MoreVisibilityPolicy.showTeachingEvaluation(true, null))
    }
}
