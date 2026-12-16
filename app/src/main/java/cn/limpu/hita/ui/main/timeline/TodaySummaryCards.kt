package cn.limpu.hita.ui.main.timeline

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.limpu.hita.R
import cn.limpu.hita.data.source.preference.TodaySummaryStore
import java.time.Instant
import java.time.format.DateTimeFormatter

private data class SummaryCardModel(
    val label: String,
    val icon: Int,
    val action: TodayAction,
    val lines: List<String>,
    val empty: String,
)

@Composable
internal fun TodaySummaryCards(state: TodayUiState, action: (TodayAction) -> Unit, showHomework: Boolean, fixed: Boolean = false, compact: Boolean = false) {
    val exam = if (state.status != TodayPageStatus.NO_TARGET) examCard(state) else null
    val homework = if (showHomework) homeworkCard(state) else null
    val cards = listOfNotNull(exam, homework)
    val fontScale = LocalDensity.current.fontScale
    val context = LocalContext.current
    val store = remember(context) { TodaySummaryStore(context) }
    // 两张卡上下排列各占整行，考试的时间与科目才有完整宽度。
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        cards.forEach { model ->
            val card = if (model.action == TodayAction.OpenExams) TodaySummaryStore.Card.EXAMS
                else TodaySummaryStore.Card.HOMEWORK
            var collapsed by remember(store, card) { mutableStateOf(store.collapsed(card)) }
            val height = when {
                collapsed -> Modifier.heightIn(min = 48.dp)
                fixed -> Modifier.height(TodayLayoutPolicy.summaryCardHeight(compact, fontScale).dp)
                else -> Modifier
            }
            SummaryCard(model, height, compact, action, collapsed) {
                collapsed = !collapsed
                store.setCollapsed(card, collapsed)
            }
        }
    }
}

@Composable
private fun examCard(state: TodayUiState): SummaryCardModel {
    val placeholder = state.agenda == null || state.status == TodayPageStatus.LOADING || state.exams == null
    val failed = state.status == TodayPageStatus.FAILED
    if (placeholder) return SummaryCardModel(
        stringResource(R.string.today_exam_card), R.drawable.ic_baseline_edit_24, TodayAction.OpenExams,
        listOf(stringResource(if (failed) R.string.today_read_failed else R.string.today_loading)), "",
    )
    val summary = requireNotNull(state.exams)
    val remote = (summary.remaining + summary.ended).any { it.source == TodayExamSource.EAS_QUERY } || summary.timeToConfirm.isNotEmpty()
    val upcoming = summary.remaining
        .mapNotNull { entry -> entry.start?.let { start -> entry to start } }
        .sortedBy { it.second }
        .map { it.first }
    val lines = (upcoming + summary.timeToConfirm).take(3).map { entry ->
        val time = entry.start?.let { cardTime(state, it) } ?: stringResource(R.string.today_exam_time_unknown)
        val title = examSubject(entry.title).ifBlank { stringResource(R.string.today_exam_untitled) }
        listOfNotNull(time, title, entry.place?.takeIf { it.isNotBlank() }).joinToString(" ")
    }
    return SummaryCardModel(
        stringResource(if (remote) R.string.today_exam_card_mixed else R.string.today_exam_card),
        R.drawable.ic_baseline_edit_24, TodayAction.OpenExams, lines, stringResource(R.string.today_exam_none),
    )
}

@Composable
private fun cardTime(state: TodayUiState, millis: Long): String {
    val at = Instant.ofEpochMilli(millis).atZone(state.window.zoneId)
    return at.format(DateTimeFormatter.ofPattern(if (at.toLocalDate() == state.window.date) "HH:mm" else "MM-dd HH:mm"))
}

/** 课表里的考试事件常带「[考试]」前缀，卡片只显示科目名。 */
private val examTitlePrefix = Regex("""^\s*[\[【]考试[\]】]\s*""")

internal fun examSubject(raw: String): String = raw.replace(examTitlePrefix, "").trim()

@Composable
private fun homeworkCard(state: TodayUiState): SummaryCardModel {
    val model = state.homework?.let(::todayHomeworkCard)
    val label = if (model?.known?.size == 1) sourceName(model.singleSource ?: TodayHomeworkSource.LOCAL)
        else stringResource(R.string.today_homework_card)
    val action = TodayAction.OpenHomework(model?.singleSource ?: TodayHomeworkSource.LOCAL)
    val base = SummaryCardModel(label, R.drawable.ic_baseline_check_24, action, emptyList(),
        stringResource(R.string.today_homework_none))
    if (model == null) return base.copy(lines = listOf(stringResource(
        if (state.status == TodayPageStatus.FAILED) R.string.today_read_failed else R.string.today_loading)))
    val items = model.items.filter { it.dueAt >= state.now }.take(3)
    val lines = items.mapNotNull { item ->
        val title = item.title.ifBlank { item.course }.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        // 时间在前、作业名在后，与考试行同一种排列。
        "${cardTime(state, item.dueAt)} $title"
    }
    if (lines.isEmpty() && model.sources.any { it.status == TodaySourceStatus.FAILED }) {
        return base.copy(lines = listOf(stringResource(R.string.today_read_failed)))
    }
    return base.copy(lines = lines)
}

@Composable
private fun SummaryCard(
    model: SummaryCardModel,
    modifier: Modifier,
    compact: Boolean,
    action: (TodayAction) -> Unit,
    collapsed: Boolean,
    onToggle: () -> Unit,
) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val titleColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.82f)
    val cardBorder = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
    val padding = if (compact) 12.dp else 14.dp
    TodayCard(modifier, padding = PaddingValues(0.dp), onClick = { action(model.action) },
        elevation = 10.dp, opaque = true, border = cardBorder) {
        // 右侧独立触控区域只管折叠。标题和正文仍可直接打开详情。
        Row(Modifier.fillMaxWidth(), verticalAlignment = if (collapsed) Alignment.CenterVertically else Alignment.Top) {
            Column(
                Modifier.weight(1f).padding(start = 14.dp).padding(vertical = if (collapsed) 4.dp else padding),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SummaryCardTitle(model, secondary, titleColor)
                if (!collapsed) {
                    if (model.lines.isEmpty()) {
                        Text(model.empty, style = todayLabel(), maxLines = 1, overflow = TextOverflow.Ellipsis, color = secondary)
                    } else {
                        model.lines.take(if (compact) 1 else 3).forEach { line ->
                            Text(line, style = todayLabel(), fontWeight = FontWeight.Medium, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = secondary)
                        }
                    }
                }
            }
            IconButton(onClick = onToggle, modifier = Modifier.size(48.dp)) {
                Icon(
                    painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                    contentDescription = stringResource(
                        if (collapsed) R.string.today_summary_expand else R.string.today_summary_collapse, model.label,
                    ),
                    modifier = Modifier.size(22.dp).rotate(if (collapsed) 90f else -90f),
                    tint = secondary,
                )
            }
        }
    }
}

@Composable
private fun SummaryCardTitle(model: SummaryCardModel, iconTint: Color, textColor: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(painterResource(model.icon), null, Modifier.size(15.dp), tint = iconTint)
        Text(model.label, style = todayLabel(), fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = textColor, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun sourceName(source: TodayHomeworkSource): String = stringResource(
    when (source) {
        TodayHomeworkSource.LOCAL -> R.string.today_homework_local_short
        TodayHomeworkSource.GRADER -> R.string.today_homework_grader_short
        TodayHomeworkSource.GENIUSTA -> R.string.geniusta_title
    },
)
