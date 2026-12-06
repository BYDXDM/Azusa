/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ai

/**
 * 主/备用接口的统一出口。
 *
 * 联想（[AiPredictionController]）与润色续写（[AiWritingGateway]）都从这里取「当前该用哪个接口」：
 * 主接口故障进入冷却期后一律走备用接口，冷却到期后的第一次真实请求重新尝试主接口。
 */
internal object AiEndpoints {
    data class Target(
        val endpoint: String,
        val model: String,
        val apiKey: String,
    )

    fun primary(prefs: AiPredictionPrefs = AiPredictionPrefs.defaultInstance()): Target = Target(
        prefs.endpoint.getValue(),
        prefs.model.getValue(),
        prefs.apiKey.getValue(),
    )

    /** 备用接口的完整配置；endpoint/model 任一为空即返回 null，表示未配置备用接口。 */
    fun secondary(prefs: AiPredictionPrefs = AiPredictionPrefs.defaultInstance()): Target? {
        val endpoint = prefs.endpoint2.getValue().trim()
        val model = prefs.model2.getValue().trim()
        if (endpoint.isEmpty() || model.isEmpty()) return null
        // 备用 Key 留空时复用主 Key：多数网关是同一个 Key 下的不同地址。
        val apiKey = prefs.apiKey2.getValue().ifBlank { prefs.apiKey.getValue() }
        return Target(endpoint, model, apiKey)
    }

    /** 冷却期内的请求直接走备用接口；冷却到期后重新尝试主接口（成功即静默回主）。 */
    fun active(prefs: AiPredictionPrefs = AiPredictionPrefs.defaultInstance()): Target {
        val secondary = secondary(prefs)
        if (secondary != null && System.currentTimeMillis() < prefs.failoverUntil.getValue()) {
            return secondary
        }
        return primary(prefs)
    }

    suspend fun chat(
        target: Target,
        prompt: AiPredictionClient.Prompt,
        userText: String,
    ): AiPredictionClient.ChatResult = AiPredictionClient.chat(
        target.endpoint,
        target.model,
        target.apiKey,
        prompt,
        userText,
    )

    suspend fun request(
        target: Target,
        userText: String,
    ): AiPredictionClient.Result = AiPredictionClient.request(
        target.endpoint,
        target.model,
        target.apiKey,
        userText,
    )
}
