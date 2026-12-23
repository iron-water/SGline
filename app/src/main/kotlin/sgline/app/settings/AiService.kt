package sgline.app.settings

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import sgline.ai.network.ChatClient
import sgline.ai.network.ChatConfig
import sgline.ai.network.ChatResult

internal class MissingKey : IllegalStateException("Missing API key")

/** Read the endpoint and the key together on a worker. No secret is written to SharedPreferences. */
internal class AiService(context: Context) {
    private val preferences = context.getSharedPreferences("ai", Context.MODE_PRIVATE)
    private val vault = KeyVault(context.applicationContext)
    private val defaults = ChatConfig()

    fun config() = synchronized(lock) {
        ChatConfig(preferences.getString("url", null) ?: defaults.baseUrl,
            preferences.getString("model", null) ?: defaults.model,
            preferences.getBoolean("stream", defaults.stream))
    }

    suspend fun configured(): Boolean = withContext(Dispatchers.IO) { vault.hasKey(config().baseUrl) }

    suspend fun save(config: ChatConfig, replacement: String) = withContext(Dispatchers.IO) {
        config.validate()
        synchronized(lock) {
            if (replacement.isNotBlank()) {
                check(vault.save(replacement, config.baseUrl)) { "密钥未保存，请检查 Android 密钥库" }
            } else if (config.baseUrl != this@AiService.config().baseUrl) {
                check(!vault.hasKey(this@AiService.config().baseUrl)) { "更换服务地址时请重新输入密钥" }
            }
            check(preferences.edit().putString("url", config.baseUrl).putString("model", config.model)
                .putBoolean("stream", config.stream).commit()) { "模型设置未能保存" }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) { synchronized(lock) { check(vault.clear()) { "密钥未能移除" } } }

    suspend fun test(config: ChatConfig, key: String): ChatResult = withContext(Dispatchers.IO) {
        config.validate()
        val client = ChatClient(config, key.trim().ifEmpty { vault.read(config.baseUrl) ?: throw MissingKey() })
        runRequest(client) { test() }
    }

    suspend fun request(messages: JSONArray, tools: JSONArray = JSONArray(), onText: (String) -> Unit = {},
                        onCall: (JSONObject) -> Unit = {}): ChatResult = withContext(Dispatchers.IO) {
        val client = synchronized(lock) {
            val config = config()
            ChatClient(config, vault.read(config.baseUrl) ?: throw MissingKey())
        }
        runRequest(client) { execute(messages, tools, onText, onCall) }
    }

    private suspend fun runRequest(client: ChatClient, run: ChatClient.() -> ChatResult) =
        suspendCancellableCoroutine<ChatResult> { continuation ->
            continuation.invokeOnCancellation { client.cancel() }
            if (continuation.isActive) continuation.resumeWith(runCatching { client.run() })
        }

    private companion object { val lock = Any() }
}

internal suspend fun complete(context: Context, system: String, user: String): String {
    val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        .put(JSONObject().put("role", "user").put("content", user))
    return AiService(context).request(messages).text.also { check(it.isNotBlank()) { "模型没有返回整理结果" } }
}
