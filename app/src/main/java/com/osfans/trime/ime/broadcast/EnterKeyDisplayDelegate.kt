/*
 * SPDX-FileCopyrightText: 2015 - 2024 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.broadcast

import android.view.inputmethod.EditorInfo
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.ime.core.EditorEnterAction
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
        // JVM 单测里 AppPrefs 未初始化会抛异常，按未开启（false）处理。
        val returnAsEnter =
            runCatching { AppPrefs.defaultInstance().keyboard.returnKeyAsEnter.getValue() }
                .getOrDefault(false)
        return labelForSpec(EditorEnterAction.resolve(inputType, imeOptions, actionId, actionLabel, returnAsEnter))
    }

    private fun labelForSpec(spec: EditorEnterAction.Spec): String {
        val labels = theme.style.enterLabels
        if (spec.label == EditorEnterAction.Label.APP) {
            return spec.appLabel ?: labels.default
        }
        // ACTION_LABEL_ONLY 只认 App 的 actionLabel（已在上面 APP 分支处理），其余回默认标签。
        if (mode == Mode.ACTION_LABEL_ONLY) return labels.default
        return when (spec.label) {
            EditorEnterAction.Label.APP -> spec.appLabel ?: labels.default
            EditorEnterAction.Label.DEFAULT -> labels.default
            EditorEnterAction.Label.GO -> labels.go
            EditorEnterAction.Label.DONE -> labels.done
            EditorEnterAction.Label.NEXT -> labels.next
            EditorEnterAction.Label.PREVIOUS -> labels.pre
            EditorEnterAction.Label.SEARCH -> labels.search
            EditorEnterAction.Label.SEND -> labels.send
        }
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
