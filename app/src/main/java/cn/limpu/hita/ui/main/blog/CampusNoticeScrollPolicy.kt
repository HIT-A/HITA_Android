package cn.limpu.hita.ui.main.blog

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import cn.limpu.hita.data.model.eas.EASToken

@Composable
internal fun ResetCampusNoticeScrollOnRefresh(
    campus: EASToken.Campus,
    request: String?,
    listState: LazyListState,
) {
    var appliedRequest by rememberSaveable(campus) { mutableStateOf<String?>(null) }
    LaunchedEffect(request, listState) {
        if (request != null && request != appliedRequest) {
            // Override LazyColumn's stable-key anchor on the refreshed items' next measure.
            listState.requestScrollToItem(0)
            appliedRequest = request
        }
    }
}
