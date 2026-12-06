/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ai

import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * 润色与续写的纯逻辑：不碰任何 Android API，可以被 JVM 单测直接驱动。
 *
 * 界面侧只提供 [Host]（读写光标前后的文本、轻提示），网络侧只提供 [Gateway]。
 */
object AiTextActions {
    /** 请求里最多带多少字：够表达一句话，又不至于把整段文章发出去。 */
    const val MAX_INPUT_CHARS = 200

    /** 续写最多同时列几条。 */
    const val MAX_SUGGESTIONS = 3

    const val POLISH_FAILED_HINT = "润色暂时不可用"
    const val CONTINUATION_FAILED_HINT = "续写暂时不可用"

    enum class Kind { POLISH, CONTINUATION }

    enum class Outcome { APPLIED, DROPPED, UNAVAILABLE, NOT_APPLICABLE }

    /** 输入法侧要提供的最小能力；实现见 TrimeInputMethodService。 */
    interface Host {
        /** 光标前最多 [maxChars] 个字符；输入框不支持时返回 null。 */
        fun readBeforeCursor(maxChars: Int): String?

        /** 把光标前仍是 [expected] 的那段文本替换成 [replacement]。 */
        fun replaceBeforeCursor(expected: String, replacement: String)

        /** 在光标处插入文本（续写结果被点选时用）。 */
        fun insert(text: String)

        /** 一次轻提示；输入法里禁止弹窗。 */
        fun hint(message: String)
    }

    /** 网络侧：返回该动作的候选（润色只取第一条），失败时抛异常。 */
    fun interface Gateway {
        suspend fun complete(kind: Kind, userText: String): List<String>
    }

    /** 请求发出时的文本在返回时是否已经变了（用户继续打字）→ 结果必须丢弃。 */
    fun isStale(requested: String, current: String?): Boolean = current == null || !current.endsWith(requested)

    /**
     * 润色：读光标前 [MAX_INPUT_CHARS] 字 → 请求改写 → 原地替换。
     *
     * 返回前再读一次光标前文本，与请求时不一致就丢弃结果，绝不覆盖用户刚敲的字。
     */
    suspend fun polish(host: Host, allowed: Boolean, gateway: Gateway): Outcome {
        if (!allowed) return Outcome.UNAVAILABLE
        val requested = requestText(host) ?: return Outcome.NOT_APPLICABLE
        val rewritten = runCatching { gateway.complete(Kind.POLISH, requested).firstOrNull() }
            .getOrElse {
                fail(host, Kind.POLISH, it)
                return Outcome.UNAVAILABLE
            }
            ?.trim()
            .orEmpty()
        if (rewritten.isEmpty() || rewritten == requested) return Outcome.DROPPED
        if (isStale(requested, host.readBeforeCursor(MAX_INPUT_CHARS))) return Outcome.DROPPED
        host.replaceBeforeCursor(requested, rewritten)
        return Outcome.APPLIED
    }

    /**
     * 续写：读光标前 [MAX_INPUT_CHARS] 字 → 请求接续 → 返回候选。
     *
     * 只返回候选，不改文档；上屏由用户点选后调用 [Host.insert]。
     */
    suspend fun continuation(host: Host, allowed: Boolean, gateway: Gateway): List<String> {
        if (!allowed) return emptyList()
        val requested = requestText(host) ?: return emptyList()
        return runCatching { gateway.complete(Kind.CONTINUATION, requested) }
            .getOrElse {
                fail(host, Kind.CONTINUATION, it)
                return emptyList()
            }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(MAX_SUGGESTIONS)
    }

    /** 满 200 字以内时原样返回，更长只取末尾 200 字；空白不请求。 */
    fun requestText(host: Host): String? {
        val before = host.readBeforeCursor(MAX_INPUT_CHARS) ?: return null
        return before.takeLast(MAX_INPUT_CHARS).takeIf { it.isNotBlank() }
    }

    private fun fail(host: Host, kind: Kind, error: Throwable) {
        if (error is CancellationException) throw error
        // 输入法里弹窗会打断打字：失败只留一行日志 + 一次轻提示，不重试。
        Timber.w(error, "AI %s failed", kind.name.lowercase())
        host.hint(if (kind == Kind.POLISH) POLISH_FAILED_HINT else CONTINUATION_FAILED_HINT)
    }
}
