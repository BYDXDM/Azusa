/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.keyboard

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class HoldVoiceGestureTest :
    StringSpec({
        "短按只产生 CLICK，不产生任何语音开始或停止" {
            val g = HoldVoiceGesture()
            g.onDown()
            g.onUp() shouldBe HoldVoiceAction.CLICK
            // 松手后迟到的长按定时回调必须无效
            g.onLongPressTimeout() shouldBe HoldVoiceAction.NONE
        }

        "长按超时开始语音，松手停止语音，绝不派发 CLICK" {
            val g = HoldVoiceGesture()
            g.onDown()
            g.onLongPressTimeout() shouldBe HoldVoiceAction.START_VOICE
            g.onLongPressTimeout() shouldBe HoldVoiceAction.NONE
            g.onUp() shouldBe HoldVoiceAction.STOP_VOICE
            g.onUp() shouldBe HoldVoiceAction.NONE
        }

        "长按开始语音后收到 cancel 也必须停止语音" {
            val g = HoldVoiceGesture()
            g.onDown()
            g.onLongPressTimeout() shouldBe HoldVoiceAction.START_VOICE
            g.onCancel() shouldBe HoldVoiceAction.STOP_VOICE
            g.onCancel() shouldBe HoldVoiceAction.NONE
        }

        "未达长按阈值就 cancel 不触发任何动作" {
            val g = HoldVoiceGesture()
            g.onDown()
            g.onCancel() shouldBe HoldVoiceAction.NONE
            g.onLongPressTimeout() shouldBe HoldVoiceAction.NONE
            g.onUp() shouldBe HoldVoiceAction.NONE
        }

        "按下后滑走再超时既不开语音，松手也不切中英" {
            val g = HoldVoiceGesture()
            g.onDown()
            g.onSwipe()
            g.onLongPressTimeout() shouldBe HoldVoiceAction.NONE
            g.onUp() shouldBe HoldVoiceAction.NONE
        }
    })
