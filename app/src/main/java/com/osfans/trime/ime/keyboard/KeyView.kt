/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.KeyEvent
import com.mikepenz.iconics.IconicsDrawable
import com.mikepenz.iconics.utils.sizeDp
import com.osfans.trime.data.theme.AdaptiveContrast
import com.osfans.trime.data.theme.ColorManager
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.feedback.InputFeedbackManager
import com.osfans.trime.ime.popup.PopupAction
import com.osfans.trime.ime.popup.PopupDelegate
import com.osfans.trime.util.isAsciiPrintable
import com.osfans.trime.util.sp
import splitties.bitflags.hasFlag
import splitties.dimensions.dp
import timber.log.Timber

@SuppressLint("ClickableViewAccessibility", "ViewConstructor")
class KeyView(
    context: Context,
    private val theme: Theme,
    private val key: Key,
    private val keyboard: Keyboard,
    private val keyboardView: KeyViewHost,
    private val keyboardActionListener: KeyboardActionListener,
) : GestureFrame(context) {

    private val service: TrimeInputMethodService
        get() = keyboardView.service

    private val popup: PopupDelegate
        get() = keyboardView.popup

    /** 触控板淡出与衬底采样只在主键盘视图上有，LiquidLayout 等其它宿主上为 null。 */
    private val hostKeyboardView: KeyboardView?
        get() = keyboardView as? KeyboardView

    private val deletedTextBuffer = ArrayDeque<String>()

    private val trackpadStepper by lazy {
        TrackpadStepper(stepPx = 10f * resources.displayMetrics.density, maxStepsPerEvent = 20)
    }

    // The Android view id is only a view identifier; popup/combo bookkeeping
    // needs the key's index within its keyboard, which is tracked separately.
    private val keyIndex: Int get() = key.index

    private var keyPressed = false
    override fun isPressed(): Boolean = keyPressed

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val symbolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val shiftPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shiftPath = Path()

    private var cachedIcon: IconicsDrawable? = null
    private var cachedIconName: String? = null

    private val cachedLocation = intArrayOf(0, 0)
    private val cachedBounds = Rect()
    private var boundsValid = false

    private val labelFontMetrics = Paint.FontMetrics()
    private var labelMetricsSize = Float.NaN
    private val symbolFontMetrics = Paint.FontMetrics()
    private var symbolMetricsSize = Float.NaN
    private var cachedSymbolText: String? = null
    private var cachedSymbolLines: List<String> = emptyList()
    private var iconColorFilter: PorterDuffColorFilter? = null
    private var iconColorFilterColor = 0

    /**
     * 键面衬底：垫在键面底下的一层半透明黑/白，让字在花背景上也能读。
     * 只画在下面，不动 [Key] 的任何颜色与按下态。
     */
    private val contrastSupport = GradientDrawable()
    private var contrastSupportColor = 0
    private var contrastSupportValid = false
    private var contrastSupportGeneration = -1L
    private var contrastSupportViewW = 0
    private var contrastSupportViewH = 0
    private var contrastSupportTextArgb = 0
    private var contrastSupportKeyBackArgb = 0

    fun updateBounds() {
        val (x, y) = cachedLocation.also { getLocationInWindow(it) }
        cachedBounds.set(x + key.extraWidthLeft, y, x + width - key.extraWidthRight, y + height)
        boundsValid = true
    }

    /**
     * 本次按压是否已被「按住说话」类按键接管。
     * 为真时松手只负责收尾，不再派发 click —— 否则松手会再启动一次识别。
     */
    private var holdActionConsumed = false

    init {
        setWillNotDraw(false)
        isRepeatable = key.click?.isRepeatable ?: false
        isSlideCursor = key.click?.isSlideCursor ?: false
        isSlideDelete = key.click?.isSlideDelete ?: false
        isHoldVoice = key.click?.command == MODE_VOICE_COMMAND
        hasLongPress = key.hasAction(KeyBehavior.LONG_CLICK)
        hasDouble = key.hasAction(KeyBehavior.DOUBLE_CLICK)
        hasLazyDouble = key.hasAction(KeyBehavior.LAZY_DOUBLE_CLICK)
        hasPopup = key.popup.isNotEmpty()

        onPress = {
            if (keyboard.firstPressedKeyIndex == -1) keyboard.firstPressedKeyIndex = keyIndex
            setPressedState(true)
            key.getCode(KeyBehavior.CLICK).let { keyboardActionListener.onPress(it) }
            holdActionConsumed =
                key.getAction(KeyBehavior.CLICK)
                    ?.let { keyboardActionListener.onActionPressStart(it) } == true
            // 拖动光标的键（空格）不弹键顶字符预览：长按后由 iOS 式光标编辑条接管
            if (!isSlideCursor) showPopupPreview()
        }

        onRelease = { behavior, isFromLongPress ->
            Timber.d("KeyView release: label=${key.getLabel()}, behavior=$behavior, fromLongPress=$isFromLongPress")
            if (holdActionConsumed) {
                // 按住说话类按键：松手只收尾，不再派发 click
                holdActionConsumed = false
                key.getAction(KeyBehavior.CLICK)?.let { keyboardActionListener.onActionRelease(it) }
                setPressedState(false)
                dismissPopupPreview()
            } else if (isFromLongPress) {
                if (hasPopup) {
                    val triggerAction = PopupAction.TriggerAction(keyIndex)
                    popup.listener.onPopupAction(triggerAction)
                    triggerAction.outAction?.let { action ->
                        keyboardActionListener.onAction(theme.resolveAction(action), keyboard)
                        dismissPopupPreview()
                    }
                    setPressedState(false)
                } else if (isRepeatable) {
                    key.getAction(KeyBehavior.CLICK)?.let { processKeyAction(it, KeyBehavior.CLICK) }
                }
            } else {
                when (behavior) {
                    KeyBehavior.CLICK -> {
                        val pressedIdx = keyboard.firstPressedKeyIndex
                        val actionBehavior = if (pressedIdx != -1 && pressedIdx != keyIndex) KeyBehavior.COMBO else behavior
                        key.getAction(actionBehavior)?.let { processKeyAction(it, actionBehavior) }
                    }

                    KeyBehavior.SWIPE_LEFT, KeyBehavior.SWIPE_RIGHT -> {
                        // 键上没有左右滑动绑定时，交给键盘级翻页（符号面板左右滑换页）
                        if (key.hasAction(behavior)) {
                            key.getAction(behavior)?.let { processKeyAction(it, behavior) }
                        } else {
                            val direction = if (behavior == KeyBehavior.SWIPE_LEFT) 1 else -1
                            keyboardActionListener.onKeyboardPaging(direction)
                        }
                    }

                    // 上下滑不再兜底翻分组：符号面板改成整块纵向滚动（KeyboardView 负责），
                    // 没被容器拦下的竖向手势直接忽略，避免「想滚一点却整组跳走」。
                    KeyBehavior.SWIPE_UP, KeyBehavior.SWIPE_DOWN ->
                        key.getAction(behavior)?.let { action ->
                            // 快捷符号（B 键上滑 ':' 这类 ASCII 标点）应用层直接上屏，
                            // 不进 Rime 标点队列 —— 否则在预测条/组词等瞬态下会滞留成
                            // 候选栏末尾的半角符号，等二次确认才上屏（见 commitQuickSymbol）。
                            quickSymbolText(action)?.let { service.commitQuickSymbol(it) }
                                ?: processKeyAction(action, behavior)
                        }

                    KeyBehavior.DOUBLE_CLICK, KeyBehavior.LAZY_DOUBLE_CLICK ->
                        key.getAction(behavior)?.let { processKeyAction(it, behavior) }

                    else -> {}
                }

                setPressedState(false)
                dismissPopupPreview()
            }
            if (keyboard.firstPressedKeyIndex == keyIndex) keyboard.firstPressedKeyIndex = -1
        }

        onSwipe = { direction ->
            setPressedState(true)
            showPopupPreview(direction)
        }

        onSlideCursorArmed = { x, y ->
            keyboardActionListener.onTrackpadGestureStarted()
            trackpadStepper.reset(x, y)
            setPressedState(false)
            dismissPopupPreview()
            hostKeyboardView?.setTrackpadMode(true)
        }

        onTrackpadMove = { x, y ->
            val steps = trackpadStepper.move(x, y)
            if (steps.dx != 0 || steps.dy != 0) moveTrackpadCursor(steps)
        }

        onTrackpadEnd = {
            hostKeyboardView?.setTrackpadMode(false)
            setPressedState(false)
            if (keyboard.firstPressedKeyIndex == keyIndex) keyboard.firstPressedKeyIndex = -1
        }

        onHoldVoiceStart = {
            keyboardActionListener.onVoiceHoldStart()
        }

        onHoldVoiceEnd = {
            keyboardActionListener.onVoiceHoldEnd()
            setPressedState(false)
            dismissPopupPreview()
            if (keyboard.firstPressedKeyIndex == keyIndex) keyboard.firstPressedKeyIndex = -1
        }

        onSlide = { delta, _, _ ->
            if (isSlideDelete) {
                val ic = service.currentInputConnection
                when {
                    delta < 0 -> {
                        val beforeText = ic.getTextBeforeCursor(1, 0) ?: ""
                        if (beforeText.isNotEmpty()) {
                            deletedTextBuffer.addFirst(beforeText.toString())
                            ic.deleteSurroundingText(1, 0)
                        }
                    }

                    delta > 0 -> {
                        if (deletedTextBuffer.isNotEmpty()) {
                            ic.commitText(deletedTextBuffer.removeFirst(), 1)
                        }
                    }
                }
            }
        }

        onLongClick = {
            if (key.popup.isNotEmpty()) {
                dismissPopupPreview()
                showPopupKeyboard()
            } else if (hasLongPress) {
                key.getAction(KeyBehavior.LONG_CLICK)?.let {
                    processKeyAction(it, KeyBehavior.LONG_CLICK)
                    setPressedState(false)
                    dismissPopupPreview()
                }
            }
        }

        onMove = { x, y, isLongPress ->
            if (isLongPress && hasPopup) {
                popup.listener.onPopupAction(PopupAction.ChangeFocusAction(keyIndex, x, y))
            }
        }

        onCancel = {
            if (holdActionConsumed) {
                // 手势取消（滑走/控件被移除）同样要收尾，否则识别器会一直收音
                holdActionConsumed = false
                key.getAction(KeyBehavior.CLICK)?.let { keyboardActionListener.onActionRelease(it) }
            }
            deletedTextBuffer.clear()
            setPressedState(false)
            dismissPopupPreview()
            hostKeyboardView?.setTrackpadMode(false)
            if (keyboard.firstPressedKeyIndex == keyIndex) keyboard.firstPressedKeyIndex = -1
        }
    }

    /** 触控板二维移动：直接发给目标 InputConnection，不绕 Rime 按键队列，并给一次轻震动。 */
    private fun moveTrackpadCursor(steps: TrackpadSteps) {
        val horizontalKey = if (steps.dx < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        val verticalKey = if (steps.dy < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
        repeat(kotlin.math.abs(steps.dx)) { service.sendDownUpKeyEvent(horizontalKey) }
        repeat(kotlin.math.abs(steps.dy)) { service.sendDownUpKeyEvent(verticalKey) }
        InputFeedbackManager.keyPressVibrate(this)
    }

    fun setPressedState(pressed: Boolean) {
        if (keyPressed != pressed) {
            keyPressed = pressed
            if (pressed) {
                key.onPressed()
            } else {
                key.onReleased()
            }
            invalidate()
        }
    }

    /**
     * 快捷符号判定：动作是「无命令/无文本的单个 ASCII 标点键码」时返回该字符
     * （如 B 键上滑的 ':' → 10005）。字母数字不算——QWERTY 上滑的数字在组词中
     * 要保留 Rime 按位选候选的语义；全角符号（swipe_down '：'）走 text 路径，
     * 上游已直接上屏，也不算。
     */
    private fun quickSymbolText(action: KeyAction): String? {
        if (action.isModifierKey || action.command.isNotEmpty() || action.select.isNotEmpty() ||
            action.toggle.isNotEmpty() || action.commit.isNotEmpty() || action.text.isNotEmpty()
        ) {
            return null
        }
        val label = KeyCode.getDisplayLabel(action.code, action.modifier)
        if (label.length != 1) return null
        val ch = label[0]
        if (!ch.isAsciiPrintable() || ch.isLetterOrDigit()) return null
        return label
    }

    private fun processKeyAction(action: KeyAction, behavior: KeyBehavior) {
        if (action.isModifierKey) {
            keyboard.setShiftHooked(false)
            if (action.modifierKeyOnMask == KeyEvent.META_SHIFT_ON) {
                // Shift 走三态循环：默认 → 单次大写 → 大写锁定 → 默认
                keyboard.cycleShiftState()
            } else {
                keyboard.clickModifierKey(
                    action.isShiftLock xor (behavior == KeyBehavior.LONG_CLICK),
                    action.modifierKeyOnMask,
                )
            }
            keyboardView.invalidateAllKeys()
            return
        }

        keyboardActionListener.onAction(action, keyboard)

        val hookArrow = if (keyboardView.hookShiftArrow) {
            when (action.code) {
                in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END -> true
                else -> false
            }
        } else {
            false
        }

        if (hookArrow) {
            // Keep Shift across the selection update caused by the arrow key.
            keyboard.setShiftHooked(keyboard.isShifted)
        } else {
            keyboard.setShiftHooked(false)
            if (keyboard.refreshModifier()) {
                keyboardView.invalidateAllKeys()
            }
        }
    }

    private fun showPopupKeyboard() {
        val popupKeys = key.popup
        if (popupKeys.isEmpty()) return

        popup.listener.onPopupAction(
            PopupAction.ShowKeyboardAction(keyIndex, popupKeys, popupBounds()),
        )
    }

    private fun showPopupPreview(behavior: KeyBehavior = KeyBehavior.CLICK) {
        if (!keyboardView.popupOnKeyPress) return
        key.getPreviewText(behavior).takeIf { it.isNotEmpty() }?.let { previewText ->
            val context = if (previewText.isIconFont) {
                previewText
            } else {
                String(Character.toChars(previewText.codePointAt(0)))
            }
            popup.listener.onPopupAction(PopupAction.PreviewAction(keyIndex, context, popupBounds()))
        }
    }

    /**
     * Refreshes the bounds instead of reusing the last popup position: moving
     * the floating card translates an ancestor without laying the keys out
     * again.
     */
    private fun popupBounds(): Rect {
        updateBounds()
        return cachedBounds
    }

    private fun dismissPopupPreview() {
        popup.listener.onPopupAction(
            PopupAction.DismissAction(keyIndex),
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalWidth = key.width + key.extraWidthLeft + key.extraWidthRight
        val desiredWidth = totalWidth + paddingLeft + paddingRight
        val desiredHeight = key.height + paddingTop + paddingBottom

        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        boundsValid = false
        contrastSupportValid = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        drawBackground(canvas, key)

        if (key.isShift) {
            // Shift 键自带三态字形（空心/实心/实心+下横线），主题里的静态 label 与角标不再绘制
            drawShiftGlyph(canvas)
        } else {
            val label = key.getLabel().let {
                if (it == "enter_labels") keyboardView.labelEnter else it
            }

            if (label.isNotEmpty()) {
                drawLabel(canvas, label)
            }

            val symbol = key.symbolLabel
            if (symbol.isNotEmpty()) {
                drawSymbol(canvas, symbol)
            }
        }

        val hint = key.hint
        if (hint.isNotEmpty()) {
            drawSymbol(canvas, hint, isTop = false)
        }
    }

    /**
     * 画衬底：取这个键脚下那块背景的亮度，决定垫黑还是垫白，
     * 画成与键面同圆角、同 bounds 的一层。
     *
     * 子键靠 translationX/translationY 摆位，getLeft()/getTop() 不跟着走，
     * 所以矩形要从 getX()/getY() 起算，否则取到的是同一行第一个键的位置。
     */
    private fun drawContrastSupport(canvas: Canvas) {
        val color = contrastSupportColor()
        if (color ushr 24 == 0) return
        contrastSupport.cornerRadius = if (key.roundCorner > 0f) dp(key.roundCorner) else 0f
        contrastSupport.setColor(color)
        contrastSupport.setBounds(
            paddingLeft,
            paddingTop,
            width - paddingRight,
            height - paddingBottom,
        )
        contrastSupport.draw(canvas)
    }

    /**
     * 衬底颜色的缓存：只在几何、配色、键的文字色/底色变化时重算。
     * 每帧重算要走一遍缩略图采样，几十个键扛不住。
     */
    private fun contrastSupportColor(): Int {
        val textArgb = key.getTextColor()
        val keyBackArgb = keyBackgroundArgb()
        val generation = ColorManager.colorGeneration
        val host = hostKeyboardView ?: return 0
        val viewW = host.width
        val viewH = host.height
        val stale = !contrastSupportValid ||
            contrastSupportGeneration != generation ||
            contrastSupportViewW != viewW ||
            contrastSupportViewH != viewH ||
            contrastSupportTextArgb != textArgb ||
            contrastSupportKeyBackArgb != keyBackArgb
        if (stale) {
            contrastSupportColor = computeContrastSupport(textArgb, keyBackArgb, viewW, viewH)
            contrastSupportValid = true
            contrastSupportGeneration = generation
            contrastSupportViewW = viewW
            contrastSupportViewH = viewH
            contrastSupportTextArgb = textArgb
            contrastSupportKeyBackArgb = keyBackArgb
        }
        return contrastSupportColor
    }

    private fun computeContrastSupport(
        textArgb: Int,
        keyBackArgb: Int,
        viewW: Int,
        viewH: Int,
    ): Int {
        val strength = hostKeyboardView?.adaptiveKeyContrast ?: 0f
        if (strength <= 0f) return 0
        return runCatching {
            // 背景是纯色时没有图可采样，整层跳过
            val thumb = hostKeyboardView?.contrastThumbnail() ?: return 0
            val left = x + paddingLeft
            val top = y + paddingTop
            val right = x + width - paddingRight
            val bottom = y + height - paddingBottom
            val localLum = AdaptiveContrast.sampleLuminance(thumb, viewW, viewH, left, top, right, bottom)
            AdaptiveContrast.supportArgb(localLum, keyBackArgb, textArgb, strength)
        }.getOrDefault(0)
    }

    /**
     * 键底色的 ARGB；键面是图片或不是 [GradientDrawable] 时返回 0（全透明），
     * 这种情况衬底完全按背景亮度算。
     */
    private fun keyBackgroundArgb(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return 0
        val bg = key.getBackgroundDrawable() as? GradientDrawable ?: return 0
        return bg.color?.defaultColor ?: 0
    }

    private fun drawBackground(canvas: Canvas, k: Key) {
        drawContrastSupport(canvas)

        val bg = k.getBackgroundDrawable() ?: return

        if (bg is GradientDrawable) {
            k.roundCorner.takeIf { it > 0f }?.let { bg.cornerRadius = dp(it) }
            k.keyBorder.takeIf { it > 0 }?.let { bg.setStroke(dp(it), k.getBorderColor()) }
        }

        bg.setBounds(
            paddingLeft,
            paddingTop,
            width - paddingRight,
            height - paddingBottom,
        )
        bg.draw(canvas)
    }

    /**
     * Shift 键的三态字形（对照搜狗）：
     *  - 默认：空心描边箭头
     *  - 单次大写：实心箭头
     *  - 大写锁定：实心箭头 + 箭头下方一条短横线
     *
     * 状态来源与 [Keyboard.isShifted] 一致，无需额外字段：
     * [Keyboard.mShiftKey] 的 isOn 即锁定态，修饰位 META_SHIFT_ON 即单次态。
     */
    private fun drawShiftGlyph(canvas: Canvas) {
        val capsLock = keyboard.mShiftKey?.isOn == true
        val oneShot = !capsLock && keyboard.modifier.hasFlag(KeyEvent.META_SHIFT_ON)

        val color = key.getTextColor()
        val glyphHeight = (height - paddingTop - paddingBottom) * SHIFT_GLYPH_HEIGHT_RATIO
        val glyphWidth = glyphHeight * SHIFT_GLYPH_ASPECT
        val centerX = (width - paddingLeft - paddingRight) / 2f + paddingLeft
        // 锁定态要为下方横线让出位置，整体略微上移
        val centerY = (height - paddingTop - paddingBottom) / 2f + paddingTop -
            if (capsLock) sp(SHIFT_LOCK_LINE_GAP) / 2f else 0f

        shiftPath.reset()
        // 箭头：顶部尖端 → 两侧翼 → 两侧竖边 → 底部
        val tipY = centerY - glyphHeight / 2f
        val shoulderY = centerY - glyphHeight / 2f + glyphHeight * SHIFT_HEAD_RATIO
        val stemHalf = glyphWidth * SHIFT_STEM_HALF_RATIO
        val bottomY = centerY + glyphHeight / 2f
        shiftPath.moveTo(centerX, tipY)
        shiftPath.lineTo(centerX + glyphWidth / 2f, shoulderY)
        shiftPath.lineTo(centerX + stemHalf, shoulderY)
        shiftPath.lineTo(centerX + stemHalf, bottomY)
        shiftPath.lineTo(centerX - stemHalf, bottomY)
        shiftPath.lineTo(centerX - stemHalf, shoulderY)
        shiftPath.lineTo(centerX - glyphWidth / 2f, shoulderY)
        shiftPath.close()

        shiftPaint.apply {
            this.color = color
            style = if (capsLock || oneShot) Paint.Style.FILL else Paint.Style.STROKE
            strokeWidth = sp(SHIFT_STROKE_WIDTH)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            isAntiAlias = true
        }
        canvas.drawPath(shiftPath, shiftPaint)

        if (capsLock) {
            val lineHalf = glyphWidth * SHIFT_LOCK_LINE_HALF_RATIO
            val lineWidth = sp(SHIFT_LOCK_LINE_WIDTH)
            // 线的中心要抬到「箭头底 + 线宽一半 + 间隙」，否则 Paint 的 stroke 会吃掉一半间隙
            val lineY = bottomY + lineWidth / 2f + sp(SHIFT_LOCK_LINE_GAP)
            canvas.drawLine(
                centerX - lineHalf,
                lineY,
                centerX + lineHalf,
                lineY,
                shiftPaint.apply {
                    style = Paint.Style.STROKE
                    strokeWidth = lineWidth
                },
            )
        }
    }

    private fun drawLabel(canvas: Canvas, label: String) {
        val textColor = key.getTextColor()
        val textSize = sp(key.keyTextSize.takeIf { it > 0 } ?: if (label.length > 1 && !label.isIconFont) keyboardView.keyLongTextSize else keyboardView.keyTextSize)

        if (label.isIconFont) {
            drawIcon(canvas, label, textSize.toInt(), textColor, key.keyTextOffsetX, key.keyTextOffsetY)
        } else {
            textPaint.apply {
                color = textColor
                this.textSize = textSize
                typeface = theme.fonts.key
                clearShadowLayer()
            }

            val centerX = (width - paddingLeft - paddingRight) / 2f + paddingLeft
            val centerY = (height - paddingTop - paddingBottom) / 2f + paddingTop
            if (labelMetricsSize != textSize) {
                textPaint.getFontMetrics(labelFontMetrics)
                labelMetricsSize = textSize
            }
            val adjustmentY = -(labelFontMetrics.ascent + labelFontMetrics.descent) / 2f

            canvas.drawText(label, centerX + sp(key.keyTextOffsetX), centerY + adjustmentY + sp(key.keyTextOffsetY), textPaint)
        }
    }

    private fun drawIcon(
        canvas: Canvas,
        iconName: String,
        size: Int,
        color: Int,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        isTop: Boolean? = null,
    ) {
        val halfSize = size / 2

        val icon = if (cachedIconName == iconName) {
            cachedIcon!!
        } else {
            IconicsDrawable(context, iconName.toIconName()).apply {
                sizeDp = size
            }.also {
                cachedIcon = it
                cachedIconName = iconName
            }
        }

        if (iconColorFilterColor != color || iconColorFilter == null) {
            iconColorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            iconColorFilterColor = color
        }
        icon.colorFilter = iconColorFilter

        val centerX = (width - paddingLeft - paddingRight) / 2f + paddingLeft + sp(offsetX)

        val centerY = when (isTop) {
            true -> paddingTop + halfSize + sp(offsetY)
            false -> height - paddingBottom - size + sp(offsetY)
            null -> (height - paddingTop - paddingBottom) / 2f + paddingTop + sp(offsetY)
        }

        icon.setBounds(
            (centerX - halfSize).toInt(),
            (centerY - halfSize).toInt(),
            (centerX + halfSize).toInt(),
            (centerY + halfSize).toInt(),
        )
        icon.draw(canvas)
    }

    private fun drawSymbol(canvas: Canvas, text: String, isTop: Boolean = true) {
        if (isTop && keyboardView.hideKeySymbol) return
        if (!isTop && keyboardView.hideKeyHint) return

        val textColor = key.getSymbolColor()
        val textSize = sp(key.symbolTextSize.takeIf { it > 0f } ?: keyboardView.symbolTextSize)
        val offsetX = if (isTop) key.keySymbolOffsetX else key.keyHintOffsetX
        val offsetY = if (isTop) key.keySymbolOffsetY else key.keyHintOffsetY

        if (text.isIconFont) {
            drawIcon(canvas, text, textSize.toInt(), textColor, offsetX, offsetY, isTop)
        } else {
            symbolPaint.apply {
                color = textColor
                this.textSize = textSize
                typeface = theme.fonts.symbol
            }

            if (cachedSymbolText != text) {
                cachedSymbolLines = text.split("\n")
                cachedSymbolText = text
            }
            val lines = cachedSymbolLines
            if (symbolMetricsSize != textSize) {
                symbolPaint.getFontMetrics(symbolFontMetrics)
                symbolMetricsSize = textSize
            }
            val fontMetrics = symbolFontMetrics
            val lineHeight = fontMetrics.descent - fontMetrics.ascent
            val totalHeight = lineHeight * lines.size

            val centerX = (width - paddingLeft - paddingRight) / 2f + paddingLeft + sp(offsetX)
            val startY = if (isTop) {
                paddingTop - fontMetrics.top + sp(offsetY) - (totalHeight - lineHeight) / 2
            } else {
                height - paddingBottom - fontMetrics.bottom + sp(offsetY) - (totalHeight - lineHeight) / 2
            }

            for (i in lines.indices) {
                val lineY = startY + lineHeight * i
                canvas.drawText(lines[i], centerX, lineY, symbolPaint)
            }
        }
    }

    private companion object {
        /** Shift 字形高度占键高的比例 */
        const val SHIFT_GLYPH_HEIGHT_RATIO = 0.34f

        /** 箭头宽度 / 高度（对齐参考图 1.08） */
        const val SHIFT_GLYPH_ASPECT = 1.08f

        /** 箭头肩线位置（自箭头顶部起，占箭头高度的比例，参考图约 0.6） */
        const val SHIFT_HEAD_RATIO = 0.6f

        /** 箭杆半宽 / 箭头宽度（参考图箭杆宽 = 箭头宽的一半） */
        const val SHIFT_STEM_HALF_RATIO = 0.25f

        /** 空心态描边宽度（dp） */
        const val SHIFT_STROKE_WIDTH = 3.0f

        /** 锁定横线与箭头底部的间距（dp） */
        const val SHIFT_LOCK_LINE_GAP = 1.5f

        /** 锁定横线粗细（dp），比空心态描边细一档，避免压过箭头 */
        const val SHIFT_LOCK_LINE_WIDTH = 2.0f

        /** 锁定横线半宽 / 箭头宽度（扣掉圆头线帽后与箭杆等宽） */
        const val SHIFT_LOCK_LINE_HALF_RATIO = 0.22f
    }
}
