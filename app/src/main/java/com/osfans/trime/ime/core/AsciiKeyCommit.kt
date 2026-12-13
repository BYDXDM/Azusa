/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.core

/**
 * Rime 未处理的 ASCII 可打印键改走 commitText 上屏，而不是转发真实按键事件。
 *
 * 英文模式下 librime 不处理字母键，按键会被转给目标应用插入；但远程桌面/串流
 * 类应用（如 UU 远程）的 InputConnection 会拒收或吞掉真实按键事件，中文候选
 * 走 commitText 能正常上屏，数字和英文却打不进去。数字键此前已单独改走
 * commitText，这里把字母、标点、空格一并纳入同一条可靠通道。
 *
 * 带 Ctrl/Alt/Meta 的组合键是快捷键语义，必须保留按键事件；Shift 只影响
 * 大小写，键值本身已是最终字符，可以上屏。
 */
internal object AsciiKeyCommit {
    fun charOrNull(
        value: Int,
        ctrl: Boolean,
        alt: Boolean,
        meta: Boolean,
    ): Char? {
        if (ctrl || alt || meta) return null
        return value.takeIf { it in 0x20..0x7E }?.toChar()
    }
}
