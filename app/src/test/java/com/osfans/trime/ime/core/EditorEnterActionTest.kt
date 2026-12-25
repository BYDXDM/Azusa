/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class EditorEnterActionTest :
    StringSpec({
        val text = InputType.TYPE_CLASS_TEXT
        val multi = text or InputType.TYPE_TEXT_FLAG_MULTI_LINE

        "显式 SEND 忽略 NO_ENTER_ACTION 派发 SEND 并走发送校验，键面标签为发送" {
            val spec = EditorEnterAction.resolve(text, EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION, 0, null)
            spec.editorAction shouldBe EditorInfo.IME_ACTION_SEND
            spec.isSendAttempt shouldBe true
            spec.label shouldBe EditorEnterAction.Label.SEND
        }

        "多行 UNSPECIFIED 带 NO_ENTER_ACTION 尝试 SEND，而不是直接换行" {
            val spec = EditorEnterAction.resolve(text, EditorInfo.IME_ACTION_UNSPECIFIED or EditorInfo.IME_FLAG_NO_ENTER_ACTION, 0, null)
            spec.editorAction shouldBe EditorInfo.IME_ACTION_SEND
            spec.isSendAttempt shouldBe true
            spec.label shouldBe EditorEnterAction.Label.SEND
        }

        "多行无 NO_ENTER_ACTION 的 UNSPECIFIED 文本框同样先尝试 SEND" {
            val spec = EditorEnterAction.resolve(multi, EditorInfo.IME_ACTION_UNSPECIFIED, 0, null)
            spec.editorAction shouldBe EditorInfo.IME_ACTION_SEND
            spec.isSendAttempt shouldBe true
            spec.label shouldBe EditorEnterAction.Label.SEND
        }

        "IME_ACTION_NONE 保持换行与默认标签" {
            val spec = EditorEnterAction.resolve(multi, EditorInfo.IME_ACTION_NONE, 0, null)
            spec.editorAction shouldBe null
            spec.isSendAttempt shouldBe false
            spec.label shouldBe EditorEnterAction.Label.DEFAULT
        }

        "DONE GO SEARCH NEXT PREVIOUS 按 App 声明动作执行并给出对应标签" {
            val cases = listOf(
                EditorInfo.IME_ACTION_DONE to EditorEnterAction.Label.DONE,
                EditorInfo.IME_ACTION_GO to EditorEnterAction.Label.GO,
                EditorInfo.IME_ACTION_SEARCH to EditorEnterAction.Label.SEARCH,
                EditorInfo.IME_ACTION_NEXT to EditorEnterAction.Label.NEXT,
                EditorInfo.IME_ACTION_PREVIOUS to EditorEnterAction.Label.PREVIOUS,
            )
            for ((action, label) in cases) {
                val spec = EditorEnterAction.resolve(text, action or EditorInfo.IME_FLAG_NO_ENTER_ACTION, 0, null)
                spec.editorAction shouldBe action
                spec.isSendAttempt shouldBe false
                spec.label shouldBe label
            }
        }

        "带非空 actionLabel 的自定义 actionId 优先并显示应用标签，SEND 仍参与校验" {
            val custom = EditorEnterAction.resolve(text, EditorInfo.IME_ACTION_SEARCH, 42, "Approve")
            custom.editorAction shouldBe 42
            custom.label shouldBe EditorEnterAction.Label.APP
            custom.appLabel shouldBe "Approve"

            val customSend = EditorEnterAction.resolve(text, EditorInfo.IME_ACTION_SEND, EditorInfo.IME_ACTION_SEND, "发送")
            customSend.editorAction shouldBe EditorInfo.IME_ACTION_SEND
            customSend.isSendAttempt shouldBe true
            customSend.label shouldBe EditorEnterAction.Label.APP
            customSend.appLabel shouldBe "发送"
        }

        "TYPE_NULL 在没有自定义标签动作时保持原始回车" {
            val spec = EditorEnterAction.resolve(InputType.TYPE_NULL, EditorInfo.IME_ACTION_SEARCH, 0, null)
            spec.editorAction shouldBe null
            spec.label shouldBe EditorEnterAction.Label.DEFAULT
        }

        "全局 returnAsEnter 显式开启时才强制真实回车与换行标签" {
            val spec = EditorEnterAction.resolve(text, EditorInfo.IME_ACTION_SEND, 0, null, returnAsEnter = true)
            spec.editorAction shouldBe null
            spec.isSendAttempt shouldBe false
            spec.label shouldBe EditorEnterAction.Label.DEFAULT
        }

        "发送回退判定：handled=false 立即回退；非空草稿延迟后一字未变才回退；空草稿与已变化不回退" {
            EditorEnterAction.shouldFallbackToEnter(false, "hi", null) shouldBe true
            EditorEnterAction.shouldFallbackToEnter(true, "hi", "hi") shouldBe true
            EditorEnterAction.shouldFallbackToEnter(true, "hi", "") shouldBe false
            EditorEnterAction.shouldFallbackToEnter(true, "hi", "h") shouldBe false
            EditorEnterAction.shouldFallbackToEnter(true, "", "") shouldBe false
            EditorEnterAction.shouldFallbackToEnter(true, null, null) shouldBe false
            EditorEnterAction.shouldFallbackToEnter(true, null, "") shouldBe false
        }

        "Muse 的发送尝试走硬件风格 Enter，其他 App 或非发送动作或开启换行不受影响" {
            EditorEnterAction.shouldSendHardwareEnter("com.facebook.aura", true) shouldBe true
            EditorEnterAction.shouldSendHardwareEnter("com.facebook.aura", false) shouldBe false
            EditorEnterAction.shouldSendHardwareEnter("com.tencent.mobileqq", true) shouldBe false
            EditorEnterAction.shouldSendHardwareEnter(null, true) shouldBe false
            // returnAsEnter=true 时 resolve 产出的 isSendAttempt=false，不会误入硬件 Enter
            val enterSpec = EditorEnterAction.resolve(
                InputType.TYPE_CLASS_TEXT,
                EditorInfo.IME_ACTION_UNSPECIFIED,
                0,
                null,
                returnAsEnter = true,
            )
            enterSpec.isSendAttempt shouldBe false
        }

        "旧版全局 raw Enter 偏好只在未迁移过时清一次" {
            EditorEnterAction.shouldClearLegacyReturnAsEnter(alreadyMigrated = false, stored = true) shouldBe true
            EditorEnterAction.shouldClearLegacyReturnAsEnter(alreadyMigrated = false, stored = false) shouldBe false
            EditorEnterAction.shouldClearLegacyReturnAsEnter(alreadyMigrated = true, stored = true) shouldBe false
        }
    })
