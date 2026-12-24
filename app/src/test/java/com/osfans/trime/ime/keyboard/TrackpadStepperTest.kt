/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.keyboard

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class TrackpadStepperTest :
    StringSpec({
        "小位移按比例累积成整步，不丢亚步余量" {
            val s = TrackpadStepper(stepPx = 10f, maxStepsPerEvent = 20)
            s.reset(100f, 100f)
            s.move(103f, 100f) shouldBe TrackpadSteps(0, 0)
            s.move(111f, 100f) shouldBe TrackpadSteps(1, 0) // 累计 11px → 1 步，余 1px
            s.move(118f, 100f) shouldBe TrackpadSteps(0, 0) // 再 +7px → 8px，不足一步
            s.move(120f, 100f) shouldBe TrackpadSteps(1, 0) // 再 +2px → 10px，再走 1 步
        }

        "反向移动先抵扣余量，不出现方向回差死区" {
            val s = TrackpadStepper(stepPx = 10f, maxStepsPerEvent = 20)
            s.reset(0f, 0f)
            s.move(7f, 0f) shouldBe TrackpadSteps(0, 0) // 余 +7
            s.move(12f, 0f) shouldBe TrackpadSteps(1, 0) // 共 +12 → 1 步，余 +2
            s.move(9f, 0f) shouldBe TrackpadSteps(0, 0) // 回 -3 → 余 -1
            s.move(-1f, 0f) shouldBe TrackpadSteps(-1, 0) // 再 -10 → 共 -11 → -1 步，余 -1
        }

        "上下与左右两轴独立计算" {
            val s = TrackpadStepper(stepPx = 10f, maxStepsPerEvent = 20)
            s.reset(50f, 50f)
            s.move(75f, 75f) shouldBe TrackpadSteps(2, 2)
        }

        "快速大幅滑移单次限制步数且不积攒超大欠账导致回弹连跳" {
            val s = TrackpadStepper(stepPx = 10f, maxStepsPerEvent = 5)
            s.reset(0f, 0f)
            s.move(1000f, 0f) shouldBe TrackpadSteps(5, 0)
            val next = s.move(1001f, 0f)
            (next.dx in 0..1) shouldBe true
        }

        "reset 清空历史位移，第二次触控板会话从落点重新起算" {
            val s = TrackpadStepper(stepPx = 10f, maxStepsPerEvent = 20)
            s.reset(0f, 0f)
            s.move(8f, 0f) shouldBe TrackpadSteps(0, 0)
            s.reset(500f, 300f)
            s.move(502f, 301f) shouldBe TrackpadSteps(0, 0)
            s.move(512f, 301f) shouldBe TrackpadSteps(1, 0)
        }
    })
