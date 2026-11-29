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

        const val DEFAULT_ENDPOINT = "https://api.deepseek.com/v1/chat/completions"
        const val DEFAULT_MODEL = "deepseek-chat"

        @Volatile
        private var instance: AiPredictionPrefs? = null

        fun defaultInstance(): AiPredictionPrefs =
            instance ?: synchronized(this) {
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
}
