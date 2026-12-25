// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.osfans.trime.ime.keyboard

import android.graphics.Point
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.osfans.trime.R
import com.osfans.trime.core.RimeMessage
import com.osfans.trime.core.SchemaItem
import com.osfans.trime.daemon.RimeConnection
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.model.TextKeyboard
import com.osfans.trime.ime.broadcast.EnterKeyDisplayDelegate
import com.osfans.trime.ime.broadcast.InputBroadcastReceiver
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.keyboard.KeyboardPrefs.isLandscapeMode
import com.osfans.trime.ime.page.InputPage
import com.osfans.trime.ime.page.InputRoute
import com.osfans.trime.ime.page.PageRetention
import com.osfans.trime.ime.popup.PopupDelegate
import com.osfans.trime.util.isLandscape
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import org.kodein.di.DI
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.systemservices.windowManager
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import timber.log.Timber

class KeyboardPage(di: DI) :
    InputPage(di),
    InputBroadcastReceiver {
    private val service: TrimeInputMethodService by instance()
    private val theme: Theme by instance()
    private val rime: RimeConnection by instance()
    private val commonKeyboardActionListener: CommonKeyboardActionListener by instance()
    private val popup: PopupDelegate by instance()
    private val enterKeyDisplay: EnterKeyDisplayDelegate by instance()

    private val cursorCapsMode: Int
        get() =
            service.currentInputEditorInfo.run {
                if (inputType != InputType.TYPE_NULL) {
                    service.currentInputConnection?.getCursorCapsMode(inputType) ?: 0
                } else {
                    0
                }
            }

    private val _currentKeyboardHeight =
        MutableSharedFlow<Int>(
            replay = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    val currentKeyboardHeight = _currentKeyboardHeight.asSharedFlow()

    /**
     * Unscaled key area height of the floating keyboard.
     *
     * Right after a mode switch the active keyboard is still the docked one,
     * so fall back to the base keyboard's configured height to keep the height
     * limit in effect until the floating keyboard is built.
     */
    val baseKeyboardHeightPx: Int
        get() {
            activeKeyboard?.takeIf { it.isFloatingLayout }?.unscaledKeyboardHeight?.let { return it }
            val config = theme.presetKeyboards[currentKeyboardBaseId] ?: theme.presetKeyboards["default"]
            val height = config?.keyboardHeight?.takeIf { it > 0 } ?: theme.style.keyboardHeight
            return context.dp(height)
        }

    private lateinit var keyboardView: FrameLayout

    /**
     * Whether the keyboard is laid out for the floating card.
     *
     * Set by the input view before this window is created: the service still
     * points at the previous view while the new one is being constructed.
     */
    var isFloating: Boolean = false

    /** Scale of the floating card's key area, chosen by the user. */
    var floatingScalePercent: Int = 100

    companion object {
        lateinit var currentKeyboard: Keyboard

        /** `import_preset` 的最大展开层数，防止主题写出环导致无限递归 */
        private const val MAX_IMPORT_PRESET_DEPTH = 8

        /** 符号分组翻页动画时长（ms）。 */
        private const val SLIDE_DURATION_MS = 180L

        /**
         * 符号分组的页序（页签顺序）。
         *
         * 2026-10-25 起每组只有一张长面板（原 p1/p2 两页已合并，组内靠上下滑动浏览），
         * 所以这里不再有 *_p2 项；∧/∨ 直接跳到上/下一个分组。
         */
        private val SYMBOLS_PAGE_ORDER =
            listOf(
                "symbols",
                "symbols_cn",
                "symbols_en",
                "symbols_net",
                "symbols_math",
                "symbols_arrow",
                "symbols_num",
            )

        private const val MAX_CACHED_KEYBOARDS = 3
    }

    override val route: InputRoute
        get() = InputRoute.Keyboard

    override val retention: PageRetention
        get() = PageRetention.Retained

    override val observesWhileHidden: Boolean
        get() = true

    private val presetKeyboardIds = theme.presetKeyboards.keys.toList()

    /**
     * 键盘名 → 它声明的 `ascii_keyboard`（未声明为空串）。
     * 中英切换靠这一份声明推导「中文盘 ↔ 英文盘」的配对，见
     * [resolveKeyboardForAsciiMode]。
     */
    private val asciiKeyboardOf = theme.presetKeyboards.mapValues { it.value.asciiKeyboard }

    private var currentKeyboardId = ""

    /**
     * The keyboard requested by the user, before the landscape variant is
     * applied for the current floating mode. It lets a mode change resolve the
     * layout again without losing the original selection.
     */
    private var currentKeyboardBaseId = ""
    private var lastKeyboardId = ""
    private var lastLockKeyboardId = ""
    private var symbolsReturnKeyboardId = ""

    /**
     * Built keyboards are expensive: one [Keyboard] with all its keys plus one [KeyboardView]
     * with a view per key. Keep a few of them so switching between the common layouts stays
     * instant, but never unbounded — a theme can define dozens of keyboards.
     *
     * Access order so the least recently used entry is evicted first; the current keyboard is
     * always the most recently used one and is additionally excluded from eviction.
     */
    private val cachedKeyboards =
        object : LinkedHashMap<String, Pair<Keyboard, KeyboardView>>(4, 0.75f, true) {}

    /** ASCII mode survives eviction, since a rebuilt keyboard would otherwise forget it. */
    private val lastAsciiModes = mutableMapOf<String, Boolean>()

    /**
     * 挂载键盘时由键盘自身 `ascii_mode` 触发的回写值。
     *
     * 那条 `ascii_mode` 通知是换键盘的**结果**，不是用户按中英键的意图；拿它去
     * [switchKeyboardForAsciiMode] 会让「进入符号面板」立刻被面板的 `ascii_keyboard`
     * 弹到英文盘（符键按下去直接变成 English）。所以只吞掉与回写值相同的那一条。
     */
    private var asciiModeWrittenOnAttach: Boolean? = null
    private val activeKeyboard: Keyboard? get() = cachedKeyboards[currentKeyboardId]?.first
    private val currentKeyboardView: KeyboardView? get() = cachedKeyboards[currentKeyboardId]?.second

    /** 本地 HTTP API 用：当前键盘 id 的只读副本（只在主线程写，读取也应在主线程）。 */
    val apiCurrentKeyboardId: String
        get() = currentKeyboardId

    /** 本地 HTTP API 用：进入符号面板前记下的键盘 id 的只读副本。 */
    val apiSymbolsReturnKeyboardId: String
        get() = symbolsReturnKeyboardId

    /** 当前是否停在符号面板的某一页（[SYMBOLS_PAGE_ORDER] 里的一页）。 */
    val isOnSymbolsPage: Boolean
        get() = currentKeyboardId in SYMBOLS_PAGE_ORDER

    private val keyboardActionListener = commonKeyboardActionListener.listener

    private var lastIsPortrait: Boolean? = null
    private var containerWidth: Int = 0
    private var allowedWidth: Int = 0

    /**
     * While the floating card is being resized, its width changes on every
     * touch move. Building keys for each of those widths is expensive, so the
     * width is recorded but the rebuild is left to the caller's final refresh.
     */
    private var layoutRefreshSuspended = false

    private val onKeyboardViewLayoutChangeListener =
        View.OnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val width = right - left
            if (width > 0 && allowedWidth != width) {
                val isPortrait = !context.resources.configuration.isLandscape()
                lastIsPortrait = isPortrait
                containerWidth = width
                allowedWidth = width
                // Cached keyboards were laid out for the old width, and the
                // floating flag applies to every cached layout.
                if (!layoutRefreshSuspended) v.post { refreshKeyboards() }
            }
        }

    override fun contentView(): View {
        keyboardView = context.frameLayout(R.id.keyboard_view)
        keyboardView.addOnLayoutChangeListener(onKeyboardViewLayoutChangeListener)
        val baseId = resolveBaseKeyboard(".default")
        attachKeyboard(resolveKeyboardId(baseId), baseId)
        return keyboardView
    }

    /**
     * 卸载当前键盘。
     *
     * @param recordAsciiMode 是否把「离开这一刻的 ascii_mode」记进旧键盘的
     *   `lastAsciiMode`。**由 `ascii_mode` 变化驱动的换键盘必须传 false**：这次模式
     *   变化不是这个键盘造成的，记下来会污染它的记忆值；它之后在别处被重新挂载
     *   （[refreshKeyboards]、`onStartInput`）时会按这个假记忆把模式写回去。
     */
    private fun detachCurrentView(recordAsciiMode: Boolean = true) {
        currentKeyboardView?.also {
            it.onDetach()
            keyboardView.removeView(it)
        }
        if (recordAsciiMode) {
            activeKeyboard?.lastAsciiMode = rime.run { statusCached }.isAsciiMode
        }
        activeKeyboard?.setShiftHooked(false)
    }

    /** 计算键盘可用宽度：优先使用已测量的容器宽度，否则回退到系统窗口测量。 */
    private fun computeAllowedWidth(): Int {
        val isPortrait = !context.resources.configuration.isLandscape()

        if (containerWidth > 0 && lastIsPortrait == isPortrait) {
            return containerWidth
        }

        val padding = theme.style.run {
            // The floating card uses the portrait layout, so it also uses the
            // portrait side padding.
            if (!isFloating && context.isLandscapeMode()) keyboardPaddingLand else keyboardPadding
        }

        val safeWidth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowMetrics = context.windowManager.maximumWindowMetrics
            val insets = windowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            val displayWidth = context.resources.displayMetrics.widthPixels
            val windowWidth = windowMetrics.bounds.width() - insets.left - insets.right
            if (windowWidth < displayWidth - context.dp(1)) displayWidth else windowWidth
        } else {
            @Suppress("DEPRECATION")
            val size = Point()
            @Suppress("DEPRECATION")
            context.windowManager.defaultDisplay.getSize(size)
            size.x
        }

        val width = safeWidth - 2 * context.dp(padding)
        allowedWidth = width
        return width
    }

    /**
     * 解析键盘名到实际的键盘配置。
     *
     * ★ 绝不能返回 null：调用方会用 `Keyboard(context, theme, width, null)` 构造键盘，
     *   那样没有任何按键、键盘区域整块空白（本 fork 的 `default` 键缺失就是这样翻车的）。
     *   所以这里多了一层「随便挑一个能画的键盘」兜底。
     *
     * [depth] 防止主题把 `import_preset` 写成环（a→b→a）时无限递归爆栈。
     */
    private fun selectKeyboardConfig(
        name: String,
        depth: Int = 0,
    ): TextKeyboard? {
        if (depth > MAX_IMPORT_PRESET_DEPTH) return null
        val config =
            theme.presetKeyboards[name]
                ?: theme.presetKeyboards["default"]
                ?: theme.presetKeyboards.values.firstOrNull { it.keys.isNotEmpty() }
        val importPreset = config?.importPreset
        if (!importPreset.isNullOrEmpty()) {
            return selectKeyboardConfig(importPreset, depth + 1)
        }
        return config
    }

    /**
     * 挂载键盘。
     *
     * @param resetInputState 是否按目标键盘的 `reset_ascii_mode` / 记忆值回写
     *   `ascii_mode`。**由 `ascii_mode` 变化驱动的换键盘必须传 false** —— 模式是那次
     *   切换的「因」，再被键盘的记忆值回写就会把用户刚切到的状态打回去，中英切换键
     *   表现为「按了没反应」。宽度/悬浮模式变化引起的几何重建同样传 false。
     */
    private fun attachKeyboard(
        target: String,
        baseId: String = target,
        resetInputState: Boolean = true,
    ) {
        currentKeyboardId = target
        currentKeyboardBaseId = baseId
        lastKeyboardId = baseId

        val config = selectKeyboardConfig(target)
        val cached = cachedKeyboards[target]
        val keyboard =
            cached?.first
                ?: Keyboard(
                    context,
                    theme,
                    computeAllowedWidth(),
                    config,
                    floating = isFloating,
                    floatingScalePercent = floatingScalePercent,
                )
        val view =
            cached?.second
                ?: KeyboardView(
                    context,
                    theme,
                    keyboard,
                    popup,
                    service,
                    keyboardActionListener,
                    enterKeyDisplay,
                )

        if (cached == null) {
            keyboard.lastAsciiMode = lastAsciiModes[target] ?: keyboard.asciiMode
            cacheKeyboard(target, keyboard to view)
        }

        keyboard.also {
            runBlocking { _currentKeyboardHeight.emit(it.keyboardHeight) }
            if (it.isLock) lastLockKeyboardId = baseId
            dispatchCapsState(it::setShifted)

            // Only a real keyboard switch may reset ASCII mode. Rebuilding the
            // same keyboard for a width or floating-mode change must keep the
            // live mode and composition untouched.
            if (resetInputState) {
                val currentMode = rime.run { statusCached }.isAsciiMode
                val targetMode = if (it.resetAsciiMode) it.asciiMode else it.lastAsciiMode

                if (currentMode != targetMode) {
                    asciiModeWrittenOnAttach = targetMode
                    service.postRimeJob {
                        commitComposition()
                        setRuntimeOption("ascii_mode", targetMode)
                    }
                }
            }

            currentKeyboard = it
        }

        // 只有符号面板才吃整块键盘的左右拖动翻页，主键盘保持逐键手势
        view.symbolsPaging = SYMBOLS_PAGE_ORDER.contains(target)
        // 换分组时回到顶部，否则会继承上一组滚到的位置
        view.resetScroll()
        // 翻页动画会把离场的视图停在屏幕外，视图是缓存复用的，
        // 不归位的话下次挂载回来整块跑到屏幕左边 —— 表现为符号面板一片空白
        view.animate().cancel()
        view.translationX = 0f

        view.let {
            keyboardView.apply {
                (it.parent as? android.view.ViewGroup)?.removeView(it)
                add(it, lParams(matchParent, matchParent))
            }
        }
    }

    /**
     * 选出与当前 Rime 方案匹配的键盘名。
     *
     * ★ 末尾的兜底会返回**主题里真实存在的**键盘名，而不是字面量 `"default"`。
     *   原因：fork 把键盘改名为 my_pinyin / my_english 等，主题里并没有
     *   `default` / `qwerty` 这些通用名。以前这里直接 `else "default"`，
     *   再往下 `selectKeyboardConfig` 查不到就返回 null，调用方用
     *   `Keyboard(context, theme, width, null)` 构造出**零按键**的键盘 ——
     *   表现就是输入法界面整块空白（首次进输入法必现）。
     */
    private fun smartMatchKeyboard(): String {
        // 主题的布局中包含方案id，直接采用
        val currentSchema = rime.run { statusCached }.schemaId
        if (presetKeyboardIds.contains(currentSchema)) {
            return currentSchema
        }
        val alphabet = rime.run { schemaCached }.alphabet
        val layout = layoutNameForAlphabet(alphabet, presetKeyboardIds, currentSchema)
        if (layout.isNotEmpty()) return layout

        // 兜底：挑一个真实存在且真的有按键的键盘，让键盘一定能画出来
        return pickFallbackKeyboard(presetKeyboardIds) { id ->
            theme.presetKeyboards[id]?.keys?.size ?: 0
        } ?: "default"
    }

    /** Keyboards that can be navigated to; landscape variants are not entries of their own. */
    private val baseKeyboardIds: List<String> by lazy {
        val variants = theme.presetKeyboards.values.mapNotNull { it.landscapeKeyboard }.toSet()
        presetKeyboardIds.filterNot { it in variants }.ifEmpty { presetKeyboardIds }
    }

    /** Resolves aliases such as `.next` to a keyboard's logical ID. */
    private fun resolveBaseKeyboard(id: String): String {
        val currentIdx = baseKeyboardIds.indexOf(currentKeyboardBaseId)
        val dot =
            when (id) {
                ".default" -> smartMatchKeyboard()

                ".prior" -> baseKeyboardIds.getOrNull(currentIdx - 1) ?: currentKeyboardBaseId

                ".next" -> baseKeyboardIds.getOrNull(currentIdx + 1) ?: currentKeyboardBaseId

                ".last" -> lastKeyboardId

                ".last_lock" -> lastLockKeyboardId

                ".ascii" -> {
                    var ascii = activeKeyboard?.asciiKeyboard
                    if (ascii.isNullOrEmpty()) {
                        ascii = lastLockKeyboardId
                    }
                    if (presetKeyboardIds.contains(ascii)) ascii else currentKeyboardBaseId
                }

                else -> {
                    id.ifEmpty {
                        if (activeKeyboard?.isLock == true) currentKeyboardBaseId else lastLockKeyboardId
                    }
                }
            }
        return dot.ifEmpty { smartMatchKeyboard() }
    }

    /** Applies the landscape variant only to the docked keyboard. */
    private fun resolveKeyboardId(baseId: String): String {
        var final = baseId
        // 切换到横屏布局；悬浮键盘始终使用竖屏布局。
        if (!isFloating && service.isLandscapeMode()) {
            val landscape =
                theme.presetKeyboards[final]?.landscapeKeyboard ?: ""
            if (landscape.isNotEmpty() && presetKeyboardIds.contains(landscape)) final = landscape
        }
        return final
    }

    /**
     * 符号面板提交实际符号后回到当前输入方案的默认键盘。
     *
     * 只接受非空、非空白且不含字母或数字的文本，避免功能命令、空白和数字
     * 等路径误触发；目标使用 `.default`，由现有键盘解析逻辑选择真实 ID。
     */
    fun returnFromSymbolsAfterCommit(text: String): Boolean {
        if (currentKeyboardId !in SYMBOLS_PAGE_ORDER ||
            text.isEmpty() ||
            text.any { it.isWhitespace() || it.isLetterOrDigit() }
        ) {
            return false
        }
        val target = resolveSymbolsReturnTarget() ?: return false
        if (target == currentKeyboardId) return false
        switchKeyboard(target)
        symbolsReturnKeyboardId = ""
        return true
    }

    /**
     * 解析「从符号面板返回」的目标键盘。
     *
     * 优先用进入符号面板时记下的键盘；没有记录时（进程刚起、第一个挂上的就是
     * 符号面板，从未 attach 过普通键盘）按当前方案推导默认键盘。两条路都必须
     * 排除符号分组本身，否则「返回」只是从一页符号跳到另一页符号。
     */
    private fun resolveSymbolsReturnTarget(): String? {
        symbolsReturnKeyboardId
            .takeIf { it.isNotEmpty() && it !in SYMBOLS_PAGE_ORDER }
            ?.let { return it }
        val matched = smartMatchKeyboard()
        if (matched !in SYMBOLS_PAGE_ORDER) return matched
        return presetKeyboardIds.firstOrNull { id ->
            id !in SYMBOLS_PAGE_ORDER && (theme.presetKeyboards[id]?.keys?.size ?: 0) > 0
        }
    }

    private fun cacheKeyboard(id: String, entry: Pair<Keyboard, KeyboardView>) {
        cachedKeyboards[id] = entry
        while (cachedKeyboards.size > MAX_CACHED_KEYBOARDS) {
            val eldest = cachedKeyboards.entries.firstOrNull { it.key != currentKeyboardId } ?: break
            lastAsciiModes[eldest.key] = eldest.value.first.lastAsciiMode
            cachedKeyboards.remove(eldest.key)
        }
    }

    private fun clearKeyboardCache() {
        cachedKeyboards.forEach { (id, entry) -> lastAsciiModes[id] = entry.first.lastAsciiMode }
        cachedKeyboards.clear()
    }

    /**
     * Drops every built keyboard but the current one, e.g. when the system is short on memory.
     */
    fun trimCache() {
        val current = cachedKeyboards[currentKeyboardId] ?: return
        if (cachedKeyboards.size <= 1) return
        clearKeyboardCache()
        cachedKeyboards[currentKeyboardId] = current
    }

    /**
     * 切换键盘。
     *
     * 从普通键盘进入符号分组时记下来源盘（见 [returnFromSymbolsAfterCommit]）；
     * 符号分组之间的切换走 [switchWithSlide] 的双页滑动，方向按页序表推断
     * （目标在后面 = 从右滑入），其余情况硬切。
     */
    fun switchKeyboard(to: String) {
        val baseId = resolveBaseKeyboard(to)
        val target = resolveKeyboardId(baseId)
        ContextCompat.getMainExecutor(service).execute {
            if (target == currentKeyboardId && baseId == currentKeyboardBaseId) return@execute
            val previousKeyboardId = currentKeyboardId
            if (target in SYMBOLS_PAGE_ORDER &&
                previousKeyboardId.isNotEmpty() &&
                previousKeyboardId !in SYMBOLS_PAGE_ORDER
            ) {
                symbolsReturnKeyboardId = previousKeyboardId
            }
            val fromIdx = SYMBOLS_PAGE_ORDER.indexOf(currentKeyboardId)
            val toIdx = SYMBOLS_PAGE_ORDER.indexOf(target)
            val slideDir = if (fromIdx >= 0 && toIdx > fromIdx) {
                1
            } else if (fromIdx > toIdx && toIdx >= 0) {
                -1
            } else {
                0
            }
            if (slideDir != 0) {
                switchWithSlide(target, baseId, slideDir)
            } else {
                detachCurrentView()
                attachKeyboard(target, baseId)
            }
        }
        Timber.d("Switched to keyboard: $target")
    }

    /**
     * 测试入口：按标签在当前键盘里找键，并复刻 [KeyView] 的点击分派顺序。
     *
     * 与手点等价的两步（见 [KeyView] 的 onPress / processKeyAction）：
     * 1. `key.getCode(KeyBehavior.CLICK)` 交给 `onPress`；
     * 2. `key.getAction(KeyBehavior.CLICK)` 交给 `onAction`；修饰键走键盘级状态机。
     *
     * 必须在主线程调用；键盘未挂载或找不到该标签时返回 false。
     */
    fun pressKeyByLabelForApi(label: String): Boolean {
        val keyboard = activeKeyboard ?: return false
        val key =
            keyboard.keys.firstOrNull { candidate ->
                candidate.getAction(KeyBehavior.CLICK) != null && candidate.getLabel() == label
            } ?: return false
        val action = key.getAction(KeyBehavior.CLICK) ?: return false
        keyboardActionListener.onPress(key.getCode(KeyBehavior.CLICK))
        if (action.isModifierKey) {
            if (action.modifierKeyOnMask == KeyEvent.META_SHIFT_ON) {
                keyboard.cycleShiftState()
            } else {
                keyboard.clickModifierKey(action.isShiftLock, action.modifierKeyOnMask)
            }
            currentKeyboardView?.invalidateAllKeys()
            return true
        }
        keyboardActionListener.onAction(action)
        if (keyboard.refreshModifier()) {
            currentKeyboardView?.invalidateAllKeys()
        }
        return true
    }

    /**
     * 符号面板整键盘左右滑翻页：按 [SYMBOLS_PAGE_ORDER] 循环切到上/下一个分组。
     *
     * @param direction 负值 = 上一组，正值 = 下一组
     * @return 当前不是符号面板时返回 false，交给调用方兜底
     */
    fun swipeSymbolsPage(direction: Int): Boolean {
        val from = SYMBOLS_PAGE_ORDER.indexOf(currentKeyboardId)
        if (from < 0 || direction == 0) return false
        val size = SYMBOLS_PAGE_ORDER.size
        val target = if (direction > 0) (from + 1) % size else (from + size - 1) % size
        switchKeyboard(SYMBOLS_PAGE_ORDER[target])
        return true
    }

    /**
     * 符号分组翻页动画：旧视图保留到动画结束再移除，两页同屏滑动。
     *
     * 位移走 [KeyboardView.applySlide] 逐键做，而不是整块 View 平移 —— 页签栏和
     * 右侧功能列（`slide_fixed`）必须留在原地，否则翻组时它们会跟着甩出去再弹回来。
     */
    private fun switchWithSlide(
        target: String,
        baseId: String,
        slideDir: Int,
    ) {
        val oldView = currentKeyboardView
        if (oldView == null) {
            detachCurrentView()
            attachKeyboard(target, baseId)
            return
        }
        oldView.onDetach()
        activeKeyboard?.lastAsciiMode = rime.run { statusCached }.isAsciiMode
        attachKeyboard(target, baseId)
        val newView = currentKeyboardView
        if (newView == null || newView == oldView) {
            keyboardView.removeView(oldView)
            return
        }
        val w = (keyboardView.width.takeIf { it > 0 } ?: oldView.width.takeIf { it > 0 })?.toFloat() ?: run {
            keyboardView.removeView(oldView)
            return
        }
        // 新页先整体偏到滑入侧，下一帧再动画回原位（同帧设值 + 启动动画起点不可靠）
        newView.applySlide(slideDir * w)
        newView.post { newView.applySlide(0f, SLIDE_DURATION_MS) }
        oldView.applySlide(-slideDir * w, SLIDE_DURATION_MS)
        oldView.postDelayed({
            // 动画期间又切回这个视图时它已被重新挂载，不能再摘掉
            if (oldView !== currentKeyboardView) keyboardView.removeView(oldView)
        }, SLIDE_DURATION_MS)
    }

    /**
     * 由 `ascii_mode` 变化驱动的换键盘（中英切换）。
     *
     * 与 [switchKeyboard] 的两点关键差别：
     *  1. **解析放进同一个主线程任务里**。[switchKeyboard] 的 detach/attach 是投递给
     *     主队列的，`currentKeyboardId` 到那时才更新。若在通知回调里先解析再投递，
     *     连续两次通知（快速连按中英键）会让第二次读到过期的 `currentKeyboardId`，
     *     解析出错切 / 漏切 —— 又变成「按了没反应」。
     *  2. **`resetInputState = false`**：模式是本次切换的「因」，不能再被键盘的记忆值
     *     回写；同时把目标键盘的记忆值对齐到新模式，免得它之后被 [refreshKeyboards]
     *     等路径重新挂载时按旧记忆把模式写回去。
     */
    private fun switchKeyboardForAsciiMode(asciiMode: Boolean) {
        ContextCompat.getMainExecutor(service).execute {
            val target = resolveKeyboardForAsciiMode(asciiMode, currentKeyboardId, asciiKeyboardOf)
            if (target == null || target == currentKeyboardId) return@execute
            detachCurrentView(recordAsciiMode = false)
            attachKeyboard(target, resetInputState = false)
            cachedKeyboards[target]?.first?.lastAsciiMode = asciiMode
            Timber.d("Switched to keyboard for ascii_mode=$asciiMode: $target")
        }
    }

    /**
     * Suspends the rebuild triggered by the keyboard view's width changing.
     *
     * The floating card is resized on every touch move, but rebuilding all key
     * views for every intermediate width is wasteful. The caller must resume
     * the listener and call [refreshKeyboards] once the final width is laid
     * out.
     */
    fun setLayoutRefreshSuspended(suspended: Boolean) {
        layoutRefreshSuspended = suspended
    }

    /**
     * Drops every built keyboard and rebuilds the current one. Needed when the available width
     * changes, because keys are laid out with absolute pixel sizes: keeping the other entries
     * would leave them at the previous width.
     *
     * This is a geometry-only rebuild: it must not run the keyboard-switch ASCII reset.
     */
    fun refreshKeyboards() {
        val target = currentKeyboardId.ifEmpty { return }
        rebuildKeyboard(target, currentKeyboardBaseId.ifEmpty { target })
    }

    /**
     * Rebuilds the current keyboard after the floating mode changed.
     *
     * Scaled or docked keyboards use different dimensions depending on whether
     * they are floating, and the landscape variant must be re-evaluated while
     * keeping the user's original keyboard selection and input state.
     */
    fun refreshKeyboardsForFloatingMode() {
        val baseId = currentKeyboardBaseId.ifEmpty { currentKeyboardId.ifEmpty { return } }
        rebuildKeyboard(resolveKeyboardId(baseId), baseId)
    }

    private fun rebuildKeyboard(target: String, baseId: String) {
        val liveAsciiMode = rime.run { statusCached }.isAsciiMode
        detachCurrentView()
        clearKeyboardCache()
        // A landscape variant may not have been cached under the new target.
        // Carry the live mode over so the rebuilt keyboard starts in sync.
        lastAsciiModes[target] = liveAsciiMode
        attachKeyboard(target, baseId, resetInputState = false)
    }

    /** Repaints the keyboard after a color-scheme switch; keys re-resolve their colors. */
    override fun refreshColors() {
        currentKeyboardView?.invalidateAllKeys()
    }

    override fun onStartInput(info: EditorInfo) {
        // A focus change can reuse the current keyboard (switchKeyboard returns
        // early for an unchanged ID), so detachCurrentView won't clear it here.
        // Drop the arrow-hook flag explicitly, otherwise dispatchCapsState keeps
        // returning early and suppresses auto-capitalization in the new editor.
        activeKeyboard?.setShiftHooked(false)
        val targetKeyboard =
            when (info.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII) {
                EditorInfo.IME_FLAG_FORCE_ASCII -> ".ascii"

                else -> {
                    when (info.inputType and InputType.TYPE_MASK_CLASS) {
                        InputType.TYPE_CLASS_NUMBER,
                        InputType.TYPE_CLASS_PHONE,
                        InputType.TYPE_CLASS_DATETIME,
                        -> "number"

                        InputType.TYPE_CLASS_TEXT -> {
                            when (info.inputType and InputType.TYPE_MASK_VARIATION) {
                                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                                -> ".ascii"

                                else -> ""
                            }
                        }

                        else -> ""
                    }
                }
            }
        switchKeyboard(targetKeyboard)
        if (targetKeyboard == ".ascii" || targetKeyboard == "number") {
            service.postRimeJob { forceAsciiMode() }
        } else {
            val resetMode =
                activeKeyboard
                    ?.takeIf { theme.style.resetAsciiModeOnFocusChange }
                    ?.let { if (it.resetAsciiMode) it.asciiMode else it.lastAsciiMode }
            service.postRimeJob {
                // Leaving an editor that forced ASCII puts its saved mode back;
                // otherwise the theme decides what this editor starts with.
                if (!restoreAsciiMode() && resetMode != null && getRuntimeOption("ascii_mode") != resetMode) {
                    setRuntimeOption("ascii_mode", resetMode)
                }
            }
        }
    }

    private fun dispatchCapsState(setShift: (Boolean, Boolean) -> Unit) {
        // Keep the Shift state that hook_shift_arrow preserved while the
        // arrow-key driven selection update is being applied. The flag is
        // consumed by onSelectionUpdate, so it cannot linger past that update.
        if (activeKeyboard?.isShiftHooked == true) return
        val status = rime.run { statusCached }
        if (theme.style.autoCaps == true && status.isAsciiMode && currentKeyboardView?.isCapsOn == false) {
            setShift(false, cursorCapsMode != 0)
        }
    }

    override fun onKeyAppearanceUpdate(composing: Boolean, menu: Boolean, paging: Boolean) {
        if (!rime.run { statusCached }.isAsciiMode) {
            activeKeyboard?.appearanceStateKeys?.forEach { key ->
                currentKeyboardView?.invalidateKeyByIndex(key.index)
            }
        }
    }

    /**
     * 回车键标签变了必须让键盘重绘：[KeyboardView.labelEnter] 是绘制时读
     * `enterKeyDisplay.keyLabel` 的，没人触发 invalidate 的话，切换 App 后回车键
     * 会残留上一个 App 的动作名。
     */
    override fun onEnterKeyLabelUpdate(label: String) {
        currentKeyboardView?.invalidateAllKeys()
        // 广播可能早于 onCreateView 到达，keyboardView 是 lateinit，必须判空。
        if (::keyboardView.isInitialized) keyboardView.invalidate()
    }

    override fun onSelectionUpdate(
        start: Int,
        end: Int,
    ) {
        val keyboard = activeKeyboard
        if (keyboard?.isShiftHooked == true) {
            // The hook exists only for the selection update caused by a
            // Shift+arrow key. Consume it here so later, unrelated cursor
            // moves still get normal auto-capitalization handling.
            keyboard.setShiftHooked(false)
            return
        }
        dispatchCapsState { on, shifted ->
            activeKeyboard?.setShifted(on, shifted)?.let { if (it) currentKeyboardView?.invalidateAllKeys() }
        }
    }

    override fun onRimeSchemaUpdated(schema: SchemaItem) {
        switchKeyboard(".default")
    }

    override fun onRimeOptionUpdated(value: RimeMessage.OptionMessage.Data) {
        val option = value.option
        when {
            // 中英切换：Rime 的 ascii_mode 变了，键盘要跟着换。
            // 主题用 `my_pinyin.ascii_keyboard: my_english` 声明配对，两个方向都
            // 由这份声明推导（见 resolveKeyboardForAsciiMode），代码里不写死键盘名。
            // 这条 OptionMessage 是唯一可靠的同步点 —— 用户按中英键时 Rime 必发它。
            option == "ascii_mode" ->
                if (asciiModeWrittenOnAttach == value.value) {
                    asciiModeWrittenOnAttach = null
                } else {
                    switchKeyboardForAsciiMode(value.value)
                }

            option.startsWith("_keyboard_") -> {
                val target = option.removePrefix("_keyboard_")
                if (target.isNotEmpty()) {
                    switchKeyboard(target)
                }
            }

            option.startsWith("_key_") -> {
                val what = option.removePrefix("_key_")
                if (what.isNotEmpty() && value.value) {
                    commonKeyboardActionListener
                        .listener
                        .onAction(theme.resolveAction(what))
                }
            }

            option == "ascii_mode" && !value.value -> {
                // 回到中文时，释放 Shift 锁定
                activeKeyboard?.resetShift()
            }
        }
        currentKeyboardView?.invalidateAllKeys()
    }

    override fun onHidden() {
        currentKeyboardView?.onDetach()
    }
}
