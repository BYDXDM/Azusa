/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ai

import com.osfans.trime.data.userdict.CustomPhrase
import com.osfans.trime.data.userdict.CustomPhraseStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 上屏后把纯英文词自动记进 `custom_phrase.txt`，让输入法「学会」用户常用的英文词。
 *
 * librime 的 ascii_composer 直接上屏英文，不经过任何 translator，
 * 所以 user_dict 永远记录不到它们；这里补上这一环。
 *
 * ## 为什么要自己攒词
 *
 * 英文模式下 ascii_composer 对每个字母单独 CommitText（ascii_composer.cc:179），
 * commitText() 一次只拿到一个字符，拿不到完整单词。所以这里像
 * [com.osfans.trime.ime.text.EnglishInputBuffer] 一样累积字母，遇到词边界再结算。
 * 拼音模式下 commitText 收到的是中文候选（多字符），不会进缓冲。
 *
 * ## 只落盘、不部署
 *
 * librime 的 StableDb 是只读的，改动要重新部署才生效；部署会阻塞输入若干秒，
 * 不能挂在上屏路径上。
 */
object AutoLearnEnglish {
    /** 词长上限；过长的多半是整句粘贴，学进来只会污染候选。 */
    private const val MAX_LENGTH = 32

    /** 学进来的权重；与词典里预置英文词（880~1000）同量级。 */
    private const val WEIGHT = 100

    /** XK 码的小写字母区间（CommonKeyboardActionListener.kt:576 已把 Android 键码换算成 XK 码）。 */
    private const val XK_A = 'a'.code
    private const val XK_Z = 'z'.code

    /** 会结束一个单词的 XK 码：空格、回车、Tab、逗号、句号、减号。 */
    private val WORD_BOUNDARY_KEYS = setOf(32, 13, 9, 44, 46, 45)

    /** 同一次按键会先后到达 DOWN 与 UP，用「键码 + 时间窗」把重复的那次丢掉。 */
    private const val DUPLICATE_WINDOW_MS = 50L
    private var lastKeyCode = -1
    private var lastKeyAt = 0L

    /** 只学这个形状：字母开头，允许字母、数字、空格、点、下划线、连字符。 */
    private val ENGLISH_WORD = Regex("^[A-Za-z][A-Za-z0-9 ._-]*$")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 正在累积的英文单词；只在 commitText 的调用线程（主线程）上访问。 */
    private val letters = StringBuilder()

    /**
     * 英文按键被转发给客户端时调用（[com.osfans.trime.core.Rime.processKeyInner] 的 forwardToClient 分支）。
     *
     * 英文模式下 librime 不处理字母键，按键直接转给 EditText 自己插入，
     * 所以既不经过 [com.osfans.trime.ime.core.TrimeInputMethodService.commitText]，
     * 也不产生 CommitTextMessage —— 只能在这里记录。
     */
    fun onKey(keyCode: Int) {
        val now = System.currentTimeMillis()
        if (keyCode == lastKeyCode && now - lastKeyAt < DUPLICATE_WINDOW_MS) {
            lastKeyAt = now
            return
        }
        lastKeyCode = keyCode
        lastKeyAt = now

        if (keyCode in XK_A..XK_Z) {
            appendLetter(keyCode.toChar())
            return
        }
        if (keyCode in WORD_BOUNDARY_KEYS) {
            val buffered = drain()
            if (buffered.length >= 2) learn(buffered)
        }
    }

    fun onCommit(text: String) {
        if (text.length == 1 && text[0].isAsciiLetter()) {
            appendLetter(text[0])
            return
        }
        // 任何非「单字母」提交都是词边界：先结算缓冲
        val buffered = drain()
        if (buffered.length >= 2) learn(buffered)

        // 多字符提交本身也可能是英文词（词典候选上屏，如 GitHub）
        val trimmed = text.trim()
        if (trimmed.length >= 2 && ENGLISH_WORD.matches(trimmed)) learn(trimmed)
    }

    private fun appendLetter(ch: Char) {
        if (letters.length < MAX_LENGTH) letters.append(ch)
    }

    private fun drain(): String {
        val word = letters.toString()
        letters.setLength(0)
        return word
    }

    private fun learn(word: String) {
        scope.launch {
            runCatching {
                val phrases = CustomPhraseStore.load()
                if (phrases.any { it.code == word && it.text == word }) return@runCatching
                val next = CustomPhraseStore.upsert(
                    phrases,
                    CustomPhrase(text = word, code = word, weight = WEIGHT),
                )
                CustomPhraseStore.save(next).getOrThrow()
                Timber.i("Auto-learned English word: %s (total=%d)", word, next.size)
            }.onFailure { Timber.w(it, "Auto-learn failed for %s", word) }
        }
    }

    private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'
}
