package cn.limpu.hita.ui.main.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun SourceOccurrenceChangesDialog(
    updates: List<PendingCourseUpdate>, onDismiss: () -> Unit,
    onConfirm: (Set<String>, Set<String>) -> Unit,
    choices: MutableMap<Pair<String, Boolean>, Boolean> = remember { mutableStateMapOf() },
    batchContent: (@Composable () -> Unit)? = null,
) {
    val review = remember(updates, choices) { TimetableChangeReview(updates, choices) }
    LaunchedEffect(review) { review.discardStaleChoices() }
    val single = review.rows.singleOrNull()
    fun submit(adopted: Set<String>, kept: Set<String>) {
        onConfirm(adopted, kept)
        onDismiss()
    }
    // 应用内深浅色与系统资源可能不同，按弹窗实际底色保证文字清晰。
    val palette = MaterialTheme.colorScheme
    val surface = palette.surfaceContainerHigh
    val ink = when {
        surface.luminance() < 0.18f && palette.onSurface.luminance() < 0.45f -> Color.White
        surface.luminance() > 0.6f && palette.onSurface.luminance() > 0.3f -> Color.Black
        else -> palette.onSurface
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(16.dp).widthIn(max = 500.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = surface, contentColor = ink,
        ) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.timetable_change_dialog_title), Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.timetable_history_close), color = lerp(palette.primary, ink, .25f))
                    }
                }
                if (single != null) {
                    val conflict = review.courses.single().conflicts(single)
                    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (batchContent != null) item { batchContent() }
                        item { LessonComparison(single, conflict) }
                    }
                    Spacer(Modifier.height(12.dp))
                    val id = setOf(single.fingerprint)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { submit(emptySet(), id) }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(8.dp)) { Text(actionText(single, false, conflict), color = ink) }
                        Button(onClick = { submit(id, emptySet()) }, modifier = Modifier.weight(1f),
                            enabled = single.canAdopt, contentPadding = PaddingValues(8.dp)) {
                            Text(actionText(single, true, conflict))
                        }
                    }
                } else {
                    ReviewList(review, batchContent, Modifier.weight(1f, fill = false).fillMaxWidth())
                    val adopted = review.selected(true)
                    val kept = review.selected(false)
                    val decided = adopted.size + kept.size
                    HorizontalDivider()
                    Text(stringResource(R.string.timetable_review_tally, adopted.size, kept.size,
                        review.rows.size - decided), Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                    // 快速连点“稍后”和“确认”时，不能提交上一帧捕获的选择。
                    Button(onClick = {
                        val acceptNow = review.selected(true)
                        val keepNow = review.selected(false)
                        if (acceptNow.isNotEmpty() || keepNow.isNotEmpty()) submit(acceptNow, keepNow)
                    }, enabled = decided > 0,
                        modifier = Modifier.fillMaxWidth()) {
                        Text(if (decided == 0) stringResource(R.string.timetable_review_empty)
                            else stringResource(R.string.timetable_review_submit, decided))
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewList(review: TimetableChangeReview, batchContent: (@Composable () -> Unit)?, modifier: Modifier) {
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val details = remember { mutableStateMapOf<String, Boolean>() }
    LazyColumn(modifier) {
        item { BatchActions(review) }
        if (batchContent != null) item { batchContent() }
        review.courses.forEachIndexed { index, course ->
            val id = course.rows.first().fingerprint
            val open = expanded[id] ?: (index == 0 && review.courses.size <= 2)
            item(key = "course:$id") {
                CourseHeader(course, review, open) { expanded[id] = !open }
            }
            if (open) course.groups.forEach { group ->
                val row = group.first()
                val key = row.fingerprint
                val showDetails = details[key] == true
                item(key = "group:$key") {
                    Column(Modifier.padding(bottom = 12.dp)) {
                        LessonComparison(row, course.conflicts(row), group, showDetails) {
                            details[key] = !showDetails
                        }
                        DecisionBar(review, group, course.conflicts(row))
                    }
                }
                if (group.size > 1 && showDetails) {
                    items(group, key = { "detail:" + it.fingerprint }) { lesson ->
                        Text(lessonDate(lesson), style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold)
                        DecisionBar(review, listOf(lesson), individualWeek =
                            requireNotNull(lesson.beforeLesson ?: lesson.afterLesson).weekOfTerm)
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchActions(review: TimetableChangeReview) {
    val count = review.rows.size - review.ordinary.size
    var confirmKeep by remember(review) { mutableStateOf(false) }
    if (confirmKeep) {
        AlertDialog(
            onDismissRequest = { confirmKeep = false },
            title = { Text(stringResource(R.string.timetable_review_keep_title)) },
            text = { Text(stringResource(R.string.timetable_review_keep_message, review.rows.size)) },
            confirmButton = {
                TextButton(onClick = {
                    review.keepAll()
                    confirmKeep = false
                }) {
                    Text(stringResource(R.string.timetable_review_keep_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmKeep = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.timetable_review_total, review.courses.size, review.rows.size),
                style = MaterialTheme.typography.titleSmall)
            if (count > 0) {
                val hint = if (review.ordinary.isEmpty()) stringResource(R.string.timetable_review_all_protected)
                    else stringResource(R.string.timetable_review_individual, count)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = LocalContentColor.current.copy(alpha = .78f))
            }
        }
        if (count > 0 && review.ordinary.isNotEmpty()) {
            TextButton(onClick = { confirmKeep = true }) { Text(stringResource(R.string.timetable_review_keep)) }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (review.ordinary.isNotEmpty()) {
            listOf(true, false).forEach { accept ->
                val label = when {
                    accept && count > 0 -> R.string.timetable_review_regular_accept
                    count > 0 -> R.string.timetable_review_regular_keep
                    accept -> R.string.timetable_review_accept
                    else -> R.string.timetable_review_keep
                }
                TextButton(onClick = { review.choose(review.ordinary, accept) }, modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(2.dp)) {
                    Text(if (count == 0) stringResource(label) else stringResource(label, review.ordinary.size))
                }
            }
        } else {
            TextButton(onClick = { confirmKeep = true }, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.timetable_review_keep))
            }
        }
        TextButton(onClick = review::clear, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(2.dp)) { Text(stringResource(R.string.timetable_review_clear)) }
    }
}

@Composable
private fun CourseHeader(course: CourseChanges, review: TimetableChangeReview, open: Boolean, toggle: () -> Unit) {
    val ink = LocalContentColor.current
    val accent = lerp(MaterialTheme.colorScheme.primary, ink, .25f)
    val state = stringResource(if (open) R.string.state_expanded else R.string.state_collapsed)
    val decided = course.rows.count { review.selection(it) != null }
    val count = course.rows.size
    val status = when {
        decided == 0 -> stringResource(R.string.timetable_review_pending, count)
        course.rows.all { review.selection(it) == true } -> stringResource(R.string.timetable_review_adopted, count)
        course.rows.all { review.selection(it) == false } -> stringResource(R.string.timetable_review_kept, count)
        else -> stringResource(R.string.timetable_review_decided, decided, count)
    }
    val protectedCount = count - course.ordinary.size
    HorizontalDivider()
    Column(Modifier.fillMaxWidth().semantics { stateDescription = state }
        .clickable(role = Role.Button, onClick = toggle).padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(course.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
            Text(status,
                style = MaterialTheme.typography.labelMedium, color = if (decided > 0) accent else ink.copy(alpha = .7f))
            Icon(painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24), null,
                Modifier.size(20.dp).rotate(if (open) 90f else 0f), tint = ink)
        }
        if (!open) {
            val summary = if (course.groups.size == 1) compactChange(course.rows.first()) else sourceChangeSummary(course.rows)
            Text(if (protectedCount > 0) stringResource(R.string.timetable_source_heading,
                stringResource(R.string.timetable_review_manual, protectedCount), summary) else summary,
                style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = .76f))
        }
    }
    // 单组已有整组操作，只有多组、多门课时才需要额外的整门课操作。
    if (open && review.courses.size > 1 && course.groups.size > 1 && course.ordinary.isNotEmpty()) {
        Row(Modifier.fillMaxWidth()) {
            listOf(true, false).forEach { accept ->
                val label = if (accept) R.string.timetable_review_course_accept else R.string.timetable_review_course_keep
                TextButton(onClick = { review.choose(course.ordinary, accept) }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(label, course.ordinary.size))
                }
            }
        }
    }
}

@Composable
private fun compactChange(row: PendingChangeRow): String {
    val a = row.beforeLesson ?: return changeTitle(row)
    val b = row.afterLesson ?: return changeTitle(row)
    val weekdays = stringArrayResource(R.array.dow2)
    fun start(item: MergeLesson): String {
        val time = item.fromMillis.localTime()
        return weekdays[time.dayOfWeek.value - 1] + " " + timeFormat.format(time)
    }
    val (before, after) = when {
        a.name != b.name -> a.name to b.name
        a.place != b.place && a.teacher == b.teacher && row.kind == PendingChangeKind.LESSON_DETAILS -> a.place to b.place
        a.teacher != b.teacher && a.place == b.place && row.kind == PendingChangeKind.LESSON_DETAILS -> a.teacher to b.teacher
        a.teacher == b.teacher && a.place == b.place -> start(a) to start(b)
        else -> return changeTitle(row)
    }
    return if (before == after || before.isBlank() || after.isBlank()) changeTitle(row)
        else stringResource(R.string.timetable_review_between, before, after)
}

@Composable
private fun DecisionBar(
    review: TimetableChangeReview, group: List<PendingChangeRow>, conflict: Boolean = false, individualWeek: Int? = null,
) {
    val ink = LocalContentColor.current
    val accent = lerp(MaterialTheme.colorScheme.primary, ink, .25f)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).selectableGroup()
        .background(ink.copy(alpha = .055f), MaterialTheme.shapes.medium).padding(3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        for (value in listOf(false, true, null)) {
            val selected = group.all { review.selection(it) == value }
            val enabled = value != true || group.all { it.canAdopt }
            val text = if (value == null) stringResource(R.string.timetable_review_later)
                else actionText(group.first(), value, conflict)
            val description = individualWeek?.let {
                stringResource(R.string.timetable_review_action, group.first().name, it, text)
            }
            Box(Modifier.weight(if (value == null) .62f else 1f).heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .background(if (selected) accent.copy(alpha = .14f) else Color.Transparent)
                .semantics { if (description != null) contentDescription = description }
                .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = { review.choose(group, value) }),
                contentAlignment = Alignment.Center) {
                Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
                    color = if (!enabled) ink.copy(alpha = .38f) else if (selected) accent else ink,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun lessonDate(row: PendingChangeRow): String {
    val first = requireNotNull(row.beforeLesson ?: row.afterLesson)
    val date = DateTimeFormatter.ofPattern("M 月 d 日", Locale.CHINA)
    val from = date.format(first.fromMillis.localTime())
    val to = row.afterLesson?.let { date.format(it.fromMillis.localTime()) }
    return stringResource(R.string.timetable_review_detail, first.weekOfTerm,
        if (to == null || from == to) from else stringResource(R.string.timetable_review_between, from, to))
}

@Composable
private fun actionText(row: PendingChangeRow, adopt: Boolean, conflict: Boolean) = stringResource(when {
    !adopt && conflict -> R.string.timetable_source_keep_local
    row.kind == PendingChangeKind.LESSON_ADDED -> if (adopt) R.string.timetable_source_add else R.string.timetable_source_skip
    !adopt -> R.string.timetable_source_keep
    row.kind == PendingChangeKind.LESSON_REMOVED -> R.string.timetable_source_remove
    else -> R.string.timetable_source_accept
})

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
private fun Long.localTime() = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault())

@Composable
private fun changeTitle(row: PendingChangeRow): String {
    val old = row.beforeLesson
    val new = row.afterLesson
    val title = when (row.kind) {
        PendingChangeKind.LESSON_MOVED -> if (old?.place != new?.place || old?.teacher != new?.teacher || old?.name != new?.name)
            R.string.timetable_source_multiple else R.string.timetable_change_time_adjusted
        PendingChangeKind.LESSON_REMOVED -> R.string.timetable_source_cancelled
        PendingChangeKind.LESSON_ADDED -> R.string.timetable_change_slot_added
        else -> when {
            old?.name != new?.name -> R.string.timetable_source_name_changed
            old?.place == new?.place && old?.teacher != new?.teacher -> R.string.timetable_change_teacher_adjusted
            old?.place != new?.place && old?.teacher == new?.teacher -> R.string.timetable_change_place_adjusted
            else -> R.string.timetable_diff_details
        }
    }
    return stringResource(title)
}

@Composable
private fun LessonComparison(
    row: PendingChangeRow, conflict: Boolean, group: List<PendingChangeRow>? = null,
    showDetails: Boolean = false, toggleDetails: () -> Unit = {},
) {
    val old = row.beforeLesson
    val new = row.afterLesson
    val count = group?.size ?: 1
    val label = changeTitle(row)
    val title = when {
        group == null -> stringResource(R.string.timetable_source_heading, row.name, label)
        count > 1 -> stringResource(R.string.timetable_review_group, label, count)
        else -> label
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (count > 1) {
            TextButton(onClick = toggleDetails, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(stringResource(if (showDetails) R.string.timetable_review_hide else R.string.timetable_review_expand))
            }
        }
    }
    if (conflict || row.previouslyKept) {
        val hint = when {
            row.blockedTarget -> R.string.timetable_source_occupied
            !row.canAdopt -> R.string.timetable_source_unmatched
            row.sourceAfterLesson != null -> R.string.timetable_source_restored
            conflict -> R.string.timetable_source_review
            else -> R.string.timetable_source_previous
        }
        Text(stringResource(hint), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall,
            color = if (conflict) lerp(MaterialTheme.colorScheme.error, LocalContentColor.current, .25f)
                else LocalContentColor.current.copy(alpha = .78f))
    }
    val weekdays = stringArrayResource(R.array.dow2)
    val from = old?.fromMillis?.localTime()
    val to = new?.fromMillis?.localTime()
    val pattern = if (from != null && to != null && from.year != to.year) "yyyy 年 M 月 d 日" else "M 月 d 日"
    val date = remember(pattern) { DateTimeFormatter.ofPattern(pattern, Locale.CHINA) }
    fun hours(lesson: MergeLesson) = timeFormat.format(lesson.fromMillis.localTime()) + "–" +
        timeFormat.format(lesson.toMillis.localTime())
    if (count == 1) Spacer(Modifier.height(6.dp))
    val compact = group != null
    @Composable fun line(label: Int, before: String?, after: String?) {
        ComparisonLine(stringResource(label), before, after, compact = compact)
    }
    val sourceBefore = conflict && !row.previouslyKept && old != null
    val beforeLabel = if (sourceBefore) R.string.timetable_source_last_record else R.string.timetable_source_before
    ComparisonLine("", stringResource(beforeLabel), stringResource(R.string.timetable_source_after),
        heading = true, compact = compact)
    if (old != null && new != null && old.name != new.name) {
        line(R.string.timetable_source_name, old.name, new.name)
    }
    if (group != null && group.size > 1) {
        @Composable fun range(a: MergeLesson?, b: MergeLesson?) = if (a == null || b == null) null
            else stringResource(R.string.timetable_review_range, a.weekOfTerm, b.weekOfTerm)
        line(R.string.timetable_review_week, range(old, group.last().beforeLesson), range(new, group.last().afterLesson))
    } else {
        line(R.string.dialog_date, from?.format(date), to?.format(date))
        if (old != null && new != null && old.weekOfTerm != new.weekOfTerm) {
            @Composable fun week(item: MergeLesson) = if (item.weekOfTerm <= 0) null
                else stringResource(R.string.timetable_source_week, item.weekOfTerm)
            line(R.string.timetable_review_week, week(old), week(new))
        }
    }
    line(R.string.name_week, from?.let { weekdays[it.dayOfWeek.value - 1] }, to?.let { weekdays[it.dayOfWeek.value - 1] })
    line(R.string.dialog_time, old?.let(::hours), new?.let(::hours))
    if (old != null && new != null && (old.fromNumber != new.fromNumber || old.lastNumber != new.lastNumber)) {
        @Composable fun periods(item: MergeLesson) = when {
            item.fromNumber <= 0 -> null
            item.lastNumber <= 1 -> stringResource(R.string.timetable_change_period_single, item.fromNumber)
            else -> stringResource(R.string.timetable_change_period_range, item.fromNumber,
                item.fromNumber + item.lastNumber - 1)
        }
        line(R.string.timetable_source_period, periods(old), periods(new))
    }
    line(R.string.dialog_classroom, old?.place, new?.place)
    line(R.string.dialog_teacher, old?.teacher, new?.teacher)
}

@Composable
private fun ComparisonLine(
    label: String, before: String?, after: String?, heading: Boolean = false, compact: Boolean = false,
) {
    val style = MaterialTheme.typography.bodyMedium
    val colors = MaterialTheme.colorScheme
    val ink = LocalContentColor.current
    val highlight = !heading && before != after && !after.isNullOrBlank()
    if (!heading) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .6f))
    Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 5.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, Modifier.width(40.dp), color = ink.copy(alpha = .78f), style = style)
        Text(before.orEmpty().ifBlank { "—" }, Modifier.weight(1f), textAlign = TextAlign.Center,
            style = style, fontWeight = if (heading) FontWeight.SemiBold else FontWeight.Normal)
        Text(after.orEmpty().ifBlank { "—" }, Modifier.weight(1f), textAlign = TextAlign.Center,
            style = style, fontWeight = if (highlight || heading) FontWeight.SemiBold else FontWeight.Normal,
            color = if (highlight) lerp(colors.primary, ink, .25f) else ink)
    }
}

@Composable
internal fun sourceChangeSummary(rows: List<PendingChangeRow>): String = buildList {
    rows.count { it.kind == PendingChangeKind.LESSON_MOVED }.takeIf { it > 0 }?.let { add(stringResource(R.string.timetable_diff_moved_count, it)) }
    rows.count { it.kind == PendingChangeKind.LESSON_REMOVED }.takeIf { it > 0 }?.let { add(stringResource(R.string.timetable_diff_removed_count, it)) }
    rows.count { it.kind == PendingChangeKind.LESSON_ADDED }.takeIf { it > 0 }?.let { add(stringResource(R.string.timetable_diff_added_count, it)) }
    rows.count { it.kind == PendingChangeKind.LESSON_DETAILS }.takeIf { it > 0 }?.let { add(stringResource(R.string.timetable_diff_details_count, it)) }
}.joinToString(" · ")
