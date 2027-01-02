package cn.limpu.hita.ui.main.navigation

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.ui.campus.CampusCardActivity
import cn.limpu.hita.ui.campus.CampusLibraryActivity
import cn.limpu.hita.ui.campus.CampusPortalCardActivity
import cn.limpu.hita.ui.campus.LabCenterActivity
import cn.limpu.hita.ui.campus.SilentPodActivity
import cn.limpu.hita.ui.campus.UniversityTownLibraryActivity
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.evaluation.TeachingEvaluationActivity
import cn.limpu.hita.ui.main.MainTab
import cn.limpu.hita.utils.ActivityUtils
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 「功能扩展」二级目录。
 *
 * 分组顺序（每组均为独立卡片，组间间距由 MoreDirectoryScaffold 的 spacedBy 统一给出）：
 * 1. 当前校区的扩展组（深圳四项 / 本部校园卡+图书馆 / 威海校园卡+图书馆；未登录不显示）；
 * 2. 评教组（仅深圳已登录，位于上方校区扩展组与下方底部功能组之间，上下各隔出与原有分组相同的间距）；
 * 3. 底部「底部功能」组。
 */
@AndroidEntryPoint
class FunctionExtensionActivity : AppCompatActivity() {

    @Inject lateinit var easRepository: EASRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(ComposeView(this).apply {
            setContent {
                HitaComposeTheme {
                    val context = LocalContext.current
                    val easToken by easRepository.observeEasToken()
                        .observeAsState(easRepository.getEasToken())
                    val campusExtensions = CampusExtension.available(
                        campus = easToken.campus,
                        loggedIn = easToken.isLogin(),
                    )
                    MoreDirectoryScaffold(
                        title = stringResource(R.string.more_dir_function_extension),
                        onBack = { finish() },
                    ) {
                        if (campusExtensions.isNotEmpty()) {
                            NavigationGroup(
                                title = stringResource(R.string.more_extension_group_title),
                                modifier = Modifier.testTag(TAG_CAMPUS_GROUP),
                            ) {
                                campusExtensions.forEach { extension ->
                                    NavigationRow(
                                        icon = extension.iconRes,
                                        title = stringResource(extension.titleRes),
                                        onClick = { context.startActivity(intentForExtension(context, extension)) },
                                    )
                                }
                            }
                        }

                        if (MoreVisibilityPolicy.showTeachingEvaluation(easToken.isLogin(), easToken.campus)) {
                            NavigationGroup(modifier = Modifier.testTag(TAG_TEACHING_EVAL_GROUP)) {
                                NavigationRow(
                                    icon = R.drawable.ic_bc_score,
                                    title = stringResource(R.string.teaching_evaluation_title),
                                    onClick = {
                                        context.startActivity(Intent(context, TeachingEvaluationActivity::class.java))
                                    },
                                    modifier = Modifier.testTag(TAG_TEACHING_EVAL_ROW),
                                )
                            }
                        }

                        NavigationGroup(modifier = Modifier.testTag(TAG_BOTTOM_FEATURES_GROUP)) {
                            NavigationRow(
                                icon = R.drawable.ic_menu_settings,
                                title = stringResource(R.string.more_features_title),
                                subtitle = MoreNavigationModel.bottomFeaturesSummary(
                                    homeworkLabel = stringResource(R.string.title_homework),
                                    infoLabel = stringResource(R.string.title_blog),
                                    agentLabel = stringResource(R.string.title_agent),
                                    infoVisible = MainTab.showsInfo(easToken),
                                    separator = stringResource(R.string.more_features_subtitle_separator),
                                ),
                                onClick = {
                                    ActivityUtils.startActivity(context, MoreFeaturesActivity::class.java)
                                },
                            )
                        }
                    }
                }
            }
        })
    }

    private fun intentForExtension(context: android.content.Context, extension: CampusExtension): Intent = when (extension) {
        CampusExtension.CAMPUS_CARD -> Intent(context, CampusCardActivity::class.java)
        CampusExtension.SILENT_POD -> Intent(context, SilentPodActivity::class.java)
        CampusExtension.LIBRARY -> Intent(context, UniversityTownLibraryActivity::class.java)
        CampusExtension.LAB_CENTER -> Intent(context, LabCenterActivity::class.java)
        CampusExtension.BENBU_CAMPUS_CARD -> Intent(context, CampusPortalCardActivity::class.java)
            .putExtra(CampusPortalCardActivity.EXTRA_CAMPUS, EASToken.Campus.BENBU.name)
        CampusExtension.BENBU_LIBRARY -> Intent(context, CampusLibraryActivity::class.java)
            .putExtra(CampusLibraryActivity.EXTRA_CAMPUS, EASToken.Campus.BENBU.name)
        CampusExtension.WEIHAI_CAMPUS_CARD -> Intent(context, CampusPortalCardActivity::class.java)
            .putExtra(CampusPortalCardActivity.EXTRA_CAMPUS, EASToken.Campus.WEIHAI.name)
        CampusExtension.WEIHAI_LIBRARY -> Intent(context, CampusLibraryActivity::class.java)
            .putExtra(CampusLibraryActivity.EXTRA_CAMPUS, EASToken.Campus.WEIHAI.name)
    }

    companion object {
        const val TAG_CAMPUS_GROUP = "more_extension_campus_group"
        const val TAG_TEACHING_EVAL_GROUP = "more_extension_teaching_eval_group"
        const val TAG_TEACHING_EVAL_ROW = "more_extension_teaching_eval_row"
        const val TAG_BOTTOM_FEATURES_GROUP = "more_extension_bottom_features_group"
    }
}
