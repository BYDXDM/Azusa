/*
 * SPDX-FileCopyrightText: 2015 - 2024 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.broadcast

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.theme.Theme
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import timber.log.Timber

class EnterKeyDisplayDelegate(override val di: DI) : DIAware {
    private val broadcaster: InputBroadcaster by instance()
    private val theme: Theme by instance()

    companion object {
        const val DEFAULT_LABEL = "Enter"
    }

    enum class Mode {
        ACTION_LABEL_NEVER,
        ACTION_LABEL_ONLY,
        ACTION_LABEL_PREFERRED,
        CUSTOM_PREFERRED,
    }

    val mode: Mode = runCatching { Mode.entries[theme.style.enterLabelMode] }.getOrDefault(Mode.ACTION_LABEL_NEVER)

    var keyLabel: String = DEFAULT_LABEL
        private set

    fun updateLabelOnEditorInfo(info: EditorInfo) {
        updateLabel(info.inputType, info.imeOptions, info.actionId, info.actionLabel)
    }

    /**
     * 本地：回车键键面文字的唯一来源，条件必须与 handleReturnKey 的实际行为同步，
     * 否则会出现「键面写发送、按下去插换行」。
     */
    private fun labelFrom(
        inputType: Int,
        imeOptions: Int,
        actionId: Int,
        actionLabel: CharSequence?,
    ): String {
        // 开了「回车键直接发真实 Enter」时键面必须跟着显示换行：
        // 显示与行为的判定条件必须同步，否则键面写「发送」、按下去只插换行。
        // JVM 单测里 AppPrefs 未初始化会抛异常；未初始化时的默认值本就是 false，
        // 因此按「未开启」处理，键面计算不依赖宿主初始化顺序。
        val returnAsEnter =
            runCatching { AppPrefs.defaultInstance().keyboard.returnKeyAsEnter.getValue() }
                .getOrDefault(false)
        if (returnAsEnter) {
            return theme.style.enterLabels.default
        }
        // 自定义动作优先：App 用 NO_ENTER_ACTION + actionId/actionLabel 自定义「发送」按钮时，
        // 唯一可靠的文字就是它自己给的 actionLabel。走下面的 NO_ENTER_ACTION 分支只会落回
        // enter_labels.default（本主题是「换行」），正是「发送键被显示成换行」的来源。
        if (actionId != EditorInfo.IME_ACTION_UNSPECIFIED && !actionLabel.isNullOrEmpty()) {
            return actionLabel.toString()
        }
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        val actionText =
            when (action) {
                EditorInfo.IME_ACTION_DONE -> theme.style.enterLabels.done
                EditorInfo.IME_ACTION_GO -> theme.style.enterLabels.go
                EditorInfo.IME_ACTION_NEXT -> theme.style.enterLabels.next
                EditorInfo.IME_ACTION_PREVIOUS -> theme.style.enterLabels.pre
                EditorInfo.IME_ACTION_SEARCH -> theme.style.enterLabels.search
                EditorInfo.IME_ACTION_SEND -> theme.style.enterLabels.send
                else -> null
            }
        // 有动作就按动作显示，**不再看 IME_FLAG_NO_ENTER_ACTION**：
        // 多行输入框会被框架自动补上这个标志，而 App 自己声明的 SEND/DONE/SEARCH
        // 依然有意义。真机实测 com.xjs.ehviewer 的编辑框 imeOptions=0x44000006
        // （IME_ACTION_DONE | IME_FLAG_NO_ENTER_ACTION | IME_FLAG_NO_EXTRACT_UI），
        // 旧逻辑一律显示成 enter_labels.default（本主题是「换行」），回车键于是
        // 既显示成换行、按下也真插一个换行，发送不出去。
        val preferCustom = mode == Mode.ACTION_LABEL_ONLY || mode == Mode.ACTION_LABEL_PREFERRED
        // 显示与行为的判定条件必须同步：handleReturnKey 只在 actionId != UNSPECIFIED 时
        // 才 performEditorAction，这里也必须带上同一条件，否则键面写「发送」、按下插换行。
        if (preferCustom && actionId != EditorInfo.IME_ACTION_UNSPECIFIED && !actionLabel.isNullOrEmpty()) {
            return actionLabel.toString()
        }
        // ACTION_LABEL_ONLY 的含义是「只认 App 给的 actionLabel」：App 没给标签时
        // 落主题默认文案，而不是退回主题的动作文案（否则就成了 PREFERRED 的语义）。
        if (actionText != null && mode != Mode.ACTION_LABEL_ONLY) return actionText
        if (mode != Mode.ACTION_LABEL_NEVER &&
            actionId != EditorInfo.IME_ACTION_UNSPECIFIED &&
            !actionLabel.isNullOrEmpty()
        ) {
            return actionLabel.toString()
        }
        // 多行文本框且 App 没声明任何动作：框架会自动补 NO_ENTER_ACTION，落到这里就是
        // 主题的 default（「换行」）。聊天类 App 的输入框正是这种形态（真机实测
        // com.openai.chatgpt 的 inputType=0x2c001、imeOptions=0x42000000、actionId=0），
        // 用户期待的是「发送」。这里统一按「发送」呈现，行为端见 handleReturnKey。
        val multiLineText =
            inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
                inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        // IME_ACTION_NONE 是 App 显式声明「没有动作」，行为侧会发真回车，这里也必须显示「换行」，
        // 否则键面写「发送」、按下去插换行（显示与行为的判定条件必须同步）。
        if (multiLineText &&
            imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0 &&
            action != EditorInfo.IME_ACTION_NONE
        ) {
            return theme.style.enterLabels.send
        }
        return theme.style.enterLabels.default
    }

    /** Updates the visible text before notifying listeners, without repeating unchanged labels. */
    private fun updateLabel(inputType: Int, imeOptions: Int, actionId: Int, actionLabel: CharSequence?) {
        val computed = labelFrom(inputType, imeOptions, actionId, actionLabel)
        // 诊断（临时）：回车键显示成「换行/发送」时，这一行能直接指出是哪个 EditorInfo
        // 字段决定的。用 info 级别是为了让正式版也能从「实时日志」里取证——真机不在开发
        // 机上时，用户截图这一行就是唯一的现场。每次切换编辑框只刷一行，代价可接受。
        Timber.i(
            "enterLabel: inputType=0x${inputType.toString(16)} imeOptions=0x${imeOptions.toString(16)}" +
                " actionId=$actionId actionLabel=$actionLabel mode=$mode -> $computed",
        )
        if (keyLabel == computed) return
        keyLabel = computed
        broadcaster.onEnterKeyLabelUpdate(keyLabel)
    }
}
