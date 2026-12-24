/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.clip

/**
 * 剪贴板建议条的放行规则：同一条内容最多在 [SUGGESTION_SHOW_LIMIT] 次「弹键盘会话」里放行，
 * 换内容重新计数。同一次弹键盘会话里的重复回调（如补读与系统通知重叠）只扣一次额度。
 *
 * 计数必须活在进程级单例（[ClipboardHelper]）里：候选栏那一层随输入会话重建，
 * 在那里计数每次弹出键盘都会归零，等于没有上限。抽成纯逻辑便于单测。
 */
internal class ClipboardSuggestionLimiter(private val limit: Int = SUGGESTION_SHOW_LIMIT) {
    private var content: String? = null

    /** 当前这条内容已在多少个不同会话里放行过。 */
    var shownCount: Int = 0
        private set

    private var sessionSeq = 0L
    private var countedSession = -1L
    private var sessionAllowed = false

    /** 每次键盘弹出（onStartInputView）调用一次，开启新计数会话。 */
    fun beginSession() {
        sessionSeq++
    }

    fun allow(text: String?): Boolean {
        val normalized = text.orEmpty()
        if (normalized != content) {
            content = normalized
            shownCount = 0
            countedSession = -1L
        }
        // 同一会话里已经判过这条内容：直接沿用判定结果，不重复加 shownCount。
        if (countedSession == sessionSeq) return sessionAllowed
        val ok = shownCount < limit
        countedSession = sessionSeq
        sessionAllowed = ok
        if (ok) shownCount++
        return ok
    }

    companion object {
        /** 同一条剪贴内容最多在多少次「弹出键盘」时把建议条送到候选栏。 */
        const val SUGGESTION_SHOW_LIMIT = 2
    }
}
