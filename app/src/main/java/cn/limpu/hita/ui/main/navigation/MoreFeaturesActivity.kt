package cn.limpu.hita.ui.main.navigation

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.source.preference.OptionalTabStore
import cn.limpu.hita.ui.design.HitaComposeTheme
import cn.limpu.hita.ui.design.HitaTheme
import cn.limpu.hita.ui.main.MainTab
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** 更多功能页：独立开关底部导航的待办、资讯与助手三个模块。返回即回到设置页。 */
@AndroidEntryPoint
class MoreFeaturesActivity : AppCompatActivity() {

    @Inject lateinit var easRepository: EASRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = OptionalTabStore(this)
        // 资讯开关与底栏共用同一个可见性判定（MainTab.showsInfo）：未登录不展示。
        val initialToken = easRepository.getEasToken()
        setContentView(ComposeView(this).apply {
            setContent {
                HitaComposeTheme {
                    val easToken by easRepository.observeEasToken().observeAsState(initialToken)
                    var homework by remember { mutableStateOf(store.features().homework) }
                    var info by remember { mutableStateOf(store.features().info) }
                    var agent by remember { mutableStateOf(store.features().agent) }
                    MoreFeaturesScreen(
                        homeworkEnabled = homework,
                        infoVisible = MainTab.showsInfo(easToken),
                        infoEnabled = info,
                        agentEnabled = agent,
                        onHomework = { homework = it; store.setHomework(it) },
                        onInfo = { info = it; store.setInfo(it) },
                        onAgent = { agent = it; store.setAgent(it) },
                        onBack = { finish() },
                    )
                }
            }
        })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoreFeaturesScreen(
    homeworkEnabled: Boolean,
    infoVisible: Boolean,
    infoEnabled: Boolean,
    agentEnabled: Boolean,
    onHomework: (Boolean) -> Unit,
    onInfo: (Boolean) -> Unit,
    onAgent: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val tokens = HitaTheme.tokens
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.more_features_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                            contentDescription = stringResource(R.string.more_features_back),
                            modifier = Modifier.rotate(180f),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = tokens.spacing.xl),
            verticalArrangement = Arrangement.spacedBy(tokens.spacing.sm),
        ) {
            NavigationGroup(title = stringResource(R.string.more_features_group_tabs)) {
                featureSwitch(
                    icon = MainTab.HOMEWORK.iconRes,
                    title = stringResource(R.string.title_homework),
                    subtitle = stringResource(R.string.more_features_homework_hint),
                    checked = homeworkEnabled,
                    onChecked = onHomework,
                )
                HorizontalDivider(Modifier.padding(horizontal = tokens.spacing.lg))
                if (infoVisible) {
                    featureSwitch(
                        icon = MainTab.BLOG.iconRes,
                        title = stringResource(R.string.title_blog),
                        subtitle = stringResource(R.string.more_features_info_hint),
                        checked = infoEnabled,
                        onChecked = onInfo,
                    )
                    HorizontalDivider(Modifier.padding(horizontal = tokens.spacing.lg))
                }
                featureSwitch(
                    icon = MainTab.AGENT.iconRes,
                    title = stringResource(R.string.title_agent),
                    subtitle = stringResource(R.string.more_features_agent_hint),
                    checked = agentEnabled,
                    onChecked = onAgent,
                )
            }
        }
    }
}

@Composable
private fun featureSwitch(
    icon: Int,
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
) {
    val spacing = HitaTheme.tokens.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChecked)
            .padding(horizontal = spacing.lg, vertical = spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircleIcon(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.xs)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
