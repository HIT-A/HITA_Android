package cn.limpu.hita.ui.main.navigation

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
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.ui.campus.contacts.CampusContactsActivity
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.links.UsefulLinksActivity
import cn.limpu.hita.utils.ActivityUtils
import cn.limpu.hita.utils.ActivityUtils.CourseResourceMode
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** 「更多资源」二级目录：查询资源、提交资料 PR、实用网址与校园通讯录在同一分组卡片内紧密相连。 */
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
                        NavigationGroup(modifier = Modifier.testTag(TAG_RESOURCES_GROUP)) {
                            NavigationRow(
                                icon = R.drawable.ic_baseline_search_24,
                                title = stringResource(R.string.navi_course_lookup),
                                subtitle = stringResource(R.string.navi_course_lookup_sub),
                                onClick = {
                                    ActivityUtils.startCourseResourceSearchActivity(context, mode = CourseResourceMode.VIEW)
                                },
                                modifier = Modifier.testTag(TAG_LOOKUP_ROW),
                            )
                            NavigationRow(
                                icon = R.drawable.ic_baseline_edit_24,
                                title = stringResource(R.string.navi_course_submit_pr),
                                subtitle = stringResource(R.string.navi_course_submit_pr_sub),
                                onClick = {
                                    ActivityUtils.startCourseResourceSearchActivity(context, mode = CourseResourceMode.SUBMIT)
                                },
                                modifier = Modifier.testTag(TAG_PR_ROW),
                            )
                            if (MoreVisibilityPolicy.showUsefulLinks(easToken.isLogin())) {
                                NavigationRow(
                                    icon = R.drawable.ic_baseline_link_24,
                                    title = stringResource(R.string.navi_useful_links),
                                    subtitle = stringResource(R.string.navi_useful_links_sub),
                                    onClick = { ActivityUtils.startActivity(context, UsefulLinksActivity::class.java) },
                                    modifier = Modifier.testTag(TAG_LINKS_ROW),
                                )
                            }
                            if (MoreVisibilityPolicy.showCampusContacts(easToken.isLogin())) {
                                NavigationRow(
                                    icon = R.drawable.ic_baseline_local_phone_24,
                                    title = stringResource(R.string.campus_contacts_title),
                                    subtitle = stringResource(R.string.campus_contacts_entry_subtitle),
                                    onClick = {
                                        ActivityUtils.startActivity(context, CampusContactsActivity::class.java)
                                    },
                                    modifier = Modifier.testTag(TAG_CONTACTS_ROW),
                                )
                            }
                        }
                    }
                }
            }
        })
    }

    companion object {
        const val TAG_RESOURCES_GROUP = "more_resources_group"
        const val TAG_LOOKUP_ROW = "more_resources_lookup_row"
        const val TAG_PR_ROW = "more_resources_pr_row"
        const val TAG_LINKS_ROW = "more_resources_links_row"
        const val TAG_CONTACTS_ROW = "more_resources_contacts_row"
    }
}
