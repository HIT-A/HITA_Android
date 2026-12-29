package cn.limpu.hita.ui.main

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import cn.limpu.hita.data.model.timetable.DisplayScope
import cn.limpu.hita.data.repository.DisplayScopeResolver
import cn.limpu.hita.data.repository.TimetableRecovery

internal data class MainUiState(
    val navigation: MainNavigationState = MainNavigationState.restore(MainTab.visibleFor(null)),
    val drawerOpen: Boolean = false,
    val drawer: DrawerUserState = DrawerUserState(),
    val todayTitle: String = "",
    /** 顶栏次级信息：教学周与星期，主标题是日期。 */
    val todaySubtitle: String = "",
    val timetableTitle: String = "",
    val timetableName: String = "",
    val showTimetableName: Boolean = false,
    val scopeOptions: List<DisplayScopeResolver.ScopeOption> = emptyList(),
    val currentScope: DisplayScope? = null,
    val blogDotVisible: Boolean = false,
    val timetableDotVisible: Boolean = false,
    val timetableChecking: Boolean = false,
    val recovery: TimetableRecovery? = null,
    val manualCheckSummary: String? = null,
    val autoCheckSummary: String? = null,
    val showTeachingVersions: Boolean = false,
    val showDeletionHistory: Boolean = false,
    val noticeEntryVisible: Boolean = false,
    /** 未读公告条数；驱动入口文字与公告红点，不触发弹窗。 */
    val noticeUnreadCount: Int = 0,
) {
    val noticeDotVisible: Boolean
        get() = cn.limpu.hita.ui.main.navigation.MoreNavigationModel.noticeDotVisible(noticeUnreadCount)
}

/** A bitmap belongs to the Activity's image loader, never the retained ViewModel. */
internal data class MainWallpaperState(
    val crop: WallpaperCrop = WallpaperCrop(),
    val bitmap: Bitmap? = null,
    val visible: Boolean = false,
    val scrimOpacity: Int = 0,
    val titleColor: Int = android.graphics.Color.WHITE,
    val labelColor: Int = android.graphics.Color.WHITE,
)

internal data class MainActions(
    val selectTab: (Int) -> Unit,
    val openDrawer: () -> Unit,
    val closeDrawer: () -> Unit,
    val selectTimetable: (DisplayScope) -> Unit,
    val timetableTitleClick: () -> Unit = {},
    /** 顶栏「按周跳转」的候选周次；按需读取，避免每次重组都查课表。 */
    val weekOptions: () -> List<cn.limpu.hita.ui.main.timetable.WeekOption> = { emptyList() },
    val pickWeek: (Long) -> Unit = {},
    val theme: () -> Unit,
    val wallpaper: () -> Unit,
    val wallpaperLongPress: () -> Unit,
    val timetableSetting: () -> Unit,
    val timetableSocial: () -> Unit,
    val openHomeworkActions: () -> Unit,
    val checkTimetable: () -> Unit,
    val answerRecovery: (TimetableRecovery, Boolean) -> Unit,
    val timetableHistory: () -> Unit = {},
    val timetableVersions: () -> Unit = {},
    val notices: () -> Unit = {},
    val addEvent: () -> Unit,
    val drawerHeader: () -> Unit,
    val drawerAvatar: () -> Unit,
    val themeStyle: () -> Unit,
    val agreement: () -> Unit,
    val userFeedback: () -> Unit,
    val about: () -> Unit,
    val githubUser: () -> Unit,
    val githubProject: () -> Unit,
    val githubMingyu: () -> Unit,
    val githubRuannuo: () -> Unit,
    val githubJixing: () -> Unit,
    val githubRadiant: () -> Unit,
    val systemBars: (wallpaper: Boolean, darkTheme: Boolean) -> Unit,
)
