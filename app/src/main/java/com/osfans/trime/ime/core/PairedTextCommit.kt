/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.core

/**
 * 成对符号提交：一次写入 open+close，批处理结束后用绝对位置 setSelection 到两者中间。
 *
 * 不依赖 sendKeyEvent(DPAD_LEFT)（串流/WebView 会吞），也不在同一个 batch 里连写两次
 * commitText（自定义编辑器会合并成一次插入并把光标放到末尾）。
 */
internal object PairedTextCommit {
    fun commit(
        open: String,
        close: String,
        beginBatch: () -> Boolean,
        endBatch: () -> Boolean,
        commitText: (String, Int) -> Boolean,
        setSelection: (Int, Int) -> Boolean,
        currentAbsCursor: () -> Int?,
    ): Boolean {
        val beforeCursor = currentAbsCursor()
        beginBatch()
        val committed = commitText(open + close, 1)
        endBatch()
        if (!committed) return false

        val target = if (beforeCursor != null) {
            beforeCursor + open.length
        } else {
            currentAbsCursor()?.minus(close.length)
        }
        if (target != null && target >= 0) {
            setSelection(target, target)
        }
        return true
    }
}
