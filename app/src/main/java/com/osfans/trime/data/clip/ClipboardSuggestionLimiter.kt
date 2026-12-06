/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.clip

/**
 * 剪贴板建议条的放行规则：同一条内容最多放行 [SUGGESTION_SHOW_LIMIT] 次，换内容重新计数。
 *
 * 计数必须活在进程级单例（[ClipboardHelper]）里：候选栏那一层随输入会话重建，
 * 在那里计数每次弹出键盘都会归零，等于没有上限。抽成纯逻辑便于单测。
 */
internal class ClipboardSuggestionLimiter(private val limit: Int = SUGGESTION_SHOW_LIMIT) {
    private var content: String? = null

    /** 当前这条内容已放行的次数。 */
    var shownCount: Int = 0
        private set

    fun allow(text: String?): Boolean {
        val normalized = text.orEmpty()
        if (normalized != content) {
            content = normalized
            shownCount = 0
        }
        if (shownCount >= limit) return false
        shownCount++
        return true
    }

    companion object {
        /** 同一条剪贴内容最多在多少次「弹出键盘」时把建议条送到候选栏。 */
        const val SUGGESTION_SHOW_LIMIT = 2
    }
}
