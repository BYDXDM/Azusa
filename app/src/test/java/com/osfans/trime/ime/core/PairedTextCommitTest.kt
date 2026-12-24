/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class PairedTextCommitTest :
    StringSpec({
        "一次提交整对符号并在批处理结束后显式 setSelection 到开符号之后" {
            val events = mutableListOf<String>()
            val ok = PairedTextCommit.commit(
                open = "(",
                close = ")",
                beginBatch = {
                    events += "begin"
                    true
                },
                endBatch = {
                    events += "end"
                    true
                },
                commitText = { text, ncp ->
                    events += "commit:$text@$ncp"
                    true
                },
                setSelection = { a, b ->
                    events += "select:$a..$b"
                    true
                },
                currentAbsCursor = { 10 },
            )
            ok shouldBe true
            events shouldBe listOf("begin", "commit:()@1", "end", "select:11..11")
        }

        "光标不在文首且开闭长度不同时仍按开符号长度定位" {
            val selections = mutableListOf<Pair<Int, Int>>()
            val texts = mutableListOf<Pair<String, Int>>()
            PairedTextCommit.commit(
                open = "「",
                close = "」",
                beginBatch = { true },
                endBatch = { true },
                commitText = { t, n ->
                    texts += t to n
                    true
                },
                setSelection = { a, b ->
                    selections += a to b
                    true
                },
                currentAbsCursor = { 25 },
            )
            texts shouldBe listOf("「」" to 1)
            selections shouldBe listOf(26 to 26)
        }

        "提交前读不到光标时退化为提交后光标减闭符号长度" {
            var beforeRead = true // 提交前第一次返回 null，提交后第二次读到绝对光标 8
            val selections = mutableListOf<Pair<Int, Int>>()
            PairedTextCommit.commit(
                open = "(",
                close = ")",
                beginBatch = { true },
                endBatch = { true },
                commitText = { _, _ -> true },
                setSelection = { a, b ->
                    selections += a to b
                    true
                },
                currentAbsCursor = {
                    if (beforeRead) {
                        beforeRead = false
                        null
                    } else {
                        8
                    }
                },
            )
            selections shouldBe listOf(7 to 7)
        }

        "commitText 失败时不写光标并返回 false" {
            val selections = mutableListOf<Pair<Int, Int>>()
            val ok = PairedTextCommit.commit(
                open = "(",
                close = ")",
                beginBatch = { true },
                endBatch = { true },
                commitText = { _, _ -> false },
                setSelection = { a, b ->
                    selections += a to b
                    true
                },
                currentAbsCursor = { 3 },
            )
            ok shouldBe false
            selections shouldBe emptyList()
        }
    })
