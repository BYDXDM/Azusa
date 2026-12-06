/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.candidates

import android.view.View
import android.widget.PopupMenu
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.R
import com.osfans.trime.ai.AiWritingPrefs
import com.osfans.trime.data.userdict.BlacklistStore
import com.osfans.trime.ime.core.BaseInputView
import com.osfans.trime.ime.feedback.InputFeedbackManager
import kotlinx.coroutines.launch

/**
 * 候选栏上的 AI 入口。
 *
 * 长按候选栏（空白处或候选词）都会列出「润色这句」与「AI 续写」，各自受设置页开关控制；
 * 两个开关都关着时走 [BaseInputView.showCandidateActionMenu] 原菜单，行为与改动前完全一致。
 * 菜单本体在 ime/core/BaseInputView（本轮地界之外），这里用同样的标题与原有条目重建一份。
 */
object AiCandidateMenus {
    /** 长按候选词：AI 项插在标题下，后面仍是原有的「忘记这个词 / 加入黑名单」。 */
    fun showCandidateLongPress(
        inputView: BaseInputView,
        idx: Int,
        text: String,
        anchor: View,
        global: Boolean,
    ) {
        if (!anyAiEntryVisible()) {
            inputView.showCandidateActionMenu(idx, text, anchor, global)
            return
        }
        showLater(inputView, anchor) {
            menu.add(title(inputView, text)).apply { isEnabled = false }
            addAiEntries(inputView, anchor)
            menu.add(R.string.forget_this_word).setOnMenuItemClickListener {
                inputView.rime.runIfReady { deleteCandidate(idx, global) }
                true
            }
            menu.add(R.string.blacklist_add).setOnMenuItemClickListener {
                BlacklistStore.add(text)
                // 黑名单是纯显示层过滤，写盘后让候选栏重新过滤一遍即可。
                inputView.onBlacklistUpdated?.invoke()
                true
            }
        }
    }

    /** 长按候选栏空白处：返回 true 表示这次长按被 AI 菜单吃掉了。 */
    fun showPolishLongPress(inputView: BaseInputView, anchor: View): Boolean {
        if (!anyAiEntryVisible()) return false
        showLater(inputView, anchor) { addAiEntries(inputView, anchor) }
        return true
    }

    /** 续写结果列表：点哪条上屏哪条，不点就什么都不写进文档。 */
    fun showContinuationMenu(inputView: BaseInputView, anchor: View, suggestions: List<String>) {
        if (suggestions.isEmpty() || !anchor.isAttachedToWindow) return
        PopupMenu(inputView.themedContext, anchor).apply {
            menu.add(title(inputView, AiWritingPrefs.CONTINUATION_TITLE)).apply { isEnabled = false }
            suggestions.forEach { suggestion ->
                menu.add(suggestion).setOnMenuItemClickListener {
                    inputView.service.commitText(suggestion)
                    true
                }
            }
            show()
        }
    }

    private fun anyAiEntryVisible(): Boolean =
        AiWritingPrefs.polishEntranceVisible() || AiWritingPrefs.continuationEntranceVisible()

    /** 两个 AI 项各自按开关出现；真正执行时服务层还会再判一次开关。 */
    private fun PopupMenu.addAiEntries(inputView: BaseInputView, anchor: View) {
        if (AiWritingPrefs.polishEntranceVisible()) {
            menu.add(AiWritingPrefs.POLISH_TITLE).setOnMenuItemClickListener {
                inputView.service.runAiPolish()
                true
            }
        }
        if (AiWritingPrefs.continuationEntranceVisible()) {
            menu.add(AiWritingPrefs.CONTINUATION_TITLE).setOnMenuItemClickListener {
                // 结果先列成候选，用户点了才上屏；失败时列表为空，什么都不弹。
                inputView.service.runAiContinuation { suggestions ->
                    showContinuationMenu(inputView, anchor, suggestions)
                }
                true
            }
        }
    }

    private fun showLater(inputView: BaseInputView, anchor: View, build: PopupMenu.() -> Unit) {
        inputView.service.lifecycleScope.launch {
            InputFeedbackManager.keyPressVibrate(anchor, longPress = true)
            PopupMenu(inputView.themedContext, anchor).apply {
                build()
                show()
            }
        }
    }

    /** 菜单首行的标题：加粗 + 主题高亮色，只作展示不可点。 */
    private fun title(inputView: BaseInputView, text: String) = buildSpannedString {
        bold {
            color(inputView.scope.colors.hilitedCandidateTextColor) { append(text) }
        }
    }
}
