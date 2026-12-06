// SPDX-FileCopyrightText: 2026 myime
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.osfans.trime.data.theme

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlin.math.abs

class AdaptiveContrastTest :
    StringSpec({
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        val transparent = 0x00000000.toInt()

        fun thumb(width: Int, height: Int, vararg argb: Int) = AdaptiveContrast.Thumbnail(width, height, argb)

        fun alphaOf(color: Int): Int = (color ushr 24) and 0xFF

        fun assertClose(actual: Double, expected: Double, tolerance: Double = 1.0) {
            if (abs(actual - expected) > tolerance) {
                throw AssertionError("期望 $expected（±$tolerance），实际 $actual")
            }
        }

        /** 垫完之后键面合成底色实际有多亮，用来验证「垫到刚好够」 */
        fun baseAfterPad(
            localLum: Double,
            keyBackArgb: Int,
            supportArgb: Int,
        ): Double {
            val a = (keyBackArgb ushr 24 and 0xFF) / 255.0
            val base = a * AdaptiveContrast.luminanceOf(keyBackArgb) + (1 - a) * localLum
            val pad = alphaOf(supportArgb) / 255.0
            val padLum = AdaptiveContrast.luminanceOf(supportArgb)
            return base * (1 - pad) + padLum * pad
        }

        "亮度换算：黑是 0，白是 255，中间灰单调递增" {
            AdaptiveContrast.luminanceOf(black) shouldBe 0.0
            assertClose(AdaptiveContrast.luminanceOf(white), 255.0, 1e-6)
            // sRGB 中灰 0x80 线性化后约 55.1，不是 128
            assertClose(AdaptiveContrast.luminanceOf(0xFF808080.toInt()), 55.1, 0.2)
            assert(
                AdaptiveContrast.luminanceOf(0xFF404040.toInt()) <
                    AdaptiveContrast.luminanceOf(0xFF808080.toInt()),
            )
            assert(
                AdaptiveContrast.luminanceOf(0xFF808080.toInt()) <
                    AdaptiveContrast.luminanceOf(0xFFC0C0C0.toInt()),
            )
        }

        "黑底白字不垫：亮字压在暗底上本来就清楚" {
            AdaptiveContrast.supportArgb(0.0, transparent, white, 1f) shouldBe 0
        }

        "白底黑字也不垫：暗字压在亮底上本来就读得清" {
            AdaptiveContrast.supportArgb(255.0, transparent, black, 1f) shouldBe 0
        }

        "白底白字要垫黑，而且只垫到刚好够" {
            val support = AdaptiveContrast.supportArgb(255.0, transparent, white, 1f)
            alphaOf(support) shouldBe 155
            (support and 0xFFFFFF) shouldBe 0x000000
            assertClose(baseAfterPad(255.0, transparent, support), AdaptiveContrast.DARK_BASE_MAX, 1.0)
        }

        "黑底黑字要垫白，垫完达到亮度下限" {
            val support = AdaptiveContrast.supportArgb(0.0, transparent, black, 1f)
            alphaOf(support) shouldBe 140
            (support and 0xFFFFFF) shouldBe 0xFFFFFF
            assertClose(baseAfterPad(0.0, transparent, support), AdaptiveContrast.LIGHT_BASE_MIN, 1.0)
        }

        "半透明键面按 alpha 混合：底色越不透明越不依赖背景" {
            // 白色半透明键面（alpha 0x80）压在纯黑背景上：base ≈ 128，离 140 只差一点
            val translucent = AdaptiveContrast.supportArgb(0.0, 0x80FFFFFF.toInt(), black, 1f)
            // 同样的键面改成完全不透明：base = 255，压根不用垫
            val opaque = AdaptiveContrast.supportArgb(0.0, white, black, 1f)
            opaque shouldBe 0
            (alphaOf(translucent) in 23..25) shouldBe true
            // 键底色全透明时完全由背景决定，垫得最狠
            val naked = AdaptiveContrast.supportArgb(0.0, transparent, black, 1f)
            assert(alphaOf(translucent) < alphaOf(naked))
        }

        "strength = 0 返回 0，等于关闭衬底" {
            AdaptiveContrast.supportArgb(255.0, transparent, white, 0f) shouldBe 0
            AdaptiveContrast.supportArgb(255.0, transparent, white, -1f) shouldBe 0
        }

        "strength 越大 alpha 越大，且不超过上限" {
            val half = AdaptiveContrast.supportArgb(200.0, transparent, white, 0.5f)
            val full = AdaptiveContrast.supportArgb(200.0, transparent, white, 1f)
            val over = AdaptiveContrast.supportArgb(255.0, transparent, white, 10f)
            assert(alphaOf(half) < alphaOf(full))
            alphaOf(over) shouldBe (AdaptiveContrast.MAX_ALPHA * 255).toInt() + 1
        }

        "CENTER_CROP 采样：宽图左右各一半分别取到黑与白" {
            val t = thumb(2, 1, black, white)
            AdaptiveContrast.sampleLuminance(t, 100, 100, 0f, 0f, 50f, 100f) shouldBe 0.0
            assertClose(AdaptiveContrast.sampleLuminance(t, 100, 100, 50f, 0f, 100f, 100f), 255.0, 1e-6)
        }

        "CENTER_CROP 采样：高图上下各一半分别取到黑与白" {
            val t = thumb(1, 2, black, white)
            AdaptiveContrast.sampleLuminance(t, 100, 50, 0f, 0f, 100f, 25f) shouldBe 0.0
            assertClose(AdaptiveContrast.sampleLuminance(t, 100, 50, 0f, 25f, 100f, 50f), 255.0, 1e-6)
        }

        "采样退化成零面积矩形也不抛异常" {
            val t = thumb(1, 1, white)
            assertClose(AdaptiveContrast.sampleLuminance(t, 100, 100, 10f, 10f, 10f, 10f), 255.0, 1e-6)
        }

        "缩略图取样倍数：解码后长边不超过 96" {
            listOf(96, 192, 200, 1080, 4000).forEach { longest ->
                val sample = AdaptiveContrast.thumbnailSampleSize(longest, longest / 2)
                assert(longest / sample <= AdaptiveContrast.THUMBNAIL_MAX_SIDE) {
                    "$longest 取样 $sample 后仍然超过 96"
                }
            }
            AdaptiveContrast.thumbnailSampleSize(192, 96) shouldBe 2
        }
    })
