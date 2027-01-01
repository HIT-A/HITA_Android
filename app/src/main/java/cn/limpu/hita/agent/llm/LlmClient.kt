package cn.limpu.hita.agent.llm

import cn.limpu.hita.data.analytics.UsageAnalyticsClient
import cn.limpu.hita.data.analytics.UsageAnalyticsEvent
import android.os.SystemClock
import android.content.Context
import cn.limpu.hita.BuildConfig
import cn.limpu.hita.data.repository.AiChatProvider
import cn.limpu.hita.data.repository.AiSettings
import cn.limpu.hita.data.repository.AiSettingsRepository
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Url

interface LlmApiService {
    @POST("v1/chat/completions")
    fun chatCompletion(
        @Header("Authorization") authorization: String,
        @Body request: ChatCompletionRequest,
    ): Call<ChatCompletionResponse>
}

/** OpenAI 兼容 Chat Completions 动态 URL 接口：URL 只能来自 OpenAiEndpoint 规范化产物，鉴权头逐请求传入。 */
interface OpenAiChatCompletionsApi {
    @POST
    fun chatCompletion(
        @Url url: String,
        @Header("Authorization") authorization: String,
        @Body request: ChatCompletionRequest,
    ): Call<ChatCompletionResponse>
}

interface ZhipuApiService {
    @POST("api/paas/v4/chat/completions")
    fun chatCompletion(
        @Header("Authorization") authorization: String,
        @Body request: ZhipuChatRequest,
    ): Call<ZhipuChatResponse>
}

data class ZhipuChatRequest(
    val model: String = "glm-4.6v-flash",
    val messages: List<ZhipuMessage>,
    val stream: Boolean = false,
)

data class ZhipuMessage(
    val role: String,
    val content: List<ZhipuContent>,
)

data class ZhipuContent(
    val type: String,
    val text: String? = null,
    val image_url: ZhipuImageUrl? = null,
    val video_url: ZhipuVideoUrl? = null,
)

data class ZhipuImageUrl(val url: String)
data class ZhipuVideoUrl(val url: String)

data class ZhipuChatResponse(
    val id: String,
    val created: Long,
    val model: String,
    val choices: List<ZhipuChoice>,
    val usage: ZhipuUsage,
)

data class ZhipuChoice(
    val index: Int,
    val message: ZhipuResponseMessage,
    val finish_reason: String,
)

data class ZhipuResponseMessage(
    val role: String,
    val content: String,
)

data class ZhipuUsage(
    val prompt_tokens: Int,
    val completion_tokens: Int,
    val total_tokens: Int,
)

object LlmClient {
    private const val DEEPSEEK_BASE_URL = "https://api.deepseek.com/"
    private const val CUSTOM_OPENAI_RETROFIT_PLACEHOLDER = "https://openai-compatible.invalid/"

    const val MODEL = "deepseek-v4-flash"

    private val directService: LlmApiService by lazy {
        val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        Retrofit.Builder()
            .baseUrl(DEEPSEEK_BASE_URL)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(LlmApiService::class.java)
    }

    /**
     * 自定义 OpenAI 兼容接口专用客户端：
     * - 不带 agent-backend 遥测关联拦截器（避免向第三方模型发送内部关联 ID，遵循 analytics-v2 契约）；
     * - 关闭自动跟随重定向（禁止 302 跳转到其他主机或降级 http 携带密钥）；
     * - Authorization 逐请求传入，不做拦截器级缓存，换 Key/换渠道不会串号。
     */
    private val customOpenAiHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val customOpenAiService: OpenAiChatCompletionsApi by lazy {
        Retrofit.Builder()
            .baseUrl(CUSTOM_OPENAI_RETROFIT_PLACEHOLDER)
            .client(customOpenAiHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(OpenAiChatCompletionsApi::class.java)
    }

    fun effectiveModel(settings: AiSettings, fallbackModel: String = MODEL): String =
        if (settings.chatProvider == AiChatProvider.CUSTOM_OPENAI) settings.customOpenAiModel.trim() else fallbackModel

    suspend fun chatCompletion(context: Context, request: ChatCompletionRequest): Response<ChatCompletionResponse> {
        val settings = AiSettingsRepository(context).getSettings()
        if (settings.chatProvider == AiChatProvider.CUSTOM_OPENAI) {
            return chatCompletionCustomOpenAi(settings, request)
        }

        val apiKey = resolveDeepSeekApiKey(
            chatProvider = settings.chatProvider,
            builtInKey = BuildConfig.DEEPSEEK_API_KEY,
            customKey = settings.customDeepSeekApiKey,
        )
        val started = SystemClock.elapsedRealtime()
        var outcome = "failure"
        var inputTokens: Long? = null
        var outputTokens: Long? = null
        try {
            val response = directService.chatCompletion(authHeader(apiKey), request).awaitCancellable()
            if (response.isSuccessful && response.body() != null) outcome = "success"
            response.body()?.usage?.let { inputTokens = it.promptTokens?.toLong(); outputTokens = it.completionTokens?.toLong() }
            return response
        } finally {
            UsageAnalyticsClient.measurement(
                UsageAnalyticsEvent.MODEL_REQUEST_FINISHED,
                mapOf("provider" to "deepseek", "model" to request.model, "outcome" to outcome),
                SystemClock.elapsedRealtime() - started,
                inputTokens,
                outputTokens,
            )
        }
    }

    private suspend fun chatCompletionCustomOpenAi(
        settings: AiSettings,
        request: ChatCompletionRequest,
    ): Response<ChatCompletionResponse> {
        val endpoint = try {
            OpenAiEndpoint.parse(settings.customOpenAiBaseUrl)
        } catch (e: IllegalArgumentException) {
            throw LlmUserFacingException(e.message ?: "自定义 OpenAI Base URL 不合法")
        }
        val keyError = OpenAiEndpoint.validateApiKey(settings.customOpenAiApiKey)
        if (keyError != null) throw LlmUserFacingException(keyError)
        val model = settings.customOpenAiModel.trim()
        val modelError = OpenAiEndpoint.validateModelName(model)
        if (modelError != null) throw LlmUserFacingException(modelError)

        val apiKey = OpenAiEndpoint.normalizeApiKey(settings.customOpenAiApiKey)
        val effectiveRequest = request.copy(model = model)
        val started = SystemClock.elapsedRealtime()
        var outcome = "failure"
        var inputTokens: Long? = null
        var outputTokens: Long? = null
        try {
            val response = customOpenAiService.chatCompletion(
                endpoint.chatCompletionsUrl,
                OpenAiEndpoint.bearerHeader(apiKey),
                effectiveRequest,
            ).awaitCancellable()
            if (response.isSuccessful && response.body() != null) outcome = "success"
            response.body()?.usage?.let {
                inputTokens = it.promptTokens?.toLong()
                outputTokens = it.completionTokens?.toLong()
            }
            return response
        } finally {
            // provider/model 维度按服务端目录白名单上报 other，不上传用户自定义模型 slug。
            UsageAnalyticsClient.measurement(
                UsageAnalyticsEvent.MODEL_REQUEST_FINISHED,
                mapOf("provider" to "other", "model" to "other", "outcome" to outcome),
                SystemClock.elapsedRealtime() - started,
                inputTokens,
                outputTokens,
            )
        }
    }

    /**
     * 测试自定义 OpenAI 兼容端点连通性并拉取 `/models` 列表（OpenAI 标准响应 `data[].id`）。
     * 抛出的异常均为已脱敏的中文说明（LlmUserFacingException 或包装后的网络异常）。
     */
    suspend fun fetchOpenAiModels(
        baseUrl: String,
        apiKey: String,
        httpClient: OkHttpClient = customOpenAiHttpClient,
    ): List<String> {
        val endpoint = try {
            OpenAiEndpoint.parse(baseUrl)
        } catch (e: IllegalArgumentException) {
            throw LlmUserFacingException(e.message ?: "Base URL 不合法")
        }
        val keyError = OpenAiEndpoint.validateApiKey(apiKey)
        if (keyError != null) throw LlmUserFacingException(keyError)
        val normalizedKey = OpenAiEndpoint.normalizeApiKey(apiKey)

        val httpRequest = Request.Builder()
            .url(endpoint.modelsUrl)
            .header("Authorization", OpenAiEndpoint.bearerHeader(normalizedKey))
            .header("Accept", "application/json")
            .get()
            .build()

        val call = httpClient.newCall(httpRequest)
        val response = try {
            call.awaitResponseCancellable()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            throw LlmUserFacingException("连接接口失败（网络不可达、TLS 校验失败或超时），请检查 Base URL 与网络环境")
        }

        return response.use { resp ->
            if (resp.code !in 200..299) {
                val bodyPreview = readBoundedUtf8Body(resp.body, MAX_ERROR_BODY_BYTES)
                throw LlmUserFacingException(
                    OpenAiEndpoint.userMessageForHttpFailure(resp.code, bodyPreview, listOf(normalizedKey)),
                )
            }
            val bodyText = readBoundedUtf8Body(resp.body, MAX_MODELS_BODY_BYTES)
            val models = OpenAiEndpoint.parseModelsOrNull(bodyText)
                ?: throw LlmUserFacingException("模型列表响应不是有效的 OpenAI /models 格式（缺少 data 数组），可直接手动填写模型名后保存")
            models
        }
    }

    private fun authHeader(apiKeyOrToken: String): String {
        return if (apiKeyOrToken.startsWith("Bearer ", ignoreCase = true)) {
            apiKeyOrToken
        } else {
            "Bearer $apiKeyOrToken"
        }
    }

    private const val MAX_ERROR_BODY_BYTES = 64 * 1024
    private const val MAX_MODELS_BODY_BYTES = 2 * 1024 * 1024
}

/** 有界读取 ResponseBody（最多 maxBytes 字节），防止恶意超大响应撑爆内存。 */
internal fun readBoundedUtf8Body(body: okhttp3.ResponseBody?, maxBytes: Int): String {
    if (body == null) return ""
    val source = body.source()
    source.request(maxBytes.toLong() + 1L)
    val size = minOf(source.buffer.size, maxBytes.toLong()).toInt()
    return if (size <= 0) "" else source.buffer.clone().readUtf8(size.toLong())
}

/**
 * Retrofit's blocking `execute()` has no coroutine cancellation hook. Keep the underlying
 * OkHttp call tied to the caller's Job so deleting a chat session can stop an in-flight request.
 */
internal suspend fun <T> Call<T>.awaitCancellable(): Response<T> =
    suspendCancellableCoroutine { continuation: CancellableContinuation<Response<T>> ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback<T> {
            override fun onResponse(call: Call<T>, response: Response<T>) {
                continuation.resume(response)
            }

            override fun onFailure(call: Call<T>, error: Throwable) {
                continuation.resumeWithException(error)
            }
        })
    }

/** OkHttp Call 的协程取消绑定版本（用于 `/models` 拉取）。 */
internal suspend fun okhttp3.Call.awaitResponseCancellable(): okhttp3.Response =
    suspendCancellableCoroutine { continuation: CancellableContinuation<okhttp3.Response> ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : okhttp3.Callback {
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                continuation.resume(response)
            }

            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }

internal fun resolveDeepSeekApiKey(
    chatProvider: AiChatProvider,
    builtInKey: String,
    customKey: String,
): String {
    val builtIn = builtInKey.trim()
    val custom = customKey.trim()
    return when (chatProvider) {
        AiChatProvider.CUSTOM_DEEPSEEK -> custom.ifBlank {
            throw IllegalStateException("请先在 AI 设置中填写 DeepSeek API Key")
        }
        AiChatProvider.BUILTIN_DEEPSEEK -> builtIn.ifBlank { custom }.ifBlank {
            throw IllegalStateException("未配置内置 DeepSeek API Key，请在 AI 设置中填写自定义 Key")
        }
        AiChatProvider.CUSTOM_OPENAI -> throw IllegalStateException("内部错误：自定义 OpenAI 不应调用 DeepSeek Key 解析")
    }
}

object ZhipuClient {
    private const val BASE_URL = "https://open.bigmodel.cn/"

    const val MODEL = "glm-4.6v-flash"

    val service: ZhipuApiService by lazy {
        val client = OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()

        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ZhipuApiService::class.java)
    }

    fun authHeader(context: Context): String {
        val customKey = AiSettingsRepository(context).getCustomZhipuApiKey()
        val apiKey = customKey.ifBlank { BuildConfig.ZHIPU_API_KEY.trim() }
        if (apiKey.isBlank()) {
            throw IllegalStateException("未配置智谱 API Key")
        }
        return if (apiKey.startsWith("Bearer ", ignoreCase = true)) apiKey else "Bearer $apiKey"
    }
}
