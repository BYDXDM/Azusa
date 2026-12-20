/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.text

import com.osfans.trime.core.CandidateProto
import com.osfans.trime.core.Candidates
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

class EnglishSuggestionTest :
    StringSpec({
        fun fresh() {
            EnglishSuggestion.setAsciiMode(false)
            EnglishSuggestion.reset()
            EnglishSuggestion.loadWords(
                listOf("the", "hello", "help", "helpful", "held", "here", "her", "hero", "he", "Hell"),
            )
            EnglishSuggestion.setAsciiMode(true)
        }

        fun type(text: String) {
            text.forEach { EnglishSuggestion.onCommitted(it.toString()) }
        }

        "prefix of two or more letters yields suggestions in word list order" {
            fresh()
            type("hel")
            EnglishSuggestion.current() shouldContainExactly listOf("hello", "help", "helpful", "held", "hell")
        }

        "a single letter yields no suggestion" {
            fresh()
            EnglishSuggestion.onCommitted("h")
            EnglishSuggestion.current() shouldBe emptyList()
        }

        "an exact word is not suggested back to itself" {
            fresh()
            type("hel")
            type("lo")
            EnglishSuggestion.current() shouldBe emptyList()
        }

        "case of the typed prefix is preserved in suggestions" {
            fresh()
            EnglishSuggestion.onCommitted("H")
            EnglishSuggestion.onCommitted("e")
            EnglishSuggestion.current() shouldContainExactly listOf("Hello", "Help", "Helpful", "Held", "Here", "Her", "Hero", "Hell")
        }

        "backspace shortens the prefix and refreshes the suggestions" {
            fresh()
            type("hel")
            EnglishSuggestion.onBackspace() shouldBe true
            EnglishSuggestion.current() shouldContainExactly listOf("hello", "help", "helpful", "held", "here", "her", "hero", "hell")
            EnglishSuggestion.onBackspace()
            EnglishSuggestion.current() shouldBe emptyList()
        }

        "a word boundary clears the suggestions" {
            fresh()
            type("hel")
            EnglishSuggestion.onCommitted(" ") shouldBe true
            EnglishSuggestion.current() shouldBe emptyList()
        }

        "picking a suggestion returns the suffix and stops suggesting until the next word" {
            fresh()
            type("hel")
            EnglishSuggestion.pick(0) shouldBe "lo"
            EnglishSuggestion.current() shouldBe emptyList()
            EnglishSuggestion.onCommitted("s") shouldBe false
            EnglishSuggestion.current() shouldBe emptyList()
            EnglishSuggestion.onCommitted(" ") shouldBe false
            type("he")
            EnglishSuggestion.current() shouldContainExactly listOf("hello", "help", "helpful", "held", "here", "her", "hero", "hell")
        }

        "picking an out-of-range index returns null" {
            fresh()
            type("hel")
            EnglishSuggestion.pick(99) shouldBe null
        }

        "ascii mode off never suggests" {
            fresh()
            EnglishSuggestion.setAsciiMode(false)
            type("hel")
            EnglishSuggestion.current() shouldBe emptyList()
        }

        "overrideBulk replaces rime's empty candidate list while suggesting" {
            fresh()
            val empty = Candidates.Bulk(total = 0, highlighted = 0, candidates = arrayOf())
            EnglishSuggestion.overrideBulk(empty) shouldBe empty
            type("hel")
            val overridden = EnglishSuggestion.overrideBulk(empty)
            overridden.total shouldBe 5
            overridden.candidates.map { it.text } shouldContainExactly listOf("hello", "help", "helpful", "held", "hell")
        }

        "overridePaged replaces rime's empty candidate list while suggesting" {
            fresh()
            val empty = Candidates.Paged(highlighted = 0, candidates = arrayOf())
            EnglishSuggestion.overridePaged(empty) shouldBe empty
            type("hel")
            val overridden = EnglishSuggestion.overridePaged(empty)
            overridden.candidates.map { it.text } shouldContainExactly listOf("hello", "help", "helpful", "held", "hell")
            overridden.hasPrevPage shouldBe false
            overridden.hasNextPage shouldBe false
        }

        "multi-character commits are word boundaries" {
            fresh()
            type("hel")
            EnglishSuggestion.onCommitted("你好") shouldBe true
            EnglishSuggestion.current() shouldBe emptyList()
        }

        "non-letter ascii commits are word boundaries" {
            fresh()
            type("hel")
            EnglishSuggestion.onCommitted("1") shouldBe true
            EnglishSuggestion.current() shouldBe emptyList()
        }

        "suggestions never exceed the candidate proto shape" {
            fresh()
            type("hel")
            val proto = EnglishSuggestion.overrideBulk(Candidates.Bulk()).candidates.first()
            proto shouldBe CandidateProto(text = "hello", comment = "", label = "")
        }
    })
