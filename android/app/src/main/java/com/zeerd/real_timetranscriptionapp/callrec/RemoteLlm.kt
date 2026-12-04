package com.zeerd.real_timetranscriptionapp.callrec

import android.content.Context
import com.aallam.openai.api.chat.ChatCompletionRequest
import com.aallam.openai.api.chat.ChatMessage
import com.aallam.openai.api.http.Timeout
import com.aallam.openai.api.logging.LogLevel
import com.aallam.openai.api.model.ModelId
import com.aallam.openai.client.LoggingConfig
import com.aallam.openai.client.OpenAI
import com.aallam.openai.client.OpenAIConfig
import com.aallam.openai.client.OpenAIHost
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import kotlin.time.Duration.Companion.seconds

/**
 * 远程大模型配置。走 OpenAI 兼容协议（/v1/chat/completions），
 * 因此 OpenAI、DeepSeek、通义、Moonshot、本地 Ollama/LM Studio 都能直接用。
 */
data class RemoteLlmConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val temperature: Double = 0.2,
    val maxTokens: Int = 1200
) {
    /** 开关打开且三项必填都有值，才真正走远程；否则静默回退到本地/规则。 */
    val isReady: Boolean
        get() = enabled &&
            baseUrl.isNotBlank() &&
            apiKey.isNotBlank() &&
            model.isNotBlank()

    companion object {
        data class Preset(val name: String, val baseUrl: String, val model: String)

        /** 只是「一键填入」的示例，用户可以改成任意 OpenAI 兼容端点。 */
        val PRESETS = listOf(
            Preset("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
            Preset("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
            Preset("Ollama（本机/局域网）", "http://192.168.1.10:11434/v1", "qwen2.5:7b")
        )
    }
}

/** 配置落盘：与 ModelManager 共用 "settings" 这份 SharedPreferences。 */
object RemoteLlmStore {
    private const val PREFS = "settings"
    private const val KEY_ENABLED = "remote_llm_enabled"
    private const val KEY_BASE_URL = "remote_llm_base_url"
    private const val KEY_API_KEY = "remote_llm_api_key"
    private const val KEY_MODEL = "remote_llm_model"
    private const val KEY_TEMPERATURE = "remote_llm_temperature"
    private const val KEY_MAX_TOKENS = "remote_llm_max_tokens"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): RemoteLlmConfig {
        val p = prefs(context)
        return RemoteLlmConfig(
            enabled = p.getBoolean(KEY_ENABLED, false),
            baseUrl = p.getString(KEY_BASE_URL, "").orEmpty(),
            apiKey = p.getString(KEY_API_KEY, "").orEmpty(),
            model = p.getString(KEY_MODEL, "").orEmpty(),
            temperature = p.getString(KEY_TEMPERATURE, null)?.toDoubleOrNull() ?: 0.2,
            maxTokens = p.getInt(KEY_MAX_TOKENS, 1200)
        )
    }

    fun save(context: Context, config: RemoteLlmConfig) {
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_BASE_URL, config.baseUrl.trim())
            .putString(KEY_API_KEY, config.apiKey.trim())
            .putString(KEY_MODEL, config.model.trim())
            .putString(KEY_TEMPERATURE, config.temperature.toString())
            .putInt(KEY_MAX_TOKENS, config.maxTokens)
            .apply()
    }
}

/**
 * 远程 LLM 调用器（[com.aallam.openai:openai-client]，MIT）。
 *
 * 只用于「最终分析」这类每次通话一次的低频请求；边转写边猜意图仍交给本地模型，
 * 避免每 1.2 秒打一次付费 API。
 */
class RemoteLlmClient(private val config: RemoteLlmConfig) : AutoCloseable {

    private val client: OpenAI by lazy {
        OpenAI(
            OpenAIConfig(
                token = config.apiKey.trim(),
                // 远程模型首 token 可能较慢（推理型模型更明显），socket 给足 120s
                timeout = Timeout(connect = 20.seconds, socket = 120.seconds, request = 180.seconds),
                host = OpenAIHost(baseUrl = normalizeBaseUrl(config.baseUrl)),
                engine = OkHttp.create(),
                // 默认日志会打印 Authorization 头，关掉
                logging = LoggingConfig(logLevel = LogLevel.None)
            )
        )
    }

    suspend fun complete(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = config.maxTokens
    ): String = withContext(Dispatchers.IO) {
        val completion = client.chatCompletion(
            ChatCompletionRequest(
                model = ModelId(config.model.trim()),
                messages = listOf(
                    ChatMessage.System(systemPrompt),
                    ChatMessage.User(userPrompt)
                ),
                temperature = config.temperature,
                maxTokens = maxTokens
            )
        )
        completion.choices.firstOrNull()?.message?.content?.trim().orEmpty()
    }

    /** 设置页「测试连接」用：发一条极短请求，成功返回模型的回复。 */
    suspend fun test(): String =
        complete("你是连通性测试助手。", "只回复两个字：正常", maxTokens = 16)

    override fun close() {
        runCatching { client.close() }
    }

    companion object {
        /**
         * OpenAIHost 要求 baseUrl 以 "/" 结尾；用户常只填到域名，
         * 这里补上默认的 /v1/。带路径的地址（如 https://xx/openai/v1）原样保留。
         */
        fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return trimmed
            val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "https://$trimmed"
            }
            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return withScheme.trimEnd('/') + "/"
            val path = uri.path.orEmpty().trim('/')
            val base = withScheme.trimEnd('/')
            return if (path.isEmpty()) "$base/v1/" else "$base/"
        }
    }
}