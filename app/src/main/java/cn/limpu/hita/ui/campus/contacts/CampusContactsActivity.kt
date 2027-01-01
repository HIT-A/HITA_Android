package cn.limpu.hita.ui.campus.contacts

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import cn.limpu.hita.R
import cn.limpu.hita.data.contacts.CampusContactsDirectory
import cn.limpu.hita.data.contacts.CampusContactsRepository
import cn.limpu.hita.data.contacts.CampusContactsSearch
import cn.limpu.hita.data.contacts.ContactCategory
import cn.limpu.hita.data.contacts.ContactPersonMatch
import cn.limpu.hita.data.contacts.ContactsCampus
import cn.limpu.hita.data.contacts.ContactsSearchIndex
import cn.limpu.hita.data.contacts.EmergencyHotline
import cn.limpu.hita.data.contacts.mailtoUriForEmail
import cn.limpu.hita.data.contacts.telUriForPhone
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** 「校园通讯录」速查页：仅登录后可访问，只展示当前登录校区所属的离线通讯录数据。 */
@AndroidEntryPoint
class CampusContactsActivity : AppCompatActivity() {

    @Inject lateinit var easRepository: EASRepository
    @Inject lateinit var contactsRepository: CampusContactsRepository

    // 测试可通过替换回调捕获外跳动作，生产默认为系统拨号/浏览器/邮件 Intent。
    internal var dialAction: ((String) -> Unit)? = null
    internal var urlAction: ((String) -> Unit)? = null
    internal var emailAction: ((String) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!easRepository.getEasToken().isLogin()) {
            finish()
            return
        }
        setContentView(androidx.compose.ui.platform.ComposeView(this).apply {
            setContent {
                HitaComposeTheme {
                    val initialToken = remember { easRepository.getEasToken() }
                    val easToken by easRepository.observeEasToken().observeAsState(initialToken)
                    if (!easToken.isLogin()) {
                        androidx.compose.runtime.LaunchedEffect(Unit) { finish() }
                    } else {
                        val campus = ContactsCampus.fromEastCampus(easToken.campus)
                        val directory = remember(campus) { contactsRepository.directory(campus) }
                        key(campus) {
                            CampusContactsScreen(
                                directory = directory,
                                onBack = { finish() },
                                onDial = ::performDial,
                                onOpenUrl = ::performOpenUrl,
                                onOpenEmail = ::performOpenEmail,
                                onCopy = ::copyToClipboard,
                            )
                        }
                    }
                }
            }
        })
    }

    private fun performDial(phone: String) {
        dialAction?.let {
            it(phone)
            return
        }
        val telUri = telUriForPhone(phone) ?: return
        runCatching {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse(telUri)))
        }.onFailure {
            Toast.makeText(this, R.string.campus_contacts_no_phone_open_dialer, Toast.LENGTH_SHORT).show()
        }
    }

    private fun performOpenUrl(url: String) {
        urlAction?.let {
            it(url)
            return
        }
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            copyToClipboard(url, getString(R.string.campus_contacts_copy_link))
        }
    }

    private fun performOpenEmail(email: String) {
        emailAction?.let {
            it(email)
            return
        }
        val mailtoUri = mailtoUriForEmail(email) ?: return
        runCatching {
            startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(mailtoUri)))
        }.onFailure {
            copyToClipboard(email, getString(R.string.campus_contacts_copy_email))
        }
    }

    private fun copyToClipboard(value: String, label: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("campus_contact", value))
        Toast.makeText(this, getString(R.string.campus_contacts_copy_done, label), Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CampusContactsScreen(
    directory: CampusContactsDirectory,
    onBack: () -> Unit,
    onDial: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenEmail: (String) -> Unit,
    onCopy: (String, String) -> Unit,
) {
    val tokens = HitaTheme.tokens
    var query by rememberSaveable { mutableStateOf("") }
    var selectedCategoryRaw by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedDepartmentId by rememberSaveable { mutableStateOf<String?>(null) }
    var activeHotlineId by rememberSaveable { mutableStateOf<String?>(null) }
    var activePersonKey by rememberSaveable { mutableStateOf<String?>(null) }

    val selectedCategory = selectedCategoryRaw?.let(ContactCategory::fromRaw)
    val searchIndex = remember(directory) { ContactsSearchIndex.build(directory) }
    val trimmedQuery = query.trim()
    val isSearching = trimmedQuery.isNotEmpty()
    val detailDepartment = directory.findDepartment(selectedDepartmentId)
    val activeHotline = activeHotlineId?.let { id ->
        directory.emergencyHotlines.firstOrNull { it.id == id }
    }
    val activePerson: ContactPersonMatch? = activePersonKey?.let { keyString ->
        val parts = keyString.split("|", limit = 2)
        if (parts.size == 2) {
            val dept = directory.findDepartment(parts[0])
            val entry = dept?.entries?.firstOrNull { it.id == parts[1] }
            if (dept != null && entry != null) ContactPersonMatch(dept, entry, 1) else null
        } else {
            null
        }
    }

    BackHandler(enabled = detailDepartment != null) { selectedDepartmentId = null }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(detailDepartment?.shortName ?: stringResource(R.string.campus_contacts_title))
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (detailDepartment != null) selectedDepartmentId = null else onBack()
                        },
                    ) {
                        Icon(
                            painter = painterResource(androidx.appcompat.R.drawable.abc_ic_ab_back_material),
                            contentDescription = stringResource(R.string.today_back),
                        )
                    }
                },
                actions = {
                    val overviewUrl = detailDepartment?.sourceUrl ?: directory.directoryUrl
                    if (overviewUrl.isNotBlank()) {
                        IconButton(onClick = { onOpenUrl(overviewUrl) }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_baseline_link_24),
                                contentDescription = stringResource(
                                    if (detailDepartment != null) R.string.campus_contacts_official_source
                                    else R.string.campus_contacts_official_overview,
                                ),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        if (detailDepartment != null) {
            DepartmentDetailListContent(
                department = detailDepartment,
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = tokens.spacing.xl),
                onDial = onDial,
                onCopy = onCopy,
                onOpenUrl = onOpenUrl,
                onOpenPerson = { match -> activePersonKey = "${match.department.id}|${match.entry.id}" },
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                CampusHeaderControls(
                    directory = directory,
                    query = query,
                    onQueryChange = { query = it },
                    selectedCategory = selectedCategory,
                    onCategoryChange = { category -> selectedCategoryRaw = category?.raw },
                )

                val searchResult = remember(directory, searchIndex, trimmedQuery, selectedCategory) {
                    CampusContactsSearch.search(
                        directory = directory,
                        index = searchIndex,
                        query = trimmedQuery.ifEmpty { null },
                        category = selectedCategory,
                        limit = null,
                    )
                }

                if (isSearching) {
                    SearchResultsList(
                        result = searchResult,
                        trimmedQuery = trimmedQuery,
                        onDial = onDial,
                        onOpenHotline = { hotline -> activeHotlineId = hotline.id },
                        onOpenDepartment = { dept -> selectedDepartmentId = dept.id },
                        onOpenPerson = { match ->
                            activePersonKey = "${match.department.id}|${match.entry.id}"
                        },
                    )
                } else {
                    BrowseHomeList(
                        directory = directory,
                        selectedCategory = selectedCategory,
                        onDial = onDial,
                        onCopy = onCopy,
                        onOpenHotline = { hotline -> activeHotlineId = hotline.id },
                        onOpenDepartment = { dept -> selectedDepartmentId = dept.id },
                    )
                }
            }
        }
    }

    activeHotline?.let { hotline ->
        ModalBottomSheet(
            onDismissRequest = { activeHotlineId = null },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            HotlineOptionsSheetContent(
                hotline = hotline,
                department = hotline.departmentId?.let(directory::findDepartment),
                onDial = onDial,
                onCopy = onCopy,
                onOpenUrl = onOpenUrl,
                onOpenDepartment = { dept ->
                    activeHotlineId = null
                    selectedDepartmentId = dept.id
                },
            )
        }
    }

    activePerson?.let { match ->
        ModalBottomSheet(
            onDismissRequest = { activePersonKey = null },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            PersonDetailSheetContent(
                match = match,
                onDial = onDial,
                onCopy = onCopy,
                onOpenEmail = onOpenEmail,
                onOpenDepartment = { dept ->
                    activePersonKey = null
                    selectedDepartmentId = dept.id
                },
            )
        }
    }
}

@Composable
private fun CampusHeaderControls(
    directory: CampusContactsDirectory,
    query: String,
    onQueryChange: (String) -> Unit,
    selectedCategory: ContactCategory?,
    onCategoryChange: (ContactCategory?) -> Unit,
) {
    val tokens = HitaTheme.tokens
    val availableCategories = remember(directory) {
        val present = directory.departments.map { it.category }.toSet()
        ContactCategory.entries.filter { it in present }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier.padding(start = tokens.spacing.lg, bottom = tokens.spacing.xs),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Text(
                text = directory.campusTitle,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = tokens.spacing.md, vertical = tokens.spacing.xs),
            )
        }

        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.xs),
            placeholder = {
                Text(
                    text = stringResource(R.string.campus_contacts_search_hint),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            textStyle = MaterialTheme.typography.bodyLarge,
            singleLine = true,
            leadingIcon = {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_search_24),
                    contentDescription = null,
                )
            },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_close_24),
                            contentDescription = stringResource(R.string.campus_contacts_clear_search),
                        )
                    }
                }
            } else {
                null
            },
            shape = MaterialTheme.shapes.large,
        )

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = tokens.spacing.lg, vertical = tokens.spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
        ) {
            item(key = "category_all") {
                FilterChip(
                    selected = selectedCategory == null,
                    onClick = { onCategoryChange(null) },
                    label = { Text(stringResource(R.string.campus_contacts_all)) },
                )
            }
            items(items = availableCategories, key = { it.raw }) { category ->
                FilterChip(
                    selected = selectedCategory == category,
                    onClick = { onCategoryChange(if (selectedCategory == category) null else category) },
                    label = { Text(stringResource(category.shortTitleRes)) },
                )
            }
        }

        if (query.isBlank() && directory.quickScenarios.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = tokens.spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
            ) {
                items(items = directory.quickScenarios, key = { it }) { scenario ->
                    SuggestionChip(
                        onClick = { onQueryChange(scenario) },
                        label = { Text(scenario, style = MaterialTheme.typography.bodyMedium) },
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowseHomeList(
    directory: CampusContactsDirectory,
    selectedCategory: ContactCategory?,
    onDial: (String) -> Unit,
    onCopy: (String, String) -> Unit,
    onOpenHotline: (EmergencyHotline) -> Unit,
    onOpenDepartment: (cn.limpu.hita.data.contacts.ContactDepartment) -> Unit,
) {
    val tokens = HitaTheme.tokens
    val categoryGroups = remember(directory, selectedCategory) {
        ContactCategory.entries.mapNotNull { category ->
            if (selectedCategory != null && category != selectedCategory) return@mapNotNull null
            val depts = directory.departments.filter { it.category == category }
            if (depts.isEmpty()) null else category to depts
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = tokens.spacing.xl),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.xs),
    ) {
        if (selectedCategory == null && directory.emergencyHotlines.isNotEmpty()) {
            item(key = "hotlines_header") {
                ContactSectionHeader(
                    title = stringResource(R.string.campus_contacts_hotlines),
                    trailing = stringResource(R.string.campus_contacts_hotlines_count, directory.emergencyHotlines.size),
                )
            }
            item(key = "hotlines_grid") {
                HotlineGrid(
                    hotlines = directory.emergencyHotlines,
                    onOpenHotline = onOpenHotline,
                    onDial = onDial,
                )
            }
        }

        categoryGroups.forEach { (category, departments) ->
            item(key = "category_header_${category.raw}") {
                ContactSectionHeader(
                    title = stringResource(category.titleRes),
                    trailing = stringResource(R.string.campus_contacts_dept_count, departments.size),
                )
            }
            items(items = departments, key = { it.id }) { department ->
                DepartmentRow(
                    department = department,
                    onOpen = { onOpenDepartment(department) },
                    onDial = onDial,
                )
            }
        }

        item(key = "campus_footer") {
            CampusInfoFooter(directory = directory, onDial = onDial, onCopy = onCopy)
        }
    }
}

@Composable
private fun SearchResultsList(
    result: cn.limpu.hita.data.contacts.ContactsSearchResult,
    trimmedQuery: String,
    onDial: (String) -> Unit,
    onOpenHotline: (EmergencyHotline) -> Unit,
    onOpenDepartment: (cn.limpu.hita.data.contacts.ContactDepartment) -> Unit,
    onOpenPerson: (ContactPersonMatch) -> Unit,
) {
    val tokens = HitaTheme.tokens
    if (result.isEmpty) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = tokens.spacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.campus_contacts_empty, trimmedQuery),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(tokens.spacing.lg))
            OutlinedButton(onClick = { onDial(result.directory.switchboard) }) {
                Text(stringResource(R.string.campus_contacts_call_switchboard, result.directory.switchboard))
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = tokens.spacing.sm, bottom = tokens.spacing.xl),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.xs),
    ) {
        if (result.hotlines.isNotEmpty()) {
            item(key = "search_hotlines_header") {
                ContactSectionHeader(title = stringResource(R.string.campus_contacts_hotlines))
            }
            item(key = "search_hotlines_grid") {
                HotlineGrid(
                    hotlines = result.hotlines,
                    onOpenHotline = onOpenHotline,
                    onDial = onDial,
                )
            }
        }

        if (result.people.isNotEmpty()) {
            item(key = "search_people_header") {
                ContactSectionHeader(
                    title = stringResource(R.string.campus_contacts_people),
                    trailing = stringResource(R.string.campus_contacts_people_count, result.people.size),
                )
            }
            items(items = result.people, key = { "person_" + it.id }) { match ->
                val meta = listOfNotNull(
                    match.department.shortName.takeIf { it.isNotBlank() },
                    match.entry.role?.takeIf { it.isNotBlank() && it != match.displayName },
                    match.entry.officeLocation?.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                StaffContactRow(
                    entry = match.entry,
                    headline = match.displayName,
                    metaText = meta,
                    onOpen = { onOpenPerson(match) },
                    onDial = onDial,
                )
            }
        }

        if (result.matches.isNotEmpty()) {
            item(key = "search_depts_header") {
                ContactSectionHeader(
                    title = stringResource(R.string.campus_contacts_departments),
                    trailing = stringResource(R.string.campus_contacts_dept_count, result.matches.size),
                )
            }
            items(items = result.matches, key = { "dept_" + it.id }) { match ->
                val preview = match.matchedEntries.firstOrNull()?.let { entry ->
                    "${entry.displayHeadline} · ${entry.duties}"
                } ?: match.department.summary
                DepartmentRow(
                    department = match.department,
                    onOpen = { onOpenDepartment(match.department) },
                    onDial = onDial,
                    matchedPreview = preview,
                    matchedCount = match.matchedEntries.size,
                )
            }
        }
    }
}
