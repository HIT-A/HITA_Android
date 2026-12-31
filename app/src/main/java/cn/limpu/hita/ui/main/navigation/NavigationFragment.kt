package cn.limpu.hita.ui.main.navigation

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.design.hitaGlassCardBorder
import cn.limpu.hita.ui.design.hitaGlassCardColors
import cn.limpu.hita.ui.design.hitaGlassCardModifier
import cn.limpu.hita.ui.design.hitaStyleCardShape
import cn.limpu.hita.ui.design.hitaUsesMainBackdrop
import cn.limpu.hita.utils.ActivityUtils
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 「更多」页：只保留课表管理与四个二级目录入口。
 * 个人信息与公告只在侧边栏；原各分组条目进入对应独立二级页面。
 */
@AndroidEntryPoint
class NavigationFragment : Fragment() {

    @Inject lateinit var easRepository: EASRepository

    private val viewModel: NavigationViewModel by viewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        return ComposeView(requireContext()).apply {
            setContent {
                HitaComposeTheme {
                    val context = LocalContext.current
                    val easToken by easRepository.observeEasToken()
                        .observeAsState(easRepository.getEasToken())
                    NavigationScreen(
                        viewModel = viewModel,
                        loggedIn = easToken.isLogin(),
                        onOpenTimetableManager = { ActivityUtils.startTimetableManager(context) },
                        onOpenDirectory = { directory ->
                            val target = when (directory) {
                                MoreDirectory.FUNCTION_EXTENSION -> FunctionExtensionActivity::class.java
                                MoreDirectory.ACADEMIC_FUNCTIONS -> AcademicFunctionsActivity::class.java
                                MoreDirectory.COURSE_RESOURCES -> CourseResourcesActivity::class.java
                                MoreDirectory.SETTINGS -> SettingsFunctionsActivity::class.java
                            }
                            ActivityUtils.startActivity(context, target)
                        },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.startRefresh()
    }
}

@Composable
internal fun NavigationScreen(
    viewModel: NavigationViewModel,
    loggedIn: Boolean,
    onOpenTimetableManager: () -> Unit,
    onOpenDirectory: (MoreDirectory) -> Unit,
) {
    val tokens = HitaTheme.tokens
    val timetableCount by viewModel.timetableCountLiveData.observeAsState(0)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .background(
                if (hitaUsesMainBackdrop()) Color.Transparent
                else MaterialTheme.colorScheme.background,
            )
            .padding(bottom = 80.dp),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
    ) {
        // 课表管理保持原样不动；导入与好友课表都收纳在管理页内。
        ShortcutCard(
            title = stringResource(R.string.title_timetable_manager),
            subtitle = if (timetableCount == 0) {
                stringResource(R.string.no_timetable)
            } else {
                stringResource(R.string.timetable_count_format, timetableCount)
            },
            icon = R.drawable.ic_list,
            onClick = onOpenTimetableManager,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = tokens.spacing.lg)
                .height(80.dp),
        )
        NavigationGroup {
            MoreVisibilityPolicy.topDirectories(loggedIn).forEach { directory ->
                NavigationRow(
                    icon = directory.iconRes,
                    title = stringResource(directory.titleRes),
                    onClick = { onOpenDirectory(directory) },
                )
            }
        }
        Spacer(modifier = Modifier.height(tokens.spacing.xl))
    }
}

@Composable
private fun ShortcutCard(
    title: String,
    subtitle: String,
    icon: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = HitaTheme.tokens
    val cardShape = hitaStyleCardShape(tokens.radius.lg, 14.dp)
    Card(
        modifier = modifier
            .hitaGlassCardModifier(cardShape, elevation = 10.dp)
            .clickable(onClick = onClick),
        shape = cardShape,
        colors = hitaGlassCardColors(glassAlpha = 0.44f),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = hitaGlassCardBorder(alpha = 0.28f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = tokens.spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleIcon(icon = icon)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = tokens.spacing.md),
            ) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = tokens.spacing.xs),
                )
            }
        }
    }
}
