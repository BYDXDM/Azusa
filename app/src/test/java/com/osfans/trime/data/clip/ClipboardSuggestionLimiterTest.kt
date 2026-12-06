// SPDX-FileCopyrightText: 2015 - 2026 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.osfans.trime.data.clip

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class ClipboardSuggestionLimiterTest :
    StringSpec({
        "同一条内容只放行两次" {
            val limiter = ClipboardSuggestionLimiter()
            listOf(
                limiter.allow("粘贴这句话"),
                limiter.allow("粘贴这句话"),
                limiter.allow("粘贴这句话"),
                limiter.allow("粘贴这句话"),
            ) shouldBe listOf(true, true, false, false)
            limiter.shownCount shouldBe 2
        }
        "换内容重新计数" {
            val limiter = ClipboardSuggestionLimiter()
            repeat(2) { limiter.allow("第一条") shouldBe true }
            limiter.allow("第一条") shouldBe false
            repeat(2) { limiter.allow("第二条") shouldBe true }
            limiter.allow("第二条") shouldBe false
        }
        "换回旧内容时重新开始计数" {
            val limiter = ClipboardSuggestionLimiter()
            repeat(2) { limiter.allow("甲") }
            repeat(2) { limiter.allow("乙") }
            limiter.allow("甲") shouldBe true
            limiter.allow("甲") shouldBe true
            limiter.allow("甲") shouldBe false
        }
        "空白内容也按同一条内容处理" {
            val limiter = ClipboardSuggestionLimiter()
            limiter.allow(null) shouldBe true
            limiter.allow("") shouldBe true
            limiter.allow(null) shouldBe false
        }
        "可自定义上限" {
            val limiter = ClipboardSuggestionLimiter(limit = 3)
            repeat(3) { limiter.allow("内容") shouldBe true }
            limiter.allow("内容") shouldBe false
            limiter.shownCount shouldBe 3
        }
    })
