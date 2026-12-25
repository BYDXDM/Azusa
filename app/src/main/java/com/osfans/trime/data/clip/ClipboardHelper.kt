/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.clip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.Keep
import androidx.room.withTransaction
import com.osfans.trime.data.db.ClipboardRetention
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.prefs.PreferenceDelegate
import com.osfans.trime.util.WeakHashSet
import com.osfans.trime.util.matchesAny
import com.osfans.trime.util.removeRegexSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import splitties.systemservices.clipboardManager
import timber.log.Timber

object ClipboardHelper :
    ClipboardManager.OnPrimaryClipChangedListener,
    CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.Default) {
    private val database: ClipDatabase get() = ClipDatabaseHolder.get()
    private val dao: ClipboardDao get() = database.clipboardDao()

    fun interface OnClipboardUpdateListener {
        fun onUpdate(entity: ClipboardEntity)
    }

    private val mutex = Mutex()

    var itemCount: Int = 0
        private set

    private suspend fun updateItemCount() {
        itemCount = dao.itemCount()
    }

    private val onUpdateListeners = WeakHashSet<OnClipboardUpdateListener>()

    fun addOnUpdateListener(listener: OnClipboardUpdateListener) {
        onUpdateListeners.add(listener)
    }

    fun removeOnUpdateListener(listener: OnClipboardUpdateListener) {
        onUpdateListeners.remove(listener)
    }

    private val clipPref = AppPrefs.defaultInstance().clipboard

    private val enabledPref = clipPref.clipboardListening

    @Keep
    private val enabledListener = PreferenceDelegate.OnChangeListener<Boolean> { _, value ->
        if (value) {
            clipboardManager.addPrimaryClipChangedListener(this)
        } else {
            clipboardManager.removePrimaryClipChangedListener(this)
        }
    }

    private val limitPref = clipPref.clipboardLimit

    @Keep
    private val limitListener = PreferenceDelegate.OnChangeListener<Int> { _, _ ->
        launch { removeOutdated() }
    }

    // 用户在设置里填的规则可能是非法正则：编译失败必须退化成「没有规则」，不能让
    // PatternSyntaxException 从 lazy 初值抛出协程（复制任意文本就崩溃）。
    private val compareRules: Set<Regex> by lazy {
        val rules by clipPref.clipboardCompareRules
        runCatching {
            rules
                .split('\n')
                .map { Regex(it.trim()) }
                .toSet()
        }.getOrNull() ?: emptySet()
    }

    private val outputRules: Set<Regex> by lazy {
        val rules by clipPref.clipboardOutputRules
        runCatching {
            rules
                .split('\n')
                .map { Regex(it) }
                .toSet()
        }.getOrNull() ?: emptySet()
    }

    var lastEntity: ClipboardEntity? = null

    /** 建议条放行计数：按弹键盘会话计次（同一条最多两次），同一会话重复回调只扣一次。 */
    private val suggestionLimiter = ClipboardSuggestionLimiter()

    /** 键盘当前是否可见：收起时只入库，不消耗建议条展示额度、也不启动用户看不见的超时。 */
    private var keyboardVisible = false

    /**
     * 通知监听器「有新剪贴内容」，并受 [ClipboardSuggestionLimiter] 限制：
     * 同一条内容最多通知两次，换内容才重新计数。计数放在这个单例里而不是 UI 层，
     * 因为 InputBarDelegate 随输入会话重建，它自己的计数每次弹出键盘都会归零。
     */
    private fun updateLastEntity(entity: ClipboardEntity) {
        lastEntity = entity
        // 键盘收起时收到剪贴事件：照常入库与更新 lastEntity，但用户根本看不到建议条，
        // 若此时就扣展示次数，等用户打开键盘再补读就会因「已达上限」而永远不弹。
        if (!keyboardVisible) {
            Timber.d("updateLastEntity: keyboard hidden, skip suggestion quota for %s", entity.text.take(20))
            return
        }
        if (!suggestionLimiter.allow(entity.text)) {
            Timber.d("updateLastEntity: suggestion limit reached for %s", entity.text.take(20))
            return
        }
        Timber.d(
            "updateLastEntity: suggestion %d/%d for %s",
            suggestionLimiter.shownCount,
            ClipboardSuggestionLimiter.SUGGESTION_SHOW_LIMIT,
            entity.text.take(20),
        )
        onUpdateListeners.forEach { it.onUpdate(entity) }
    }

    fun init(context: Context) {
        ClipDatabaseHolder.init(context)
        // 监听器只交给 enabledListener 按开关统一注册/反注册。这里若再无条件 add 一次，
        // 开启状态下会注册两遍，一次复制触发两次回调、瞬间扣光两次展示额度。
        enabledListener.onChange(enabledPref.key, enabledPref.getValue())
        enabledPref.registerOnChangeListener(enabledListener)
        limitListener.onChange(limitPref.key, limitPref.getValue())
        limitPref.registerOnChangeListener(limitListener)
        launch { updateItemCount() }
    }

    suspend fun get(id: Int) = dao.get(id)

    suspend fun haveUnpinned() = dao.haveUnpinned()

    fun allEntities() = dao.all()

    suspend fun pin(id: Int) = dao.updatePinned(id, true)

    suspend fun unpin(id: Int) = dao.updatePinned(id, false)

    suspend fun updateText(
        id: Int,
        text: String,
    ) {
        lastEntity?.let {
            if (id == it.id) updateLastEntity(it.copy(text = text))
        }
        dao.updateText(id, text)
    }

    suspend fun delete(id: Int) {
        dao.delete(id)
        updateItemCount()
    }

    suspend fun deleteAll(skipUnpinned: Boolean = true) {
        if (skipUnpinned) {
            dao.deleteAllUnpinned()
        } else {
            dao.deleteAll()
        }
        updateItemCount()
    }

    private var lastClipTimestamp = -1L

    private var lastClipHash = 0

    /**
     * 此方法设置监听剪贴板变化，如有新的剪贴内容，就启动选定的剪贴板管理器
     *
     * - [compareRules] 比较规则。每次通知剪贴板管理器，都会保存 ClipBoardCompare 处理过的 string。
     * 如果两次处理过的内容不变，则不通知。
     *
     * - [outputRules] 输出规则。如果剪贴板内容与规则匹配，则不通知剪贴板管理器。
     * - [compareRules] / [outputRules] 规则可能因为用户填了非法正则而整组不可用，
     * 那时只能当作「没有规则」跳过匹配，不能在复制文本的路径上抛异常。
     */
    override fun onPrimaryClipChanged() {
        val clip = clipboardManager.primaryClip ?: return
        val timestamp = clip.description.timestamp
        val hash = clip.hashCode()
        // 部分应用（微信、浏览器等）连续复制不同内容时 timestamp 不变，
        // 只看时间戳会把后续内容全当重复丢弃；时间戳与内容都相同才算重复
        if (timestamp == lastClipTimestamp && hash == lastClipHash) return
        lastClipTimestamp = timestamp
        lastClipHash = hash
        suggestionLimiter.resetDismissal()
        ingest(clip)
    }

    /**
     * 读系统剪贴板的实时内容。
     *
     * 建议条点击必须走这里而不是 [lastEntity]：`ingest` 是异步协程，用户复制完
     * 立刻点建议条时 [lastEntity] 还停在上一条（表现为「粘贴短文本却贴出上一次的长文本」）。
     * 本输入法此刻持有焦点，读剪贴板一定合法。
     */
    fun currentClipText(): String? = clipboardManager.primaryClip?.let { ClipboardEntity.fromClipData(it)?.text }

    /**
     * 键盘每次显示时补读一次系统剪贴板。
     *
     * [onPrimaryClipChanged] 只在「复制的那一刻」有回调，而常见路径是先在别的应用里复制、
     * 再切回来打开键盘：那时建议条早已按默认 20s 超时消失；若复制时输入法进程还没起来，
     * 监听器压根不存在，回调直接丢掉。此刻本输入法已获得焦点，读剪贴板一定合法，补录一次即可。
     *
     * 放行次数由 [suggestionLimiter] 统一把关（同一条内容最多两次），这里只负责
     * 把当前内容送进剪贴板库，所以每次弹键盘都补读一遍不会有副作用。
     */
    fun syncOnKeyboardShown() {
        keyboardVisible = true
        suggestionLimiter.beginSession()
        if (!enabledPref.getValue()) {
            Timber.d("syncOnKeyboardShown: clipboard listening disabled")
            return
        }
        val clip = clipboardManager.primaryClip
        if (clip == null) {
            Timber.d("syncOnKeyboardShown: primaryClip is null (system denied clipboard read)")
            return
        }
        val text = ClipboardEntity.fromClipData(clip)?.text
        if (text == null) {
            Timber.d("syncOnKeyboardShown: clip has no text")
            return
        }
        Timber.d("syncOnKeyboardShown: text=%s", text.take(20))
        ingest(clip)
    }

    /** 键盘收起回调：后续剪贴变化只入库，不消耗建议条额度，直到下一次 syncOnKeyboardShown。 */
    fun onKeyboardHidden() {
        keyboardVisible = false
    }

    /** 用户点击建议条粘贴或手动关闭：标记该条剪贴已处理，避免后续回调或下次弹键盘又弹出来。 */
    fun dismissSuggestion(text: String?) {
        suggestionLimiter.dismiss(text)
    }

    /** 查询该条剪贴是否已被用户处理（供排队中的 UI 协程在真正置位前二次核对）。 */
    fun isSuggestionDismissed(text: String?): Boolean =
        suggestionLimiter.isDismissed(text)

    private fun ingest(clip: ClipData) {
        launch {
            mutex.withLock {
                val entity = ClipboardEntity.fromClipData(clip)
                if (entity == null) {
                    Timber.d("ingest: clip produced no entity")
                    return@withLock
                }
                val text = entity.text.takeUnless { it.isBlank() } ?: return@withLock
                if (text.matchesAny(outputRules) || text.removeRegexSet(compareRules).isEmpty()) {
                    Timber.d("ingest: filtered by output/compare rules: %s", text.take(48))
                    return@withLock
                }
                try {
                    dao.find(entity.text, entity.sensitive)?.let {
                        updateLastEntity(it.copy(timestamp = entity.timestamp))
                        dao.updateTimestamp(it.id, entity.timestamp)
                        return@withLock
                    }
                    val insertedEntity =
                        database.withTransaction {
                            val rowId = dao.insert(entity)
                            removeOutdated()
                            updateItemCount()
                            dao.get(rowId) ?: entity
                        }
                    updateLastEntity(insertedEntity)
                    updateItemCount()
                } catch (exception: Exception) {
                    Timber.w("Failed to update clipboard database: $exception")
                    updateLastEntity(entity)
                }
            }
        }
    }

    private suspend fun removeOutdated() {
        val limit = limitPref.getValue()
        database.withTransaction {
            val expired =
                ClipboardRetention.expiredIds(
                    dao.getAllUnpinned().map {
                        ClipboardRetention.Row(it.id, it.timestamp, it.pinned)
                    },
                    limit,
                )
            if (expired.isNotEmpty()) dao.deleteUnpinnedByIds(expired)
        }
    }
}
