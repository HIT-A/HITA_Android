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
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.links.UsefulLinksActivity
import cn.limpu.hita.utils.ActivityUtils
import cn.limpu.hita.utils.ActivityUtils.CourseResourceMode
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** 「课程资源」二级目录。 */
@AndroidEntryPoint
class CourseResourcesActivity : AppCompatActivity() {

    @Inject lateinit var easRepository: EASRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(ComposeView(this).apply {
            setContent {
                HitaComposeTheme {
                    val context = LocalContext.current
                    val easToken by easRepository.observeEasToken()
                        .observeAsState(easRepository.getEasToken())
                    MoreDirectoryScaffold(
                        title = stringResource(R.string.navi_course_resource_title),
                        onBack = { finish() },
                    ) {
                        NavigationGroup {
                            NavigationRow(
                                icon = R.drawable.ic_baseline_search_24,
                                title = stringResource(R.string.navi_course_lookup),
                                subtitle = stringResource(R.string.navi_course_lookup_sub),
                                onClick = {
                                    ActivityUtils.startCourseResourceSearchActivity(context, mode = CourseResourceMode.VIEW)
                                },
                            )
                            NavigationRow(
                                icon = R.drawable.ic_baseline_edit_24,
                                title = stringResource(R.string.navi_course_submit_pr),
                                subtitle = stringResource(R.string.navi_course_submit_pr_sub),
                                onClick = {
                                    ActivityUtils.startCourseResourceSearchActivity(context, mode = CourseResourceMode.SUBMIT)
                                },
                            )
                            if (easToken.isLogin()) {
                                NavigationRow(
                                    icon = R.drawable.ic_baseline_link_24,
                                    title = stringResource(R.string.navi_useful_links),
                                    subtitle = stringResource(R.string.navi_useful_links_sub),
                                    onClick = { ActivityUtils.startActivity(context, UsefulLinksActivity::class.java) },
                                )
                            }
                        }
                    }
                }
            }
        })
    }
}
