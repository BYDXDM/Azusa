/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ai

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.io.IOException

/**
 * 润色 / 续写的纯逻辑（[AiTextActions]）用例。
 *
 * 全部是 JVM 单测：只依赖 [AiTextActions.Host] 与 [AiTextActions.Gateway] 两个接口，
 * 不碰 InputConnection、SharedPreferences 和网络。
 */
class AiTextActionsTest :
    StringSpec({
        "请求文本只带光标前最近 200 字" {
            // 300 字：前 100 个「甲」会被截掉，发出去的必须是后 200 字。
            val host = FakeHost("甲".repeat(150) + "乙".repeat(150))
            val gateway = RecordingGateway { _, _ -> listOf("改写结果") }

            AiTextActions.polish(host, allowed = true, gateway = gateway) shouldBe AiTextActions.Outcome.APPLIED

            gateway.calls.size shouldBe 1
            gateway.calls.single().length shouldBe AiTextActions.MAX_INPUT_CHARS
            gateway.calls.single() shouldBe "甲".repeat(50) + "乙".repeat(150)
            // 只替换被请求的那 200 字，光标前更早的内容原样留着。
            host.replacements.single().first shouldBe "甲".repeat(50) + "乙".repeat(150)
            host.replacements.single().second shouldBe "改写结果"
            host.text shouldBe "甲".repeat(100) + "改写结果"
        }

        "返回时用户已经继续打字，结果必须丢弃" {
            val host = FakeHost("今天开会讨论方案")
            val gateway =
                RecordingGateway { _, _ ->
                    // 模拟请求飞行期间用户又敲了几个字。
                    host.text = host.text + "的细节"
                    listOf("今天开会讨论了方案")
                }

            AiTextActions.polish(host, allowed = true, gateway = gateway) shouldBe AiTextActions.Outcome.DROPPED

            host.replacements.isEmpty() shouldBe true
            host.text shouldBe "今天开会讨论方案的细节"
        }

        "请求失败不抛给调用方，只留一次轻提示" {
            val host = FakeHost("写个总结")
            val gateway =
                RecordingGateway { _, _ ->
                    throw IOException("HTTP 500: boom")
                }

            AiTextActions.polish(host, allowed = true, gateway = gateway) shouldBe AiTextActions.Outcome.UNAVAILABLE

            host.hints shouldContainExactly listOf(AiTextActions.POLISH_FAILED_HINT)
            host.replacements.isEmpty() shouldBe true
            host.text shouldBe "写个总结"
        }

        "润色开关关闭时一个请求都不发" {
            val host = FakeHost("写个总结")
            val gateway = RecordingGateway { _, _ -> listOf("总结一下") }

            AiTextActions.polish(host, allowed = false, gateway = gateway) shouldBe AiTextActions.Outcome.UNAVAILABLE

            gateway.calls.isEmpty() shouldBe true
            host.replacements.isEmpty() shouldBe true
            host.hints.isEmpty() shouldBe true
        }

        "续写只返回候选、不动文档，失败时返回空列表" {
            val host = FakeHost("明天上午十点开会")
            val gateway = RecordingGateway { _, _ -> listOf(" 讨论预算 ", "", "确认排期", "同步给客户", "多余的一条") }

            AiTextActions.continuation(host, allowed = true, gateway = gateway) shouldContainExactly
                listOf("讨论预算", "确认排期", "同步给客户")
            host.text shouldBe "明天上午十点开会"
            host.replacements.isEmpty() shouldBe true

            val failing = RecordingGateway { _, _ -> throw IOException("HTTP 401: bad key") }
            AiTextActions.continuation(host, allowed = true, gateway = failing).isEmpty() shouldBe true
            host.hints shouldContainExactly listOf(AiTextActions.CONTINUATION_FAILED_HINT)
        }
    })

/** 记录每次请求文本的网关；[onCall] 里可以改 host 模拟「用户继续打字」。 */
private class RecordingGateway(
    private val onCall: (AiTextActions.Kind, String) -> List<String>,
) : AiTextActions.Gateway {
    val calls = mutableListOf<String>()

    override suspend fun complete(kind: AiTextActions.Kind, userText: String): List<String> {
        calls.add(userText)
        return onCall(kind, userText)
    }
}

/** 只保存一份文本的假输入框，行为对齐 InputConnection 的「光标前取 N 字」。 */
private class FakeHost(
    var text: String,
) : AiTextActions.Host {
    val replacements = mutableListOf<Pair<String, String>>()
    val hints = mutableListOf<String>()

    override fun readBeforeCursor(maxChars: Int): String? = text.takeLast(maxChars)

    override fun replaceBeforeCursor(expected: String, replacement: String) {
        replacements.add(expected to replacement)
        text = text.dropLast(expected.length) + replacement
    }

    override fun insert(text: String) {
        this.text = this.text + text
    }

    override fun hint(message: String) {
        hints.add(message)
    }
}
