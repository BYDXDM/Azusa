/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.voice

import android.speech.SpeechRecognizer

/**
 * 语音输入会话所处的状态。
 *
 * 同一个 SpeechRecognizer 不能同时开两路识别：上一轮还没收到回调就再按一次，
 * 两个会话会抢麦克风，谁都收不到 onEndOfSpeech，麦克风就一直被占着。
 */
enum class VoiceState {
    /** 空闲，可以开始新一轮 */
    Idle,

    /** 正在收音 */
    Listening,

    /** 已松手、等最终结果，此时不能再开新一轮 */
    Stopping,
}

/** 按下语音键这一下的结果，调用方据此决定给用户什么提示。 */
enum class VoiceStartResult {
    /** 已经开始收音 */
    Started,

    /** 没有麦克风权限 */
    NoPermission,

    /** 系统没有可用的语音识别引擎 */
    Unavailable,

    /** 上一轮识别还没结束 */
    Busy,
}

/**
 * 语音输入的纯逻辑：不碰 Android 组件，单测直接覆盖。
 *
 * 抽出来的目的：识别引擎的错误码、候选列表的形态在各家引擎上都不一样，
 * 真机只能试到其中一两种，剩下的分支靠单测兜住。
 */
object VoiceInputRules {
    /**
     * 按下到松手短于这个时长算「点一下」而不是「按住说话」。
     *
     * 400ms 取自系统长按阈值（ViewConfiguration.getLongPressTimeout() = 500ms）之内：
     * 比它短的一下几乎不可能说完一句话，按「立刻停止」处理只会得到一次空识别。
     */
    const val TAP_MAX_MS = 400L

    /**
     * 松手时该「继续保持收音」还是「停下来等结果」。
     *
     * 点按 → 继续保持（免提模式，再点一下结束），否则点按会表现为「按了没反应」；
     * 按住后松手 → 停下来等结果，这就是「说到一半松手要停」。
     */
    fun keepListeningOnRelease(pressedMs: Long): Boolean = pressedMs < TAP_MAX_MS

    /**
     * 这次按下能得到什么结果，按「权限 → 引擎 → 忙」的优先级判定。
     * 顺序有意义：没权限时说「没有引擎」会把用户引去做无用的设置。
     */
    fun startResultFor(
        permissionGranted: Boolean,
        recognizerAvailable: Boolean,
        state: VoiceState,
    ): VoiceStartResult =
        when {
            !permissionGranted -> VoiceStartResult.NoPermission
            !recognizerAvailable -> VoiceStartResult.Unavailable
            state != VoiceState.Idle -> VoiceStartResult.Busy
            else -> VoiceStartResult.Started
        }

    /**
     * 从识别结果里挑一条上屏。
     *
     * 只取第一条非空白候选：其余候选是近音词，一起上屏会在输入框写出一串近似句子。
     */
    fun pickResultText(candidates: List<String>?): String? =
        candidates?.firstOrNull { it.isNotBlank() }?.trim()

    /** 错误码 → 用户看得懂的提示。未知错误码带上码值，方便对着 logcat 查。 */
    fun describeError(code: Int): String =
        when (code) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "没有麦克风权限，无法语音输入"
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "没听清，请再说一次"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "语音识别联网失败"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "识别器正忙，请稍后再试"
            SpeechRecognizer.ERROR_AUDIO -> "麦克风录音出错"
            SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_CLIENT -> "语音识别服务出错"
            else -> "语音识别失败（$code）"
        }
}

/**
 * 语音会话状态机。
 *
 * 只做三件事：占位、占位转停止、收尾回空闲。所有状态迁移都由这里判定，
 * 保证任何一条结束路径（结果、出错、超时兜底、取消）都能回到 Idle。
 */
class VoiceSessionGate {
    var state: VoiceState = VoiceState.Idle
        private set

    /** @return true 表示成功开始新一轮；false 表示上一轮还没结束 */
    fun tryStart(): Boolean {
        if (state != VoiceState.Idle) return false
        state = VoiceState.Listening
        return true
    }

    /** @return true 表示这次松手需要真的去 stopListening；false 表示没在收音 */
    fun tryStop(): Boolean {
        if (state != VoiceState.Listening) return false
        state = VoiceState.Stopping
        return true
    }

    /** 识别器已释放，回到空闲 */
    fun finish() {
        state = VoiceState.Idle
    }
}
