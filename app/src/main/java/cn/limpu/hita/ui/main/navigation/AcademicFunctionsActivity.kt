package cn.limpu.hita.ui.main.navigation

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import cn.limpu.hita.R
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.canImportOpenLab
import cn.limpu.hita.ui.credit.CreditStatsActivity
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.eas.catalog.ShenzhenCourseCatalogActivity
import cn.limpu.hita.ui.eas.catalog.CourseCatalogMode
import cn.limpu.hita.ui.eas.catalog.courseCatalogMode
import cn.limpu.hita.ui.eas.classroom.EmptyClassroomActivity
import cn.limpu.hita.ui.eas.exam.ExamActivity
import cn.limpu.hita.ui.eas.grade.ShenzhenGradeAnalysisActivity
import cn.limpu.hita.ui.eas.imp.OpenLabImportActivity
import cn.limpu.hita.ui.eas.login.PopUpLoginEAS
import cn.limpu.hita.ui.eas.score.ScoreInquiryActivity
import cn.limpu.hita.utils.ActivityUtils
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** 「教务功能」二级目录：保留原教务功能全部入口，去掉条目小字说明。 */
@AndroidEntryPoint
class AcademicFunctionsActivity : AppCompatActivity() {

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
                        title = stringResource(R.string.navi_jw_title),
                        onBack = { finish() },
                    ) {
                        NavigationGroup {
                            NavigationRow(
                                icon = R.drawable.ic_baseline_today_24,
                                title = stringResource(R.string.ade_exam),
                                onClick = { openExam() },
                            )
                            NavigationRow(
                                icon = R.drawable.ic_baseline_format_list_bulleted_24,
                                title = stringResource(R.string.jw_tabs_cj),
                                onClick = { ActivityUtils.startActivity(context, ScoreInquiryActivity::class.java) },
                            )
                            if (easToken.campus == EASToken.Campus.SHENZHEN) {
                                NavigationRow(
                                    icon = R.drawable.ic_baseline_format_list_bulleted_24,
                                    title = "个人成绩明细",
                                    onClick = { ActivityUtils.startActivity(context, ShenzhenGradeAnalysisActivity::class.java) },
                                )
                            }
                            NavigationRow(
                                icon = R.drawable.ic_baseline_location_city_24,
                                title = stringResource(R.string.shortcut_empty_classroom_short),
                                onClick = { ActivityUtils.startActivity(context, EmptyClassroomActivity::class.java) },
                            )
                            NavigationRow(
                                icon = R.drawable.ic_baseline_format_list_bulleted_24,
                                title = if (easToken.campus == EASToken.Campus.SHENZHEN) {
                                    "培养方案"
                                } else {
                                    stringResource(R.string.navi_credit_stats)
                                },
                                onClick = { ActivityUtils.startActivity(context, CreditStatsActivity::class.java) },
                            )
                            if (easToken.canImportOpenLab()) {
                                NavigationRow(
                                    icon = R.drawable.ic_import,
                                    title = stringResource(R.string.weihai_lab_import_entry),
                                    onClick = { ActivityUtils.startActivity(context, OpenLabImportActivity::class.java) },
                                )
                            }
                            easToken.courseCatalogMode()?.let { mode ->
                                val graduate = mode == CourseCatalogMode.WEIHAI_GRADUATE
                                NavigationRow(
                                    icon = R.drawable.ic_baseline_search_24,
                                    title = stringResource(
                                        if (graduate) R.string.graduate_catalog_entry_title
                                        else R.string.shenzhen_course_catalog_title
                                    ),
                                    onClick = {
                                        ActivityUtils.startActivity(context, ShenzhenCourseCatalogActivity::class.java)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        })
    }

    private fun openExam() {
        ActivityUtils.showEasVerifyWindow(
            this,
            easRepository,
            directTo = ExamActivity::class.java,
            onResponseListener = object : PopUpLoginEAS.OnResponseListener {
                override fun onSuccess(window: PopUpLoginEAS) {
                    ActivityUtils.startActivity(this@AcademicFunctionsActivity, ExamActivity::class.java)
                    window.dismiss()
                }

                override fun onFailed(window: PopUpLoginEAS) {}
            },
        )
    }
}
