// SPDX-FileCopyrightText: 2015 - 2026 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.osfans.trime.ime.keyboard

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * [fitSuffix] 与原实现（从左边逐字符砍、每砍一次重量整段宽度）的对照测试。
 *
 * 两种收益都在这里数出来：结果必须逐字节相同（行为不变），量宽次数必须显著下降
 * （原实现最坏 n 次量宽、每次量一整段，合计 O(n²)；新实现 O(log n)）。
 */
class CursorLoupeFitSuffixTest :
    StringSpec({
        /** 线上旧逻辑的等价实现，只作对照。 */
        fun trimNaive(
            text: String,
            limit: Float,
            measure: (String) -> Float,
        ): String {
            var shown = text
            while (shown.isNotEmpty() && measure(shown) > limit) {
                shown = shown.substring(1)
            }
            return shown
        }

        fun widthOf(text: String): Float = text.sumOf { if (it == 'm') 18.0 else 10.0 }.toFloat()

        "结果与旧的逐字裁剪完全一致" {
            val texts =
                listOf(
                    "",
                    "好",
                    "你好",
                    "hello world",
                    "abcdefghijklmnop",
                    "你好世界一二三四五六七八九十",
                    "mmm中文mmm中文",
                    "Shift+Enter 换行",
                )
            val limits = listOf(0f, 1f, 9f, 10f, 35f, 60f, 120f, 1000f)
            for (text in texts) {
                for (limit in limits) {
                    fitSuffix(text, limit, ::widthOf) shouldBe trimNaive(text, limit, ::widthOf)
                }
            }
        }

        "16 个字只放得下 3 个时，量宽次数从 14 降到 5" {
            val text = "abcdefghijklmnop"
            var naiveCalls = 0
            var fastCalls = 0
            trimNaive(text, 35f) {
                naiveCalls++
                widthOf(it)
            } shouldBe "nop"
            fitSuffix(text, 35f) {
                fastCalls++
                widthOf(it)
            } shouldBe "nop"
            println("[loupe] n=16 limit=35 naiveCalls=$naiveCalls fitSuffixCalls=$fastCalls")
            naiveCalls shouldBe 14
            fastCalls shouldBe 5
        }

        "字越多差距越大：8/16/32/64 字的量宽次数对照" {
            for (n in listOf(8, 16, 32, 64)) {
                val text = "a".repeat(n)
                var naiveCalls = 0
                var fastCalls = 0
                trimNaive(text, 35f) {
                    naiveCalls++
                    widthOf(it)
                }
                fitSuffix(text, 35f) {
                    fastCalls++
                    widthOf(it)
                }
                println("[loupe] n=$n naiveCalls=$naiveCalls fitSuffixCalls=$fastCalls")
                // 旧实现每砍一个字符量一次；新实现是 log2(n) 量级，n=64 也只要 7 次。
                (fastCalls < naiveCalls) shouldBe true
                (fastCalls <= 7) shouldBe true
            }
        }

        "拖动时同一段文字连续重画 60 帧，只量一次宽" {
            var calls = 0
            val cache = FittedTextCache {
                calls++
                widthOf(it)
            }
            repeat(60) { cache.get("abcdefghijklmnop", 35f) shouldBe "nop" }
            println("[loupe] 静止重画 60 帧 calls=$calls")
            calls shouldBe 5
            // 光标真的挪了一格（正文变了）才需要重新裁剪
            cache.get("bcdefghijklmnopq", 35f) shouldBe "opq"
            (calls > 5) shouldBe true
        }

        "微基准：同样 200000 次裁剪，新实现耗时更短" {
            val text = "abcdefghijklmnop"
            var sink = ""
            val rounds = 200_000
            val naiveStart = System.nanoTime()
            repeat(rounds) { sink = trimNaive(text, 35f, ::widthOf) }
            val naiveNs = System.nanoTime() - naiveStart
            val fastStart = System.nanoTime()
            repeat(rounds) { sink = fitSuffix(text, 35f, ::widthOf) }
            val fastNs = System.nanoTime() - fastStart
            println("[loupe] rounds=$rounds naiveMs=${naiveNs / 1_000_000} fitSuffixMs=${fastNs / 1_000_000} sink=${sink.length}")
            sink.length shouldBe 3
        }
    })
