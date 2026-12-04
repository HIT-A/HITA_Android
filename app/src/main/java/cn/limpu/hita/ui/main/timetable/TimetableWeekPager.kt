package cn.limpu.hita.ui.main.timetable

import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.snapFlingBehavior
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import cn.limpu.hita.data.model.timetable.WEEK_MILLS
import cn.limpu.hita.ui.design.HitaMotion
import cn.limpu.hita.ui.design.LocalHitaReducedMotion
import kotlinx.coroutines.flow.first
import kotlin.math.abs

private const val MIDDLE_PAGE = 5_200
private const val PAGE_COUNT = 2 * MIDDLE_PAGE + 1
private const val WEEK_SWIPE_THRESHOLD = 0.15f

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
        val dragTarget = remember(pager) { WeekDragTarget(selectedPage) }
        val requestedPage by rememberUpdatedState(selectedPage)
        val navigate by rememberUpdatedState(onWeek)

        LaunchedEffect(pager, selectedPage) {
            if (selectedPage != appliedPage) {
                dragTarget.reset(selectedPage)
                pager.requestScrollToPage(selectedPage)
                snapshotFlow { pager.settledPage == selectedPage && !pager.isScrollInProgress }.first { it }
                appliedPage = selectedPage
            }
        }
        LaunchedEffect(pager) {
            // Swipe commits update the model once, after settling. A date picker or clock
            // change takes precedence over any settled page from the preceding gesture.
            snapshotFlow { pager.settledPage }.collect { settled ->
                if (requestedPage == appliedPage && settled != appliedPage && settled == pager.settledPage) {
                    val previous = anchor + (appliedPage - MIDDLE_PAGE) * WEEK_MILLS
                    val next = anchor + (settled - MIDDLE_PAGE) * WEEK_MILLS
                    if (navigate(previous, next)) {
                        appliedPage = settled
                        if (!pager.isScrollInProgress && dragTarget.page != settled) dragTarget.reset(settled)
                    }
                }
            }
        }

        val layoutDirection = LocalLayoutDirection.current
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize().trackWeekDrags(pager, dragTarget, layoutDirection),
            beyondViewportPageCount = 1,
            key = { anchor + (it - MIDDLE_PAGE) * WEEK_MILLS },
            flingBehavior = rememberWeekFling(pager, dragTarget),
        ) { page ->
            // Keep the selected week's neighbors ready. During a rapid serial drag,
            // only add pages outside that window once they actually reach the viewport.
            val shouldRender by remember(pager, page) {
                derivedStateOf {
                    val current = pager.currentPage
                    val offset = pager.currentPageOffsetFraction
                    abs(page - requestedPage) <= 1 || when (page - current) {
                        0 -> true
                        1 -> offset > 0f
                        -1 -> offset < 0f
                        else -> false
                    }
                }
            }
            if (shouldRender) {
                val canInteract = remember(pager, page) {
                    { requestedPage == page && pager.settledPage == page && !pager.isScrollInProgress }
                }
                content(anchor + (page - MIDDLE_PAGE) * WEEK_MILLS, verticalScroll, page == selectedPage, canInteract)
            }
        }
    }
}

private class WeekDragTarget(initialPage: Int) {
    var page = initialPage
    var generation = 0
        private set
    var released = false

    fun reset(newPage: Int) {
        page = newPage
        generation++
        released = false
    }
}

/** Observe the gesture before the pager processes release, leaving drag and layout to the pager. */
private fun Modifier.trackWeekDrags(
    pager: PagerState,
    target: WeekDragTarget,
    direction: LayoutDirection,
): Modifier = pointerInput(pager, target, direction) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val startPage = target.page
        val generation = target.generation
        target.released = false
        var pointer = down
        var singlePointer = true
        while (pointer.pressed) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.any { it.id != down.id && it.pressed }) singlePointer = false
            pointer = event.changes.firstOrNull { it.id == down.id } ?: break
        }

        if (singlePointer && !pointer.pressed && target.generation == generation && pager.isScrollInProgress) {
            val travel = pointer.position - down.position
            val horizontal = if (direction == LayoutDirection.Ltr) travel.x else -travel.x
            val move = if (!pointer.isConsumed && abs(travel.x) > abs(travel.y)) {
                TimetableGridGeometry.swipe(horizontal, size.width.toFloat())
            } else 0
            target.page = (startPage + move).coerceIn(0, pager.pageCount - 1)
            target.released = true
        }
    }
}

@Composable
private fun rememberWeekFling(pager: PagerState, target: WeekDragTarget): TargetedFlingBehavior {
    val reduced = LocalHitaReducedMotion.current
    val settle = remember(reduced) { HitaMotion.settle<Float>(reduced) }
    val standard = PagerDefaults.flingBehavior(
        state = pager,
        snapPositionalThreshold = WEEK_SWIPE_THRESHOLD,
        snapAnimationSpec = settle,
    )
    val decay = rememberSplineBasedDecay<Float>()
    val tracked = remember(pager, target, decay, settle) {
        snapFlingBehavior(
            snapLayoutInfoProvider = object : SnapLayoutInfoProvider {
                override fun calculateApproachOffset(velocity: Float, decayOffset: Float): Float = 0f

                override fun calculateSnapOffset(velocity: Float): Float =
                    (target.page - pager.currentPage - pager.currentPageOffsetFraction) * pager.layoutInfo.pageSize
            },
            decayAnimationSpec = decay,
            snapAnimationSpec = settle,
        )
    }
    return remember(target, standard, tracked) {
        object : TargetedFlingBehavior {
            override suspend fun ScrollScope.performFling(
                initialVelocity: Float,
                onRemainingDistanceUpdated: (Float) -> Unit,
            ): Float {
                // Continue from the preceding gesture's target, even if it has not
                // finished settling. Velocity must not add another page at release.
                return if (target.released) {
                    target.released = false
                    with(tracked) { performFling(0f, onRemainingDistanceUpdated) }
                } else {
                    with(standard) { performFling(initialVelocity, onRemainingDistanceUpdated) }
                }
            }
        }
    }
}
