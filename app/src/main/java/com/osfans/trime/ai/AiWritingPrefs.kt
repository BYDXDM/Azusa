/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ai

import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.osfans.trime.util.appContext

/**
 * 润色 / 续写两个开关的存储。
 *
 * 没有复用 [com.osfans.trime.data.prefs.PreferenceDelegateOwner]：它的标题必须是 `@StringRes`，
 * 而本轮的地界不含 res/values/strings.xml，所以这里直接读写同一份 SharedPreferences，
 * 文案由设置页用 Kotlin 字面量给出（缺 i18n，已记进 PROGRESS.md）。
 */
object AiWritingPrefs {
    const val POLISH_ENABLED = "ai_prediction/polish_enabled"
    const val CONTINUATION_ENABLED = "ai_prediction/continuation_enabled"

    const val POLISH_TITLE = "润色这句"
    const val POLISH_SUMMARY = "长按候选栏空白处，把光标前这段话交给 AI 改写后原地替换"
    const val CONTINUATION_TITLE = "AI 续写"
    const val CONTINUATION_SUMMARY = "长按候选词，让 AI 接着写几句；结果先列出来，点了才上屏"
    const val PRIVACY_TITLE = "隐私说明"
    const val PRIVACY_SUMMARY =
        "润色与续写只在你点选菜单时，把光标前最多 200 字发送到上面填写的 AI 服务；请求失败只记一行日志，不弹窗、不改文档。"

    fun polishEnabled(): Boolean = shared().getBoolean(POLISH_ENABLED, false)

    fun continuationEnabled(): Boolean = shared().getBoolean(CONTINUATION_ENABLED, false)

    fun setPolishEnabled(value: Boolean) {
        shared().edit().putBoolean(POLISH_ENABLED, value).apply()
    }

    fun setContinuationEnabled(value: Boolean) {
        shared().edit().putBoolean(CONTINUATION_ENABLED, value).apply()
    }

    /** 长按空白处出不出「润色这句」：AI 总开关与子开关都开才出。 */
    fun polishEntranceVisible(): Boolean = AiPredictionPrefs.defaultInstance().enabled.getValue() && polishEnabled()

    /** 长按候选词出不出「AI 续写」：AI 总开关与子开关都开才出。 */
    fun continuationEntranceVisible(): Boolean = AiPredictionPrefs.defaultInstance().enabled.getValue() && continuationEnabled()

    private fun shared(): SharedPreferences = PreferenceManager.getDefaultSharedPreferences(appContext)
}
