package cn.limpu.hita.ui.eas.classroom

import cn.limpu.hita.data.model.classroom.BuildingItem
import cn.limpu.hita.data.model.classroom.ClassroomItem
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limpu.component.data.DataState
import cn.limpu.hita.R
import cn.limpu.hita.data.analytics.UsageAnalyticsClient
import cn.limpu.hita.data.analytics.UsageAnalyticsDimensions
import cn.limpu.hita.data.analytics.UsageAnalyticsEvent
import cn.limpu.hita.data.model.eas.TermItem
import cn.limpu.hita.ui.base.ComposeViewBinding
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.eas.EASActivity
import cn.limpu.hita.ui.eas.classroom.detail.EmptyClassroomDetailFragment
import cn.limpu.hita.utils.TermNameFormatter
import cn.limpu.hita.utils.TimeTools
import com.limpu.style.widgets.PopUpCheckableList
import dagger.hilt.android.AndroidEntryPoint
import cn.limpu.hita.ui.eas.AcademicRefreshFeedback
import cn.limpu.hita.ui.eas.academicRefreshFailure
import cn.limpu.hita.ui.eas.AcademicReloginButton

@AndroidEntryPoint
class EmptyClassroomActivity :
    EASActivity<EmptyClassroomViewModel, ComposeViewBinding>() {

    override val viewModel: EmptyClassroomViewModel by viewModels()
    override val supportsShenzhenApiLogin = true
    private var isRefreshing by mutableStateOf(false)
    private var waitingForSelection by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    override fun initViewBinding(): ComposeViewBinding {
        return ComposeViewBinding(ComposeView(this))
    }

    private fun bindLiveData() {
        fun onOptions(state: DataState<*>) {
            recoverAcademicSession(state)
            if (academicRefreshFailure(state) != null ||
                (state.state == DataState.STATE.SUCCESS && (state.data as? List<*>)?.isEmpty() == true)
            ) isRefreshing = false
        }
        viewModel.termsLiveData.observe(this, ::onOptions)
        viewModel.buildingsLiveData.observe(this, ::onOptions)
        fun selectionChanged() {
            waitingForSelection = true
            isRefreshing = true
        }
        viewModel.selectedBuildingLiveData.observe(this) { selectionChanged() }
        viewModel.selectedTermLiveData.observe(this) { selectionChanged() }
        viewModel.selectedWeekLiveData.observe(this) { selectionChanged() }
        viewModel.classroomLiveData.observe(this) {
            // NOTHING is the initial cache miss, not the end of the network request.
            if (it.state != DataState.STATE.NOTHING) {
                isRefreshing = it.state == DataState.STATE.LOADING
                if (!isRefreshing) waitingForSelection = false
            }
            recoverAcademicSession(it)
        }
    }

    override fun refresh() {
        isRefreshing = true
        viewModel.startRefresh()
    }

    override fun initViews() {
        super.initViews()
        bindLiveData()
        (binding.root as ComposeView).setContent {
            HitaComposeTheme() {
                EmptyClassroomScreen(
                    viewModel = viewModel,
                    isRefreshing = isRefreshing,
                    waitingForSelection = waitingForSelection,
                    getDisplayTermName = ::getDisplayTermName,
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onRefresh = ::refresh,
                    onRelogin = ::launchQueryLogin,
                    onPickTerm = { pickTerm() },
                    onPickBuilding = { pickBuilding() },
                    onPickWeek = { pickWeek() },
                    onOpenDetail = { classroom ->
                        val term = viewModel.selectedTermDisplay.current() ?: return@EmptyClassroomScreen
                        val week = viewModel.selectedWeekLiveData.value ?: return@EmptyClassroomScreen
                        val structure = viewModel.timetableStructureLiveData.value?.data
                            ?: return@EmptyClassroomScreen
                        EmptyClassroomDetailFragment(
                            term,
                            week,
                            classroom,
                            structure
                        ).show(supportFragmentManager, "detail")
                    }
                )
            }
        }
    }

    private fun pickTerm() {
        viewModel.termsLiveData.value?.data?.let { terms ->
            val filteredTerms = cn.limpu.hita.utils.TermUtils.filterTermsForStudent(
                terms,
                easRepository.getEasToken().grade
            )
            val names = filteredTerms.map { getDisplayTermName(it) }
            if (names.isEmpty()) return
            PopUpCheckableList<TermItem>()
                .setListData(names, filteredTerms)
                .setTitle(getString(R.string.pick_quety_term))
                .setOnConfirmListener(object : PopUpCheckableList.OnConfirmListener<TermItem> {
                    override fun OnConfirm(title: String?, key: TermItem) {
                        viewModel.selectTerm(key)
                    }
                }).show(supportFragmentManager, "terms")
        }
    }

    private fun pickBuilding() {
        viewModel.buildingsLiveData.value?.data?.let { buildings ->
            val names = buildings.mapNotNull { it.name }
            if (names.isEmpty()) return
            PopUpCheckableList<BuildingItem>()
                .setListData(names, buildings)
                .setTitle(getString(R.string.pick_query_building))
                .setOnConfirmListener(object : PopUpCheckableList.OnConfirmListener<BuildingItem> {
                    override fun OnConfirm(title: String?, key: BuildingItem) {
                        viewModel.selectBuilding(key)
                    }
                }).show(supportFragmentManager, "building")
        }
    }

    private fun pickWeek() {
        val names = (1..20).map { it.toString() }
        PopUpCheckableList<Int>()
            .setListData(names, (1..20).toList())
            .setTitle(getString(R.string.pick_query_week))
            .setOnConfirmListener(object : PopUpCheckableList.OnConfirmListener<Int> {
                override fun OnConfirm(title: String?, key: Int) {
                    viewModel.selectWeek(key)
                }
            }).show(supportFragmentManager, "weeks")
    }

    private fun getDisplayTermName(term: TermItem): String {
        return TermNameFormatter.fullTermName(term)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmptyClassroomScreen(
    viewModel: EmptyClassroomViewModel,
    isRefreshing: Boolean,
    waitingForSelection: Boolean,
    getDisplayTermName: (TermItem) -> String,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRelogin: () -> Unit,
    onPickTerm: () -> Unit,
    onPickBuilding: () -> Unit,
    onPickWeek: () -> Unit,
    onOpenDetail: (ClassroomItem) -> Unit
) {
    val tokens = HitaTheme.tokens
    val selectedTermDisplay by viewModel.selectedTermDisplay.observeAsState()
    val selectedTerm = selectedTermDisplay?.toTermItem()
    val selectedBuilding by viewModel.selectedBuildingLiveData.observeAsState()
    val selectedWeek by viewModel.selectedWeekLiveData.observeAsState()
    val termState by viewModel.termsLiveData.observeAsState()
    val buildingsState by viewModel.buildingsLiveData.observeAsState()
    val result by viewModel.classroomLiveData.observeAsState()
    val classroomState = result.takeUnless { waitingForSelection }
    val token by viewModel.easRepo.observeEasToken().observeAsState()
    val benbu = token?.isBenbuCampus() == true
    // Cached rooms arrive before the remote pages. Do not restart that query on a second tap.
    val refreshingCache = benbu && classroomState?.fromCache == true && !classroomState.refreshFailed
    val structureState by viewModel.timetableStructureLiveData.observeAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars)
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.label_activity_empty_classroom),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.rotate(180f)
                    )
                }
            },
            actions = {
                AcademicReloginButton(onRelogin)
                IconButton(onClick = onRefresh, enabled = !refreshingCache) {
                    if (isRefreshing || refreshingCache) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_settings_backup_restore_24),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background
            )
        )
        FilterBar(
            building = selectedBuilding?.name.orEmpty(),
            term = selectedTerm?.let(getDisplayTermName).orEmpty(),
            week = selectedWeek,
            onPickBuilding = onPickBuilding,
            onPickTerm = onPickTerm,
            onPickWeek = onPickWeek
        )
        // Apply the same order to cached and fresh data. Keep each room's own occupancy details.
        val classrooms = remember(classroomState, benbu) {
            val rooms = classroomState?.data.orEmpty()
            if (benbu) sortBenbuClassrooms(rooms) else rooms
        }
        if (benbu && classrooms.isNotEmpty()) {
            Text(
                text = stringResource(
                    if (classroomState?.fromCache == true) R.string.empty_classroom_cached_count
                    else R.string.empty_classroom_count,
                    classrooms.size
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
        academicRefreshFailure(classroomState, termState, buildingsState)?.let {
            AcademicRefreshFeedback(it, onRefresh, onRelogin = null)
        }
        val minute by produceState(initialValue = System.currentTimeMillis() / 60_000L) {
            while (true) {
                delay(60_000L - System.currentTimeMillis() % 60_000L)
                value = System.currentTimeMillis() / 60_000L
            }
        }
        val current = remember(structureState, minute) {
            structureState?.data?.let(TimeTools::getCurrentScheduleNumber)
        }
        val dow = remember(minute) { TimeTools.getDow(System.currentTimeMillis()) }
        val minWidth = (150 * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
        Box(modifier = Modifier.fillMaxSize()) {
            key(selectedBuilding?.id, selectedTermDisplay, selectedWeek) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minWidth),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(tokens.spacing.sm)
                ) {
                    // Room names can repeat. Calculate only visible rows, keyed by the response
                    // because ClassroomItem.equals deliberately ignores scheduleList.
                    itemsIndexed(classrooms, key = { index, room -> "$index:${room.id}" }) { _, classroom ->
                        val status = remember(classroomState, current, dow) {
                            getClassroomState(classroom, current, dow)
                        }
                        EmptyClassroomCard(classroom, status) { onOpenDetail(classroom) }
                    }
                }
            }
            if (isRefreshing && classrooms.isEmpty()) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun FilterBar(
    building: String,
    term: String,
    week: Int?,
    onPickBuilding: () -> Unit,
    onPickTerm: () -> Unit,
    onPickWeek: () -> Unit
) {
    val tokens = HitaTheme.tokens
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.spacing.sm),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = tokens.spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChipText(
                text = building.ifBlank { stringResource(R.string.load_failed) },
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.Start,
                onClick = onPickBuilding
            )
            FilterChipText(
                text = term.ifBlank { stringResource(R.string.load_failed) },
                modifier = Modifier.weight(1.7f),
                horizontalAlignment = Alignment.CenterHorizontally,
                onClick = onPickTerm
            )
            FilterChipText(
                text = week?.let { stringResource(R.string.week_title, it) }
                    ?: stringResource(R.string.load_failed),
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.End,
                onClick = onPickWeek
            )
        }
    }
    Spacer(modifier = Modifier.height(tokens.spacing.sm))
}

@Composable
private fun FilterChipText(
    text: String,
    modifier: Modifier,
    horizontalAlignment: Alignment.Horizontal,
    onClick: () -> Unit
) {
    val tokens = HitaTheme.tokens
    Row(
        modifier = modifier
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 3.dp, vertical = tokens.spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(3.dp, horizontalAlignment),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f, fill = false)
        )
        Icon(
            painter = painterResource(R.drawable.ic_expand),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(12.dp)
        )
    }
}

@Composable
private fun EmptyClassroomCard(
    classroom: ClassroomItem,
    state: String,
    onClick: () -> Unit
) {
    val tokens = HitaTheme.tokens
    val isFree = state == "空闲"
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(tokens.spacing.sm)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = classroom.name,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                modifier = Modifier.weight(1f)
            )
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (isFree) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                }
            ) {
                Text(
                    text = state,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(
                        horizontal = 7.dp,
                        vertical = tokens.spacing.xs
                    ),
                    color = if (isFree) MaterialTheme.colorScheme.primary else Color.Gray,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

private val roomDigits = Regex("[0-9]+")

internal fun sortBenbuClassrooms(rooms: List<ClassroomItem>): List<ClassroomItem> =
    rooms.map { room -> roomDigits.replace(room.name) { it.value.padStart(10, '0') } to room }
        .sortedBy { it.first }
        .map { it.second }

internal fun getClassroomState(data: ClassroomItem, current: Int?, currentDow: Int): String {
    if (current == null) return "未知"
    val next = current + if (current % 10 == 5) 5 else 10
    var soon = false
    for (entry in data.scheduleList) {
        if (entry.optInt("XQJ") != currentDow) continue
        val period = entry.optInt("XJ") * 10
        if (period != current && period != next) continue
        if (entry.optString("JYBJ").isBlank() && entry.optString("PKBJ").isBlank()) continue
        if (period == current) return "被占"
        soon = true
    }
    return if (soon) "将占" else "空闲"
}
