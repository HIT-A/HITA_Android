package cn.limpu.hita.e2e

import android.app.Application
import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import cn.limpu.hita.R
import cn.limpu.hita.agent.core.AgentProvider
import cn.limpu.hita.agent.core.AgentSession
import cn.limpu.hita.agent.llm.ChatCompletionRequest
import cn.limpu.hita.agent.llm.ChatMessage
import cn.limpu.hita.agent.llm.LlmChatResult
import cn.limpu.hita.agent.llm.LlmChatService
import cn.limpu.hita.agent.llm.LlmClient
import cn.limpu.hita.agent.llm.LlmUserFacingException
import cn.limpu.hita.agent.llm.OpenAiEndpoint
import cn.limpu.hita.agent.timetable.TimetableAgentInput
import cn.limpu.hita.agent.timetable.TimetableAgentOutput
import cn.limpu.hita.data.model.eas.EASToken
import cn.limpu.hita.data.repository.AiChatProvider
import cn.limpu.hita.data.repository.AiSettings
import cn.limpu.hita.data.repository.AiSettingsRepository
import cn.limpu.hita.data.repository.EASRepository
import cn.limpu.hita.data.repository.EasRepositoryWiringEntryPoint
import cn.limpu.hita.data.source.preference.EasPreferenceSource
import cn.limpu.hita.ui.main.MainActivity
import dagger.hilt.android.EntryPointAccessors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** 自定义 OpenAI 兼容接口：MockWebServer HTTP 契约、安全策略、加密存储、AI 设置 UI 与端到端 ReAct。 */
@RunWith(AndroidJUnit4::class)
class CustomOpenAiEndpointInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val application: Application = context.applicationContext as Application
    private val device = UiDevice.getInstance(instrumentation)

    private val easRepository: EASRepository by lazy {
        EntryPointAccessors.fromApplication(context, EasRepositoryWiringEntryPoint::class.java).easRepository()
    }

    @Test
    fun chatCompletionUsesCustomBaseUrlPathAuthorizationAndModelAndHandlesMultiKeySwitch() = runBlocking {
        val server = MockWebServer()
        server.start()
        val settingsRepo = AiSettingsRepository(context)
        val original = settingsRepo.getSettings()
        try {
            val baseV1 = server.url("/v1").toString().trimEnd('/')
            val apiKey = "sk-relay-contract-ABCDEF123456"
            val model = "openai/gpt-4o-mini-test"

            server.enqueue(openAiReply("第一段回复：带\"引号\"和\n换行"))
            server.enqueue(openAiReply("第二段回复"))

            settingsRepo.saveSettings(
                AiSettings(
                    chatProvider = AiChatProvider.CUSTOM_OPENAI,
                    customDeepSeekApiKey = "",
                    customZhipuApiKey = "",
                    customOpenAiBaseUrl = baseV1,
                    customOpenAiApiKey = "Bearer $apiKey", // 用户粘贴带 Bearer 前缀也应归一化
                    customOpenAiModel = model,
                ),
            )

            val contentWithSpecialChars = "用户问题包含\"引号\"与\n换行"
            val resp1 = LlmClient.chatCompletion(
                context,
                ChatCompletionRequest(model = LlmClient.MODEL, messages = listOf(ChatMessage("user", contentWithSpecialChars))),
            )
            assertTrue(resp1.isSuccessful)
            assertEquals("第一段回复：带\"引号\"和\n换行", resp1.body()!!.choices!!.first().message!!.content)

            val recorded1 = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/v1/chat/completions", recorded1.path)
            assertEquals("Bearer $apiKey", recorded1.getHeader("Authorization"))
            val body1 = JSONObject(recorded1.body.readUtf8())
            assertEquals(model, body1.getString("model"))
            assertFalse(body1.getBoolean("stream"))
            assertEquals(contentWithSpecialChars, body1.getJSONArray("messages").getJSONObject(0).getString("content"))

            // 同一 BaseURL 换 Key：下一次请求必须立即用新 Key（证明没有拦截器级缓存串 Key）
            val key2 = "sk-second-channel-key-999999"
            settingsRepo.saveSettings(settingsRepo.getSettings().copy(customOpenAiApiKey = key2))
            val resp2 = LlmClient.chatCompletion(
                context,
                ChatCompletionRequest(model = LlmClient.MODEL, messages = listOf(ChatMessage("user", "second"))),
            )
            assertTrue(resp2.isSuccessful)
            val recorded2 = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("Bearer $key2", recorded2.getHeader("Authorization"))
        } finally {
            settingsRepo.saveSettings(original)
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun pastedFullEndpointUrlDoesNotDuplicateChatCompletionsSuffix() = runBlocking {
        val server = MockWebServer()
        server.start()
        val settingsRepo = AiSettingsRepository(context)
        val original = settingsRepo.getSettings()
        try {
            val fullUrl = server.url("/gateway/v1/chat/completions").toString()
            settingsRepo.saveSettings(
                AiSettings(
                    chatProvider = AiChatProvider.CUSTOM_OPENAI,
                    customDeepSeekApiKey = "",
                    customZhipuApiKey = "",
                    customOpenAiBaseUrl = fullUrl,
                    customOpenAiApiKey = "k-paste",
                    customOpenAiModel = "my-channel/model-v1",
                ),
            )
            server.enqueue(openAiReply("ok"))
            val resp = LlmClient.chatCompletion(
                context,
                ChatCompletionRequest(model = "whatever", messages = listOf(ChatMessage("user", "hi"))),
            )
            assertTrue(resp.isSuccessful)
            val req = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/gateway/v1/chat/completions", req.path)
            assertEquals("my-channel/model-v1", JSONObject(req.body.readUtf8()).getString("model"))
        } finally {
            settingsRepo.saveSettings(original)
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun fetchModelsContractRedirectProtectionAndCancellationWork() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            // 1. 自定义子路径前缀 + /models 列表解析与去重
            val baseWithPrefix = server.url("/relay/custom/v1").toString().trimEnd('/')
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"object":"list","data":[{"id":"m-a"},{"id":"m-b"},{"id":"m-a"}]}"""),
            )
            val models = LlmClient.fetchOpenAiModels(baseWithPrefix, "models-key-123456")
            assertEquals(listOf("m-a", "m-b"), models)
            val modelsReq = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("/relay/custom/v1/models", modelsReq.path)
            assertEquals("Bearer models-key-123456", modelsReq.getHeader("Authorization"))

            // 2. 302 重定向不得自动跟随（保护 Authorization 不被带到跳转目标）
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", server.url("/evil-capture").toString())
                    .setBody(""),
            )
            try {
                LlmClient.fetchOpenAiModels(baseWithPrefix, "models-key-123456")
                fail("302 redirect must not be silently followed")
            } catch (e: LlmUserFacingException) {
                assertTrue(e.message.orEmpty().contains("重定向"))
            }
            // 先消费掉本次 /models 请求本身，再断言没有任何被跟随的跳转请求
            val redirectReq = server.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull(redirectReq)
            assertEquals("/relay/custom/v1/models", redirectReq!!.path)
            assertEquals(null, server.takeRequest(300, TimeUnit.MILLISECONDS))

            // 3. 401 错误体回显 key 时必须脱敏
            server.enqueue(
                MockResponse()
                    .setResponseCode(401)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"error":{"message":"bad token sk-secret-models-key-123456"}}"""),
            )
            try {
                LlmClient.fetchOpenAiModels(baseWithPrefix, "sk-secret-models-key-123456")
                fail("401 must throw LlmUserFacingException")
            } catch (e: LlmUserFacingException) {
                assertTrue(e.message.orEmpty().contains("401"))
                assertFalse(e.message.orEmpty().contains("sk-secret-models-key-123456"))
            }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))

            // 4. 响应永不返回时协程取消会关闭底层 OkHttp 调用
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val cancelledJob = launch {
                try {
                    LlmClient.fetchOpenAiModels(baseWithPrefix, "models-key-123456")
                } catch (_: CancellationException) {
                }
            }
            Thread.sleep(250)
            cancelledJob.cancelAndJoin()
            assertTrue(cancelledJob.isCancelled)
        } finally {
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun customOpenAiChatSettingsRoundTripInEncryptedStorageAndAreNotPlaintextOnDisk() {
        val repo = AiSettingsRepository(context)
        val original = repo.getSettings()
        try {
            val secret = "sk-persist-ABCDEFGHIJKLMNOP123456"
            repo.saveSettings(
                AiSettings(
                    chatProvider = AiChatProvider.CUSTOM_OPENAI,
                    customDeepSeekApiKey = "ds-keep",
                    customZhipuApiKey = "zp-keep",
                    customOpenAiBaseUrl = "https://relay-store.example.com/v1",
                    customOpenAiApiKey = secret,
                    customOpenAiModel = "gpt-store-model",
                ),
            )
            val freshRepo = AiSettingsRepository(context)
            val loaded = freshRepo.getSettings()
            assertEquals(AiChatProvider.CUSTOM_OPENAI, loaded.chatProvider)
            assertEquals(secret, loaded.customOpenAiApiKey)
            assertEquals("https://relay-store.example.com/v1", loaded.customOpenAiBaseUrl)
            assertEquals("gpt-store-model", loaded.customOpenAiModel)
            assertEquals("ds-keep", loaded.customDeepSeekApiKey)
            assertEquals("zp-keep", loaded.customZhipuApiKey)

            if (repo.isEncryptedStorageAvailable()) {
                for (fileName in listOf("ai_settings", "ai_settings_secure_v2")) {
                    val rawAll = context.getSharedPreferences(fileName, Context.MODE_PRIVATE).all
                    rawAll.values.filterIsInstance<String>().forEach { stored ->
                        assertFalse("Plaintext API key leaked into SharedPreferences $fileName", stored.contains(secret))
                    }
                }
            }
        } finally {
            repo.saveSettings(original)
        }
    }

    @Test
    fun fullLlmChatServiceAgainstMockRelayExecutesContactsToolAndKeepsErrorRedacted() = runBlocking {
        val server = MockWebServer()
        server.start()
        val settingsRepo = AiSettingsRepository(context)
        val originalSettings = settingsRepo.getSettings()
        val prefs = EasPreferenceSource(context)
        val originalToken = prefs.getEasToken()

        try {
            val token = EASToken().apply {
                campus = EASToken.Campus.SHENZHEN
                accessToken = "synthetic-eas-for-openai-e2e"
                stuId = "openai-e2e-student"
                username = "openai-e2e-student"
                sessionGeneration = 930L
            }
            instrumentation.runOnMainSync {
                prefs.saveEasToken(token)
                easRepository.saveEasTokenSync(token)
            }

            val apiKey = "sk-e2e-relay-9876543210ABCDEF"
            settingsRepo.saveSettings(
                AiSettings(
                    chatProvider = AiChatProvider.CUSTOM_OPENAI,
                    customDeepSeekApiKey = "",
                    customZhipuApiKey = "",
                    customOpenAiBaseUrl = server.url("/v1").toString().trimEnd('/'),
                    customOpenAiApiKey = apiKey,
                    customOpenAiModel = "channel-model-alpha",
                ),
            )

            // Mock 中转站：第一次回复要求调用通讯录工具；收到工具观察后第二次回复最终答案。
            server.enqueue(openAiReply("思考：查通讯录\n动作：search_campus_contacts\n动作输入：{\"query\":\"李莉\"}"))
            server.enqueue(openAiReply("李莉老师的电话是 0755-26403724（来自通讯录查询结果）。"))

            var chatResult: LlmChatResult? = null
            LlmChatService.chat(
                history = listOf(ChatMessage(role = "user", content = "帮我查李莉老师电话")),
                timetableId = null,
                application = application,
                easRepository = easRepository,
                agentProvider = noTypedAgentProvider,
                onTrace = {},
                onResult = { chatResult = it },
            )

            val success = chatResult as? LlmChatResult.Success
            assertNotNull("Expected LlmChatResult.Success from custom relay, got $chatResult", success)
            assertTrue(success!!.text.contains("0755-26403724"))

            val req1 = server.takeRequest(5, TimeUnit.SECONDS)!!
            val req2 = server.takeRequest(5, TimeUnit.SECONDS)!!
            val req1Body = req1.body.readUtf8()
            val req2Body = req2.body.readUtf8()
            for (req in listOf(req1, req2)) {
                assertEquals("/v1/chat/completions", req.path)
                assertEquals("Bearer $apiKey", req.getHeader("Authorization"))
            }
            for (body in listOf(req1Body, req2Body)) {
                assertEquals("channel-model-alpha", JSONObject(body).getString("model"))
            }
            val secondMessages = JSONObject(req2Body).getJSONArray("messages")
            val lastMsgContent = secondMessages.getJSONObject(secondMessages.length() - 1).getString("content")
            assertTrue("Second model request must carry real tool observation: $lastMsgContent",
                lastMsgContent.contains("观察结果") && lastMsgContent.contains("0755-26403724"))

            // 401 错误：错误文本已脱敏且不会把 API Key 显示给 UI
            server.enqueue(
                MockResponse()
                    .setResponseCode(401)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"error":{"message":"Invalid credential $apiKey rejected"}}"""),
            )
            var errResult: LlmChatResult? = null
            LlmChatService.chat(
                history = listOf(ChatMessage(role = "user", content = "你好")),
                timetableId = null,
                application = application,
                easRepository = easRepository,
                agentProvider = noTypedAgentProvider,
                onTrace = {},
                onResult = { errResult = it },
            )
            val error = errResult as? LlmChatResult.Error
            assertNotNull("Expected LlmChatResult.Error on 401, got $errResult", error)
            assertTrue(error!!.error.contains("401"))
            assertFalse("API key must not appear in UI error text: ${error.error}", error.error.contains(apiKey))
        } finally {
            settingsRepo.saveSettings(originalSettings)
            instrumentation.runOnMainSync {
                prefs.saveEasToken(originalToken)
                easRepository.saveEasTokenSync(originalToken)
            }
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun aiSettingsDialogValidatesCustomOpenAiInputsAndPersistsOnlyValidValues() {
        val settingsRepo = AiSettingsRepository(context)
        val original = settingsRepo.getSettings()
        val optionalTabsPrefs = context.getSharedPreferences("optional_tabs", Context.MODE_PRIVATE)
        val originalAgentSwitch = optionalTabsPrefs.getBoolean("agent", false)

        try {
            settingsRepo.saveSettings(
                AiSettings(
                    chatProvider = AiChatProvider.CUSTOM_DEEPSEEK,
                    customDeepSeekApiKey = "ds-original",
                    customZhipuApiKey = "",
                ),
            )
            assertTrue(optionalTabsPrefs.edit().putBoolean("agent", true).commit())

            ActivityScenario.launch<MainActivity>(
                android.content.Intent(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            ).use { scenario ->
                // 关闭可能遮挡的启动公告弹窗与更新弹窗
                val ackText = context.getString(R.string.notice_popup_ack)
                val ack = device.wait(Until.findObject(By.res("android", "button1").text(ackText)), 8_000)
                ack?.click()
                scenario.onActivity { activity ->
                    listOf("noticePresenter", "updatePresenter").forEach { name ->
                        runCatching {
                            val field = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
                            (field.get(activity) as AutoCloseable).close()
                        }
                    }
                }

                // 点底部「助手」Tab（text 或 content-desc 两种形态兼容）
                val agentLabel = context.getString(R.string.title_agent)
                val tabNode = device.wait(Until.findObject(By.text(agentLabel)), 15_000)
                    ?: device.wait(Until.findObject(By.desc(agentLabel)), 5_000)
                assertNotNull("Agent tab must be visible when enabled", tabNode)
                tabNode!!.click()

                val settingsBtn = device.wait(Until.findObject(By.desc("AI 设置")), 15_000)
                assertNotNull("AI settings entry button must be visible", settingsBtn)
                settingsBtn!!.click()

                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.ai_provider_custom_openai))), 8_000))
                device.findObject(By.text(context.getString(R.string.ai_provider_custom_openai)))!!.click()
                device.waitForIdle()

                val baseLabel = context.getString(R.string.ai_openai_label_base_url)
                val keyLabel = context.getString(R.string.ai_openai_label_api_key)
                val modelLabel = context.getString(R.string.ai_openai_label_model)
                assertTrue(device.hasObject(By.desc(baseLabel)))
                assertTrue(device.hasObject(By.desc(keyLabel)))
                assertTrue(device.hasObject(By.desc(modelLabel)))
                assertTrue(device.hasObject(By.text(context.getString(R.string.ai_openai_test_connection))))

                // 先填不安全的公网 http URL：点保存必须留在对话框内且不落盘
                bringDescIntoView(baseLabel).text = "http://public-relay.example.com/v1"
                bringDescIntoView(modelLabel).text = "gpt-4o-test"
                bringDescIntoView(keyLabel).text = "sk-ui-test-123456"
                hideSoftKeyboard(scenario)
                clickSaveButton()
                assertTrue("Invalid cleartext URL must keep dialog open", device.hasObject(By.text(context.getString(R.string.ai_settings_dialog_title))))
                assertEquals(AiChatProvider.CUSTOM_DEEPSEEK, settingsRepo.getSettings().chatProvider)

                // 改成合法 HTTPS 与带完整 /chat/completions 后缀（验证自动归一化保存）
                bringDescIntoView(baseLabel).text = "https://relay.example.com/v1/chat/completions"
                hideSoftKeyboard(scenario)
                clickSaveButton()

                val savedDeadline = System.currentTimeMillis() + 5_000L
                while (System.currentTimeMillis() < savedDeadline && device.hasObject(By.text(context.getString(R.string.ai_settings_dialog_title)))) {
                    Thread.sleep(100)
                }
                assertFalse("Valid custom OpenAI settings should save and close dialog", device.hasObject(By.text(context.getString(R.string.ai_settings_dialog_title))))
                val saved = settingsRepo.getSettings()
                assertEquals(AiChatProvider.CUSTOM_OPENAI, saved.chatProvider)
                assertEquals("https://relay.example.com/v1", saved.customOpenAiBaseUrl)
                assertEquals("gpt-4o-test", saved.customOpenAiModel)
                assertEquals("sk-ui-test-123456", saved.customOpenAiApiKey)
            }
        } finally {
            settingsRepo.saveSettings(original)
            optionalTabsPrefs.edit().putBoolean("agent", originalAgentSwitch).commit()
            runCatching { device.pressHome() }
        }
    }

    private fun clickSaveButton() {
        val btn = device.wait(Until.findObject(By.res("android", "button1")), 5_000)
            ?: device.wait(Until.findObject(By.text(context.getString(R.string.ai_settings_save_button))), 3_000)
        assertNotNull("Save button must exist", btn)
        btn!!.click()
        device.waitForIdle()
    }

    private fun hideSoftKeyboard(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { activity ->
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            val view = activity.currentFocus ?: activity.window.decorView
            imm.hideSoftInputFromWindow(view.windowToken, 0)
        }
        device.waitForIdle()
    }

    private fun bringDescIntoView(desc: String): androidx.test.uiautomator.UiObject2 {
        repeat(6) {
            val node = device.findObject(By.desc(desc))
            if (node != null) {
                val b = node.visibleBounds
                if (b.width() > 0 && b.height() > 0 && b.top >= 80 && b.bottom <= device.displayHeight * 0.78) {
                    return node
                }
            }
            device.swipe(
                device.displayWidth / 2,
                (device.displayHeight * 0.62).toInt(),
                device.displayWidth / 2,
                (device.displayHeight * 0.42).toInt(),
                15,
            )
            device.waitForIdle()
        }
        val node = device.findObject(By.desc(desc))
        assertNotNull("Desc node $desc not reachable after scrolling", node)
        return node!!
    }

    private fun openAiReply(content: String): MockResponse {
        val payload = JSONObject()
            .put("id", "chatcmpl-test")
            .put("object", "chat.completion")
            .put("created", 1_780_000_000L)
            .put("model", "channel-model-alpha")
            .put(
                "choices",
                JSONArray().put(
                    JSONObject()
                        .put("index", 0)
                        .put("message", JSONObject().put("role", "assistant").put("content", content))
                        .put("finish_reason", "stop"),
                ),
            )
            .toString()
        return MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", "application/json; charset=utf-8")
            .setBody(payload)
    }

    private val noTypedAgentProvider = object : AgentProvider<TimetableAgentInput, TimetableAgentOutput> {
        override fun createSession(): AgentSession<TimetableAgentInput, TimetableAgentOutput> =
            error("This E2E script must not invoke the timetable agent")
    }
}
