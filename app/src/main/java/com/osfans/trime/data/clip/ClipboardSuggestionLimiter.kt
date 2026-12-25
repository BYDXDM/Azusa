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
    private var dismissedContent: String? = null

    /** 每次键盘弹出（onStartInputView）调用一次，开启新计数会话。 */
    fun beginSession() {
        sessionSeq++
    }

    /** 用户点击粘贴或点 X 关闭建议条：同一条内容后续不再弹（直到复制了新内容或产生新的剪贴事件）。 */
    fun dismiss(text: String?) {
        val normalized = text.orEmpty()
        dismissedContent = normalized
        if (normalized == content) {
            sessionAllowed = false
        }
    }

    fun isDismissed(text: String?): Boolean = dismissedContent != null && text.orEmpty() == dismissedContent

    /** 系统剪贴板发生了一次真实的新复制（已通过时间戳+内容去重）时解除关闭标记。 */
    fun resetDismissal() {
        dismissedContent = null
        countedSession = -1L
    }

    fun allow(text: String?): Boolean {
        val normalized = text.orEmpty()
        if (isDismissed(normalized)) return false
        if (normalized != content) {
            content = normalized
            shownCount = 0
            countedSession = -1L
            dismissedContent = null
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
