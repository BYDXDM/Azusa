/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.theme

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/**
 * ThemeScope lifecycle semantics: colors stay unreadable until the first
 * scheme activation, and every activation replaces the typed colors view so
 * views that re-read it pick up the new scheme.
 */
class ThemeScopeTest :
    BehaviorSpec({
        val theme = ThemeTestSupport.decodeBuiltinTheme("trime.yaml")

        fun scope() = ThemeScope(theme, ThemeTestSupport::parseHexColor)

        // 解析结果一律是不透明 ARGB（上游 ColorTable 会给缺省 alpha 补 0xFF）。
        val schemeA = mapOf("candidate_text_color" to "#112233")
        val schemeB = mapOf("candidate_text_color" to "#445566")

        Given("a fresh scope before any activation") {
            val fresh = scope()
            Then("colors is not readable yet") {
                shouldThrow<IllegalArgumentException> { fresh.colors }
            }
        }
        Given("a scope after activating scheme A") {
            val s = scope()
            s.updateScheme(schemeA)
            Then("colors resolves through the scheme") {
                s.activeColorScheme shouldBe schemeA
                s.colors.candidateTextColor shouldBe 0xFF112233.toInt()
            }
            Then("keys the scheme omits are inherited from the theme's default scheme") {
                s.colors.backColor shouldBe 0xFFF7F8FA.toInt()
                s.colors.textColor shouldBe 0xFF1A1A1A.toInt()
            }
        }
        Given("a partial scheme that only sets a landscape key") {
            val s = scope()
            s.updateScheme(
                mapOf("keyboard_back_color_land" to "#00FF00"),
                landscape = true,
            )
            Then("the landscape value wins and the rest still resolves instead of throwing") {
                s.colors.keyboardBackground shouldBe 0xFF00FF00.toInt()
                s.colors.textColor shouldBe 0xFF1A1A1A.toInt()
                s.colors.keyBackColor shouldBe 0x40FFFFFF
            }
        }
        Given("a scope whose scheme switches from A to B") {
            val s = scope()
            s.updateScheme(schemeA)
            val colorsBefore = s.colors
            s.updateScheme(schemeB)
            Then("the colors view is replaced with the new scheme's values") {
                s.activeColorScheme shouldBe schemeB
                s.colors shouldNotBe colorsBefore
                s.colors.candidateTextColor shouldBe 0xFF445566.toInt()
            }
        }
        Given("a scope activated in landscape with a landscape variant") {
            val s = scope()
            s.updateScheme(
                mapOf(
                    "candidate_text_color" to "#112233",
                    "candidate_text_color_land" to "#445566",
                ),
                landscape = true,
            )
            Then("the landscape value wins over the base value") {
                s.colors.candidateTextColor shouldBe 0xFF445566.toInt()
            }
        }
        Given("a scope with an unresolvable scheme key") {
            val s = scope()
            s.updateScheme(mapOf("candidate_text_color" to "not-a-color"))
            Then("activation succeeds and the key throws when read") {
                shouldThrow<IllegalArgumentException> { s.colors.candidateTextColor }
            }
        }
    })
