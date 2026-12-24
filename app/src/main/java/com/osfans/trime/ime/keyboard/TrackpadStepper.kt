/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.keyboard

internal data class TrackpadSteps(
    val dx: Int,
    val dy: Int,
)

/**
 * 触控板二维位移换算：把手指位移按 [stepPx] 步长累积成整格步数。
 *
 * 亚步余量保留，反向移动先抵消余量所以没有方向回差；单次步数封顶且余量不超过一个步长，
 * 快速甩动后不会背着超长欠账在下一帧突然连跳。
 */
internal class TrackpadStepper(
    private val stepPx: Float,
    private val maxStepsPerEvent: Int = 20,
) {
    private var lastX = 0f
    private var lastY = 0f
    private var pendingX = 0f
    private var pendingY = 0f

    fun reset(
        x: Float,
        y: Float,
    ) {
        lastX = x
        lastY = y
        pendingX = 0f
        pendingY = 0f
    }

    fun move(
        x: Float,
        y: Float,
    ): TrackpadSteps {
        val totalX = pendingX + (x - lastX)
        val totalY = pendingY + (y - lastY)
        lastX = x
        lastY = y

        val dx = (totalX / stepPx).toInt().coerceIn(-maxStepsPerEvent, maxStepsPerEvent)
        val dy = (totalY / stepPx).toInt().coerceIn(-maxStepsPerEvent, maxStepsPerEvent)
        pendingX = (totalX - dx * stepPx).coerceIn(-stepPx, stepPx)
        pendingY = (totalY - dy * stepPx).coerceIn(-stepPx, stepPx)
        return TrackpadSteps(dx, dy)
    }
}
