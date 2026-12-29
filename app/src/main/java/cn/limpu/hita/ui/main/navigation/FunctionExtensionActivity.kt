package cn.limpu.hita.ui.main.navigation

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.ui.campus.CampusCardActivity
import cn.limpu.hita.ui.campus.LabCenterActivity
import cn.limpu.hita.ui.campus.SilentPodActivity
import cn.limpu.hita.ui.campus.UniversityTownLibraryActivity
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.main.MainTab
import cn.limpu.hita.utils.ActivityUtils
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** 「功能扩展」二级目录：合并原「扩展」入口与「底部功能」入口。 */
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
                            NavigationGroup(title = stringResource(R.string.more_extension_group_title)) {
                                campusExtensions.forEach { extension ->
                                    NavigationRow(
                                        icon = extension.iconRes,
                                        title = stringResource(extension.titleRes),
                                        onClick = {
                                            val target = when (extension) {
                                                CampusExtension.CAMPUS_CARD -> CampusCardActivity::class.java
                                                CampusExtension.SILENT_POD -> SilentPodActivity::class.java
                                                CampusExtension.LIBRARY -> UniversityTownLibraryActivity::class.java
                                                CampusExtension.LAB_CENTER -> LabCenterActivity::class.java
                                            }
                                            ActivityUtils.startActivity(context, target)
                                        },
                                    )
                                }
                            }
                        }
                        NavigationGroup {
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
}
