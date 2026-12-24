/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.keyboard

internal enum class HoldVoiceAction {
    NONE,
    CLICK,
    START_VOICE,
    STOP_VOICE,
}

/**
 * 「点按切中英、长按语音松手即停」合并键的纯手势状态机。
 *
 * 按下不立刻开麦，等长按超时；一旦开始收音，松手或取消只产生 [HoldVoiceAction.STOP_VOICE]，
 * 绝不回落成 CLICK。按下后若先滑走则本次按压作废，既不点按也不开语音。
 */
internal class HoldVoiceGesture {
    private enum class Phase {
        IDLE,
        PENDING,
        HOLDING,
        CONSUMED,
    }

    private var phase = Phase.IDLE

    fun onDown() {
        phase = Phase.PENDING
    }

    fun onLongPressTimeout(): HoldVoiceAction = if (phase == Phase.PENDING) {
        phase = Phase.HOLDING
        HoldVoiceAction.START_VOICE
    } else {
        HoldVoiceAction.NONE
    }

    fun onSwipe() {
        if (phase == Phase.PENDING) phase = Phase.CONSUMED
    }

    fun onUp(): HoldVoiceAction {
        val action = when (phase) {
            Phase.HOLDING -> HoldVoiceAction.STOP_VOICE
            Phase.PENDING -> HoldVoiceAction.CLICK
            Phase.IDLE, Phase.CONSUMED -> HoldVoiceAction.NONE
        }
        phase = Phase.IDLE
        return action
    }

    fun onCancel(): HoldVoiceAction {
        val action = if (phase == Phase.HOLDING) HoldVoiceAction.STOP_VOICE else HoldVoiceAction.NONE
        phase = Phase.IDLE
        return action
    }
}
