/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ai

import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.osfans.trime.R
import com.osfans.trime.data.prefs.PreferenceDelegate
import com.osfans.trime.data.prefs.PreferenceDelegateOwner
import com.osfans.trime.util.appContext

/**
 * AI 联想的偏好设置。
 *
 * 复用项目既有的 [PreferenceDelegateOwner]（底层是
 * [PreferenceManager.getDefaultSharedPreferences]，与 AppPrefs 同一份存储），
 * 因此设置页写入的值与 [com.osfans.trime.ai.AiPredictionController] 读到的是同一份。
 */
class AiPredictionPrefs(
    shared: SharedPreferences,
) : PreferenceDelegateOwner(shared, R.string.ai_prediction) {
    companion object {
        const val ENABLED = "ai_prediction/enabled"
        const val ENDPOINT = "ai_prediction/endpoint"
        const val MODEL = "ai_prediction/model"
        const val API_KEY = "ai_prediction/api_key"

        /** 备用接口；三项任一为空即视为未配置，主接口失败时不做切换。 */
        const val ENDPOINT_2 = "ai_prediction/endpoint2"
        const val MODEL_2 = "ai_prediction/model2"
        const val API_KEY_2 = "ai_prediction/api_key2"

        /** 主接口故障切换的冷却截止时间（epoch millis）；不暴露到设置页。 */
        const val FAILOVER_UNTIL = "ai_prediction/failover_until"

        const val DEFAULT_ENDPOINT = "https://api.deepseek.com/v1/chat/completions"
        const val DEFAULT_MODEL = "deepseek-chat"

        @Volatile
        private var instance: AiPredictionPrefs? = null

        fun defaultInstance(): AiPredictionPrefs = instance ?: synchronized(this) {
            instance ?: AiPredictionPrefs(
                PreferenceManager.getDefaultSharedPreferences(appContext),
            ).also { instance = it }
        }
    }

    val enabled: PreferenceDelegate<Boolean> = switch(
        R.string.ai_prediction_enabled_title,
        ENABLED,
        false,
        summary = R.string.ai_prediction_enabled_summary,
    )

    val endpoint: PreferenceDelegate<String> = editText(
        R.string.ai_prediction_endpoint_title,
        ENDPOINT,
        DEFAULT_ENDPOINT,
        enableUiOn = { enabled.getValue() },
    )

    val model: PreferenceDelegate<String> = editText(
        R.string.ai_prediction_model_title,
        MODEL,
        DEFAULT_MODEL,
        enableUiOn = { enabled.getValue() },
    )

    val apiKey: PreferenceDelegate<String> = editText(
        R.string.ai_prediction_api_key_title,
        API_KEY,
        "",
        message = R.string.ai_prediction_api_key_message,
        enableUiOn = { enabled.getValue() },
    )

    val endpoint2: PreferenceDelegate<String> = editText(
        R.string.ai_prediction_endpoint2_title,
        ENDPOINT_2,
        "",
        enableUiOn = { enabled.getValue() },
    )

    val model2: PreferenceDelegate<String> = editText(
        R.string.ai_prediction_model2_title,
        MODEL_2,
        "",
        enableUiOn = { enabled.getValue() },
    )

    val apiKey2: PreferenceDelegate<String> = editText(
        R.string.ai_prediction_api_key2_title,
        API_KEY_2,
        "",
        message = R.string.ai_prediction_api_key2_message,
        enableUiOn = { enabled.getValue() },
    )

    /**
     * 主接口故障后进入冷却，冷却期内请求直接走备用接口；冷却结束后的第一次请求会重新尝试主接口。
     * 用 [long] 而非 [editText]：这个值由代码维护，不需要出现在设置页。
     */
    val failoverUntil = long(FAILOVER_UNTIL, 0L)
}
