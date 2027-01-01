package cn.limpu.hita.ui.campus.contacts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.limpu.hita.R
import cn.limpu.hita.data.contacts.CampusContactsDirectory
import cn.limpu.hita.data.contacts.ContactDepartment
import cn.limpu.hita.data.contacts.ContactEntry
import cn.limpu.hita.data.contacts.ContactPersonMatch
import cn.limpu.hita.data.contacts.EmergencyHotline
import cn.limpu.hita.ui.design.HitaTheme

@Composable
internal fun ContactSectionHeader(
    title: String,
    trailing: String? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = HitaTheme.tokens
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun ContactListCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val tokens = HitaTheme.tokens
    val shape = RoundedCornerShape(tokens.radius.md)
    Surface(
        modifier = modifier
            .padding(horizontal = tokens.spacing.lg)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
        content = content,
    )
}

@Composable
internal fun MonogramBadge(shortName: String) {
    val label = shortName.trim().take(2)
    Box(
        modifier = Modifier
            .size(40.dp)
            .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
    }
}

internal fun compactHotlineTitle(rawTitle: String): String {
    val first = rawTitle.split('/', '、').firstOrNull()?.trim().orEmpty().ifEmpty { rawTitle }
    val cleaned = first
        .replace("24小时", "")
        .replace("24h", "")
        .replace("24 h", "")
        .replace(Regex("\\s+"), " ")
        .trim()
    return if (cleaned.length <= 8) cleaned else cleaned.take(7)
}

@Composable
internal fun HotlineCard(
    hotline: EmergencyHotline,
    onOpenDetails: () -> Unit,
    onDial: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = HitaTheme.tokens
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(tokens.radius.md),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .padding(start = tokens.spacing.md, end = tokens.spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenDetails)
                    .padding(vertical = tokens.spacing.sm),
            ) {
                Text(
                    text = compactHotlineTitle(hotline.title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(tokens.spacing.xs))
                Text(
                    text = hotline.phone,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = { onDial(hotline.phone) },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_local_phone_24),
                    contentDescription = stringResource(R.string.campus_contacts_call_named, hotline.title),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
internal fun HotlineGrid(
    hotlines: List<EmergencyHotline>,
    onOpenHotline: (EmergencyHotline) -> Unit,
    onDial: (String) -> Unit,
) {
    val tokens = HitaTheme.tokens
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
    ) {
        hotlines.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
            ) {
                pair.forEach { hotline ->
                    HotlineCard(
                        hotline = hotline,
                        onOpenDetails = { onOpenHotline(hotline) },
                        onDial = onDial,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (pair.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun DepartmentRow(
    department: ContactDepartment,
    onOpen: () -> Unit,
    onDial: (String) -> Unit,
    matchedPreview: String? = null,
    matchedCount: Int? = null,
) {
    val tokens = HitaTheme.tokens
    val trailingLabel = when {
        matchedCount != null -> stringResource(R.string.campus_contacts_matched_count, matchedCount)
        else -> stringResource(R.string.campus_contacts_posts_count, department.entries.size)
    }
    ContactListCard(onClick = onOpen) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .padding(horizontal = tokens.spacing.md, vertical = tokens.spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonogramBadge(shortName = department.shortName)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = tokens.spacing.md),
            ) {
                Text(
                    text = department.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = matchedPreview ?: department.summary.ifBlank { stringResource(department.category.titleRes) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = trailingLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
            val phone = department.primaryPhone
            if (phone != null) {
                IconButton(
                    onClick = { onDial(phone) },
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_local_phone_24),
                        contentDescription = stringResource(R.string.campus_contacts_call_named, department.name),
                        tint = MaterialTheme.colorScheme.primary,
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

@Composable
internal fun StaffContactRow(
    entry: ContactEntry,
    headline: String,
    metaText: String,
    onOpen: () -> Unit,
    onDial: (String) -> Unit,
) {
    val tokens = HitaTheme.tokens
    ContactListCard(onClick = onOpen) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = tokens.spacing.lg, end = tokens.spacing.sm, top = tokens.spacing.md, bottom = tokens.spacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (metaText.isNotBlank()) {
                        Text(
                            text = "  $metaText",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (entry.duties.isNotBlank()) {
                    Spacer(modifier = Modifier.height(tokens.spacing.xs))
                    Text(
                        text = entry.duties,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.height(tokens.spacing.xs))
                Text(
                    text = entry.phones.joinToString("  /  ").ifBlank { entry.email.orEmpty() },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val phone = entry.primaryPhone
            if (entry.phones.size > 1 && phone != null) {
                MultiPhoneDialButton(entry.phones, headline, onDial)
            } else if (phone != null) {
                IconButton(
                    onClick = { onDial(phone) },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_local_phone_24),
                        contentDescription = stringResource(R.string.campus_contacts_call_named, headline),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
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
private fun MultiPhoneDialButton(
    phones: List<String>,
    personLabel: String,
    onDial: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_baseline_local_phone_24),
                contentDescription = stringResource(R.string.campus_contacts_select_phone_for, personLabel),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            phones.forEach { phone ->
                DropdownMenuItem(
                    text = { Text(text = phone, style = MaterialTheme.typography.bodyLarge) },
                    onClick = {
                        expanded = false
                        onDial(phone)
                    },
                )
            }
        }
    }
}

@Composable
internal fun CampusInfoFooter(
    directory: CampusContactsDirectory,
    onDial: (String) -> Unit,
    onCopy: (String, String) -> Unit,
) {
    val tokens = HitaTheme.tokens
    val addressLabel = stringResource(R.string.campus_contacts_campus_address)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onDial(directory.switchboard) }) {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_local_phone_24),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(tokens.spacing.xs))
                Text(
                    text = "${stringResource(R.string.campus_contacts_switchboard)} ${directory.switchboard}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(modifier = Modifier.width(tokens.spacing.sm))
            TextButton(
                onClick = { onCopy("${directory.address}（${directory.postalCode}）", addressLabel) },
            ) {
                Text(
                    text = stringResource(R.string.campus_contacts_copy_address),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Text(
            text = "${directory.address} · ${stringResource(R.string.campus_contacts_updated_at, directory.updatedAt)}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = tokens.spacing.sm),
        )
    }
}

@Composable
internal fun DepartmentDetailListContent(
    department: ContactDepartment,
    contentPadding: androidx.compose.foundation.layout.PaddingValues,
    onDial: (String) -> Unit,
    onCopy: (String, String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenPerson: (ContactPersonMatch) -> Unit,
) {
    val tokens = HitaTheme.tokens
    val copyPhoneLabel = stringResource(R.string.campus_contacts_copy_phone)
    val officialSourceLabel = stringResource(R.string.campus_contacts_official_source)
    val groups = remember(department) { department.entries.groupBy { it.unit } }
    val shouldGroupByUnit = groups.size >= 2 && department.entries.size >= 6

    androidx.compose.foundation.lazy.LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
    ) {
        item(key = "dept_header") {
            val shape = RoundedCornerShape(tokens.radius.md)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = tokens.spacing.lg)
                    .background(MaterialTheme.colorScheme.surface, shape)
                    .padding(tokens.spacing.lg),
            ) {
                Text(
                    text = department.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val meta = listOfNotNull(
                    department.officeLocation?.takeIf { it.isNotBlank() },
                    department.primaryPhone?.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                if (meta.isNotBlank()) {
                    Spacer(modifier = Modifier.height(tokens.spacing.xs))
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (department.summary.isNotBlank()) {
                    Spacer(modifier = Modifier.height(tokens.spacing.xs))
                    Text(
                        text = department.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!department.accessNote.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(tokens.spacing.sm))
                    Text(
                        text = department.accessNote.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(tokens.radius.sm))
                            .padding(tokens.spacing.sm),
                    )
                }
                Spacer(modifier = Modifier.height(tokens.spacing.md))
                Row(horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm)) {
                    department.primaryPhone?.let { phone ->
                        Button(onClick = { onDial(phone) }) {
                            Text(stringResource(R.string.campus_contacts_dial))
                        }
                        OutlinedButton(
                            onClick = { onCopy(phone, copyPhoneLabel) },
                        ) {
                            Text(stringResource(R.string.campus_contacts_copy))
                        }
                    }
                    if (department.sourceUrl != null) {
                        OutlinedButton(onClick = { onOpenUrl(department.sourceUrl.orEmpty()) }) {
                            Text(officialSourceLabel)
                        }
                    }
                }
            }
        }

        department.externalAction?.let { action ->
            item(key = "dept_external_action") {
                ContactListCard(onClick = { onOpenUrl(action.url) }) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(tokens.spacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_link_24),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = tokens.spacing.md),
                        ) {
                            Text(
                                text = action.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (!action.subtitle.isNullOrBlank()) {
                                Text(
                                    text = action.subtitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.campus_contacts_open),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }

        if (shouldGroupByUnit) {
            groups.forEach { (unit, entries) ->
                item(key = "unit_${unit}") {
                    ContactSectionHeader(
                        title = unit,
                        trailing = stringResource(R.string.campus_contacts_people_unit, entries.size),
                    )
                }
                items(
                    count = entries.size,
                    key = { index -> entries[index].id },
                ) { index ->
                    val entry = entries[index]
                    val roleMeta = entry.role?.takeIf { it.isNotBlank() && it != entry.person }.orEmpty()
                    val meta = listOfNotNull(roleMeta.ifBlank { null }, entry.officeLocation?.takeIf { it.isNotBlank() })
                        .joinToString(" · ")
                    StaffContactRow(
                        entry = entry,
                        headline = entry.person?.trim()?.takeIf { it.isNotEmpty() } ?: entry.unit,
                        metaText = meta,
                        onOpen = { onOpenPerson(ContactPersonMatch(department, entry, 1)) },
                        onDial = onDial,
                    )
                }
            }
        } else {
            item(key = "entries_header") {
                ContactSectionHeader(
                    title = stringResource(R.string.campus_contacts_department_entries, department.entries.size),
                )
            }
            items(
                count = department.entries.size,
                key = { index -> department.entries[index].id },
            ) { index ->
                val entry = department.entries[index]
                StaffContactRow(
                    entry = entry,
                    headline = entry.displayHeadline,
                    metaText = entry.officeLocation?.takeIf { it.isNotBlank() }.orEmpty(),
                    onOpen = { onOpenPerson(ContactPersonMatch(department, entry, 1)) },
                    onDial = onDial,
                )
            }
        }
    }
}

@Composable
internal fun HotlineOptionsSheetContent(
    hotline: EmergencyHotline,
    department: ContactDepartment?,
    onDial: (String) -> Unit,
    onCopy: (String, String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenDepartment: (ContactDepartment) -> Unit,
) {
    val tokens = HitaTheme.tokens
    val copyPhoneLabel = stringResource(R.string.campus_contacts_copy_phone)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.md),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
    ) {
        Text(
            text = hotline.title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (hotline.subtitle.isNotBlank()) {
            Text(
                text = hotline.subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(tokens.spacing.sm)) {
            Button(onClick = { onDial(hotline.phone) }) {
                Text(stringResource(R.string.campus_contacts_call_named, hotline.phone))
            }
            OutlinedButton(onClick = { onCopy(hotline.phone, copyPhoneLabel) }) {
                Text(stringResource(R.string.campus_contacts_copy))
            }
        }
        if (!hotline.options.isNullOrEmpty()) {
            HorizontalDivider(
                modifier = Modifier.padding(vertical = tokens.spacing.xs),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            hotline.options.orEmpty().forEach { option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(tokens.radius.md),
                        )
                        .padding(horizontal = tokens.spacing.md, vertical = tokens.spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = option.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val detail = listOfNotNull(
                            option.phone?.takeIf { it.isNotBlank() },
                            option.subtitle?.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (detail.isNotBlank()) {
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    option.externalUrl?.let { url ->
                        TextButton(onClick = { onOpenUrl(url) }) {
                            Text(stringResource(R.string.campus_contacts_open))
                        }
                    }
                    option.phone?.let { phone ->
                        TextButton(onClick = { onDial(phone) }) {
                            Text(stringResource(R.string.campus_contacts_dial))
                        }
                    }
                }
            }
        }
        if (department != null) {
            OutlinedButton(
                onClick = { onOpenDepartment(department) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.campus_contacts_view_department, department.shortName))
            }
        }
        Spacer(modifier = Modifier.height(tokens.spacing.xl))
    }
}

@Composable
internal fun PersonDetailSheetContent(
    match: ContactPersonMatch,
    onDial: (String) -> Unit,
    onCopy: (String, String) -> Unit,
    onOpenEmail: (String) -> Unit,
    onOpenDepartment: (ContactDepartment) -> Unit,
) {
    val tokens = HitaTheme.tokens
    val copyPhoneLabel = stringResource(R.string.campus_contacts_copy_phone)
    val copyEmailLabel = stringResource(R.string.campus_contacts_copy_email)
    val copyAddressLabel = stringResource(R.string.campus_contacts_campus_address)
    val entry = match.entry
    val department = match.department
    val roleLine = buildList {
        if (entry.person?.trim()?.isNotEmpty() == true) add(entry.unit) else add(department.shortName)
        entry.role?.takeIf { it.isNotBlank() && it != entry.unit }?.let(::add)
    }.joinToString(" · ")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = tokens.spacing.lg, vertical = tokens.spacing.md),
        verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
    ) {
        Text(
            text = match.displayName,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (roleLine.isNotBlank()) {
            Text(
                text = roleLine,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (entry.duties.isNotBlank()) {
            Text(
                text = entry.duties,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(
            modifier = Modifier.padding(vertical = tokens.spacing.xs),
            color = MaterialTheme.colorScheme.outlineVariant,
        )

        entry.phones.forEach { phone ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_local_phone_24),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = phone,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = tokens.spacing.sm),
                )
                TextButton(onClick = { onDial(phone) }) {
                    Text(stringResource(R.string.campus_contacts_dial))
                }
                TextButton(onClick = { onCopy(phone, copyPhoneLabel) }) {
                    Text(stringResource(R.string.campus_contacts_copy))
                }
            }
        }

        entry.email?.takeIf { it.isNotBlank() }?.let { email ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_email_24),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = email,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = tokens.spacing.sm),
                )
                TextButton(onClick = { onOpenEmail(email) }) {
                    Text(stringResource(R.string.campus_contacts_email))
                }
                TextButton(onClick = { onCopy(email, copyEmailLabel) }) {
                    Text(stringResource(R.string.campus_contacts_copy))
                }
            }
        }

        entry.officeLocation?.takeIf { it.isNotBlank() }?.let { location ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_location_24),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = location,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = tokens.spacing.sm),
                )
                TextButton(
                    onClick = { onCopy(location, copyAddressLabel) },
                ) {
                    Text(stringResource(R.string.campus_contacts_copy))
                }
            }
        }

        OutlinedButton(
            onClick = { onOpenDepartment(department) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.campus_contacts_view_department, department.shortName))
        }
        Spacer(modifier = Modifier.height(tokens.spacing.xl))
    }
}
