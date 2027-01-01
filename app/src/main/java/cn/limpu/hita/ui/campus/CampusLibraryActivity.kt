package cn.limpu.hita.ui.campus

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import cn.limpu.hita.R
import cn.limpu.hita.data.model.campus.CampusLibraryOpeningHour
import cn.limpu.hita.data.model.campus.CampusLibraryServiceGroup
import cn.limpu.hita.data.model.campus.CampusLibrarySiteConfig
import cn.limpu.hita.data.model.campus.CampusLibrarySnapshot
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.source.preference.CampusLibrarySnapshotStore
import cn.limpu.hita.data.source.web.campus.CampusLibraryInfoClient
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.design.hitaGlassCardBorder
import cn.limpu.hita.ui.design.hitaGlassCardColors
import cn.limpu.hita.ui.design.hitaGlassCardModifier
import dagger.hilt.android.AndroidEntryPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

data class CampusLibraryUiState(
    val snapshot: CampusLibrarySnapshot? = null,
    val loading: Boolean = false,
    val errorMessage: String? = null,
)

internal class CampusLibraryViewModel(
    context: Context,
    val campus: EASToken.Campus,
) : ViewModel() {
    private val appContext = context.applicationContext
    private val store = CampusLibrarySnapshotStore(appContext)
    private val client = CampusLibraryInfoClient()
    private val _state = MutableLiveData(CampusLibraryUiState(snapshot = store.load(campus)))
    val state: LiveData<CampusLibraryUiState> = _state
    private var job: Job? = null

    fun start() {
        if (_state.value?.snapshot != null && _state.value?.loading == true) return
        refresh()
    }

    fun refresh() {
        if (job?.isActive == true) return
        val previous = _state.value?.snapshot
        _state.value = CampusLibraryUiState(snapshot = previous, loading = true, errorMessage = null)
        job = viewModelScope.launch {
            try {
                val fetched = client.fetchSnapshot(campus)
                // 部分分区失败时保留该分区上一次成功的数据，不因单接口抖动清空可用信息。
                val merged = fetched.copy(
                    hours = if (fetched.hoursFailed && previous != null) previous.hours else fetched.hours,
                    notices = if (fetched.noticesFailed && previous != null) previous.notices else fetched.notices,
                )
                store.save(fetched)
                _state.value = CampusLibraryUiState(snapshot = merged, loading = false, errorMessage = null)
            } catch (e: Exception) {
                _state.value = CampusLibraryUiState(
                    snapshot = previous,
                    loading = false,
                    errorMessage = e.message ?: appContext.getString(R.string.campus_library_load_failed),
                )
            }
        }
    }

    class Factory(private val context: Context, private val campus: EASToken.Campus) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            CampusLibraryViewModel(context, campus) as T
    }
}

/** 本部/威海图书馆服务页：OPAC 检索、开放时间、公告与分组服务链接。仅对应校区已登录可进入。 */
@AndroidEntryPoint
class CampusLibraryActivity : AppCompatActivity() {

    @Inject lateinit var easRepository: EASRepository

    private fun resolveRequestedCampus(): EASToken.Campus {
        val raw = intent.getStringExtra(EXTRA_CAMPUS)
        return runCatching { EASToken.Campus.valueOf(raw.orEmpty()) }.getOrElse {
            easRepository.getEasToken().campus
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val campus = resolveRequestedCampus()
        val token = easRepository.getEasToken()
        if (!canDisplay(campus, token.campus, token.isLogin())) {
            Toast.makeText(this, R.string.campus_extension_wrong_campus, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val libraryVm = ViewModelProvider(
            this,
            CampusLibraryViewModel.Factory(applicationContext, campus),
        )[CampusLibraryViewModel::class.java]

        easRepository.observeEasToken().observe(this) { current ->
            if (isFinishing || current == null) return@observe
            if (!canDisplay(campus, current.campus, current.isLogin())) {
                Toast.makeText(this, R.string.campus_extension_wrong_campus, Toast.LENGTH_SHORT).show()
                finish()
            }
        }

        setContent {
            HitaComposeTheme {
                val initialState = libraryVm.state.value ?: CampusLibraryUiState()
                val state by libraryVm.state.observeAsState(initialState)
                CampusLibraryScreen(
                    campus = campus,
                    state = state,
                    onBack = { finish() },
                    onRefresh = { libraryVm.refresh() },
                )
            }
        }
        libraryVm.start()
    }

    companion object {
        const val EXTRA_CAMPUS = "campus"

        fun canDisplay(requested: EASToken.Campus, current: EASToken.Campus, loggedIn: Boolean): Boolean =
            loggedIn && requested == current && CampusLibrarySiteConfig.forCampus(requested) != null
    }
}

private enum class LibraryTab { SERVICES, HOURS, NOTICES }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CampusLibraryScreen(
    campus: EASToken.Campus,
    state: CampusLibraryUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val tokens = HitaTheme.tokens
    val config = CampusLibrarySiteConfig.forCampus(campus) ?: return
    var selectedTab by rememberSaveable { mutableIntStateOf(LibraryTab.SERVICES.ordinal) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val title = stringResource(
        if (campus == EASToken.Campus.BENBU) R.string.campus_library_title_benbu else R.string.campus_library_title_weihai,
    )
    val placeholder = stringResource(
        if (campus == EASToken.Campus.BENBU) R.string.campus_library_search_hint_benbu else R.string.campus_library_search_hint_weihai,
    )

    fun submitSearch() {
        val url = config.searchUrl(searchQuery) ?: return
        val activity = context as? android.app.Activity ?: return
        CampusLinkOpener.open(activity, title, url)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                            contentDescription = stringResource(R.string.today_back),
                            modifier = Modifier.rotate(180f),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !state.loading) {
                        if (state.loading) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.ic_baseline_settings_backup_restore_24),
                                contentDescription = stringResource(R.string.campus_library_refresh),
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            (context as? android.app.Activity)?.let { CampusLinkOpener.open(it, title, config.siteUrl) }
                        },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_link_24),
                            contentDescription = stringResource(R.string.campus_library_open_website),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (state.loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("campus_library_content"),
                contentPadding = PaddingValues(tokens.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(tokens.spacing.md),
            ) {
                item {
                    LibraryCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.campus_library_opac_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            state.snapshot?.fetchedAtMillis?.let { time ->
                                Text(
                                    stringResource(R.string.campus_library_updated_at, formatClock(time)),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text(placeholder, fontSize = 13.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.sm).testTag("campus_library_search_input"),
                        )
                        Button(
                            onClick = ::submitSearch,
                            enabled = searchQuery.trim().isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().padding(top = tokens.spacing.sm).testTag("campus_library_search_button"),
                        ) {
                            Text(stringResource(R.string.campus_library_search_button))
                        }
                        if (campus == EASToken.Campus.WEIHAI) {
                            Text(
                                stringResource(R.string.campus_library_weihai_network_hint),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = tokens.spacing.xs),
                            )
                        }
                    }
                }

                if (state.errorMessage != null) {
                    item {
                        ErrorBanner(message = state.errorMessage, onRetry = onRefresh)
                    }
                }

                val snapshot = state.snapshot
                val hours = snapshot?.hours.orEmpty()
                if (LibraryTab.entries[selectedTab] == LibraryTab.SERVICES && hours.isNotEmpty()) {
                    item {
                        LibraryCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(R.string.campus_library_hours_summary),
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 14.sp,
                                )
                                Spacer(modifier = Modifier.weight(1f))
                                TextButton(onClick = { selectedTab = LibraryTab.HOURS.ordinal }) {
                                    Text(stringResource(R.string.campus_library_all_hours_count, hours.size), fontSize = 12.sp)
                                }
                            }
                            hours.take(2).forEachIndexed { index, item ->
                                if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = tokens.spacing.xs))
                                HourItem(item)
                            }
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
                    ) {
                        FilterChip(
                            selected = selectedTab == LibraryTab.SERVICES.ordinal,
                            onClick = { selectedTab = LibraryTab.SERVICES.ordinal },
                            label = { Text(stringResource(R.string.campus_library_tab_services)) },
                            modifier = Modifier.weight(1f).testTag("library_tab_services"),
                        )
                        FilterChip(
                            selected = selectedTab == LibraryTab.HOURS.ordinal,
                            onClick = { selectedTab = LibraryTab.HOURS.ordinal },
                            label = { Text(stringResource(R.string.campus_library_tab_hours)) },
                            modifier = Modifier.weight(1f).testTag("library_tab_hours"),
                        )
                        FilterChip(
                            selected = selectedTab == LibraryTab.NOTICES.ordinal,
                            onClick = { selectedTab = LibraryTab.NOTICES.ordinal },
                            label = {
                                val count = snapshot?.notices?.size ?: 0
                                Text(if (count > 0) "${stringResource(R.string.campus_library_tab_notices)}($count)" else stringResource(R.string.campus_library_tab_notices))
                            },
                            modifier = Modifier.weight(1f).testTag("library_tab_notices"),
                        )
                    }
                }

                when (LibraryTab.entries[selectedTab]) {
                    LibraryTab.SERVICES -> {
                        items(config.serviceGroups, key = { it.id }) { group ->
                            ServiceGroupCard(group) { linkTitle, url ->
                                (context as? android.app.Activity)?.let { CampusLinkOpener.open(it, linkTitle, url) }
                            }
                        }
                    }
                    LibraryTab.HOURS -> {
                        if (snapshot?.hoursFailed == true && hours.isEmpty()) {
                            item { ErrorBanner(message = stringResource(R.string.campus_library_hours_load_failed), onRetry = onRefresh) }
                        } else if (hours.isEmpty() && !state.loading) {
                            item { EmptyHint(stringResource(R.string.campus_library_empty_hours)) }
                        } else {
                            item {
                                LibraryCard {
                                    hours.forEachIndexed { index, item ->
                                        if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = tokens.spacing.sm))
                                        HourItem(item)
                                    }
                                }
                            }
                        }
                    }
                    LibraryTab.NOTICES -> {
                        val notices = snapshot?.notices.orEmpty()
                        if (snapshot?.noticesFailed == true && notices.isEmpty()) {
                            item { ErrorBanner(message = stringResource(R.string.campus_library_notices_load_failed), onRetry = onRefresh) }
                        } else if (notices.isEmpty() && !state.loading) {
                            item { EmptyHint(stringResource(R.string.campus_library_empty_notices)) }
                        } else {
                            item {
                                LibraryCard {
                                    notices.forEachIndexed { index, notice ->
                                        if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    (context as? android.app.Activity)?.let {
                                                        CampusLinkOpener.open(it, notice.title, notice.url)
                                                    }
                                                }
                                                .padding(vertical = tokens.spacing.sm),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(notice.title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                                                if (notice.date.isNotBlank()) {
                                                    Text(
                                                        notice.date,
                                                        fontSize = 12.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(top = 2.dp),
                                                    )
                                                }
                                            }
                                            Icon(
                                                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryCard(content: @Composable () -> Unit) {
    val tokens = HitaTheme.tokens
    val shape = RoundedCornerShape(tokens.radius.lg)
    Card(
        modifier = Modifier.fillMaxWidth().hitaGlassCardModifier(shape),
        shape = shape,
        colors = hitaGlassCardColors(),
        border = hitaGlassCardBorder(),
        elevation = CardDefaults.cardElevation(0.dp),
    ) {
        Column(modifier = Modifier.padding(tokens.spacing.lg)) { content() }
    }
}

@Composable
private fun ServiceGroupCard(group: CampusLibraryServiceGroup, onOpen: (String, String) -> Unit) {
    val tokens = HitaTheme.tokens
    LibraryCard {
        Text(group.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        if (!group.subtitle.isNullOrBlank()) {
            Text(
                group.subtitle,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = tokens.spacing.xs),
            )
        }
        group.links.forEach { link ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(link.title, link.url) }
                    .padding(vertical = tokens.spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(link.title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                    Text(link.subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HourItem(item: CampusLibraryOpeningHour) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(item.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
        Text(item.detail, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun ErrorBanner(message: String, onRetry: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f)),
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, fontSize = 13.sp, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry) { Text(stringResource(R.string.homework_retry)) }
        }
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(text, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
}

private fun formatClock(millis: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
