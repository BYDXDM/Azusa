/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.ime.feedback.InputFeedbackManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor

open class GestureFrame(context: Context) : FrameLayout(context) {

    private var touchId = 0
    private var startX = 0f
    private var startY = 0f
    private var currentTouchX = 0f
    private var currentTouchY = 0f
    private var lastX = 0f
    private var startTime = 0L

    private var isLongPressed = false
    private var slideActivated = false
    private var swipeTriggered = false

    /**
     * 长按已进入「拖动模式」（仅 [isSlideCursor] 的键，如空格）。
     *
     * 不能复用 [isLongPressed]：那个一置真，ACTION_MOVE 里的滑动分支就被
     * `!isLongPressed` 挡死，光标永远拖不动；而且 `repeatable: true` 的空格
     * 还会在长按期间一直重复上屏空格。所以拖动类按键长按后改置这个标志。
     */
    private var slideArmed = false
    private var holdVoiceActive = false
    private val holdVoiceGesture = HoldVoiceGesture()

    private var longPressJob: Job? = null
    private var repeatJob: Job? = null
    private var doubleTapJob: Job? = null

    private var lastTapTime = 0L
    private var lastSwipeBehavior: KeyBehavior = KeyBehavior.CLICK

    private val lifecycleScope by lazy {
        findViewTreeLifecycleOwner()?.lifecycleScope!!
    }

    var onClick: (() -> Unit)? = null
    var onDoubleClick: (() -> Unit)? = null
    var onLazyDoubleClick: (() -> Unit)? = null
    var onLongClick: (() -> Unit)? = null

    var onSwipeLeft: (() -> Unit)? = null
    var onSwipeRight: (() -> Unit)? = null
    var onSwipeUp: (() -> Unit)? = null
    var onSwipeDown: (() -> Unit)? = null

    var onSlide: ((delta: Int, x: Float, y: Float) -> Unit)? = null

    /** 长按进入触控板模式时触发（仅 [isSlideCursor] 的键，如空格），参数为当前手指位置。 */
    var onSlideCursorArmed: ((x: Float, y: Float) -> Unit)? = null
    var onTrackpadMove: ((x: Float, y: Float) -> Unit)? = null
    var onTrackpadEnd: (() -> Unit)? = null
    var onHoldVoiceStart: (() -> Unit)? = null
    var onHoldVoiceEnd: (() -> Unit)? = null

    var onPress: (() -> Unit)? = null
    var onRelease: ((behavior: KeyBehavior, longPress: Boolean) -> Unit)? = null
    var onCancel: (() -> Unit)? = null
    var onMove: ((x: Float, y: Float, longPress: Boolean) -> Unit)? = null
    var onSwipe: ((behavior: KeyBehavior) -> Unit)? = null

    var isRepeatable = false
    var isSlideCursor = false
    var isSlideDelete = false
    var isHoldVoice = false

    var hasLongPress = false
    var hasDouble = false
    var hasLazyDouble = false
    var hasPopup = false

    init {
        // disable system sound effect and haptic feedback
        isSoundEffectsEnabled = false
        isHapticFeedbackEnabled = false
        // avoid gaining focus unexpectedly
        isFocusable = false
        isFocusableInTouchMode = false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!isEnabled) return false
                touchId = (touchId + 1) and 0xFFFF
                val currentTouchId = touchId
                startX = x
                startY = y
                currentTouchX = x
                currentTouchY = y
                lastX = startX
                startTime = SystemClock.elapsedRealtime()

                isLongPressed = false
                slideActivated = false
                slideArmed = false
                holdVoiceActive = false
                holdVoiceGesture.onDown()
                swipeTriggered = false
                lastSwipeBehavior = KeyBehavior.CLICK

                drawableHotspotChanged(x, y)
                isPressed = true
                if (vibrateOnKeyPress) InputFeedbackManager.keyPressVibrate(this)
                onPress?.invoke()

                if (hasLongPress || isRepeatable || hasPopup || isHoldVoice || isSlideCursor) {
                    startLongPressJob(currentTouchId)
                }

                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isEnabled) return false
                drawableHotspotChanged(x, y)
                currentTouchX = x
                currentTouchY = y

                // 已进入长按语音或触控板模式后不再走弹窗预览、swipe 检测或普通滑动手势。
                if (holdVoiceActive) return true
                if (isSlideCursor && slideArmed) {
                    onTrackpadMove?.invoke(x, y)
                    return true
                }

                val dx = x - startX
                val dy = y - startY

                onMove?.invoke(x, y, isLongPressed)

                // swipeTravel / slideStepSize 在偏好里以 dp 为单位，这里的 dx 是像素，
                // 必须先按屏幕密度换算，否则高密度屏上阈值会缩水成 1/3 左右。
                val density = resources.displayMetrics.density

                // 预长按滑动只保留给滑动删除（isSlideDelete）；空格移动光标只在长按进入触控板后生效，
                // 避免轻蹭空格就偷偷移动正文光标。
                if (isSlideDelete && onSlide != null && !isLongPressed && swipeTravel > 0) {
                    if (!slideActivated) {
                        if (abs(dx) >= swipeTravel * density) {
                            slideActivated = true
                            lastX = startX
                        }
                    }

                    if (slideActivated) {
                        val step = getNStep(lastX, x, slideStepSize * density)
                        if (step != 0) {
                            onSlide?.invoke(step, x, y)
                            lastX = x
                        }
                    }
                }

                if (!isLongPressed) {
                    val behavior = detectSwipe(dx, dy)
                    if (behavior != lastSwipeBehavior) {
                        lastSwipeBehavior = behavior
                        if (behavior != KeyBehavior.CLICK) {
                            if (isHoldVoice) holdVoiceGesture.onSwipe()
                            onSwipe?.invoke(behavior)
                        }
                    }
                }

                return true
            }

            MotionEvent.ACTION_UP -> {
                val dx = x - startX
                val dy = y - startY

                isPressed = false
                if (vibrateOnKeyRelease) InputFeedbackManager.keyPressVibrate(this)
                cancelJobs()

                if (isHoldVoice) {
                    holdVoiceActive = false
                    when (holdVoiceGesture.onUp()) {
                        HoldVoiceAction.STOP_VOICE -> onHoldVoiceEnd?.invoke()

                        HoldVoiceAction.CLICK -> dispatchBehavior(KeyBehavior.CLICK, false)

                        // 滑走取消：走 onCancel 让 KeyView 清掉按下高亮与弹窗预览
                        else -> onCancel?.invoke()
                    }
                    return true
                }

                if (slideArmed) {
                    slideArmed = false
                    onTrackpadEnd?.invoke()
                    return true
                }

                if (slideActivated) {
                    onSlide?.invoke(0, x, y)
                    onCancel?.invoke()
                    return true
                }

                if (isLongPressed) {
                    dispatchBehavior(KeyBehavior.LONG_CLICK, true)
                    return true
                }

                if (swipeTriggered) {
                    dispatchBehavior(lastSwipeBehavior, false)
                    return true
                }

                if (!hasDouble && !hasLazyDouble) {
                    dispatchBehavior(KeyBehavior.CLICK, false)
                    return true
                }

                val now = SystemClock.elapsedRealtime()
                val delta = now - lastTapTime
                if (delta <= doubleTapTimeout) {
                    lastTapTime = 0
                    doubleTapJob?.cancel()
                    if (hasDouble) {
                        dispatchBehavior(KeyBehavior.DOUBLE_CLICK, false)
                    } else {
                        dispatchBehavior(KeyBehavior.LAZY_DOUBLE_CLICK, false)
                    }
                } else {
                    lastTapTime = now
                    if (hasLazyDouble && !hasDouble) {
                        doubleTapJob = lifecycleScope.launch {
                            delay(doubleTapTimeout.toLong())
                            if (lastTapTime == now) {
                                lastTapTime = 0
                                dispatchBehavior(KeyBehavior.CLICK, false)
                            }
                        }
                    } else {
                        dispatchBehavior(KeyBehavior.CLICK, false)
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                cancelJobs()

                if (isHoldVoice) {
                    holdVoiceActive = false
                    if (holdVoiceGesture.onCancel() == HoldVoiceAction.STOP_VOICE) onHoldVoiceEnd?.invoke()
                }
                if (slideArmed) {
                    slideArmed = false
                    onTrackpadEnd?.invoke()
                }

                isLongPressed = false
                slideActivated = false
                slideArmed = false
                swipeTriggered = false

                onCancel?.invoke()
                return true
            }
        }

        return true
    }

    private fun startLongPressJob(currentTouchId: Int) {
        longPressJob = lifecycleScope.launch {
            delay(longPressTimeout.toLong())
            if (touchId != currentTouchId) return@launch
            if (swipeTriggered || slideActivated) {
                if (isHoldVoice) holdVoiceGesture.onSwipe()
                return@launch
            }

            if (vibrateOnKeyPress) InputFeedbackManager.keyPressVibrate(this@GestureFrame, true)

            if (isHoldVoice) {
                if (holdVoiceGesture.onLongPressTimeout() == HoldVoiceAction.START_VOICE) {
                    holdVoiceActive = true
                    onHoldVoiceStart?.invoke()
                }
                return@launch
            }

            // 拖动类按键（空格）：长按的语义是「进入拖动模式」，
            // 既不能置 isLongPressed（会挡死滑动分支），也不能走 repeat（会一直上屏空格）。
            if (isSlideCursor) {
                slideArmed = true
                onSlideCursorArmed?.invoke(currentTouchX, currentTouchY)
                return@launch
            }

            isLongPressed = true

            if (isRepeatable) {
                startRepeatJob()
            } else {
                performLongClick()
            }
        }
    }

    private fun startRepeatJob() {
        repeatJob = lifecycleScope.launch {
            try {
                while (true) {
                    if (vibrateOnKeyRepeat) InputFeedbackManager.keyPressVibrate(this@GestureFrame)
                    dispatchBehavior(KeyBehavior.CLICK, true)
                    delay(repeatInterval.toLong())
                }
            } finally {
                onCancel?.invoke()
            }
        }
    }

    private fun detectSwipe(dx: Float, dy: Float): KeyBehavior {
        val absDx = abs(dx)
        val absDy = abs(dy)

        val distance = if (absDx > absDy) absDx else absDy
        val elapsed = SystemClock.elapsedRealtime() - startTime

        val velocity = if (elapsed > 0) {
            (distance / elapsed) * 1000f
        } else {
            0f
        }

        // swipeTravel（dp）与 swipeVelocity（dp/s）是偏好里的单位，而 distance/velocity
        // 由像素位移算出，必须按屏幕密度换算；否则 20dp 只按 20px 比（高密度屏上约 7dp），
        // 轻点一下就会被误判成滑动：字母键滑出角标符号导致打不出中文，
        // 修饰键（Shift）的点击被静默吞掉导致大小写切换失效。
        val density = resources.displayMetrics.density
        val travelPx = swipeTravel * density
        val velocityPx = swipeVelocity * density
        // 速度判定同样要求一个最小真实位移，避免轻点抖动被当成「快速轻扫」。
        val minSwipePx = MIN_SWIPE_DISTANCE_DP * density

        val isSwipe =
            (swipeTravel > 0 && distance >= travelPx) ||
                (swipeVelocity > 0 && distance >= minSwipePx && velocity >= velocityPx)
        swipeTriggered = isSwipe

        if (!isSwipe) return KeyBehavior.CLICK
        return if (absDx > absDy) {
            if (dx > 0) KeyBehavior.SWIPE_RIGHT else KeyBehavior.SWIPE_LEFT
        } else {
            if (dy > 0) KeyBehavior.SWIPE_DOWN else KeyBehavior.SWIPE_UP
        }
    }

    private fun dispatchBehavior(
        behavior: KeyBehavior,
        longPress: Boolean,
    ) {
        onRelease?.invoke(behavior, longPress)
        when (behavior) {
            KeyBehavior.CLICK -> performClick()
            KeyBehavior.DOUBLE_CLICK -> onDoubleClick?.invoke()
            KeyBehavior.LAZY_DOUBLE_CLICK -> onLazyDoubleClick?.invoke()
            KeyBehavior.SWIPE_LEFT -> onSwipeLeft?.invoke()
            KeyBehavior.SWIPE_RIGHT -> onSwipeRight?.invoke()
            KeyBehavior.SWIPE_UP -> onSwipeUp?.invoke()
            KeyBehavior.SWIPE_DOWN -> onSwipeDown?.invoke()
            else -> {}
        }
    }

    private fun cancelJobs() {
        longPressJob?.cancel()
        repeatJob?.cancel()
        doubleTapJob?.cancel()
    }

    fun getNStep(start: Float, end: Float, step: Float): Int = (if (start < end) 1 else -1) *
        floor(abs(end - start) / step).toInt()

    override fun setOnLongClickListener(l: OnLongClickListener?) {
        hasLongPress = l != null
        super.setOnLongClickListener(l)
    }

    override fun performClick(): Boolean {
        super.performClick()
        onClick?.invoke()
        return true
    }

    override fun performLongClick(): Boolean {
        val handled = super.performLongClick()
        onLongClick?.invoke()
        return handled || onLongClick != null
    }

    companion object {
        /** 走速度判定时也必须满足的最小位移（dp），防止轻点抖动被判成快速轻扫。 */
        private const val MIN_SWIPE_DISTANCE_DP = 8f

        private val swipeTravel by AppPrefs.defaultInstance().keyboard.swipeTravel
        private val swipeVelocity by AppPrefs.defaultInstance().keyboard.swipeVelocity
        private val longPressTimeout by AppPrefs.defaultInstance().keyboard.longPressTimeout
        private val repeatInterval by AppPrefs.defaultInstance().keyboard.repeatInterval
        private val doubleTapTimeout by AppPrefs.defaultInstance().keyboard.doubleTapTimeout
        private val slideStepSize by AppPrefs.defaultInstance().keyboard.slideStepSize
        private val vibrateOnKeyPress by AppPrefs.defaultInstance().keyboard.vibrateOnKeyPress
        private val vibrateOnKeyRelease by AppPrefs.defaultInstance().keyboard.vibrateOnKeyRelease
        private val vibrateOnKeyRepeat by AppPrefs.defaultInstance().keyboard.vibrateOnKeyRepeat
    }
}
