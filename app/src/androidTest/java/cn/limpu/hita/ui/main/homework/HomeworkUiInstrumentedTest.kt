package cn.limpu.hita.ui.main.homework

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModel
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.limpu.hita.R
import cn.limpu.hita.data.model.homework.ImportedTodo
import cn.limpu.hita.data.repository.geniusta.GeniusTaError
import cn.limpu.hita.data.repository.geniusta.GeniusTaRepository
import cn.limpu.hita.data.repository.geniusta.GeniusTaState
import cn.limpu.hita.data.repository.geniusta.GeniusTaStep
import cn.limpu.hita.data.repository.homework.HomeworkRepository
import cn.limpu.hita.data.repository.grader.GraderError
import cn.limpu.hita.data.repository.grader.GraderRepository
import cn.limpu.hita.data.repository.grader.GraderState
import cn.limpu.hita.data.source.preference.TodoLoginCredential
import cn.limpu.hita.data.source.preference.TodoLoginProvider
import cn.limpu.hita.data.source.preference.TodoPlatformCredentialStore
import cn.limpu.hita.ui.design.HitaComposeTheme
import androidx.activity.ComponentActivity
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeworkUiInstrumentedTest {
    private val base = ApplicationProvider.getApplicationContext<Application>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation

    @Test fun geniusTaAutomaticallySubmitsSavedAccountOnceAndLeavesManualEntryAfterRejection() {
        val attempts = LinkedBlockingQueue<String>()
        val form = TodoLoginFormState(
            TodoLoginCredential("fixture-user", "fixture-password", "fixture-account"),
            autoSubmit = true,
        )
        val state = mutableStateOf(GeniusTaState(ready = true))
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        HitaComposeTheme {
                            TodoLoginPage(TodoLoginProvider.GENIUSTA, state.value.syncing, state.value.failureMessageRes) {
                                // Recreate the fields when the server rejects the first submission.
                                key(state.value.error) {
                                    TodoLoginForm(
                                        provider = TodoLoginProvider.GENIUSTA,
                                        form = form,
                                        busy = state.value.syncing,
                                        onForget = {},
                                        onLogin = { username, password, remember, expectedAccount ->
                                            check(password == "fixture-password" && remember)
                                            attempts.add("$username:$expectedAccount")
                                            state.value = GeniusTaState(ready = true, error = GeniusTaError.AUTHENTICATION)
                                        },
                                        onDismiss = { error("rejected credentials cannot close the login form") },
                                    )
                                }
                            }
                        }
                    }
                })
            }
            assertEquals("fixture-user:fixture-account", attempts.poll(10, TimeUnit.SECONDS))
            awaitText(base.getString(R.string.homework_platform_login, base.getString(R.string.geniusta_title)))
            awaitText(base.getString(R.string.geniusta_authentication_error))
            awaitNode("manual password after rejected saved login") { it.isVisibleToUser && it.isEnabled && it.isEditable && it.isPassword }
            assertTrue("A failed automatic submission must not loop", attempts.isEmpty())
            scenario.onActivity {
                assertEquals("", form.password)
                assertEquals("fixture-user", form.username)
                form.editPassword("corrected")
                form.submit { user, secret, remember, expected ->
                    check(user == "fixture-user" && secret == "corrected" && !remember && expected == null)
                    attempts.add("manual")
                }
            }
            assertEquals("manual", attempts.poll(5, TimeUnit.SECONDS))
            assertTrue(attempts.isEmpty())
        }
    }

    @Test fun recreatedGraderFormCanContinueOnTheOfficialPageWithoutSubmittingAgain() {
        val actions = LinkedBlockingQueue<String>()
        val form = TodoLoginFormState(
            TodoLoginCredential("fixture-user", "fixture-password", "fixture-account"),
            autoSubmit = false,
        )
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        HitaComposeTheme {
                            TodoLoginPage(TodoLoginProvider.GRADER, loading = false, error = null) {
                                TodoLoginForm(
                                    provider = TodoLoginProvider.GRADER,
                                    form = form,
                                    busy = false,
                                    onForget = {},
                                    onLogin = { _, _, _, _ -> actions.add("submit") },
                                    onDismiss = { actions.add("cancel") },
                                    onUseWeb = { actions.add("web") },
                                )
                            }
                        }
                    }
                })
            }
            awaitText(base.getString(R.string.grader_login_title))
            awaitNode("prefilled account") { it.isVisibleToUser && it.isEditable && it.text?.toString() == "fixture-user" }
            assertFalse(hasText("fixture-password"))
            clickText(base.getString(R.string.grader_open_web))
            assertEquals("web", actions.poll(5, TimeUnit.SECONDS))
            assertTrue(actions.isEmpty())
        }
    }

    @Test fun changingOrForgettingAPrefilledAccountDropsItsPasswordAndPendingSubmission() {
        val saved = TodoLoginCredential("fixture-user", "fixture-password", "fixture-account")
        for (forget in listOf(false, true)) {
            val form = TodoLoginFormState(saved, autoSubmit = true)
            if (forget) form.forgotten() else form.editUsername("another")
            assertEquals(!forget, form.hasSaved)
            assertEquals(if (forget) "" else "another", form.username)
            assertFalse(form.remembered)
            assertFalse(form.canSubmit)
            assertEquals("", form.password)
            form.submit(automatic = true) { _, _, _, _ -> fail("The original credentials must not be sent") }
        }
    }

    @Test fun failedReadsExposeTheStageWithoutAccountOrTaskData() {
        val state = GeniusTaState(accountId = "private-account", ready = true)
        for (error in listOf(GeniusTaError.NETWORK, GeniusTaError.INVALID_RESPONSE)) {
            val messages = GeniusTaStep.entries.map { stage ->
                val message = state.copy(error = error, failedAt = stage).failureMessageRes
                base.getString(requireNotNull(message))
            }
            assertEquals(GeniusTaStep.entries.size, messages.distinct().size)
            assertTrue(messages.all { it.contains("GeniusTA") && !it.contains("private-account") })
        }
    }

    @Test fun bothLoginRoutesUseSamePrivateScreenAndOnlyPassTheProvider() {
        TodoLoginProvider.entries.forEach { provider ->
            val intent = TodoPlatformLoginActivity.intent(base, provider)
            assertEquals(TodoPlatformLoginActivity::class.java.name, intent.component?.className)
            val extras = requireNotNull(intent.extras)
            assertEquals(1, extras.size())
            assertEquals(provider.name, extras.getString(extras.keySet().single()))
            @Suppress("DEPRECATION")
            assertFalse(base.packageManager.getActivityInfo(requireNotNull(intent.component), 0).exported)
        }
    }

    @Test fun expiredSessionsOfferReloginWhileConnectedFailuresOfferRetry() {
        val expired = mutableStateOf(true)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        HitaComposeTheme {
                            Column(Modifier.safeDrawingPadding()) {
                                TodoPlatformConnections(
                                    GraderState(accountId = "g", ready = true, needsLogin = expired.value,
                                        error = if (expired.value) GraderError.AUTHENTICATION else GraderError.NETWORK),
                                    GeniusTaState(accountId = "t", ready = true, needsLogin = expired.value,
                                        error = if (expired.value) GeniusTaError.AUTHENTICATION else GeniusTaError.PARTIAL),
                                    {}, {}, {}, {}, {}, {},
                                )
                            }
                        }
                    }
                })
            }
            val titles = listOf(base.getString(R.string.grader_title), base.getString(R.string.geniusta_title))
            for (title in titles) {
                awaitText(base.getString(R.string.homework_platform_relogin, title))
                assertFalse(hasDescription(base.getString(R.string.homework_platform_refresh, title)))
            }
            scenario.onActivity { expired.value = false }
            for (title in titles) {
                awaitText(base.getString(R.string.homework_platform_refresh, title))
                assertFalse(hasText(base.getString(R.string.homework_platform_relogin, title)))
            }
            awaitText(base.getString(R.string.geniusta_partial_error))
        }
    }

    @Test fun dailyScreenSupportsEditingCompletionAndLegacyTasks() = runBlocking {
        val preferenceName = "homework-ui-" + UUID.randomUUID()
        val isolatedApp = object : Application() {
            init { attachBaseContext(base) }
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences("$preferenceName-$name", mode)
        }
        val repository = HomeworkRepository(isolatedApp)
        val today = LocalDate.now()
        assertTrue(repository.add("fixture-today", today.toString()))
        assertTrue(repository.add("fixture-tomorrow", today.plusDays(1).toString()))
        assertTrue(repository.add("fixture-yesterday", today.minusDays(1).toString()))
        assertTrue(repository.add("fixture-undated"))
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val easRepository = dagger.hilt.android.EntryPointAccessors.fromApplication(
                        base, cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint::class.java,
                    ).easRepository()
                    val model = ViewModelProvider(activity, object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: Class<T>): T =
                            HomeworkViewModel(
                                repository,
                                GraderRepository(isolatedApp),
                                GeniusTaRepository(isolatedApp),
                                TodoPlatformCredentialStore(isolatedApp),
                                easRepository,
                            ) as T
                    })[HomeworkViewModel::class.java]
                    activity.setContentView(ComposeView(activity).apply {
                        // 测试进程没有教务登录态，显式关掉评阅入口以保持断言稳定。
                        setContent {
                            HomeworkHost(model) { HomeworkScreen(model, graderVisibleOverride = false) }
                        }
                    })
                }
                val geniusLogin = base.getString(R.string.homework_platform_login, base.getString(R.string.geniusta_title))
                val actions = base.getString(R.string.homework_actions)
                awaitText("fixture-today")
                assertFalse(hasText(geniusLogin))
                assertFalse(hasText(base.getString(R.string.homework_external_services)))
                clickText(actions)
                clickText(geniusLogin)
                val password = awaitNode("masked GeniusTA password field") {
                    it.isVisibleToUser && it.isEditable && it.isPassword
                }
                val sample = "fixture-password"
                assertTrue(password.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, sample)
                }))
                assertFalse(hasText(sample))
                clickText(base.getString(R.string.show_password))
                awaitNode("revealed GeniusTA password") { it.isEditable && it.text?.toString() == sample }
                clickText(base.getString(R.string.hide_password))
                awaitNode("remasked GeniusTA password") { it.isEditable && it.isPassword && it.text?.toString() != sample }
                clickText(base.getString(R.string.homework_cancel))
                awaitText("fixture-today")
                assertFalse(hasText(geniusLogin))
                assertFalse(hasText(base.getString(R.string.grader_login_title)))
                // 所有日期的待办常驻显示：不再因为选中日期而隐藏其它日子。
                awaitText("fixture-today")
                awaitText("fixture-yesterday")
                awaitText("fixture-tomorrow")
                awaitText("fixture-undated")

                // 列表不提供日期导航。截止日期仅在编辑器中选择，默认今天。
                val todayLabel = base.getString(R.string.homework_today)
                awaitText("fixture-today")
                assertFalse("今天应当只是分组标题", freshRoot()?.findAccessibilityNodeInfosByText(todayLabel)?.any {
                    it.text?.toString() == todayLabel && clickableAncestor(it) != null
                } == true)
                clickText(actions)
                clickDialogText(base.getString(R.string.homework_add))
                val deadline = base.getString(R.string.homework_planned_date, today.toString())
                awaitText(deadline)
                awaitText(base.getString(R.string.homework_deadline_time, "23:59"))
                clickDialogText(base.getString(R.string.homework_no_due_date))
                awaitText(base.getString(R.string.homework_no_deadline))
                clickDialogText(base.getString(R.string.homework_today))
                awaitText(deadline)
                val quickInput = awaitNode { it.isEnabled && it.isVisibleToUser && it.isEditable }
                assertTrue(quickInput.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "fixture-quick")
                }))
                awaitNode("quick input contains the entered title") {
                    it.isEditable && it.text?.toString() == "fixture-quick"
                }
                clickDialogText(base.getString(R.string.homework_save))
                awaitText("fixture-quick")
                awaitText("fixture-tomorrow")

                // 编辑
                clickText("fixture-today", matchDescription = false)
                awaitText(base.getString(R.string.homework_cancel))
                val input = awaitNode { it.className?.toString() == "android.widget.EditText" }
                // 聚焦编辑器并确认新标题可见，再验证取消和保存。
                assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                instrumentation.waitForIdleSync()
                val focused = awaitNode("focused title input") {
                    it.className?.toString() == "android.widget.EditText" && it.isFocused
                }
                assertTrue(focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "fixture-edited")
                }))
                awaitNode("edited title reached the field") {
                    it.className?.toString() == "android.widget.EditText" && it.text?.toString() == "fixture-edited"
                }
                clickText(base.getString(R.string.homework_cancel))
                awaitText(base.getString(R.string.homework_discard_title))
                clickDialogText(base.getString(R.string.homework_keep_editing))
                awaitText("fixture-edited")
                // 编辑器内的 OutlinedTextField 用 Compose 语义接收输入；直接点保存按钮，
                // 比依赖背景列表的滚动定位更接近真实触摸路径。
                clickDialogText(base.getString(R.string.homework_save))
                awaitText("fixture-edited")

                // 完成：条目进入折叠区，撤销入口在展开后的行内，而不是一次性 Snackbar。
                val checkbox = awaitNode { it.isCheckable && it.contentDescription?.toString() == "fixture-edited" }
                assertTrue(checkbox.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val completedHeader = base.getString(R.string.homework_completed_section, 1)
                val expandCompleted = base.getString(R.string.homework_show_all, 1)
                val collapseCompleted = base.getString(R.string.homework_collapse)
                awaitText(completedHeader)
                awaitText(expandCompleted)
                assertFalse("已完成项在默认收起时不应出现", hasText("fixture-edited"))
                clickText(expandCompleted)
                awaitText(collapseCompleted)
                awaitText(base.getString(R.string.homework_undo))
                clickText(base.getString(R.string.homework_undo))
                awaitNode { it.isCheckable && it.contentDescription?.toString() == "fixture-edited" && !it.isChecked }
                assertTrue(awaitNode {
                    it.isCheckable && it.contentDescription?.toString() == "fixture-edited"
                }.performAction(AccessibilityNodeInfo.ACTION_CLICK))

                // 撤销最后一项会移除区块，但不会重置用户之前的展开选择。
                awaitText(completedHeader)
                awaitText(collapseCompleted)
                awaitText("fixture-edited")
                assertTrue(awaitNode { it.isCheckable && it.contentDescription?.toString() == "fixture-edited" }.isChecked)
                clickText(collapseCompleted)
                awaitText(expandCompleted)
                val collapseDeadline = System.nanoTime() + 5_000_000_000L
                while (hasText("fixture-edited") && System.nanoTime() < collapseDeadline) {
                    instrumentation.waitForIdleSync()
                    Thread.sleep(50)
                }
                assertFalse("收起后已完成项应隐藏", hasText("fixture-edited"))
                clickText(expandCompleted)
                awaitText(collapseCompleted)
                awaitText("fixture-edited")
                assertTrue(awaitNode {
                    it.isCheckable && it.contentDescription?.toString() == "fixture-edited"
                }.isChecked)
            }
        } finally {
            base.deleteSharedPreferences("$preferenceName-timeline_homework_v1")
            base.deleteSharedPreferences("$preferenceName-grader_secure_v1")
            base.deleteSharedPreferences("$preferenceName-geniusta_secure_v1")
        }
    }

    @Test fun bothPlatformControlsAndImportedTodosShareTheBoard() = runBlocking<Unit> {
        val preferenceName = "homework-grader-" + UUID.randomUUID()
        val upcoming = System.currentTimeMillis() + 3_600_000L
        val isolatedApp = object : Application() {
            init { attachBaseContext(base) }
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences("$preferenceName-$name", mode)
        }
        val repository = HomeworkRepository(isolatedApp)
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val easRepository = dagger.hilt.android.EntryPointAccessors.fromApplication(
                        base, cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint::class.java,
                    ).easRepository()
                    val model = ViewModelProvider(activity, object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: Class<T>): T =
                            HomeworkViewModel(
                                repository,
                                GraderRepository(isolatedApp),
                                GeniusTaRepository(isolatedApp),
                                TodoPlatformCredentialStore(isolatedApp),
                                easRepository,
                            ) as T
                    })[HomeworkViewModel::class.java]
                    activity.setContentView(ComposeView(activity).apply {
                        setContent {
                            HomeworkHost(model) {
                                HomeworkScreen(
                                    model,
                                    graderVisibleOverride = true,
                                    graderStateOverride = GraderState(
                                        accountId = "account",
                                        tasks = listOf(
                                            ImportedTodo("old", "fixture-expired-grader", "fixture-course", 1L, false),
                                            ImportedTodo("upcoming", "fixture-grader", "fixture-course", upcoming, false),
                                            ImportedTodo("submitted", "fixture-submitted-grader", "fixture-course",
                                                upcoming, completed = true, submitted = true),
                                        ),
                                        ready = true,
                                        error = GraderError.NETWORK,
                                    ),
                                    geniusTaStateOverride = GeniusTaState(
                                        accountId = "genius",
                                        ready = true,
                                        tasks = listOf(
                                            ImportedTodo("old-complete", "fixture-expired-geniusta", "fixture-course", 2L, true),
                                            ImportedTodo("completed", "fixture-geniusta", "fixture-course", upcoming, true),
                                        ),
                                    ),
                                )
                            }
                        }
                    })
                }
                val grader = base.getString(R.string.grader_title)
                awaitText("fixture-grader")
                assertFalse(hasText(base.getString(R.string.homework_platform_relogin, grader)))
                clickText(base.getString(R.string.homework_actions))
                awaitText(base.getString(R.string.homework_platform_refresh, grader))
                assertTrue(hasDescription(base.getString(R.string.homework_platform_disconnect, grader)))
                assertFalse(hasText(base.getString(R.string.homework_platform_relogin, grader)))
                awaitText(base.getString(R.string.grader_network_error))
                awaitText(base.getString(R.string.homework_platform_refresh, base.getString(R.string.geniusta_title)))
                assertFalse("不得为重新登录弹窗", hasText(base.getString(R.string.grader_login_title)))
                assertTrue(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))

                awaitText("fixture-grader")
                awaitText(base.getString(R.string.grader_submit_action))
                awaitText(base.getString(R.string.homework_imported_source, base.getString(R.string.grader_title)))
                assertFalse("过期 Grader 待办不显示", hasText("fixture-expired-grader"))
                assertFalse("手动完成项应默认收起", hasText("fixture-geniusta"))
                assertFalse("服务端已提交项应默认收起", hasText("fixture-submitted-grader"))
                clickText(base.getString(R.string.homework_completed_section, 2))
                awaitText("fixture-geniusta")
                awaitText(base.getString(R.string.homework_imported_source, base.getString(R.string.geniusta_title)))
                assertFalse("过期 GeniusTA 待办不显示在已完成中", hasText("fixture-expired-geniusta"))
                val submitted = awaitNode("remote completion is read-only", scroll = true) {
                    it.isVisibleToUser && it.isCheckable && it.contentDescription?.toString() == "fixture-submitted-grader"
                }
                assertTrue(submitted.isChecked)
                assertFalse(submitted.isEnabled)
                clickText(base.getString(R.string.grader_submit_resubmit_action))
                awaitText(base.getString(R.string.grader_submit_error_detail))
                clickText(base.getString(R.string.homework_cancel))
                awaitText("fixture-submitted-grader")
            }
        } finally {
            base.deleteSharedPreferences("$preferenceName-timeline_homework_v1")
            base.deleteSharedPreferences("$preferenceName-grader_secure_v1")
            base.deleteSharedPreferences("$preferenceName-geniusta_secure_v1")
        }
    }

    @Composable
    private fun HomeworkHost(model: HomeworkViewModel, content: @Composable () -> Unit) {
        HitaComposeTheme {
            // This bare test activity has no app bar to keep the first button below system UI.
            Column(Modifier.safeDrawingPadding()) {
                HomeworkActionsButton(model::showActions)
                content()
            }
        }
    }

    private fun freshRoot(): AccessibilityNodeInfo? {
        instrumentation.waitForIdleSync()
        // Compose updates virtual nodes asynchronously; cached enabled/text values can
        // still describe the empty input after ACTION_SET_TEXT has already succeeded.
        if (Build.VERSION.SDK_INT >= 33) automation.clearCache()
        return automation.rootInActiveWindow
    }

    private fun hasText(text: String): Boolean =
        freshRoot()?.findAccessibilityNodeInfosByText(text)?.any {
            it.isVisibleToUser && it.text?.toString() == text
        } == true

    private fun hasDescription(description: String): Boolean {
        fun contains(node: AccessibilityNodeInfo?): Boolean {
            if (node == null) return false
            if (node.isVisibleToUser && node.contentDescription?.toString() == description) return true
            return (0 until node.childCount).any { contains(node.getChild(it)) }
        }
        return contains(freshRoot())
    }

    private fun awaitText(text: String) = awaitNode("text: $text", scroll = true) {
        it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString() == text)
    }

    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        return target?.takeIf { it.isEnabled }
    }

    /** 对话框里的按钮不该靠滚动背景列表来命中。 */
    private fun clickDialogText(text: String) {
        val node = awaitNode("enabled dialog click target: $text", scroll = false) { candidate ->
            candidate.isVisibleToUser && candidate.text?.toString() == text && clickableAncestor(candidate) != null
        }
        val target = requireNotNull(clickableAncestor(node))
        assertTrue("Accessibility click was rejected: $text", target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    private fun clickText(text: String, matchDescription: Boolean = true) {
        val node = awaitNode("enabled click target: $text", scroll = true) { candidate ->
            candidate.isVisibleToUser &&
                (candidate.text?.toString() == text ||
                    (matchDescription && candidate.contentDescription?.toString() == text)) &&
                clickableAncestor(candidate) != null
        }
        // Finding a node must not click it: polling used to conflate missing, disabled
        // and rejected actions, and could retry an action without reporting which failed.
        val target = requireNotNull(clickableAncestor(node))
        assertTrue("Accessibility click was rejected: $text", target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    private fun describeTree(node: AccessibilityNodeInfo?, depth: Int = 0): String {
        if (node == null) return "<no active window>"
        return buildString {
            append("  ".repeat(depth))
            append("${node.className} text=${node.text} description=${node.contentDescription}")
            append(" visible=${node.isVisibleToUser} enabled=${node.isEnabled} clickable=${node.isClickable}\n")
            for (index in 0 until node.childCount) append(describeTree(node.getChild(index), depth + 1))
        }
    }

    private fun awaitNode(
        description: String = "homework control",
        scroll: Boolean = false,
        matches: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (matches(node)) return node
            for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
            return null
        }
        fun verticalList(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isScrollable && node.actionList.any {
                it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id ||
                    it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
            }) return node
            for (index in 0 until node.childCount) verticalList(node.getChild(index))?.let { return it }
            return null
        }
        val deadline = System.nanoTime() + 10_000_000_000L
        var nextScroll = System.nanoTime() + 350_000_000L
        var forward = true
        while (System.nanoTime() < deadline) {
            val root = freshRoot()
            find(root)?.let { return it }
            if (scroll && System.nanoTime() >= nextScroll) {
                // LazyColumn items can be outside the viewport on CI's 320 x 640 emulator.
                // Scroll only vertically so looking for an item cannot change the selected day.
                verticalList(root)?.let { list ->
                    val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    if (!list.performAction(action)) forward = !forward
                }
                nextScroll = System.nanoTime() + 350_000_000L
            }
            Thread.sleep(50)
        }
        throw AssertionError("Timed out waiting for $description\n${describeTree(freshRoot())}")
    }
}
