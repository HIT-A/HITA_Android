package cn.limpu.hita.agent.llm

import cn.limpu.hita.data.repository.AiChatProvider
import cn.limpu.hita.data.repository.AiSettings
import cn.limpu.hita.data.repository.AiSettingsLegacyStoragePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCompatibleTest {

    @Test
    fun `base url normalization follows OpenAI SDK and handles pasted full endpoints`() {
        val standard = OpenAiEndpoint.parse("https://api.openai.com/v1")
        assertEquals("https://api.openai.com/v1", standard.baseUrl)
        assertEquals("https://api.openai.com/v1/chat/completions", standard.chatCompletionsUrl)
        assertEquals("https://api.openai.com/v1/models", standard.modelsUrl)
        assertFalse(standard.isLoopbackHttp)

        assertEquals("https://api.openai.com/v1", OpenAiEndpoint.parse("  https://api.openai.com/v1/  ").baseUrl)
        assertEquals(
            "https://relay.example.com/api/v1",
            OpenAiEndpoint.parse("https://relay.example.com/api/v1///").baseUrl,
        )
        assertEquals(
            "https://relay.example.com/api/v1/chat/completions",
            OpenAiEndpoint.parse("https://relay.example.com/api/v1/").chatCompletionsUrl,
        )

        for (full in listOf(
            "https://relay.example.com/v1/chat/completions",
            "https://relay.example.com/v1/chat/completions/",
        )) {
            val endpoint = OpenAiEndpoint.parse(full)
            assertEquals("https://relay.example.com/v1", endpoint.baseUrl)
            assertEquals("https://relay.example.com/v1/chat/completions", endpoint.chatCompletionsUrl)
            assertEquals("https://relay.example.com/v1/models", endpoint.modelsUrl)
        }

        // SDK 规则：严格在传入 Base 后追加 /chat/completions（不擅自改动子路径）
        assertEquals("https://api.deepseek.com/chat/completions", OpenAiEndpoint.parse("https://api.deepseek.com").chatCompletionsUrl)
        assertEquals("https://relay.example.com:8443/v1/models", OpenAiEndpoint.parse("https://relay.example.com:8443/v1").modelsUrl)
    }

    @Test
    fun `base url security rejects cleartext public hosts userinfo query fragments and bad schemes`() {
        val badUrls = listOf(
            "",
            "   ",
            "not-a-url",
            "ftp://example.com/v1",
            "file:///etc/passwd",
            "ws://example.com/v1",
            "content://contacts",
            "https://user:password@example.com/v1",
            "https://user@example.com/v1",
            "https://example.com/v1?api_key=secret",
            "https://example.com/v1#section",
            "https://exa mple.com/v1",
            "http://example.com/v1",
            "http://192.168.1.20:8080/v1",
            "http://10.0.0.5/v1",
            "http://0.0.0.0:8080/v1",
            "https://" + "a".repeat(2100),
        )
        for (url in badUrls) {
            assertNotNull("Expected rejection for $url", OpenAiEndpoint.validateBaseUrl(url))
        }
    }

    @Test
    fun `loopback http is allowed while https loopback also allowed`() {
        for (loopback in listOf("http://localhost:8080/v1", "http://127.0.0.1:11434/v1", "http://[::1]:8080/v1", "http://LOCALHOST:1234/")) {
            assertNull("Loopback should be allowed: $loopback", OpenAiEndpoint.validateBaseUrl(loopback))
            assertTrue(OpenAiEndpoint.parse(loopback).isLoopbackHttp)
        }
        assertNull(OpenAiEndpoint.validateBaseUrl("https://127.0.0.1:8443/v1"))
        assertFalse(OpenAiEndpoint.parse("https://127.0.0.1:8443/v1").isLoopbackHttp)
    }

    @Test
    fun `api key normalization strips bearer prefix and allows non sk placeholder keys safely`() {
        assertEquals("sk-abc", OpenAiEndpoint.normalizeApiKey("  sk-abc  "))
        assertEquals("sk-abc", OpenAiEndpoint.normalizeApiKey("Bearer sk-abc"))
        assertEquals("sk-xyz", OpenAiEndpoint.normalizeApiKey("bearer sk-xyz"))
        assertEquals("Bearer sk-abc", OpenAiEndpoint.bearerHeader("Bearer sk-abc"))
        assertEquals("Bearer ollama", OpenAiEndpoint.bearerHeader("ollama"))

        assertNull(OpenAiEndpoint.validateApiKey("sk-relay-key-12345"))
        assertNull(OpenAiEndpoint.validateApiKey("ollama"))
        assertNull(OpenAiEndpoint.validateApiKey("rk_live_999"))

        assertNotNull(OpenAiEndpoint.validateApiKey(""))
        assertNotNull(OpenAiEndpoint.validateApiKey("   "))
        assertNotNull(OpenAiEndpoint.validateApiKey("sk-abc\nsk-def"))
        assertNotNull(OpenAiEndpoint.validateApiKey("sk abc"))
        assertNotNull(OpenAiEndpoint.validateApiKey("a".repeat(600)))
    }

    @Test
    fun `model name validation accepts slugs and rejects injection characters`() {
        for (model in listOf("deepseek-chat", "gpt-4o-mini", "openai/gpt-4o", "anthropic/claude-3.5-sonnet", "qwen/qwen2.5:7b", "glm-4.6")) {
            assertNull("Model should be valid: $model", OpenAiEndpoint.validateModelName(model))
        }
        for (bad in listOf("", "   ", "has space", "quote\"x", "line\nbreak", "-leading-dash", "a".repeat(150))) {
            assertNotNull("Model should be invalid: $bad", OpenAiEndpoint.validateModelName(bad))
        }
    }

    @Test
    fun `masking and redaction never expose secret material`() {
        val fullKey = "sk-live-AbCdEf1234567890XYZ"
        val masked = OpenAiEndpoint.maskApiKey(fullKey)
        assertTrue(masked.contains("•••"))
        assertFalse(masked.contains("AbCdEf123456"))
        assertEquals("••••••••", OpenAiEndpoint.maskApiKey("short"))
        assertFalse(OpenAiEndpoint.maskApiKey("short").contains("short"))
        assertEquals("未填写", OpenAiEndpoint.maskApiKey(""))

        val echoed = "Upstream error: Incorrect key $fullKey or Bearer tok_abcdef1234567890 failed"
        val redacted = OpenAiEndpoint.redactSecrets(echoed, listOf(fullKey))
        assertFalse(redacted.contains(fullKey))
        assertFalse(redacted.contains("tok_abcdef1234567890"))
        assertTrue(redacted.length <= 300)

        // key 含正则元字符也不能让 replaceAll 失效或误匹配
        val specialKey = "sk+a(b)*[c]123456"
        val redactedSpecial = OpenAiEndpoint.redactSecrets("failed for $specialKey", listOf(specialKey))
        assertFalse(redactedSpecial.contains(specialKey))
    }

    @Test
    fun `http failure user message is informative and strips html or echoed keys`() {
        val m401 = OpenAiEndpoint.userMessageForHttpFailure(
            401,
            """{"error":{"message":"Incorrect API key provided: sk-secret1234567890"}}""",
            listOf("sk-secret1234567890"),
        )
        assertTrue(m401.contains("401"))
        assertTrue(m401.contains("鉴权失败"))
        assertFalse(m401.contains("sk-secret1234567890"))

        val m404 = OpenAiEndpoint.userMessageForHttpFailure(404, """{"message":"route /v1/chat/completions not found"}""")
        assertTrue(m404.contains("404"))
        assertTrue(m404.contains("Base URL"))
        assertTrue(m404.contains("route"))

        val html502 = OpenAiEndpoint.userMessageForHttpFailure(502, "<html><body>Bad Gateway with stack trace</body></html>")
        assertTrue(html502.contains("502"))
        assertFalse(html502.contains("<html>"))

        val redirect = OpenAiEndpoint.userMessageForHttpFailure(302, "redirecting")
        assertTrue(redirect.contains("重定向"))

        val topLevelMsg = OpenAiEndpoint.parseErrorDetail("""{"message":"quota exceeded"}""")
        assertEquals("quota exceeded", topLevelMsg)
    }

    @Test
    fun `models response parser deduplicates ids and rejects invalid envelopes`() {
        val body = """
            {"object":"list","data":[
              {"id":"gpt-4o","object":"model"},
              {"id":"gpt-4o","object":"model"},
              {"id":" openai/gpt-4o-mini "},
              {"object":"model"}
            ]}
        """.trimIndent()
        assertEquals(listOf("gpt-4o", "openai/gpt-4o-mini"), OpenAiEndpoint.parseModelsOrNull(body))

        assertEquals(emptyList<String>(), OpenAiEndpoint.parseModelsOrNull("""{"object":"list","data":[]}"""))
        assertNull(OpenAiEndpoint.parseModelsOrNull("{broken"))
        assertNull(OpenAiEndpoint.parseModelsOrNull("""{"models":[{"id":"x"}]}"""))
        assertNull(OpenAiEndpoint.parseModelsOrNull("[]"))
    }

    @Test
    fun `AiSettings defaults stay backward compatible and provider roundtrips`() {
        val legacyConstruction = AiSettings(AiChatProvider.CUSTOM_DEEPSEEK, "k1", "k2")
        assertEquals("", legacyConstruction.customOpenAiBaseUrl)
        assertEquals("", legacyConstruction.customOpenAiApiKey)
        assertEquals("", legacyConstruction.customOpenAiModel)

        assertEquals(AiChatProvider.CUSTOM_OPENAI, AiChatProvider.from("custom_openai"))
        assertEquals(AiChatProvider.BUILTIN_DEEPSEEK, AiChatProvider.from(null))
        assertEquals(AiChatProvider.BUILTIN_DEEPSEEK, AiChatProvider.from("unknown_provider"))
        for (p in AiChatProvider.entries) {
            assertEquals(p, AiChatProvider.from(p.value))
        }

        val customSettings = AiSettings(
            chatProvider = AiChatProvider.CUSTOM_OPENAI,
            customDeepSeekApiKey = "",
            customZhipuApiKey = "zp-key",
            customOpenAiBaseUrl = "https://relay.example.com/v1",
            customOpenAiApiKey = "rk-123",
            customOpenAiModel = "openai/gpt-4o",
        )
        assertEquals("openai/gpt-4o", LlmClient.effectiveModel(customSettings))
        assertEquals(LlmClient.MODEL, LlmClient.effectiveModel(legacyConstruction))
        // 自定义 OpenAI 配置绝不向 DeepSeek 解析函数暴露其 Key
        try {
            resolveDeepSeekApiKey(AiChatProvider.CUSTOM_OPENAI, builtInKey = "b", customKey = "custom-openai-key")
            org.junit.Assert.fail("CUSTOM_OPENAI must not resolve DeepSeek key")
        } catch (expected: IllegalStateException) {
            assertFalse(expected.message.orEmpty().contains("custom-openai-key"))
        }
    }

    @Test
    fun `legacy plaintext policy includes new openai keys and ignores non strings`() {
        val policy = AiSettingsLegacyStoragePolicy.inspect(
            mapOf<String, Any>(
                "chat_provider" to "custom_openai",
                "custom_openai_base_url" to "https://relay.example.com/v1",
                "custom_openai_api_key" to "sk-plain-openai",
                "custom_openai_model" to "gpt-4o",
                "custom_openai_api_key_extra" to 42,
            ),
        )
        assertTrue(policy is AiSettingsLegacyStoragePolicy.Plaintext)
        val values = (policy as AiSettingsLegacyStoragePolicy.Plaintext).values
        assertEquals("sk-plain-openai", values["custom_openai_api_key"])
        assertEquals("https://relay.example.com/v1", values["custom_openai_base_url"])
        assertEquals("gpt-4o", values["custom_openai_model"])
        assertFalse(values.containsKey("custom_openai_api_key_extra"))
    }
}
