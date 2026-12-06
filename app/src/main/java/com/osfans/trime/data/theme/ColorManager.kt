// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.osfans.trime.data.theme

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.NinePatch
import android.graphics.Rect
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.NinePatchDrawable
import android.os.Build
import androidx.annotation.ColorInt
import androidx.collection.LruCache
import androidx.core.graphics.drawable.toDrawable
import androidx.core.math.MathUtils
import com.osfans.trime.data.base.DataManager
import com.osfans.trime.data.theme.model.ColorScheme
import com.osfans.trime.util.ColorUtils
import com.osfans.trime.util.NinePatchBitmapFactory
import com.osfans.trime.util.WeakHashSet
import com.osfans.trime.util.isNightMode
import java.io.File
import kotlin.math.roundToInt

/**
 * Global entry point for the colors and drawables of the active theme.
 *
 * The activation state itself lives in the current [ThemeScope], which
 * [attachTheme] replaces on every theme switch; scheme switches update the
 * same scope in place. String-keyed lookups below ([getColor], [getDrawable])
 * resolve through that scope so that keys only a theme can define (per-key
 * keyboard colors, image-valued entries) keep working, while [activeColorScheme]
 * and the scope's [ThemeScope.colors] expose the typed view for UI code.
 */
object ColorManager {
    /** 缩略图缓存上限，超过就整体清空（一个主题的背景图通常只有一两张）。 */
    private const val MAX_THUMBNAILS = 4

    /** 键盘背景在 drawable 侧的键名，与 [ThemeScope.drawable] 调用处一致。 */
    private const val KEYBOARD_BACKGROUND_DRAWABLE = "keyboard_background"

    private var scope: ThemeScope? = null
    private val prefs = ThemeManager.prefs

    private var isNightMode = false

    private var isLandscape = false

    val activeColorScheme: ColorScheme
        get() = requireNotNull(requireScope().activeColorScheme) { "ColorManager is not initialized" }

    private var bitmapCache: LruCache<String, Bitmap>? = null

    /**
     * 键盘背景图缩略图缓存，键是图片绝对路径。
     *
     * 键面衬底只需要知道每个键脚下那块背景有多亮，不需要原图分辨率：
     * 按 [AdaptiveContrast.THUMBNAIL_MAX_SIDE] 采样解码一次就够，
     * 换主题时整体清空。
     */
    private val thumbnailCache = HashMap<String, Bitmap>()

    private var generation = 0L

    /**
     * Bumped whenever the active scheme changes. Scheme-dependent caches
     * (e.g. per-key colors in Key) re-resolve when it moves.
     */
    val colorGeneration: Long
        get() = generation

    fun interface OnColorChangeListener {
        fun onColorChange(theme: Theme)
    }

    private val onChangeListeners = WeakHashSet<OnColorChangeListener>()

    fun addOnChangedListener(listener: OnColorChangeListener) {
        onChangeListeners.add(listener)
    }

    fun removeOnChangedListener(listener: OnColorChangeListener) {
        onChangeListeners.remove(listener)
    }

    private fun fireChange() {
        onChangeListeners.forEach { it.onColorChange(requireScope().theme) }
    }

    fun init(
        configuration: Configuration,
        landscape: Boolean,
    ) {
        isNightMode = configuration.isNightMode()
        isLandscape = landscape
        // ThemeManager.init attaches the theme before it calls init here, and
        // attachTheme already activated the scheme with the default landscape
        // flag. Without force the early return below keeps that portrait table,
        // so a landscape start would show the portrait background.
        activateScheme(notify = false, force = true)

        val maxMemory = Runtime.getRuntime().maxMemory() / 1024
        val cacheSize = maxMemory / 8
        bitmapCache =
            object : LruCache<String, Bitmap>(cacheSize.toInt()) {
                override fun sizeOf(
                    key: String,
                    value: Bitmap,
                ): Int = value.byteCount / 1024
            }
    }

    /**
     * Re-resolves the active scheme after the system configuration changed
     * (day/night mode, screen orientation).
     *
     * [landscape] is decided by the caller, not read from [configuration]:
     * the keyboard lays itself out in landscape mode on any wide screen
     * (`KeyboardPrefs.isLandscapeMode`), and the wallpaper must follow the
     * keyboard it sits behind, not the display orientation.
     *
     * A direction change must force the rebuild: the landscape override only
     * lives in the scope's color table, while [activateScheme] returns early
     * for an unchanged scheme, which would leave the portrait background in
     * place after rotating.
     */
    fun onConfigurationChanged(
        configuration: Configuration,
        landscape: Boolean,
    ) {
        val night = configuration.isNightMode()
        if (night == isNightMode && landscape == isLandscape) return
        val directionChanged = landscape != isLandscape
        isNightMode = night
        isLandscape = landscape
        activateScheme(notify = true, force = directionChanged)
    }

    /** The current theme scope, or null before the first theme is attached. */
    fun currentScope(): ThemeScope? = scope

    /**
     * Attaches a theme, replacing the current scope. Theme switches notify
     * through ThemeManager, so no color listener fires here.
     */
    fun attachTheme(theme: Theme) {
        bitmapCache?.evictAll()
        thumbnailCache.clear()
        scope = ThemeScope(theme)
        activateScheme(notify = false)
    }

    fun setColorScheme(scheme: ColorScheme) {
        activateScheme(scheme, notify = true)
        prefs.normalModeColor.setValue(scheme.id)
    }

    private fun requireScope(): ThemeScope = requireNotNull(scope) { "ColorManager is not initialized" }

    private fun resolveActiveScheme(theme: Theme): ColorScheme = ColorSchemeResolver.resolve(
        schemes = theme.colorSchemes,
        selectedSchemeId = prefs.normalModeColor.getValue(),
        followSystemDayNight = prefs.followSystemDayNight.getValue(),
        isNightMode = isNightMode,
    )

    /**
     * Re-resolves the active scheme from the prefs and current theme, or
     * activates the given one. Listener notification fires only when the
     * scheme actually changed.
     */
    private fun activateScheme(
        scheme: ColorScheme? = null,
        notify: Boolean,
        force: Boolean = false,
    ) {
        val activeScope = scope ?: return
        val target = scheme ?: resolveActiveScheme(activeScope.theme)
        if (!force && activeScope.activeColorScheme == target) return
        activeScope.updateScheme(target, isLandscape)
        generation++
        if (notify) fireChange()
    }

    private fun backgroundFolder(scope: ThemeScope) = scope.theme.generalStyle.backgroundFolder

    /**
     * Resolves a color key against the given scope. Exposed so UI code can
     * look up keys only a theme can define through an injected scope.
     */
    @ColorInt
    internal fun resolveColor(
        scope: ThemeScope,
        key: String,
    ): Int {
        val tableEntry = ColorKey.from(key)?.let { scope.colorTable?.get(it) }
        if (tableEntry is ColorTable.Value.Color) return tableEntry.argb
        // Keys defined only by a theme resolve through the same chain rules.
        val scheme = requireNotNull(scope.activeColorScheme)
        val raw = ColorTable.resolveRaw(key, scheme.colors, scope.theme.fallbackColors)
        return try {
            if (raw == null) throw IllegalArgumentException("$key not found")
            ColorUtils.parseColor(raw)
        } catch (_: IllegalArgumentException) {
            ColorUtils.parseColor(key)
        }
    }

    /** Resolves a drawable key (color or image asset) against the given scope. */
    internal fun resolveDrawable(
        scope: ThemeScope,
        key: String,
    ): Drawable? {
        val tableEntry = ColorKey.from(key)?.let { scope.colorTable?.get(it) }
        if (tableEntry != null) {
            return when (tableEntry) {
                is ColorTable.Value.Color -> GradientDrawable().apply { setColor(tableEntry.argb) }
                is ColorTable.Value.Image -> imageDrawable(scope, tableEntry.path)
                ColorTable.Value.None -> parseDrawable(scope, key)
            }
        }
        // Keys defined only by a theme resolve through the same chain rules.
        val scheme = requireNotNull(scope.activeColorScheme)
        val raw = ColorTable.resolveRaw(key, scheme.colors, scope.theme.fallbackColors)
        return parseDrawable(scope, raw ?: key)
    }

    private fun parseDrawable(
        scope: ThemeScope,
        value: String,
    ): Drawable? {
        if (value.isEmpty()) return null
        if (ColorTable.isImageValue(value)) return imageDrawable(scope, value)
        val color = runCatching { ColorUtils.parseColor(value) }.getOrDefault(Color.TRANSPARENT)
        return GradientDrawable().apply { setColor(color) }
    }

    private fun imageDrawable(
        scope: ThemeScope,
        value: String,
    ): Drawable? {
        val path = resolveImageFilePath(scope, value)

        // GIF 必须走 AnimatedImageDrawable：下面的 BitmapFactory 只会解出第一帧，
        // 动图背景会变成静态图。仅支持 Android 9+，低版本自动落到静态分支。
        if (value.endsWith(".gif", ignoreCase = true) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            createAnimatedGif(path)?.let { return it }
        }

        val bitmap =
            bitmapCache?.get(path)
                ?: BitmapFactory.decodeFile(path)?.also {
                    bitmapCache?.put(path, it)
                } ?: return null
        if (path.endsWith(".9.png")) {
            val chunk = bitmap.ninePatchChunk
            return if (NinePatch.isNinePatchChunk(chunk)) {
                // for compiled nine patch image
                NinePatchDrawable(Resources.getSystem(), bitmap, chunk, Rect(), null)
            } else {
                // for source nine patch image
                NinePatchBitmapFactory.createNinePatchDrawable(Resources.getSystem(), bitmap)
            }
        }
        return bitmap.toDrawable(Resources.getSystem())
    }

    /**
     * 把 GIF 解码成自动播放的 [AnimatedImageDrawable]；失败返回 null，
     * 由调用方回落到静态解码。
     *
     * 用 [ImageDecoder]（API 28+）而不是 `Drawable.createFromPath`，
     * 唯一原因是前者支持 [ImageDecoder.setTargetSize] —— 动图每帧都要重解码，
     * 像素数直接决定 CPU 与内存带宽开销。这里按
     * [KeyboardBackground.animatedDecodeScale] 把帧尺寸压到预算内，
     * 于是「1920×1080 的大图」也能正常当动图播放，而不是被硬性拒绝。
     */
    private fun createAnimatedGif(path: String): Drawable? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        val file = File(path)
        if (!KeyboardBackground.gifWithinSizeLimit(file)) return null
        return runCatching {
            val source = ImageDecoder.createSource(file)
            val decoded =
                ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                    val width = info.size.width
                    val height = info.size.height
                    val scale = KeyboardBackground.animatedDecodeScale(width, height)
                    if (scale < 1f) {
                        decoder.setTargetSize(
                            (width * scale).roundToInt().coerceAtLeast(1),
                            (height * scale).roundToInt().coerceAtLeast(1),
                        )
                    }
                }
            (decoded as? AnimatedImageDrawable)?.apply {
                repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                start()
            }
        }.getOrNull()
    }

    /**
     * 当前配色下键盘背景图的缩略图；背景是纯色（或读不到图）时返回 null。
     *
     * 只有 [ColorTable.Value.Image] 才解码 —— 纯色背景没有图可采样，
     * 返回 null 让调用方（键面衬底）整层跳过。
     */
    fun keyboardBackgroundThumbnail(): Bitmap? {
        val activeScope = scope ?: return null
        val value = keyboardBackgroundImageValue(activeScope) ?: return null
        val path = resolveImageFilePath(activeScope, value)
        thumbnailCache[path]?.let { return it }
        if (thumbnailCache.size >= MAX_THUMBNAILS) thumbnailCache.clear()
        val bitmap = decodeThumbnail(path) ?: return null
        thumbnailCache[path] = bitmap
        return bitmap
    }

    /**
     * 与 [resolveDrawable] 对 `keyboard_background` 的解析保持一致：返回实际会被当作图片绘制的那条原始值。
     *
     * 主题可以只写 `style: background` 而不建色表条目，此时 [ColorTable.Value.Image] 分支取不到图，
     * 必须回退到 colors 链，否则衬底采样的是另一张图（或干脆采样不到），键面就看不到效果。
     */
    private fun keyboardBackgroundImageValue(activeScope: ThemeScope): String? {
        val entry = ColorKey.from(KEYBOARD_BACKGROUND_DRAWABLE)?.let { activeScope.colorTable?.get(it) }
        when (entry) {
            is ColorTable.Value.Image -> return entry.path
            is ColorTable.Value.Color -> return null
            else -> Unit
        }
        val scheme = activeScope.activeColorScheme ?: return null
        val raw =
            ColorTable.resolveRaw(
                KEYBOARD_BACKGROUND_DRAWABLE,
                scheme.colors,
                activeScope.theme.fallbackColors,
            ) ?: KEYBOARD_BACKGROUND_DRAWABLE
        return raw.takeIf { ColorTable.isImageValue(it) }
    }

    private fun decodeThumbnail(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = AdaptiveContrast.thumbnailSampleSize(width, height)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        // 动图也只能取第一帧 —— 衬底只按亮度采样，不需要逐帧。
        return runCatching { BitmapFactory.decodeFile(path, options) }.getOrNull()
    }

    private fun resolveImageFilePath(
        scope: ThemeScope,
        value: String,
    ): String {
        val default = DataManager.userDataDir.resolve("backgrounds/${backgroundFolder(scope)}/$value")
        if (!default.exists()) {
            val fallback = DataManager.userDataDir.resolve("backgrounds/$value")
            if (fallback.exists()) return fallback.absolutePath
        }
        return default.absolutePath
    }

    @ColorInt
    fun getColor(key: String): Int = resolveColor(requireScope(), key)

    fun getDrawable(key: String): Drawable? = resolveDrawable(requireScope(), key)

    internal fun resolveDecorDrawable(
        scope: ThemeScope,
        colorKey: String,
        borderColorKey: String?,
        borderPx: Int,
        cornerRadius: Float,
        alpha: Int,
    ): Drawable? = when (val drawable = resolveDrawable(scope, colorKey)) {
        is GradientDrawable ->
            drawable.also {
                it.cornerRadius = cornerRadius
                it.alpha = MathUtils.clamp(alpha, 0, 255)
                if (!borderColorKey.isNullOrEmpty()) {
                    try {
                        val borderColor = resolveColor(scope, borderColorKey)
                        it.setStroke(borderPx, borderColor)
                    } catch (_: Exception) {
                    }
                }
            }

        else -> drawable?.also { it.alpha = MathUtils.clamp(alpha, 0, 255) }
    }

    fun getDecorDrawable(
        colorKey: String,
        borderColorKey: String? = null,
        borderPx: Int = 0,
        cornerRadius: Float = 0f,
        alpha: Int = 255,
    ): Drawable? = resolveDecorDrawable(requireScope(), colorKey, borderColorKey, borderPx, cornerRadius, alpha)
}
