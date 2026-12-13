/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class AsciiKeyCommitTest :
    StringSpec({
        "plain digits, letters, punctuation and space commit as text" {
            for (value in 0x20..0x7E) {
                AsciiKeyCommit.charOrNull(value, ctrl = false, alt = false, meta = false) shouldBe value.toChar()
            }
        }

        "ctrl, alt and meta combinations stay key events" {
            AsciiKeyCommit.charOrNull('a'.code, ctrl = true, alt = false, meta = false) shouldBe null
            AsciiKeyCommit.charOrNull('a'.code, ctrl = false, alt = true, meta = false) shouldBe null
            AsciiKeyCommit.charOrNull('a'.code, ctrl = false, alt = false, meta = true) shouldBe null
        }

        "control keys and non-ascii values stay key events" {
            // Tab / Return / Escape / BackSpace 等控制键不是可打印字符。
            for (value in listOf(0x08, 0x09, 0x0D, 0x1B, 0x7F)) {
                AsciiKeyCommit.charOrNull(value, ctrl = false, alt = false, meta = false) shouldBe null
            }
            AsciiKeyCommit.charOrNull('中'.code, ctrl = false, alt = false, meta = false) shouldBe null
            AsciiKeyCommit.charOrNull(-1, ctrl = false, alt = false, meta = false) shouldBe null
        }

        "upper and lower case are both committed as typed" {
            // 硬件按键路径由 KeyValue.fromKeyEvent 取 event.unicodeChar，大小写已在值里，
            // 判定只看是不是可打印 ASCII，不再按 Shift 改写。
            AsciiKeyCommit.charOrNull('a'.code, ctrl = false, alt = false, meta = false) shouldBe 'a'
            AsciiKeyCommit.charOrNull('A'.code, ctrl = false, alt = false, meta = false) shouldBe 'A'
            AsciiKeyCommit.charOrNull('0'.code, ctrl = false, alt = false, meta = false) shouldBe '0'
        }
    })
