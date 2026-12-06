/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 调用 OpenAI 兼容的 /v1/chat/completions 接口，把结果解析成联想候选。
 *
 * 项目未引入 OkHttp，这里直接用 [HttpURLConnection]，无新增依赖。
 * 所有网络异常都以 [IOException] 抛出，由调用方 [AiPredictionController] 静默处理。
 */
object AiPredictionClient {
    /** 网关回报的 token 用量与配额；缺字段时为 null。 */
    data class Usage(
        val promptTokens: Int,
        val completionTokens: Int,
        val totalTokens: Int,
        val quotaPercent: Int? = null,
        val quotaResetAt: Long? = null,
        val quotaModel: String? = null,
    )

    /** 一次联想请求的结果：可用候选 + 用量（供 [AiUsageStats] 统计）。 */
    data class Result(
        val candidates: List<String>,
        val usage: Usage?,
    )

    private const val CONNECT_TIMEOUT_MS = 1000
    private const val READ_TIMEOUT_MS = 12000
    private const val MAX_TOKENS = 40
    private const val MAX_CANDIDATES = 3
    private const val MAX_CANDIDATE_LENGTH = 12

    private const val SYSTEM_PROMPT =
        "你是中文输入法联想助手，根据用户刚输入的文本预测接下来最可能输入的 3 个短语（每个 2-8 字），" +
            "不要重复用户已经输入的文本，只输出 JSON 字符串数组，不要解释"

    /** 一次请求用的提示词与生成参数；联想、润色、续写各用各的。 */
    internal data class Prompt(
        val system: String,
        val temperature: Double,
        val maxTokens: Int,
    )

    /** 模型返回的原始正文与用量；正文怎么解析交给各个动作自己决定。 */
    internal data class ChatResult(
        val content: String,
        val usage: Usage?,
    )

    private val predictionPrompt = Prompt(SYSTEM_PROMPT, temperature = 0.7, maxTokens = MAX_TOKENS)

    suspend fun request(
        endpoint: String,
        model: String,
        apiKey: String,
        userText: String,
    ): Result = withContext(Dispatchers.IO) {
        val lastLine = userText.substringAfterLast('\n')
        val chat = chat(endpoint, model, apiKey, predictionPrompt, userText)
        Result(asIOException { parseCandidates(chat.content) }.filter { it != lastLine }, chat.usage)
    }

    /**
     * 发一次对话请求，只负责传输与外壳解析（choices[0].message.content）。
     *
     * 润色与续写复用这条通道，避免在项目里再抄一份 [HttpURLConnection] 代码。
     */
    internal suspend fun chat(
        endpoint: String,
        model: String,
        apiKey: String,
        prompt: Prompt,
        userText: String,
    ): ChatResult = withContext(Dispatchers.IO) {
        val root = asIOException {
            JSONObject(post(endpoint, apiKey, buildBody(model, prompt, userText)))
        }
        ChatResult(asIOException { extractContent(root) }, parseUsage(root))
    }

    /** 模型正文不是合法 JSON 等解析错误也按 [IOException] 抛出，调用方只需静默处理一种异常。 */
    private inline fun <T> asIOException(block: () -> T): T =
        try {
            block()
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("bad response: ${e.message}", e)
        }

    private fun buildBody(
        model: String,
        prompt: Prompt,
        userText: String,
    ): String = JSONObject().apply {
        put("model", model)
        put("temperature", prompt.temperature)
        put("max_tokens", prompt.maxTokens)
        put(
            "messages",
            JSONArray().apply {
                put(
                    JSONObject().apply {
                        put("role", "system")
                        put("content", prompt.system)
                    },
                )
                put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", userText)
                    },
                )
            },
        )
    }.toString()

    private fun post(
        endpoint: String,
        apiKey: String,
        body: String,
    ): String {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Authorization", "Bearer $apiKey")
        }
        return try {
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                val error = connection.errorStream?.bufferedReader()?.use { it.readText() }
                throw IOException("HTTP $code: $error")
            }
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** 取出 choices[0].message.content；推理类模型会把预算花在 reasoning_content 上，这里是 null。 */
    private fun extractContent(root: JSONObject): String {
        val choice = root.getJSONArray("choices").getJSONObject(0)
        val message = choice.getJSONObject("message")
        if (!message.has("content") || message.isNull("content")) {
            throw IOException(
                "no content (finish_reason=" +
                    choice.optString("finish_reason") +
                    ")，推理类模型不适合联想，请换普通对话模型",
            )
        }
        return message.getString("content")
    }

    /** 把模型正文解析成候选数组；容忍围栏代码块、前后解释文字与超长项。 */
    internal fun parseCandidates(
        content: String,
        maxLength: Int = MAX_CANDIDATE_LENGTH,
    ): List<String> {
        val array = JSONArray(extractJsonArray(content))
        val result = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val item = array.optString(i, "").trim()
            if (item.isEmpty()) continue
            if (item.length > maxLength) continue
            result.add(item)
            if (result.size >= MAX_CANDIDATES) break
        }
        return result
    }

    private fun parseUsage(root: JSONObject): Usage? {
        val u = root.optJSONObject("usage") ?: return null
        val quota = u.optJSONObject("quota")
        return Usage(
            promptTokens = u.optInt("prompt_tokens", 0),
            completionTokens = u.optInt("completion_tokens", 0),
            totalTokens = u.optInt("total_tokens", 0),
            quotaPercent = quota?.optInt("percent"),
            quotaResetAt = quota?.optString("reset_at")?.toLongOrNull(),
            quotaModel = quota?.optString("model"),
        )
    }

    /** 容忍模型把数组包在 ```json 围栏里，或前后夹带解释文字。 */
    private fun extractJsonArray(content: String): String {
        var text = content.trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```").trim()
            if (text.startsWith("json", ignoreCase = true)) {
                text = text.substring(4).trim()
            }
            if (text.endsWith("```")) {
                text = text.dropLast(3).trim()
            }
        }
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start >= 0 && end > start) {
            text = text.substring(start, end + 1)
        }
        return text
    }
}
