// SPDX-FileCopyrightText: 2015 - 2026 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.osfans.trime.data.clip

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class ClipboardSuggestionLimiterTest :
    StringSpec({
        "同一次弹键盘会话内重复回调只扣一次额度" {
            val limiter = ClipboardSuggestionLimiter()
            limiter.beginSession()
            limiter.allow("粘贴这句话") shouldBe true
            limiter.allow("粘贴这句话") shouldBe true
            limiter.allow("粘贴这句话") shouldBe true
            limiter.shownCount shouldBe 1
        }

        "每个弹键盘会话计一次，同一条内容最多在两个会话放行" {
            val limiter = ClipboardSuggestionLimiter()
            limiter.beginSession()
            limiter.allow("粘贴这句话") shouldBe true
            limiter.beginSession()
            limiter.allow("粘贴这句话") shouldBe true
            limiter.beginSession()
            limiter.allow("粘贴这句话") shouldBe false
            limiter.shownCount shouldBe 2
        }

        "同一会话内换内容时独立计数，不误用上一内容的会话缓存" {
            val limiter = ClipboardSuggestionLimiter()
            limiter.beginSession()
            limiter.allow("A") shouldBe true
            limiter.allow("B") shouldBe true
            limiter.allow("B") shouldBe true
            limiter.shownCount shouldBe 1

            limiter.beginSession()
            limiter.allow("B") shouldBe true
            limiter.shownCount shouldBe 2
            limiter.beginSession()
            limiter.allow("B") shouldBe false
        }

        "换内容或换回旧内容重新计数" {
            val limiter = ClipboardSuggestionLimiter()
            repeat(2) {
                limiter.beginSession()
                limiter.allow("第一条") shouldBe true
            }
            limiter.beginSession()
            limiter.allow("第一条") shouldBe false

            limiter.beginSession()
            limiter.allow("第二条") shouldBe true
            limiter.beginSession()
            limiter.allow("第一条") shouldBe true
            limiter.beginSession()
            limiter.allow("第一条") shouldBe true
            limiter.beginSession()
            limiter.allow("第一条") shouldBe false
        }

        "空白内容 null 与空串按同一条内容处理" {
            val limiter = ClipboardSuggestionLimiter()
            limiter.beginSession()
            limiter.allow(null) shouldBe true
            limiter.allow("") shouldBe true
            limiter.beginSession()
            limiter.allow(null) shouldBe true
            limiter.beginSession()
            limiter.allow("") shouldBe false
        }

        "可自定义上限" {
            val limiter = ClipboardSuggestionLimiter(limit = 3)
            repeat(3) {
                limiter.beginSession()
                limiter.allow("内容") shouldBe true
            }
            limiter.beginSession()
            limiter.allow("内容") shouldBe false
            limiter.shownCount shouldBe 3
        }
    })
