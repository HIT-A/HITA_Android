package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.EASToken
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShenzhenStudentRoleTest {
    private fun resolve(raw: String, type: EASToken.TYPE? = null) =
        ShenzhenCoreDataSourcePolicy.studentRole(JSONObject(raw), type)

    @Test fun onlySelectsAssignedStudentRoles() {
        assertEquals("01", resolve("""{"info":{"roles":["01"]}}"""))
        assertEquals("02", resolve("""{"info":{"roles":["06","02","02"]}}"""))
        assertEquals("01", resolve("""{"data":{"rolecode":["01"]}}"""))
        assertEquals("02", resolve("""{"info":{"rolecode":"02"}}"""))
    }

    @Test fun trainingTypeOnlyDisambiguatesAssignedRoles() {
        val both = """{"info":{"roles":["01","02"]}}"""
        assertNull(resolve(both))
        assertEquals("01", resolve(both, EASToken.TYPE.UNDERGRAD))
        assertEquals("02", resolve(both, EASToken.TYPE.GRAD))
        assertEquals("01", resolve("""{"info":{"roles":["01"]}}""", EASToken.TYPE.GRAD))
    }

    @Test fun missingUnknownAndStaffRolesDoNotSynthesizePermissions() {
        for (unusable in listOf("[]", "[1]", "[null]", """["06","03"]""", """["unknown"]""", """["01,02"]""")) {
            assertNull(resolve("""{"info":{"roles":$unusable},"data":{"roles":["01"]}}""", EASToken.TYPE.UNDERGRAD))
        }
        assertNull(resolve("""{"data":{"pylx":"2"}}""", EASToken.TYPE.GRAD))
    }

    @Test fun replacingBearerClearsPreviousAssignment() {
        val token = EASToken().apply { accessToken = "first"; shenzhenApiRole = "02" }
        token.accessToken = "second"
        assertNull(token.shenzhenApiRole)
        token.shenzhenApiRole = "06"
        assertNull(token.shenzhenApiRole)
        token.shenzhenApiRole = "01"
        token.accessToken = null
        assertNull(token.shenzhenApiRole)
    }
}
