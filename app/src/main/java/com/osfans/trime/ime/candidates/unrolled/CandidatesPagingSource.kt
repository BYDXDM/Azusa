/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.candidates.unrolled

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.osfans.trime.core.CandidateProto
import com.osfans.trime.daemon.RimeConnection
import com.osfans.trime.data.userdict.BlacklistStore
import com.osfans.trime.ime.candidates.CandidateGlyphFilter
import com.osfans.trime.ime.text.EnglishSuggestion
import timber.log.Timber

/** 展开面板里的一项：候选本体 + 它在 librime 原始候选列表里的下标。 */
data class IndexedCandidate(
    val index: Int,
    val proto: CandidateProto,
)

internal data class ProjectedCandidatePage(
    val candidates: List<IndexedCandidate>,
    val nextKey: Int?,
)

/** All fetch calls must belong to the same synchronous candidate read operation. */
internal fun loadProjectedCandidatePage(
    key: Int?,
    offset: Int,
    pageSize: Int,
    total: Int,
    blacklist: Set<String>,
    fetch: (startIndex: Int, limit: Int) -> Array<CandidateProto>,
): ProjectedCandidatePage {
    // The expanded grid covers the bar, so it must start at the first candidate;
    // starting after the bar prefix would hide those entries forever (the seed
    // is replaced by the first pager page). Subsequent keys are raw indices.
    val startIndex = key ?: 0
    val kept = ArrayList<IndexedCandidate>(pageSize)
    var cursor = startIndex
    var reachedEnd = false
    while (kept.size < pageSize && !reachedEnd) {
        val want = pageSize - kept.size
        val batch = fetch(cursor, want)
        if (batch.isEmpty()) {
            reachedEnd = true
            break
        }
        val filtered = CandidateGlyphFilter.filter(batch.toList(), blacklist = blacklist)
        filtered.indices.forEachIndexed { i, rawIndex ->
            kept += IndexedCandidate(cursor + rawIndex, filtered.candidates[i])
        }
        cursor += batch.size
        if (batch.size < want) reachedEnd = true
    }
    val nextKey = when {
        reachedEnd -> null
        total > 0 && cursor >= total -> null
        else -> cursor
    }
    return ProjectedCandidatePage(kept, nextKey)
}

class CandidatesPagingSource(
    val rime: RimeConnection,
    val total: Int,
    val offset: Int,
) : PagingSource<Int, IndexedCandidate>() {
    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, IndexedCandidate> {
        // 英文联想生效时，展开页显示联想的候选，不去读 librime（它此时没有候选）。
        val english = EnglishSuggestion.current()
        if (english.isNotEmpty()) {
            val items =
                english.mapIndexed { index, word ->
                    IndexedCandidate(index, CandidateProto(text = word, comment = "", label = ""))
                }
            return LoadResult.Page(items, null, null)
        }
        val blacklist = BlacklistStore.words()
        val page = rime.runOnReady {
            readCandidatesAtomically { fetch ->
                loadProjectedCandidatePage(params.key, offset, params.loadSize, total, blacklist, fetch)
            }
        }
        Timber.d("getCandidates(key=" + params.key + ", limit=" + params.loadSize + ") -> " + page.candidates.size + ", next=" + page.nextKey)
        // Earlier expanded pages remain loaded; the compact prefix must not be prepended.
        return LoadResult.Page(page.candidates, null, page.nextKey)
    }

    // always reload from beginning
    override fun getRefreshKey(state: PagingState<Int, IndexedCandidate>) = null
}
