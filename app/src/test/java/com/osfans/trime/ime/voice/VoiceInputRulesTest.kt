/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.voice

import android.speech.SpeechRecognizer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * 语音输入纯逻辑的单测：结果挑选、错误提示、启动优先级、会话状态机。
 *
 * 这些分支真机上很难穷举（每家的识别引擎错误码不一样），抽成纯函数在这里覆盖。
 */
class VoiceInputRulesTest :
    StringSpec({
        "startResultFor 按 权限 → 引擎 → 忙 的顺序判定" {
            VoiceInputRules.startResultFor(
                permissionGranted = false,
                recognizerAvailable = false,
                state = VoiceState.Listening,
            ) shouldBe VoiceStartResult.NoPermission
            VoiceInputRules.startResultFor(
                permissionGranted = true,
                recognizerAvailable = false,
                state = VoiceState.Listening,
            ) shouldBe VoiceStartResult.Unavailable
            VoiceInputRules.startResultFor(
                permissionGranted = true,
                recognizerAvailable = true,
                state = VoiceState.Listening,
            ) shouldBe VoiceStartResult.Busy
            VoiceInputRules.startResultFor(
                permissionGranted = true,
                recognizerAvailable = true,
                state = VoiceState.Idle,
            ) shouldBe VoiceStartResult.Started
        }

        "pickResultText 取第一条非空白候选并去掉首尾空白" {
            VoiceInputRules.pickResultText(listOf("   ", " 你好世界 ")) shouldBe "你好世界"
            VoiceInputRules.pickResultText(listOf("hello")) shouldBe "hello"
        }

        "pickResultText 没有可用候选时返回 null" {
            VoiceInputRules.pickResultText(null) shouldBe null
            VoiceInputRules.pickResultText(emptyList()) shouldBe null
            VoiceInputRules.pickResultText(listOf("", "   ")) shouldBe null
        }

        "describeError 把常见错误码翻成中文提示" {
            VoiceInputRules.describeError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) shouldBe
                "没有麦克风权限，无法语音输入"
            VoiceInputRules.describeError(SpeechRecognizer.ERROR_NO_MATCH) shouldBe "没听清，请再说一次"
            VoiceInputRules.describeError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) shouldBe "没听清，请再说一次"
            VoiceInputRules.describeError(SpeechRecognizer.ERROR_NETWORK) shouldBe "语音识别联网失败"
            VoiceInputRules.describeError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) shouldBe "识别器正忙，请稍后再试"
            VoiceInputRules.describeError(SpeechRecognizer.ERROR_AUDIO) shouldBe "麦克风录音出错"
            VoiceInputRules.describeError(SpeechRecognizer.ERROR_CLIENT) shouldBe "语音识别服务出错"
        }

        "describeError 对未知错误码给出带码值的兜底文案" {
            VoiceInputRules.describeError(4321) shouldBe "语音识别失败（4321）"
        }

        "keepListeningOnRelease 只在点按时进入免提，按住松手要停" {
            VoiceInputRules.keepListeningOnRelease(0L) shouldBe true
            VoiceInputRules.keepListeningOnRelease(VoiceInputRules.TAP_MAX_MS - 1) shouldBe true
            // 边界值本身算「按住」：正好 400ms 已经能说完一两个字，按停止处理更自然
            VoiceInputRules.keepListeningOnRelease(VoiceInputRules.TAP_MAX_MS) shouldBe false
            VoiceInputRules.keepListeningOnRelease(5_000L) shouldBe false
        }

        "长按语音合并键禁止免提时，再短的收音松手都直接停止" {
            VoiceInputRules.keepListeningOnRelease(50L, allowHandsFree = false) shouldBe false
            VoiceInputRules.keepListeningOnRelease(0L, allowHandsFree = false) shouldBe false
            VoiceInputRules.keepListeningOnRelease(50L, allowHandsFree = true) shouldBe true
        }

        "状态机只允许 Idle→Listening→Stopping→Idle，不允许重入与重复停止" {
            val gate = VoiceSessionGate()
            gate.state shouldBe VoiceState.Idle
            gate.tryStart() shouldBe true
            gate.state shouldBe VoiceState.Listening
            // 上一轮还在收音，再按一次不能开新会话
            gate.tryStart() shouldBe false
            gate.tryStop() shouldBe true
            gate.state shouldBe VoiceState.Stopping
            // 已松手停过一次，不能再停
            gate.tryStop() shouldBe false
            gate.finish()
            gate.state shouldBe VoiceState.Idle
            // 释放之后可以再按
            gate.tryStart() shouldBe true
        }

        "状态机在 Idle 时直接 stop 不会误报监听中" {
            val gate = VoiceSessionGate()
            gate.tryStop() shouldBe false
            gate.state shouldBe VoiceState.Idle
        }
    })
