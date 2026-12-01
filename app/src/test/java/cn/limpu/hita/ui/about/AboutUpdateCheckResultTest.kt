package cn.limpu.hita.ui.about

import com.limpu.component.data.DataState
import com.limpu.hitauser.data.model.CheckUpdateResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutUpdateCheckResultTest {
    @Test
    fun `only a new terminal request is handled`() {
        val success = AboutUpdateCheckResult(
            requestId = 2,
            state = DataState(CheckUpdateResult().apply { shouldUpdate = true }),
        )

        assertTrue(success.shouldHandle(handledRequestId = 1))
        assertFalse(success.shouldHandle(handledRequestId = 2))
    }

    @Test
    fun `loading and empty states never trigger a prompt`() {
        val loading = AboutUpdateCheckResult(3, DataState(DataState.STATE.LOADING))
        val nothing = AboutUpdateCheckResult(3, DataState(DataState.STATE.NOTHING))

        assertFalse(loading.shouldHandle(handledRequestId = 0))
        assertFalse(nothing.shouldHandle(handledRequestId = 0))
    }
}
