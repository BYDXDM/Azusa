/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * 回车键「键面文案」与「按下行为」的唯一判定源，显示侧与执行侧共用，杜绝各写一套条件漂移。
 */
internal object EditorEnterAction {
    enum class Label {
        APP,
        DEFAULT,
        GO,
        DONE,
        NEXT,
        PREVIOUS,
        SEARCH,
        SEND,
    }

    /**
     * @param editorAction null = 发真实 Enter（换行）；非 null = performEditorAction(editorAction)。
     * @param isSendAttempt true 时 performEditorAction 成功后须延迟按效果校验，被串流吞掉才回退真实 Enter。
     */
    data class Spec(
        val editorAction: Int?,
        val isSendAttempt: Boolean,
        val label: Label,
        val appLabel: String? = null,
    )

    fun resolve(
        inputType: Int,
        imeOptions: Int,
        actionId: Int,
        actionLabel: CharSequence?,
        returnAsEnter: Boolean = false,
    ): Spec {
        if (returnAsEnter) return Spec(null, false, Label.DEFAULT)

        if (actionId != EditorInfo.IME_ACTION_UNSPECIFIED && !actionLabel.isNullOrEmpty()) {
            return Spec(
                editorAction = actionId,
                isSendAttempt = actionId == EditorInfo.IME_ACTION_SEND,
                label = Label.APP,
                appLabel = actionLabel.toString(),
            )
        }

        if (inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL) {
            return Spec(null, false, Label.DEFAULT)
        }

        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        return when (action) {
            EditorInfo.IME_ACTION_SEND -> Spec(action, true, Label.SEND)

            EditorInfo.IME_ACTION_DONE -> Spec(action, false, Label.DONE)

            EditorInfo.IME_ACTION_GO -> Spec(action, false, Label.GO)

            EditorInfo.IME_ACTION_NEXT -> Spec(action, false, Label.NEXT)

            EditorInfo.IME_ACTION_PREVIOUS -> Spec(action, false, Label.PREVIOUS)

            EditorInfo.IME_ACTION_SEARCH -> Spec(action, false, Label.SEARCH)

            EditorInfo.IME_ACTION_NONE -> Spec(null, false, Label.DEFAULT)

            EditorInfo.IME_ACTION_UNSPECIFIED -> {
                if (inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT) {
                    Spec(EditorInfo.IME_ACTION_SEND, true, Label.SEND)
                } else {
                    Spec(null, false, Label.DEFAULT)
                }
            }

            else -> Spec(action, false, Label.DEFAULT)
        }
    }

    /**
     * performEditorAction 返回 false 说明被明确拒绝，立即回退；
     * 返回 true 时必须等到应用异步处理完（由调用方延迟后调用）再看：
     * 只有原本非空草稿一字未变才判定被吞。空草稿原样不变不算失败（例如空草稿发送被忽略）。
     */
    fun shouldFallbackToEnter(
        handled: Boolean,
        before: String?,
        after: String?,
    ): Boolean = !handled || (before != null && before.isNotEmpty() && before == after)

    private const val MUSE_PACKAGE_NAME = "com.facebook.aura"

    /**
     * Muse 的 Compose 输入框声明 UNSPECIFIED + NO_ENTER_ACTION：performEditorAction(SEND) 空返回 true，
     * 普通软键盘回车（带 FLAG_SOFT_KEYBOARD、deviceId = -1）又被它的 onPreviewKeyEvent 判为换行。
     * 其硬件回车分支只认 flags 不含 FLAG_SOFT_KEYBOARD 且 deviceId != -1 的 Enter。
     * （isSendAttempt 为 false 或开启「回车换行」时不走此分支，避免 Muse 非发送输入态被劫持。）
     */
    fun shouldSendHardwareEnter(
        packageName: String?,
        isSendAttempt: Boolean,
    ): Boolean = packageName == MUSE_PACKAGE_NAME && isSendAttempt

    /** 一次性清理旧版本为了 UU 远程而开过的全局 raw Enter 开关，避免升级后仍劫持正常 App。 */
    fun shouldClearLegacyReturnAsEnter(
        alreadyMigrated: Boolean,
        stored: Boolean,
    ): Boolean = !alreadyMigrated && stored
}
