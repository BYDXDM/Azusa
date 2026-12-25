/*
 * SPDX-FileCopyrightText: 2015 - 2024 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

interface KeyboardActionListener {
    /**
     * Called when the user presses a key. This is sent before the [.onKey] is called. For
     * keys that repeat, this is only called once.
     *
     * @param keyEventCode the unicode of the key being pressed. If the touch is not on a valid key,
     * the value will be zero.
     */
    fun onPress(keyEventCode: Int)

    /**
     * @param keyboard the keyboard the action originated from. When omitted,
     *   listeners fall back to the current keyboard.
     */
    fun onAction(
        action: KeyAction,
        keyboard: Keyboard? = null,
    )

    /**
     * Send a key press to the listener.
     *
     * @param keyEventCode this is the key that was pressed
     * @param metaState the codes for all the possible alternative keys with the primary code being the
     * first. If the primary key code is a single character such as an alphabet or number or
     * symbol, the alternatives will include other characters that may be on the same key or
     * adjacent keys. These codes are useful to correct for accidental presses of a key adjacent
     * to the intended key.
     */
    fun onKey(
        keyEventCode: Int,
        metaState: Int,
    )

    /**
     * Sends a sequence of characters to the listener.
     *
     * @param input the sequence of characters to be displayed.
     */
    fun onText(input: String)

    /**
     * 符号面板整键盘左右滑动翻页。按键自身没有对应滑动绑定时才会走到这里。
     *
     * @param direction 负值 = 上一页（手指右滑），正值 = 下一页（手指左滑）
     * @return 是否消费了本次滑动；返回 false 时由按键的默认滑动行为兜底
     */
    fun onKeyboardPaging(direction: Int): Boolean = false

    /**
     * 按住类按键（语音）按下的一瞬间调用。
     *
     * @return true 表示这次按压被该键自己接管：松手时只回调 [onActionRelease]，
     *   不再把 click 动作当成普通点按派发一遍（否则松手会再启动一次识别）。
     */
    fun onActionPressStart(action: KeyAction): Boolean = false

    /** 按住类按键松手（含手势取消）。与 [onActionPressStart] 成对出现。 */
    fun onActionRelease(action: KeyAction) = Unit

    /** 「点按中英 / 长按语音」合并键到达长按阈值：开始收音。 */
    fun onVoiceHoldStart() = Unit

    /** 长按语音结束（松手或取消）：必须直接停止收音，不进入免提。 */
    fun onVoiceHoldEnd() = Unit

    /** 进入空格触控板：重置双空格计时，避免紧接着的下一次点空格被误判成双击补句号。 */
    fun onTrackpadGestureStarted() = Unit
}
