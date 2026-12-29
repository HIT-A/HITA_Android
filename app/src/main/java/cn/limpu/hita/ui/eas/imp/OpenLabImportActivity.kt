package cn.limpu.hita.ui.eas.imp

import android.os.Bundle
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.OpenLabImportRepository
import cn.limpu.hita.data.repository.OpenLabImportRepository.Account
import cn.limpu.hita.data.repository.OpenLabImportRepository.Plan
import cn.limpu.hita.data.repository.OpenLabImportRepository.Target
import cn.limpu.hita.data.source.web.eas.OpenLabLesson
import cn.limpu.hita.data.work.CourseReminderScheduler
import cn.limpu.hita.feature.livecourse.scheduler.LiveCourseScheduler
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.main.navigation.NavigationGroup
import cn.limpu.hita.ui.main.navigation.NavigationRow
import cn.limpu.hita.ui.widgets.WidgetUtils
import dagger.hilt.android.AndroidEntryPoint
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@AndroidEntryPoint
class OpenLabImportActivity : AppCompatActivity() {
    @Inject internal lateinit var importer: OpenLabImportRepository
    @Inject lateinit var easRepository: EASRepository

    // Only in-process instrumentation can change the site; intent extras cannot supply URLs.
    internal var site = OpenLabSite.SCHOOL
    private var account: Account? = null
    private var portal by mutableStateOf<OpenLabPortal?>(null)
    private var page by mutableStateOf<Page>(Page.Loading)
    private var work: Job? = null

    private sealed interface Page {
        data object Loading : Page
        data object Start : Page
        data object Login : Page
        data object NoTable : Page
        data class Centers(val names: List<String>) : Page
        data class Preview(val read: OpenLabPortal.State.Read, val targets: List<Target>, val plan: Plan) : Page
        data class Done(val count: Int, val target: Target) : Page
        data class Message(@StringRes val label: Int, val retry: Boolean) : Page
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        account = importer.account()
        setContentView(ComposeView(this).apply { setContent { HitaComposeTheme { Screen(page) } } })
        lifecycleScope.launch {
            easRepository.querySessions.collect {
                if (account != null && account != importer.account()) {
                    work?.cancel()
                    closePortal()
                    account = null
                    page = Page.Message(R.string.weihai_lab_account_changed, false)
                }
            }
        }
        checkTarget()
    }

    override fun onResume() {
        super.onResume()
        if (page == Page.NoTable) checkTarget()
    }

    override fun onDestroy() {
        closePortal()
        super.onDestroy()
    }

    private fun checkTarget() = runRead {
        page = if (importer.targets(it).isEmpty()) Page.NoTable else Page.Start
    }

    private fun runRead(action: suspend (Account) -> Unit) {
        val owner = account
        if (owner == null) {
            page = Page.Message(R.string.weihai_lab_ineligible, false)
            return
        }
        work?.cancel()
        page = Page.Loading
        work = lifecycleScope.launch {
            try {
                action(owner)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                page = Page.Message(R.string.weihai_lab_stale, true)
            }
        }
    }

    private fun openPortal() {
        closePortal()
        if (account == null || account != importer.account()) {
            page = Page.Message(R.string.weihai_lab_ineligible, false)
            return
        }
        page = Page.Loading
        try {
            val browser = OpenLabPortal(this, site, lifecycleScope, ::onPortalState)
            portal = browser
            browser.start()
        } catch (_: RuntimeException) {
            closePortal()
            page = Page.Message(R.string.weihai_lab_browser_update, true)
        }
    }

    private fun onPortalState(state: OpenLabPortal.State) {
        when (state) {
            OpenLabPortal.State.Loading -> page = Page.Loading
            OpenLabPortal.State.Login -> page = Page.Login
            is OpenLabPortal.State.Centers -> page = Page.Centers(state.names)
            is OpenLabPortal.State.Failed -> {
                closePortal()
                page = Page.Message(state.message, true)
            }
            is OpenLabPortal.State.Read -> {
                closePortal()
                if (state.lessons.isEmpty()) page = Page.Message(R.string.weihai_lab_empty, true)
                else runRead { owner ->
                    val targets = importer.targets(owner, state.lessons)
                    val target = targets.firstOrNull()
                    page = if (target == null) Page.Message(R.string.weihai_lab_no_matching_term, true)
                    else Page.Preview(state, targets, importer.preview(owner, target.id, state.platform, state.lessons))
                }
            }
        }
    }

    private fun chooseTarget(preview: Page.Preview, target: Target) = runRead { owner ->
        page = preview.copy(plan = importer.preview(owner, target.id, preview.read.platform, preview.read.lessons))
    }

    private fun confirm(plan: Plan) = runRead { owner ->
        val count = importer.apply(owner, plan)
        page = Page.Done(count, plan.target)
        // Persistence already committed; a failed refresh must not turn success into an invitation to retry.
        runCatching { WidgetUtils.sendRefreshToAll(application) }
        runCatching { CourseReminderScheduler.autoSchedule(application) }
        runCatching { LiveCourseScheduler.autoSchedule(application) }
    }

    private fun closePortal() {
        val current = portal
        portal = null
        current?.close()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen(state: Page) {
        Scaffold(topBar = {
            TopAppBar(title = { Text(stringResource(R.string.weihai_lab_import_entry)) }, navigationIcon = {
                IconButton(onClick = { finish() }) {
                    Icon(painterResource(androidx.appcompat.R.drawable.abc_ic_ab_back_material), stringResource(R.string.today_back))
                }
            })
        }) { inset ->
            Box(Modifier.fillMaxSize().padding(inset).clipToBounds()) {
                portal?.let { active ->
                    val showing = state == Page.Login
                    AndroidView(
                        factory = { active.web },
                        modifier = if (showing) Modifier.fillMaxSize().padding(top = 48.dp)
                        else Modifier.fillMaxSize().offset(x = (-10000).dp),
                        update = {
                            it.importantForAccessibility = if (showing) android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                            else android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        },
                    )
                }
                when (state) {
                    Page.Loading -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.weihai_lab_loading))
                    }
                    Page.Login -> Text(stringResource(R.string.weihai_lab_login), Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                    Page.Start -> Message(R.string.weihai_lab_intro, R.string.weihai_lab_open_platform, ::openPortal)
                    Page.NoTable -> Message(R.string.weihai_lab_no_table, R.string.title_import_timetable) {
                        if (intent.getBooleanExtra(EXTRA_FROM_TIMETABLE_IMPORT, false)) finish()
                        else startActivity(android.content.Intent(this@OpenLabImportActivity, ImportTimetableActivity::class.java))
                    }
                    is Page.Centers -> LazyColumn(Modifier.fillMaxSize()) {
                        item { Text(stringResource(R.string.weihai_lab_choose_center), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium) }
                        item {
                            NavigationGroup {
                                state.names.forEach { name ->
                                    NavigationRow(R.drawable.ic_import, name.removeSuffix("教学中心"), onClick = { portal?.choose(name) })
                                }
                            }
                        }
                    }
                    is Page.Preview -> Preview(state)
                    is Page.Done -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(stringResource(R.string.weihai_lab_done, state.count, state.target.name))
                        Button(onClick = { finish() }) { Text(stringResource(R.string.weihai_lab_finish)) }
                    }
                    is Page.Message -> Message(state.label, if (state.retry) R.string.weihai_lab_retry else null, ::checkTarget)
                }
            }
        }
    }

    @Composable
    private fun Message(@StringRes label: Int, @StringRes action: Int?, perform: () -> Unit) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(label))
            if (action != null) Button(onClick = perform) { Text(stringResource(action)) }
        }
    }

    @Composable
    private fun Preview(state: Page.Preview) {
        val plan = state.plan
        Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(stringResource(R.string.weihai_lab_target, plan.target.name), style = MaterialTheme.typography.titleMedium)
                        state.targets.filter { it.id != plan.target.id }.forEach { target ->
                            TextButton(onClick = { chooseTarget(state, target) }) {
                                Text(stringResource(R.string.weihai_lab_change_target, target.name))
                            }
                        }
                        Text(stringResource(R.string.weihai_lab_preview_count, plan.rows.size, plan.skipped))
                    }
                }
                items(plan.rows) { row ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val lesson = row.lesson
                        Text(lesson.name, style = MaterialTheme.typography.titleMedium)
                        Text(formatTime(lesson))
                        val place = listOf(lesson.lab, lesson.address, lesson.seat.takeIf(String::isNotEmpty)?.let {
                            stringResource(R.string.weihai_lab_seat, it)
                        }.orEmpty()).filter(String::isNotEmpty).distinct().joinToString(" · ")
                        if (place.isNotEmpty()) Text(place)
                        val action = when (row.action) {
                            OpenLabImportRepository.Action.ADD -> R.string.weihai_lab_add
                            OpenLabImportRepository.Action.UPDATE -> R.string.weihai_lab_update
                            OpenLabImportRepository.Action.PRESENT -> R.string.weihai_lab_present
                            OpenLabImportRepository.Action.LOCAL_EDIT -> R.string.weihai_lab_keep_edit
                        }
                        Text(stringResource(action), color = MaterialTheme.colorScheme.primary)
                        if (lesson.estimated) Text(stringResource(R.string.weihai_lab_estimated))
                        row.conflict?.let { Text(stringResource(R.string.weihai_lab_conflict, it), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            if (plan.changed > 0) {
                Button(onClick = { confirm(plan) }, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(stringResource(R.string.weihai_lab_confirm, plan.changed))
                }
            } else {
                TextButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(stringResource(R.string.weihai_lab_finish))
                }
            }
        }
    }

    private fun formatTime(lesson: OpenLabLesson): String {
        val zone = ZoneId.systemDefault()
        val start = Instant.ofEpochMilli(lesson.start).atZone(zone)
        val end = Instant.ofEpochMilli(lesson.end).atZone(zone)
        return "${DATE_TIME.format(start)}–${CLOCK.format(end)}"
    }

    companion object {
        internal const val EXTRA_FROM_TIMETABLE_IMPORT = "from_timetable_import"
        private val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
        private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
