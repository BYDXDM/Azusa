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
import com.osfans.trime.ime.core.InputView
import com.osfans.trime.ime.keyboard.InputFeedbackManager
import kotlinx.coroutines.launch

/**
 * 候选栏上的 AI 入口。
 *
 * 长按菜单本体在 [com.osfans.trime.ime.core.BaseInputView]（ime/core，本轮地界之外），
 * 所以这里在 ime/candidates/ 下重建同款菜单：标题行 + AI 项 + 原本的「忘记这个词 / 加入黑名单」。
 * 两个开关任一关掉时，这里不弹任何 AI 菜单，长按行为与改动前完全一致。
 */
object AiCandidateMenus {
    /** 长按候选词：续写开关打开时多加一项「AI 续写」。 */
    fun showCandidateLongPress(
        inputView: InputView,
        idx: Int,
        text: String,
        anchor: View,
        global: Boolean,
    ) {
        if (!AiWritingPrefs.continuationEntranceVisible()) {
            inputView.showCandidateActionMenu(idx, text, anchor, global)
            return
        }
        showLater(inputView, anchor) {
            menu.add(title(inputView, text)).apply { isEnabled = false }
            menu.add(AiWritingPrefs.CONTINUATION_TITLE).setOnMenuItemClickListener {
                // 结果先列成候选，用户点了才上屏；失败时列表为空，什么都不弹。
                inputView.service.runAiContinuation { suggestions ->
                    showContinuationMenu(inputView, anchor, suggestions)
                }
                true
            }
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

    /** 长按候选栏空白处：返回 true 表示这次长按被「润色这句」吃掉了。 */
    fun showPolishLongPress(inputView: InputView, anchor: View): Boolean {
        if (!AiWritingPrefs.polishEntranceVisible()) return false
        showLater(inputView, anchor) {
            menu.add(AiWritingPrefs.POLISH_TITLE).setOnMenuItemClickListener {
                inputView.service.runAiPolish()
                true
            }
        }
        return true
    }

    /** 续写结果列表：点哪条上屏哪条，不点就什么都不写进文档。 */
    fun showContinuationMenu(inputView: InputView, anchor: View, suggestions: List<String>) {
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

    private fun showLater(inputView: InputView, anchor: View, build: PopupMenu.() -> Unit) {
        inputView.service.lifecycleScope.launch {
            InputFeedbackManager.keyPressVibrate(anchor, longPress = true)
            PopupMenu(inputView.themedContext, anchor).apply {
                build()
                show()
            }
        }
    }

    /** 菜单首行的标题：加粗 + 主题高亮色，只作展示不可点。 */
    private fun title(inputView: InputView, text: String) = buildSpannedString {
        bold {
            color(inputView.scope.colors.hilitedCandidateTextColor) { append(text) }
        }
    }
}
