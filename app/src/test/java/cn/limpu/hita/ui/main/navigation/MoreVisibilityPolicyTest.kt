package cn.limpu.hita.ui.main.navigation

import cn.limpu.hita.data.model.eas.EASToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoreVisibilityPolicyTest {

    private fun token(
        campus: EASToken.Campus,
        loggedIn: Boolean = true,
        type: EASToken.TYPE = EASToken.TYPE.UNDERGRAD,
        stuId: String? = "2026123456",
    ): EASToken = EASToken().apply {
        this.campus = campus
        this.stutype = type
        this.stuId = stuId
        if (loggedIn) {
            accessToken = "synthetic-token"
        }
    }

    @Test
    fun `top directories hide academic functions when logged out regardless of default shenzhen campus`() {
        val loggedOut = MoreVisibilityPolicy.topDirectories(loggedIn = false)
        assertEquals(
            listOf(
                MoreDirectory.FUNCTION_EXTENSION,
                MoreDirectory.COURSE_RESOURCES,
                MoreDirectory.SETTINGS,
            ),
            loggedOut,
        )
        assertFalse(MoreDirectory.ACADEMIC_FUNCTIONS in loggedOut)
        assertTrue(MoreDirectory.COURSE_RESOURCES in loggedOut)

        assertEquals(MoreDirectory.entries.toList(), MoreVisibilityPolicy.topDirectories(loggedIn = true))
    }

    @Test
    fun `contacts and useful links follow login gate only`() {
        assertFalse(MoreVisibilityPolicy.showCampusContacts(false))
        assertTrue(MoreVisibilityPolicy.showCampusContacts(true))
        assertFalse(MoreVisibilityPolicy.showUsefulLinks(false))
        assertTrue(MoreVisibilityPolicy.showUsefulLinks(true))
    }

    @Test
    fun `aTrust requires sdk and login and shenzhen campus`() {
        assertFalse(MoreVisibilityPolicy.showATrust(true, false, EASToken.Campus.SHENZHEN))
        assertFalse(MoreVisibilityPolicy.showATrust(false, true, EASToken.Campus.SHENZHEN))
        assertFalse(MoreVisibilityPolicy.showATrust(true, true, EASToken.Campus.BENBU))
        assertFalse(MoreVisibilityPolicy.showATrust(true, true, EASToken.Campus.WEIHAI))
        assertTrue(MoreVisibilityPolicy.showATrust(true, true, EASToken.Campus.SHENZHEN))
    }

    @Test
    fun `academic functions are completely empty when logged out for every campus`() {
        for (campus in EASToken.Campus.entries) {
            for (type in EASToken.TYPE.entries) {
                val t = token(campus, loggedIn = false, type = type)
                assertTrue(
                    "logged-out $campus $type must have no academic items",
                    MoreVisibilityPolicy.academicFunctions(false, t).isEmpty(),
                )
                assertTrue(MoreVisibilityPolicy.academicFunctions(t.isLogin(), t).isEmpty())
            }
        }
        // 未登录时即使默认 campus 是 SHENZHEN 也不能泄漏深圳专属项
        assertTrue(MoreVisibilityPolicy.academicFunctions(EASToken().isLogin(), EASToken()).isEmpty())
    }

    @Test
    fun `logged in academic items preserve original single-campus and program constraints`() {
        val szUndergrad = MoreVisibilityPolicy.academicFunctions(true, token(EASToken.Campus.SHENZHEN))
        assertEquals(
            listOf(
                AcademicFunctionItem.EXAM,
                AcademicFunctionItem.SCORE,
                AcademicFunctionItem.SHENZHEN_GRADE_DETAIL,
                AcademicFunctionItem.EMPTY_CLASSROOM,
                AcademicFunctionItem.CREDIT_OR_PLAN,
                AcademicFunctionItem.COURSE_CATALOG,
            ),
            szUndergrad,
        )

        val benbu = MoreVisibilityPolicy.academicFunctions(true, token(EASToken.Campus.BENBU))
        assertEquals(
            listOf(
                AcademicFunctionItem.EXAM,
                AcademicFunctionItem.SCORE,
                AcademicFunctionItem.EMPTY_CLASSROOM,
                AcademicFunctionItem.CREDIT_OR_PLAN,
            ),
            benbu,
        )

        val weihaiUndergrad = MoreVisibilityPolicy.academicFunctions(true, token(EASToken.Campus.WEIHAI))
        assertTrue(AcademicFunctionItem.WEIHAI_OPEN_LAB in weihaiUndergrad)
        assertFalse(AcademicFunctionItem.SHENZHEN_GRADE_DETAIL in weihaiUndergrad)
        assertFalse(AcademicFunctionItem.COURSE_CATALOG in weihaiUndergrad)

        val weihaiGrad = MoreVisibilityPolicy.academicFunctions(
            true,
            token(EASToken.Campus.WEIHAI, type = EASToken.TYPE.GRAD),
        )
        assertTrue(AcademicFunctionItem.COURSE_CATALOG in weihaiGrad)
        assertFalse(AcademicFunctionItem.WEIHAI_OPEN_LAB in weihaiGrad)

        val benbuGrad = MoreVisibilityPolicy.academicFunctions(
            true,
            token(EASToken.Campus.BENBU, type = EASToken.TYPE.GRAD),
        )
        assertFalse(AcademicFunctionItem.COURSE_CATALOG in benbuGrad)

        // 威海本科但无教学身份时不显示实验导入（与 canImportOpenLab 一致）
        val noIdentity = token(EASToken.Campus.WEIHAI, stuId = null)
        assertFalse(AcademicFunctionItem.WEIHAI_OPEN_LAB in MoreVisibilityPolicy.academicFunctions(true, noIdentity))
    }

    @Test
    fun `every campus related more entry is covered by policy or campus extension gate`() {
        assertTrue(CampusExtension.available(EASToken.Campus.SHENZHEN, loggedIn = false).isEmpty())
        assertTrue(CampusExtension.available(EASToken.Campus.BENBU, loggedIn = false).isEmpty())
        assertTrue(CampusExtension.available(EASToken.Campus.WEIHAI, loggedIn = false).isEmpty())

        val sz = CampusExtension.available(EASToken.Campus.SHENZHEN, loggedIn = true)
        val benbu = CampusExtension.available(EASToken.Campus.BENBU, loggedIn = true)
        val weihai = CampusExtension.available(EASToken.Campus.WEIHAI, loggedIn = true)
        assertEquals(4, sz.size)
        assertEquals(2, benbu.size)
        assertEquals(2, weihai.size)
        assertEquals(CampusExtension.entries.size, (sz + benbu + weihai).toSet().size)

        assertTrue(MoreVisibilityPolicy.showTeachingEvaluation(true, EASToken.Campus.SHENZHEN))
        assertFalse(MoreVisibilityPolicy.showTeachingEvaluation(true, EASToken.Campus.BENBU))
        assertFalse(MoreVisibilityPolicy.showTeachingEvaluation(true, EASToken.Campus.WEIHAI))
        assertFalse(MoreVisibilityPolicy.showTeachingEvaluation(false, EASToken.Campus.SHENZHEN))
    }
}
