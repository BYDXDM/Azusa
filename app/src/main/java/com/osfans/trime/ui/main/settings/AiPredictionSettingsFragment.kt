/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings

import android.content.DialogInterface
import android.text.InputType
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreference
import com.osfans.trime.R
import com.osfans.trime.ai.AiPredictionPrefs
import com.osfans.trime.ai.AiUsageStats
import com.osfans.trime.ai.AiWritingPrefs
import com.osfans.trime.data.prefs.PreferenceDelegateFragment

class AiPredictionSettingsFragment : PreferenceDelegateFragment(AiPredictionPrefs.defaultInstance()) {
    private companion object {
        const val STATS_KEY = "ai_prediction/stats"
        const val PRIVACY_KEY = "ai_prediction/writing_privacy"
    }

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        screen.findPreference<SwitchPreference>(AiPredictionPrefs.ENABLED)?.apply {
            setOnPreferenceClickListener {
                // apply 块内 this 就是 SwitchPreference；lambda 参数类型是 Preference，取不到 isChecked。
                if (isChecked) {
                    confirmEnable(this)
                } else {
                    refreshUiState()
                }
                true
            }
        }
        // 项目既有的 EditText delegate 不支持密码输入，这里补上，并避免明文 Key 显示在列表里。
        maskSecret(screen, AiPredictionPrefs.API_KEY, R.string.ai_prediction_api_key_message)
        maskSecret(screen, AiPredictionPrefs.API_KEY_2, R.string.ai_prediction_api_key2_message)
        // EditText delegate 只会显示当前值，空值时补一句用途说明。
        screen.findPreference<EditTextPreference>(AiPredictionPrefs.ENDPOINT_2)?.apply {
            summaryProvider =
                Preference.SummaryProvider<EditTextPreference> { preference ->
                    preference.text?.takeIf { it.isNotBlank() }
                        ?: preference.context.getString(R.string.ai_prediction_endpoint2_summary)
                }
        }
        screen.addPreference(
            Preference(requireContext()).apply {
                key = STATS_KEY
                title = getString(R.string.ai_prediction_stats_title)
                summary = getString(R.string.ai_prediction_stats_summary)
                setOnPreferenceClickListener {
                    showStatsDialog()
                    true
                }
            },
        )
        addAiWritingPreferences(screen)
    }

    /**
     * 润色 / 续写两个开关 + 隐私说明。
     *
     * 不走 delegate：delegate 的标题必须是 `@StringRes`，而本轮改动不许碰 res/values/strings.xml
     * （地界之外），这里改用 [SwitchPreference] + Kotlin 字面量，读写的是同一份 SharedPreferences。
     */
    private fun addAiWritingPreferences(screen: PreferenceScreen) {
        screen.addPreference(
            SwitchPreference(requireContext()).apply {
                key = AiWritingPrefs.POLISH_ENABLED
                title = AiWritingPrefs.POLISH_TITLE
                summary = AiWritingPrefs.POLISH_SUMMARY
                isChecked = AiWritingPrefs.polishEnabled()
                setOnPreferenceChangeListener { _, newValue ->
                    AiWritingPrefs.setPolishEnabled(newValue as? Boolean ?: false)
                    true
                }
            },
        )
        screen.addPreference(
            SwitchPreference(requireContext()).apply {
                key = AiWritingPrefs.CONTINUATION_ENABLED
                title = AiWritingPrefs.CONTINUATION_TITLE
                summary = AiWritingPrefs.CONTINUATION_SUMMARY
                isChecked = AiWritingPrefs.continuationEnabled()
                setOnPreferenceChangeListener { _, newValue ->
                    AiWritingPrefs.setContinuationEnabled(newValue as? Boolean ?: false)
                    true
                }
            },
        )
        screen.addPreference(
            Preference(requireContext()).apply {
                key = PRIVACY_KEY
                title = AiWritingPrefs.PRIVACY_TITLE
                summary = AiWritingPrefs.PRIVACY_SUMMARY
                isSelectable = false
            },
        )
    }

    /** 把 Key 输入框改成密码样式，并在列表里只显示掩码。 */
    private fun maskSecret(
        screen: PreferenceScreen,
        key: String,
        @StringRes emptyHint: Int,
    ) {
        screen.findPreference<EditTextPreference>(key)?.apply {
            setOnBindEditTextListener { editText ->
                editText.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            summaryProvider =
                Preference.SummaryProvider<EditTextPreference> { preference ->
                    if (preference.text.isNullOrBlank()) {
                        preference.context.getString(emptyHint)
                    } else {
                        "••••••••"
                    }
                }
        }
    }

    /** 用量数字直接读 [AiUsageStats]，不做缓存：Dialog 每次打开都是最新值。 */
    private fun showStatsDialog() {
        val today = AiUsageStats.today()
        val week = AiUsageStats.recent(7)
        val total = AiUsageStats.total()
        val text =
            buildString {
                appendLine("今日：${today.requests} 次请求，${today.totalTokens} tokens")
                appendLine("  提示 ${today.promptTokens} / 生成 ${today.completionTokens}")
                appendLine("最近 7 天：${week.requests} 次，${week.totalTokens} tokens")
                appendLine("累计：${total.requests} 次，${total.totalTokens} tokens")
                AiUsageStats.lastQuota()?.let {
                    append("配额：${it.percent}%（${it.model}）")
                }
            }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ai_prediction_stats_dialog_title)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // 本页不在 AppPrefs.providers 里，收不到全局 SharedPreferences 变更回调，手动刷新一次联动状态。
    private fun refreshUiState() {
        view?.post {
            evaluateVisibility()
            syncAiWritingSwitches()
        }
    }

    /** 两个子开关跟随 AI 总开关：总开关关着时置灰（值保留，重新打开即恢复）。 */
    private fun syncAiWritingSwitches() {
        val screen = preferenceScreen ?: return
        val masterEnabled = AiPredictionPrefs.defaultInstance().enabled.getValue()
        listOf(AiWritingPrefs.POLISH_ENABLED, AiWritingPrefs.CONTINUATION_ENABLED).forEach { key ->
            screen.findPreference<SwitchPreference>(key)?.isEnabled = masterEnabled
        }
    }

    /**
     * 点击时 SwitchPreference 已把 isChecked 翻成 true，这里要求用户确认内容会外发；
     * 取消（含点外部关闭）则把开关拨回 false，避免未经确认就开启。
     */
    private fun confirmEnable(preference: SwitchPreference) {
        val dismiss = DialogInterface.OnClickListener { _, _ ->
            preference.isChecked = false
            refreshUiState()
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ai_prediction_enabled_title)
            .setMessage(R.string.ai_prediction_enabled_warning)
            .setPositiveButton(android.R.string.ok) { _, _ -> refreshUiState() }
            .setNegativeButton(android.R.string.cancel, dismiss)
            .setOnCancelListener {
                preference.isChecked = false
                refreshUiState()
            }
            .show()
    }
}
