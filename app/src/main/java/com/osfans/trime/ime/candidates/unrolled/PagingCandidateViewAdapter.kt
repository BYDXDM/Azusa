/*
 * SPDX-FileCopyrightText: 2015 - 2024 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.candidates.unrolled

import android.view.ViewGroup
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.ime.candidates.CandidateItemUi
import com.osfans.trime.ime.candidates.CandidateViewHolder

open class PagingCandidateViewAdapter(
    val scope: ThemeScope,
) : PagingDataAdapter<IndexedCandidate, CandidateViewHolder>(diffCallback) {
    companion object {
        private val diffCallback =
            object : DiffUtil.ItemCallback<IndexedCandidate>() {
                override fun areItemsTheSame(
                    oldItem: IndexedCandidate,
                    newItem: IndexedCandidate,
                ): Boolean = oldItem.index == newItem.index

                override fun areContentsTheSame(
                    oldItem: IndexedCandidate,
                    newItem: IndexedCandidate,
                ): Boolean = oldItem == newItem
            }
    }

    var highlightedIndex: Int = -1
        private set

    /** 展开面板的起始原始下标（见 [CandidatesPagingSource]）。 */
    var offset: Int = 0
        private set

    /**
     * 从候选栏末尾接着展开：偏移或高亮变了就重建分页源。
     * 偏移没变时只更新高亮，避免把已经同步好的首页重新清空（闪白）。
     */
    fun refreshWith(
        offset: Int,
        highlightedIndex: Int,
    ) {
        val offsetChanged = this.offset != offset
        this.offset = offset
        this.highlightedIndex = highlightedIndex
        if (offsetChanged) refresh()
    }

    /**
     * Sets the highlight without clearing the list. The expanded page seeds
     * itself with the first page synchronously, so [refresh] would blank it for
     * the frames until the pager delivers the same page again.
     */
    fun prepare(highlightedIndex: Int) {
        this.highlightedIndex = highlightedIndex
    }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): CandidateViewHolder = CandidateViewHolder(CandidateItemUi(parent.context, scope))

    override fun onBindViewHolder(
        holder: CandidateViewHolder,
        position: Int,
    ) {
        val item = getItem(position) ?: return
        // 分页源已经滤掉黑名单候选，显示位置不再等于 librime 下标，下标随项携带。
        holder.ui.update(item.proto, item.index == highlightedIndex)
        holder.text = item.proto.text
        holder.comment = item.proto.comment
        holder.idx = item.index
    }
}
