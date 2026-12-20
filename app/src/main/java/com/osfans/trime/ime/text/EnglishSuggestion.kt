/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.text

import android.content.Context
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.Candidates
import timber.log.Timber

/**
 * 英文输入联想：英文模式下按已输入的字母前缀给出单词补全候选。
 *
 * 英文模式的字母由 Rime 的 ascii_composer 逐字直通上屏，不产生任何候选。
 * 这里在 commitText 的收口处累积前缀，查内置词频表（assets/english/words.txt，
 * 按词频排序）生成候选；候选由 [overrideBulk] / [overridePaged] 在 UI 侧替换进去，
 * 选中后把剩下的后缀补上屏（[pick]）。
 */
object EnglishSuggestion {
    private const val MAX_SUGGESTIONS = 8
    private const val MIN_PREFIX = 2
    private const val MAX_PREFIX = 32
    private const val WORD_LIST_ASSET = "english/words.txt"

    /** 按词频排序的英文词表（小写）。 */
    @Volatile private var words: List<String> = emptyList()
    @Volatile private var loaded = false

    // ascii_mode 的切换在 Rime 线程，前缀与候选在主线程读写，状态字段用 @Volatile 保证可见性。
    @Volatile private var asciiMode = false
    @Volatile private var prefix = ""
    @Volatile private var suggestions: List<String> = emptyList()

    /** 刚补全过一个词，下一个词边界之前不再给联想。 */
    @Volatile private var suppressed = false

    val isActive: Boolean get() = suggestions.isNotEmpty()

    fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            context.assets.open(WORD_LIST_ASSET).bufferedReader().use { reader ->
                loadWords(reader.lineSequence().toList())
            }
        }.onFailure { Timber.w(it, "English suggestion: load word list failed") }
    }

    /** 词表保持传入顺序（词频从高到低），只保留纯小写字母词。 */
    internal fun loadWords(lines: List<String>) {
        words =
            lines.map { it.trim().lowercase() }
                .filter { it.length >= MIN_PREFIX && it.all { ch -> ch in 'a'..'z' } }
    }

    fun current(): List<String> = suggestions

    fun setAsciiMode(on: Boolean) {
        if (asciiMode == on) return
        asciiMode = on
        reset()
    }

    /**
     * 收到一段已上屏的文本。返回 true 表示候选列表变了（调用方需要刷新候选栏）。
     *
     * 单个 ASCII 字母 → 前缀增长；其它任何内容（空格、标点、中文候选……）都是词边界。
     */
    fun onCommitted(text: String): Boolean {
        if (!asciiMode) return false
        if (text.length == 1 && text[0].isAsciiLetter()) {
            if (suppressed) return false
            if (prefix.length < MAX_PREFIX) prefix += text[0]
            return recompute()
        }
        suppressed = false
        return clearPrefix()
    }

    /** 退格删掉一个字符：前缀同步缩短。返回 true 表示候选列表变了。 */
    fun onBackspace(): Boolean {
        if (!asciiMode || prefix.isEmpty()) return false
        prefix = prefix.dropLast(1)
        return recompute()
    }

    /** 重置状态（切换输入框、切模式、回车等）。 */
    fun reset() {
        prefix = ""
        suppressed = false
        suggestions = emptyList()
    }

    /**
     * 选中第 [index] 个联想候选，返回需要补上屏的后缀文本（已按输入时的大小写风格匹配）。
     * 调用方负责把后缀 commit 给编辑框；没有该候选时返回 null。
     */
    fun pick(index: Int): String? {
        val word = suggestions.getOrNull(index) ?: return null
        val suffix = word.substring(prefix.length)
        prefix = ""
        suggestions = emptyList()
        suppressed = true
        return suffix.ifEmpty { null }
    }

    /** 英文联想候选生效时，用联想的候选替换 Rime 给出的（空）候选列表。 */
    fun overrideBulk(data: Candidates.Bulk): Candidates.Bulk =
        if (suggestions.isEmpty()) {
            data
        } else {
            Candidates.Bulk(total = suggestions.size, highlighted = -1, candidates = protos())
        }

    fun overridePaged(data: Candidates.Paged): Candidates.Paged =
        if (suggestions.isEmpty()) {
            data
        } else {
            Candidates.Paged(
                hasPrevPage = false,
                hasNextPage = false,
                highlighted = -1,
                candidates = protos(),
            )
        }

    private fun protos(): Array<CandidateProto> =
        suggestions.map { word -> CandidateProto(text = word, comment = "", label = "") }.toTypedArray()

    private fun clearPrefix(): Boolean {
        prefix = ""
        if (suggestions.isEmpty()) return false
        suggestions = emptyList()
        return true
    }

    private fun recompute(): Boolean {
        val next = if (prefix.length >= MIN_PREFIX) suggest(prefix) else emptyList()
        if (next == suggestions) return false
        suggestions = next
        return true
    }

    private fun suggest(typed: String): List<String> {
        val lower = typed.lowercase()
        val out = ArrayList<String>(MAX_SUGGESTIONS)
        for (word in words) {
            if (word == lower || !word.startsWith(lower)) continue
            out += matchCase(word, typed)
            if (out.size >= MAX_SUGGESTIONS) break
        }
        return out
    }

    /** 让补全词的大小写风格跟用户已输入的前缀一致。 */
    private fun matchCase(word: String, typed: String): String = when {
        typed.isNotEmpty() && typed.all { it.isUpperCase() } -> word.uppercase()
        typed.firstOrNull()?.isUpperCase() == true -> word.replaceFirstChar { it.uppercase() }
        else -> word
    }

    private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'
}
