package cn.limpu.hita.ui.main.timetable

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import cn.limpu.hita.data.model.timetable.WEEK_MILLS
import cn.limpu.hita.ui.design.HitaMotion
import cn.limpu.hita.ui.design.LocalHitaReducedMotion
import kotlinx.coroutines.flow.first
import kotlin.math.abs

private const val MIDDLE_PAGE = 5_200
private const val PAGE_COUNT = 2 * MIDDLE_PAGE + 1

@Composable
internal fun TimetableWeekPager(
    week: Long,
    onWeek: (previous: Long, next: Long) -> Boolean,
    content: @Composable (startDate: Long, scroll: ScrollState, selected: Boolean, canInteract: () -> Boolean) -> Unit,
) {
    val verticalScroll = rememberScrollState()
    var origin by rememberSaveable { mutableLongStateOf(week) }
    val difference = week - origin
    val relativeWeek = difference / WEEK_MILLS
    val rebase = difference % WEEK_MILLS != 0L || abs(relativeWeek) >= MIDDLE_PAGE
    val anchor = if (rebase) week else origin
    val selectedPage = if (rebase) MIDDLE_PAGE else MIDDLE_PAGE + relativeWeek.toInt()
    SideEffect { origin = anchor }

    key(anchor) {
        val pager = rememberPagerState(initialPage = selectedPage) { PAGE_COUNT }
        var appliedPage by remember { mutableIntStateOf(-1) }
        val requestedPage by rememberUpdatedState(selectedPage)
        val navigate by rememberUpdatedState(onWeek)

        LaunchedEffect(pager, selectedPage) {
            if (selectedPage != appliedPage) {
                pager.requestScrollToPage(selectedPage)
                snapshotFlow { pager.settledPage == selectedPage && !pager.isScrollInProgress }.first { it }
                appliedPage = selectedPage
            }
        }
        LaunchedEffect(pager) {
            // Swipe commits update the model once, after settling. A date picker or clock
            // change takes precedence over any settled page from the preceding gesture.
            snapshotFlow { pager.settledPage }.collect { page ->
                if (page != appliedPage && requestedPage == appliedPage && pager.settledPage == page) {
                    val previous = anchor + (appliedPage - MIDDLE_PAGE) * WEEK_MILLS
                    val next = anchor + (page - MIDDLE_PAGE) * WEEK_MILLS
                    if (navigate(previous, next)) appliedPage = page
                }
            }
        }

        val reduced = LocalHitaReducedMotion.current
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
            key = { anchor + (it - MIDDLE_PAGE) * WEEK_MILLS },
            flingBehavior = PagerDefaults.flingBehavior(
                state = pager,
                snapPositionalThreshold = 0.15f,
                snapAnimationSpec = HitaMotion.settle(reduced),
            ),
        ) { page ->
            // Keep the measured neighbours ready for this drag. The lazy pager may
            // ask for a second neighbour as the first comes into view mid-gesture.
            if (abs(page - selectedPage) <= 1) {
                val canInteract = remember(pager, page) {
                    { requestedPage == page && pager.settledPage == page && !pager.isScrollInProgress }
                }
                content(anchor + (page - MIDDLE_PAGE) * WEEK_MILLS, verticalScroll, page == selectedPage, canInteract)
            }
        }
    }
}
