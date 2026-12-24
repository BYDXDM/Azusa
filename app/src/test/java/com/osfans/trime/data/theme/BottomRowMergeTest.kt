/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.data.theme

import com.osfans.trime.data.theme.model.KeyActionToken
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

class BottomRowMergeTest :
    StringSpec({
        "中英文主键盘底栏合并中英与语音并加宽回车到 20，行宽合计 100" {
            val theme = ThemeTestSupport.decodeBuiltinTheme("trime.yaml")
            for (id in listOf("my_pinyin", "my_english")) {
                val kb = theme.presetKeyboards.getValue(id)
                val last7 = kb.keys.takeLast(7)
                // KeyDef 省略 width 时存 0，实际宽度取键盘默认 width（10）。
                last7.sumOf { if (it.width > 0f) it.width.toDouble() else kb.width.toDouble() } shouldBe 100.0
                val merged = last7[5]
                merged.click shouldBe KeyActionToken.Plain("ModeVoice")
                merged.labelSymbol shouldBe "麦"
                merged.width shouldBe 10f

                val ret = last7[6]
                ret.click shouldBe KeyActionToken.Plain("Return")
                ret.longClick shouldBe KeyActionToken.Plain("ReturnNewline")
                ret.width shouldBe 20f

                kb.keys.none { it.click == KeyActionToken.Plain("Voice") } shouldBe true
                kb.keys.none { it.click == KeyActionToken.Plain("Mode_switch") } shouldBe true
            }
            theme.presetKeyboards.getValue("my_pinyin").keys.size shouldBe 37
        }

        "ModeVoice 预设保持 ascii_mode 状态标签与 FUNCTION 命令，ReturnNewline 提交换行" {
            val theme = ThemeTestSupport.decodeBuiltinTheme("trime.yaml")
            val mv = theme.presetKeys["ModeVoice"]
            mv shouldNotBe null
            mv!!.toggle shouldBe "ascii_mode"
            mv.states shouldBe listOf("中", "EN")
            mv.send shouldBe "FUNCTION"
            mv.command shouldBe "mode_voice"

            val nl = theme.presetKeys["ReturnNewline"]
            nl shouldNotBe null
            nl!!.commit shouldBe "\n"

            val sp = theme.presetKeys.getValue("space_cursor")
            sp.repeatable shouldBe false
            sp.slideCursor shouldBe true
        }
    })
