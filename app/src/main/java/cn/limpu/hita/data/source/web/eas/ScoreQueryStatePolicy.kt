package cn.limpu.hita.data.source.web.eas

import cn.limpu.hita.data.model.eas.ScoreQueryResult
import com.limpu.component.data.DataState

/** 成绩列表本身来自网页时，提示网页会话失效并保留列表。仅补查网页 GPA 不使用此状态。 */
internal object ScoreQueryStatePolicy {
    fun sessionExpired(
        successfulResult: ScoreQueryResult,
        message: String = "深圳 Web 会话已失效"
    ): DataState<ScoreQueryResult> =
        DataState(successfulResult, DataState.STATE.SUCCESS).apply {
            this.message = message
            stateRetried = DataState.STATE.NOT_LOGGED_IN
        }
}
