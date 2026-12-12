/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.theme

import com.charleskorn.kaml.yamlMap
import com.osfans.trime.data.theme.ThemeDiagnostics.Code
import com.osfans.trime.data.theme.ThemeDiagnostics.Severity
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

/**
 * Pins the `preset_keys.*.select` target check: a `select` naming a keyboard the
 * theme never defines switches to nothing, so the lint reports it once per entry,
 * naming the target — and never for the aliases the runtime resolves itself
 * (`.default`, `.next`, `.last`, `.last_lock`, `.prior`, `.ascii`).
 */
class PresetSelectLintTest :
    BehaviorSpec({
        fun lint(yaml: String): List<ThemeDiagnostics.Finding> {
            val node = ThemeTestSupport.yaml.parseToYamlNode(yaml)
            val theme = ThemeTestSupport.yaml.decodeFromYamlNode<Theme>(node)
            return ThemeDiagnostics.lint(theme, node.yamlMap, ThemeTestSupport::parseHexColor)
        }

        fun lintFile(relativePath: String): List<ThemeDiagnostics.Finding> {
            val (theme, node) = ThemeTestSupport.themeAndNode(relativePath)
            return ThemeDiagnostics.lint(theme, node, ThemeTestSupport::parseHexColor)
        }

        /** The keyboard name a finding says is missing. */
        fun missingTarget(finding: ThemeDiagnostics.Finding): String =
            finding.message.substringAfter("selects missing keyboard '").substringBefore("'")

        fun danglingSelects(findings: List<ThemeDiagnostics.Finding>) = findings.filter { it.code == Code.MISSING_PRESET_SELECT_TARGET }

        val fixture =
            """
            config_version: "3.0"
            name: t
            style: {}
            preset_color_schemes: {default: {back_color: "#000000"}}
            preset_keyboards:
              letter: {name: letter, keys: [{click: a}]}
            preset_keys:
            """.trimIndent() + "\n"

        Given("a preset key selecting a keyboard the theme defines") {
            Then("nothing is reported") {
                val findings =
                    lint(
                        fixture +
                            "  Keyboard_letter: {label: 字母, send: Eisu_toggle, select: letter}\n",
                    )
                danglingSelects(findings) shouldBe emptyList()
            }
        }

        Given("a preset key selecting a keyboard the theme does not define") {
            Then("it is a warning naming the entry and the target") {
                val findings =
                    danglingSelects(
                        lint(
                            fixture +
                                "  Keyboard_letter: {label: 字母, send: Eisu_toggle, select: nope}\n",
                        ),
                    )
                findings.single().let {
                    it.severity shouldBe Severity.WARNING
                    it.code shouldBe Code.MISSING_PRESET_SELECT_TARGET
                    it.path shouldBe "preset_keys/Keyboard_letter/select"
                    it.message shouldBe "preset 'Keyboard_letter' selects missing keyboard 'nope' via 'select'"
                }
            }
        }

        Given("a preset key selecting one of the runtime aliases") {
            Then("the alias is not treated as a keyboard reference") {
                val findings =
                    lint(
                        fixture +
                            """
                            Keyboard_default: {label: 返回, send: Eisu_toggle, select: .default}
                            Keyboard_next: {label: 后退, send: Eisu_toggle, select: .next}
                            Keyboard_last: {label: 后退, send: Eisu_toggle, select: .last}
                            Keyboard_last_lock: {label: 返回, send: Eisu_toggle, select: .last_lock}
                            Keyboard_prior: {label: 上一, send: Eisu_toggle, select: .prior}
                            Keyboard_ascii: {label: 英文, send: Eisu_toggle, select: .ascii}
                            """.trimIndent().prependIndent("  ") + "\n",
                    )
                danglingSelects(findings) shouldBe emptyList()
            }
        }

        Given("a preset key selecting a dot-prefixed value that is not an alias") {
            Then("it is reported like a misspelled name") {
                val findings =
                    danglingSelects(
                        lint(
                            fixture +
                                "  Keyboard_default: {label: 返回, send: Eisu_toggle, select: .nxet}\n",
                        ),
                    )
                findings.single().let {
                    it.path shouldBe "preset_keys/Keyboard_default/select"
                    missingTarget(it) shouldBe ".nxet"
                }
            }
        }

        Given("a preset key whose send is not a keyboard switch") {
            Then("its select is not read as a keyboard reference") {
                val findings =
                    lint(
                        fixture +
                            """
                            IME_next: {label: 下一输入法, send: LANGUAGE_SWITCH, select: .next}
                            IME_prev: {label: 上一输入法, send: LANGUAGE_SWITCH, select: whatever}
                            """.trimIndent().prependIndent("  ") + "\n",
                    )
                danglingSelects(findings) shouldBe emptyList()
            }
        }

        Given("a preset key without select") {
            Then("there is nothing to resolve") {
                val findings =
                    lint(
                        fixture +
                            "  select_all: {label: 全选, send: Control+a}\n",
                    )
                danglingSelects(findings) shouldBe emptyList()
            }
        }

        Given("the shipped themes") {
            Then("tongwenfeng.trime.yaml reports exactly its four dangling selects") {
                val findings = danglingSelects(lintFile("src/main/assets/shared/tongwenfeng.trime.yaml"))
                findings.map { missingTarget(it) } shouldContainExactly listOf("move", "bqrw7", "bqrw8", "bqfh4")
                findings.map { it.path } shouldContainExactly
                    listOf(
                        "preset_keys/Keyboard_move/select",
                        "preset_keys/Keyboard_bqrw7/select",
                        "preset_keys/Keyboard_bqrw8/select",
                        "preset_keys/Keyboard_bqfh4/select",
                    )
                findings.forEach { it.severity shouldBe Severity.WARNING }
            }

            Then("trime.yaml has none") {
                danglingSelects(lintFile("src/main/assets/shared/trime.yaml")) shouldBe emptyList()
            }
        }
    })
