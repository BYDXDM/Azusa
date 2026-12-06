/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ai

/**
 * [AiTextActions.Gateway] 的真实实现：复用 [AiPredictionClient] 的网络栈（HttpURLConnection，无新增依赖）。
 *
 * 只用 [AiEndpoints.active] 选出的那一个接口，失败即结束——不在这里立刻换接口重试：
 * 输入法要的是「要么一次成功，要么安静地什么都没有」。
 */
internal object AiWritingGateway : AiTextActions.Gateway {
    private const val POLISH_MAX_TOKENS = 200
    private const val CONTINUATION_MAX_TOKENS = 120
    private const val MAX_SUGGESTION_LENGTH = 40

    private const val POLISH_SYSTEM =
        "你是中文写作助手。把用户给出的这段文字改得更通顺、更简洁，保留原意与原语气，" +
            "不要扩写、不要解释、不要加引号，只输出改写后的正文"
    private const val CONTINUATION_SYSTEM =
        "你是中文输入法的接续助手。顺着用户给出的这段文字继续写下去，" +
            "给 3 个各 6-20 字的接续片段，不要重复原文，只输出 JSON 字符串数组，不要解释"

    private val polishPrompt = AiPredictionClient.Prompt(POLISH_SYSTEM, 0.3, POLISH_MAX_TOKENS)
    private val continuationPrompt = AiPredictionClient.Prompt(CONTINUATION_SYSTEM, 0.8, CONTINUATION_MAX_TOKENS)

    override suspend fun complete(kind: AiTextActions.Kind, userText: String): List<String> {
        val prompt = when (kind) {
            AiTextActions.Kind.POLISH -> polishPrompt
            AiTextActions.Kind.CONTINUATION -> continuationPrompt
        }
        val result = AiEndpoints.chat(AiEndpoints.active(), prompt, userText)
        result.usage?.let { AiUsageStats.record(it) }
        return when (kind) {
            AiTextActions.Kind.POLISH -> listOfNotNull(parseRewrite(result.content))
            AiTextActions.Kind.CONTINUATION -> AiPredictionClient.parseCandidates(result.content, MAX_SUGGESTION_LENGTH)
        }
    }

    /** 润色只要一行正文：去掉围栏标记、首尾引号与模型多余的解释行。 */
    internal fun parseRewrite(content: String): String? {
        val line = content.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("```") }
            ?: return null
        return line.trim('"', '\'', '“', '”', '「', '」', ' ', '\t').takeIf { it.isNotEmpty() }
    }
}
