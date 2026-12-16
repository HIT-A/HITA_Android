package cn.limpu.hita.ui.eas.catalog

import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.ui.eas.requiresAcademicLogin
import com.limpu.component.data.DataState

internal enum class CourseCatalogMode { SHENZHEN, WEIHAI_GRADUATE }

/** Keep the original campus route even when its credentials expire. */
internal fun EASToken.courseCatalogMode(): CourseCatalogMode? = when {
    campus == EASToken.Campus.SHENZHEN -> CourseCatalogMode.SHENZHEN
    campus == EASToken.Campus.WEIHAI && stutype == EASToken.TYPE.GRAD -> CourseCatalogMode.WEIHAI_GRADUATE
    else -> null
}

internal sealed interface CatalogUiState {
    data object Loading : CatalogUiState
    data class NeedsWebLogin(val message: String?) : CatalogUiState
    data class Error(val message: String) : CatalogUiState
    data class Ready(
        val refreshing: Boolean = false,
        val message: String? = null
    ) : CatalogUiState
}

internal object CatalogUiStateProjection {
    fun current(
        terms: DataState<*>?,
        courses: DataState<*>?,
        hasQuery: Boolean,
        hasItems: Boolean,
    ): CatalogUiState {
        val options = terms?.let(::fromTerms) ?: return CatalogUiState.Loading
        if (options !is CatalogUiState.Ready) return options
        if (!hasQuery) return CatalogUiState.Ready()
        return courses?.let { fromCourses(it, hasItems) } ?: CatalogUiState.Ready(refreshing = true)
    }

    fun fromTerms(state: DataState<*>): CatalogUiState? = when {
        state.requiresAcademicLogin() -> CatalogUiState.NeedsWebLogin(state.message)
        state.state == DataState.STATE.SUCCESS -> CatalogUiState.Ready()
        state.state == DataState.STATE.FETCH_FAILED -> CatalogUiState.Error(state.message ?: "学期列表加载失败")
        state.state == DataState.STATE.NOTHING -> null
        state.state == DataState.STATE.LOADING -> CatalogUiState.Loading
        else -> CatalogUiState.Error(state.message ?: "学期列表暂不可用")
    }

    fun fromCourses(state: DataState<*>, hasItems: Boolean): CatalogUiState? = when {
        state.requiresAcademicLogin() -> CatalogUiState.NeedsWebLogin(state.message)
        state.state == DataState.STATE.SUCCESS -> CatalogUiState.Ready(
            message = if (hasItems) null else "当前筛选条件下没有课程",
        )
        state.state == DataState.STATE.FETCH_FAILED -> CatalogUiState.Ready(message = state.message ?: "课程数据加载失败")
        state.state == DataState.STATE.NOTHING -> null
        state.state == DataState.STATE.LOADING -> CatalogUiState.Ready(refreshing = true)
        else -> CatalogUiState.Ready(message = state.message ?: "课程数据暂不可用")
    }
}
