package cn.limpu.hita.ui.eas.exam

import cn.limpu.hita.data.model.eas.ExamItem
import com.limpu.component.data.DataState
import org.junit.Assert.assertEquals
import org.junit.Test

class ExamDataStateMergeTest {
    @Test
    fun `failed retry stays actionable when cached results and memos are merged`() {
        val remote = ExamItem().apply { courseName = "exam" }
        val memo = ExamItem().apply {
            memoId = "local"
            courseName = "memo"
        }
        val stale = DataState(listOf(remote)).setFromCache(true).setStale(901L, "expired")
            .setRetryState(DataState.STATE.TOKEN_INVALID)
        val merged = mergeExamDataState(listOf(remote), listOf(memo), stale)
        assertEquals(DataState.STATE.TOKEN_INVALID, merged.stateRetried)
        assertEquals(901L, merged.cachedAtMillis)
        assertEquals(true, merged.refreshFailed)
        assertEquals(true, merged.fromCache)
        assertEquals(2, merged.data?.size)
        assertEquals("expired", merged.message)
    }

    @Test
    fun `local memo does not hide expired remote session`() {
        val memo = ExamItem().apply {
            memoId = "memo-reauth"
            courseName = "本地考试备忘"
        }
        val expired = DataState<List<ExamItem>>(
            DataState.STATE.NOT_LOGGED_IN,
            "深圳 Web 会话已失效"
        )

        val merged = mergeExamDataState(emptyList(), listOf(memo), expired)

        assertEquals(DataState.STATE.NOT_LOGGED_IN, merged.state)
        assertEquals(listOf("本地考试备忘"), merged.data.orEmpty().map { it.courseName })
        assertEquals(expired.message, merged.message)
    }
}
