/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.theme

import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 键面自适应衬底的计算部分。
 *
 * 键面全透明的主题里，字母直接浮在背景插画上，暗处看不清。这里按每个键脚下
 * 那块背景的亮度，算出一层垫在黑字/亮字与背景之间的半透明黑或白，只垫不改色。
 *
 * 全部是纯算术，不引用任何 Android 类，以便在 JVM 单测里逐条验证。
 */
object AdaptiveContrast {
    /** 衬底 alpha 上限：再烂的背景也不会把键面糊成实心色块。 */
    const val MAX_ALPHA = 0.85f

    /** 亮字时键面合成底色的亮度上限（含）。 */
    const val DARK_BASE_MAX = 100.0

    /** 暗字时键面合成底色的亮度下限（含）。 */
    const val LIGHT_BASE_MIN = 140.0

    /** 文字亮度分界：高于它算亮字（要压暗底），否则算暗字（要提亮底）。 */
    const val TEXT_BRIGHT_THRESHOLD = 128.0

    /** 采样网格边长，3 即矩形内 3x3 平均。 */
    const val SAMPLES = 3

    /** 背景缩略图长边上限。 */
    const val THUMBNAIL_MAX_SIDE = 96

    /** 缩略图不可用时用的中性亮度，避免整个键面被判成纯黑或纯白。 */
    const val NEUTRAL_LUMINANCE = 128.0

    /**
     * 背景缩略图：长边不超过 [THUMBNAIL_MAX_SIDE] 的逐像素 ARGB。
     *
     * 只留像素数组不持有 Bitmap，单测里可以直接造一张假图。
     */
    class Thumbnail(
        val width: Int,
        val height: Int,
        private val pixels: IntArray,
    ) {
        init {
            require(width > 0 && height > 0) { "缩略图尺寸非法: ${width}x$height" }
            require(pixels.size >= width * height) { "缩略图像素数不足: ${pixels.size} < ${width * height}" }
        }

        fun argbAt(x: Int, y: Int): Int = pixels[y * width + x]
    }

    /** sRGB 线性化后的相对亮度，0..255（0 = 纯黑，255 = 纯白）。忽略 alpha。 */
    fun luminanceOf(argb: Int): Double {
        val r = linearize((argb shr 16) and 0xFF)
        val g = linearize((argb shr 8) and 0xFF)
        val b = linearize(argb and 0xFF)
        return (r * 0.2126 + g * 0.7152 + b * 0.0722) * 255.0
    }

    private fun linearize(channel: Int): Double {
        val c = channel / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    /**
     * 算这个键该垫什么颜色，返回 ARGB；0 表示不用垫。
     *
     * 键面合成底色 base = 键底色 alpha * 键底色亮度 + (1 - alpha) * [localLum]，
     * 也就是半透明键面底下的真实颜色。文字亮就要求 base <= [DARK_BASE_MAX]（垫黑），
     * 文字暗就要求 base >= [LIGHT_BASE_MIN]（垫白），够不着才垫，垫到刚好够为止。
     *
     * @param localLum 键面底下那块背景的亮度，来自 [sampleLuminance]
     * @param keyBackArgb 键底色，alpha 参与混合
     * @param textArgb 这个键的文字颜色，决定垫黑还是垫白
     * @param strength 主题里的 adaptive_key_contrast，<= 0 直接关闭
     */
    fun supportArgb(
        localLum: Double,
        keyBackArgb: Int,
        textArgb: Int,
        strength: Float,
    ): Int {
        if (strength <= 0f) return 0
        val keyAlpha = ((keyBackArgb ushr 24) and 0xFF) / 255.0
        val base = keyAlpha * luminanceOf(keyBackArgb) + (1.0 - keyAlpha) * localLum
        val brightText = luminanceOf(textArgb) > TEXT_BRIGHT_THRESHOLD
        val needed = if (brightText) {
            if (base <= DARK_BASE_MAX) return 0
            1.0 - DARK_BASE_MAX / base
        } else {
            if (base >= LIGHT_BASE_MIN) return 0
            (LIGHT_BASE_MIN - base) / (255.0 - base)
        }
        val alpha = (needed * strength).coerceAtMost(MAX_ALPHA.toDouble())
        val a = (alpha * 255.0).roundToInt().coerceIn(0, 255)
        if (a == 0) return 0
        val rgb = if (brightText) 0x000000 else 0xFFFFFF
        return (a shl 24) or rgb
    }

    /**
     * 取键面矩形下面那块背景的平均亮度。
     *
     * 背景图在 [com.osfans.trime.ime.core.InputView] 里是 CENTER_CROP 铺满的，
     * 所以先把视图坐标换算成缩略图坐标（等比放大到盖满，再居中裁掉超出部分），
     * 然后在矩形内取 [SAMPLES]x[SAMPLES] 个点求平均 —— 单点采样会因为一条
     * 高光或一道阴影把整个键判错。
     *
     * @param l t r b 键面在父容器坐标系里的绘制矩形（像素）
     */
    fun sampleLuminance(
        thumb: Thumbnail,
        viewW: Int,
        viewH: Int,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
    ): Double {
        if (viewW <= 0 || viewH <= 0) return NEUTRAL_LUMINANCE
        val scale = max(viewW.toDouble() / thumb.width, viewH.toDouble() / thumb.height)
        if (scale <= 0.0) return NEUTRAL_LUMINANCE
        val dx = (viewW - thumb.width * scale) / 2.0
        val dy = (viewH - thumb.height * scale) / 2.0

        val left = l.toDouble()
        val top = t.toDouble()
        val right = r.toDouble()
        val bottom = b.toDouble()

        var sum = 0.0
        var count = 0
        for (row in 0 until SAMPLES) {
            val vy = top + (bottom - top) * (row + 0.5) / SAMPLES
            val py = ((vy - dy) / scale).toInt().coerceIn(0, thumb.height - 1)
            for (col in 0 until SAMPLES) {
                val vx = left + (right - left) * (col + 0.5) / SAMPLES
                val px = ((vx - dx) / scale).toInt().coerceIn(0, thumb.width - 1)
                sum += luminanceOf(thumb.argbAt(px, py))
                count++
            }
        }
        return if (count == 0) NEUTRAL_LUMINANCE else sum / count
    }

    /**
     * 解码缩略图用的 [android.graphics.BitmapFactory.Options.inSampleSize]：
     * 结果长边不超过 [maxSide]，且尽量贴紧它。
     */
    fun thumbnailSampleSize(
        width: Int,
        height: Int,
        maxSide: Int = THUMBNAIL_MAX_SIDE,
    ): Int {
        if (width <= 0 || height <= 0 || maxSide <= 0) return 1
        var sample = 1
        val longest = max(width, height)
        while (longest / sample > maxSide) sample *= 2
        return sample
    }
}
