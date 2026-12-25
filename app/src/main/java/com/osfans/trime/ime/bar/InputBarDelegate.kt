/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.bar

import android.os.Build
import android.util.Size
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.LinearLayout
import android.widget.ViewAnimator
import android.widget.inline.InlineContentView
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.R
import com.osfans.trime.core.Candidates
import com.osfans.trime.core.RimeMessage
import com.osfans.trime.daemon.RimeConnection
import com.osfans.trime.daemon.launchOnReady
import com.osfans.trime.data.clip.ClipboardEntity
import com.osfans.trime.data.clip.ClipboardHelper
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.data.theme.model.effectiveCandidateBarHeight
import com.osfans.trime.ime.bar.ui.AlwaysUi
import com.osfans.trime.ime.bar.ui.CandidateUi
import com.osfans.trime.ime.bar.ui.TabUi
import com.osfans.trime.ime.bar.ui.ToolButton
import com.osfans.trime.ime.broadcast.InputBroadcastReceiver
import com.osfans.trime.ime.candidates.compact.CompactCandidateDelegate
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.keyboard.CommonKeyboardActionListener
import com.osfans.trime.ime.keyboard.KeyBehavior
import com.osfans.trime.ime.page.InputNavigator
import com.osfans.trime.ime.page.InputPage
import com.osfans.trime.ime.page.InputRoute
import com.osfans.trime.ui.main.ClipEditActivity
import com.osfans.trime.util.AppUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.math.min

class InputBarDelegate(override val di: DI) :
    DIAware,
    InputBroadcastReceiver {
    private val context: ContextThemeWrapper by instance()
    private val service: TrimeInputMethodService by instance()
    private val scope: ThemeScope by instance()
    private val theme: Theme get() = scope.theme
    private val navigator: InputNavigator by instance()
    private val commonKeyboardActionListener: CommonKeyboardActionListener by instance()
    private val candidate: CompactCandidateDelegate by instance()
    private val rime: RimeConnection by instance()

    val themedHeight = theme.style.effectiveCandidateBarHeight

    private val prefs = AppPrefs.defaultInstance()

    private val clipboardSuggestion by prefs.clipboard.clipboardSuggestion

    private val clipboardSuggestionTimeout by prefs.clipboard.clipboardSuggestionTimeout

    private val clipboardMaskSensitive by prefs.clipboard.clipboardMaskSensitive

    private var clipboardTimeoutJob: Job? = null

    private var isClipboardFresh: Boolean = false
    private var isInlineSuggestionPresent: Boolean = false
    private var currentSuggestionRawText: String? = null

    @Keep
    private val onClipboardUpdateListener = ClipboardHelper.OnClipboardUpdateListener {
        if (!clipboardSuggestion) return@OnClipboardUpdateListener
        service.lifecycleScope.launch {
            // 协程排队期间用户可能已点粘贴或关闭，置位前再核对一次
            if (it.text.isEmpty() || ClipboardHelper.isSuggestionDismissed(it.text)) {
                isClipboardFresh = false
            } else {
                // 敏感内容（上游策略）优先打码；否则长文本截断后必须带省略号：
                // 不同内容的前 42 字相同时，建议条看起来就像「重复显示同一项」
                alwaysUi.clipboardUi.text.text = if (it.sensitive && clipboardMaskSensitive) {
                    ClipboardEntity.BULLET.repeat(min(42, it.text.length))
                } else if (it.text.length > 42) {
                    it.text.take(42) + "…"
                } else {
                    it.text
                }
                currentSuggestionRawText = it.text
                isClipboardFresh = true
                launchClipboardTimeoutJob()
            }
            evalAlwaysUiState()
        }
    }

    private fun launchClipboardTimeoutJob() {
        clipboardTimeoutJob?.cancel()
        val timeout = clipboardSuggestionTimeout * 1000L
        if (timeout < 0L) return
        clipboardTimeoutJob = service.lifecycleScope.launch {
            delay(timeout)
            isClipboardFresh = false
            clipboardTimeoutJob = null
            evalAlwaysUiState()
        }
    }

    private fun evalAlwaysUiState() {
        val newState =
            when {
                isClipboardFresh -> AlwaysUi.State.Clipboard
                isInlineSuggestionPresent -> AlwaysUi.State.InlineSuggestion
                else -> AlwaysUi.State.Toolbar
            }
        if (newState == alwaysUi.currentState) return
        alwaysUi.updateState(newState)
    }

    private val swipeDownHideKeyboardCallback: ((KeyBehavior) -> Unit) = { d ->
        if (d == KeyBehavior.SWIPE_DOWN) {
            service.requestHideSelf(0)
        }
    }

    /** 常驻在整条 bar 右端的收起键：工具条/候选栏/页签任何状态都可见、可点、可下滑。 */
    private val pinnedHideButton: ToolButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_arrow_drop_down_24, scope).apply {
            setOnClickListener { service.requestHideSelf(0) }
            onSwipe = swipeDownHideKeyboardCallback
        }
    }

    private val alwaysUi: AlwaysUi by lazy {
        AlwaysUi(context, scope) { action ->
            // A touch that started on the toolbar can finish after candidates replace it.
            // ViewAnimator keeps that touch target even when its child becomes GONE.
            if (barStateMachine.currentState != InputBarStateMachine.State.Always) return@AlwaysUi
            if (action.isNotEmpty()) {
                commonKeyboardActionListener.listener.onAction(theme.resolveAction(action))
            } else {
                navigator.open(InputRoute.Switches)
            }
        }.apply {
            floatingToggleButton.apply {
                contentDescription = context.getString(R.string.floating_keyboard_float)
                setOnClickListener {
                    service.requestFloatingMode(!service.isFloatingKeyboardActive)
                }
            }
            clipboardUi.suggestionView.apply {
                setOnClickListener {
                    // 优先读实时剪贴板：lastEntity 由异步 ingest 更新，刚复制完就点
                    // 会拿到上一条内容（粘出旧的长文本）。读不到才退回 lastEntity。
                    val content = ClipboardHelper.currentClipText() ?: ClipboardHelper.lastEntity?.text
                    content?.let { service.commitText(it) }
                    dismissClipboardSuggestion(markHandled = true, text = content)
                }
                setOnLongClickListener {
                    ClipboardHelper.lastEntity?.let {
                        AppUtils.launchClipEdit(context, it.id, ClipEditActivity.FROM_CLIPBOARD)
                    }
                    true
                }
            }
            clipboardUi.dismiss.setOnClickListener {
                dismissClipboardSuggestion(markHandled = true, text = currentSuggestionRawText)
            }
        }
    }

    private fun dismissClipboardSuggestion(
        markHandled: Boolean = false,
        text: String? = null,
    ) {
        if (markHandled) {
            ClipboardHelper.dismissSuggestion(text ?: currentSuggestionRawText)
        }
        clipboardTimeoutJob?.cancel()
        clipboardTimeoutJob = null
        isClipboardFresh = false
        evalAlwaysUiState()
    }

    private val candidateUi by lazy {
        CandidateUi(context, scope, candidate.view).apply {
            unrollButton.apply {
                onSwipe = swipeDownHideKeyboardCallback
            }
        }
    }

    private val tabUi by lazy {
        TabUi(context, scope)
    }

    private val barStateMachine =
        InputBarStateMachine.new {
            switchUiByState(it)
        }

    private fun initUnrollButton() {
        candidateUi.unrollButton.setOnClickListener {
            navigator.open(InputRoute.Candidates)
        }
        candidateUi.unrollButton.setIcon(R.drawable.ic_baseline_expand_more_24)
    }

    init {
        initUnrollButton()
        candidate.onCanExpandChanged = { enabled ->
            candidateUi.unrollButton.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
        }
    }

    override fun onCandidateListUpdate(data: Candidates.Bulk) {
        // 剪贴板建议条只提示一次：一旦开始打字（出现非空候选）立即让位，不等超时。
        // 空候选（上屏后清空、键盘刚打开的初始推送）不算打字，避免建议条刚弹出就被误杀。
        if (isClipboardFresh && data.candidates.isNotEmpty()) {
            dismissClipboardSuggestion()
        }
        barStateMachine.push(
            InputBarStateMachine.TransitionEvent.CandidatesUpdated,
            InputBarStateMachine.BooleanKey.CandidateEmpty to data.candidates.isEmpty(),
        )
    }

    private fun switchUiByState(state: InputBarStateMachine.State) {
        val index = state.ordinal
        if (animator.displayedChild == index) return
        val new = animator.getChildAt(index)
        if (new != tabUi.root) {
            tabUi.setBackButtonOnClickListener { }
            tabUi.setTitle("")
            tabUi.removeExternal()
        }
        animator.displayedChild = index
    }

    /** 工具条 / 候选栏 / 页签栏三态切换的主体；右侧给常驻收起键让出一格。 */
    private val animator by lazy {
        ViewAnimator(context).apply {
            add(alwaysUi.root, lParams(matchParent, matchParent))
            add(candidateUi.root, lParams(matchParent, matchParent))
            add(tabUi.root, lParams(matchParent, matchParent))

            // 工具条 / 候选栏 / 页签栏之间切换原本是直接跳变（没设 in/out 动画），
            // 观感上"闪一下"。加 150ms 淡入淡出，切换是"溶"过去。
            inAnimation = AnimationUtils.loadAnimation(context, R.anim.bar_fade_in)
            outAnimation = AnimationUtils.loadAnimation(context, R.anim.bar_fade_out)

            evalAlwaysUiState()
            ClipboardHelper.addOnUpdateListener(onClipboardUpdateListener)
            syncToolbarOptionStates()
        }
    }

    val view by lazy {
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background =
                scope.decorDrawable(
                    "candidate_background",
                    "candidate_border_color",
                    dp(theme.style.candidateBorder),
                    dp(theme.style.candidateBorderRound),
                )
            add(animator, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            add(
                pinnedHideButton,
                LinearLayout.LayoutParams(dp(themedHeight), ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
    }

    fun setFloatingActive(active: Boolean) {
        alwaysUi.setFloatingActive(active)
    }

    /** Restyles the bar after a scheme switch without rebuilding its views. */
    fun refreshColors() {
        view.background =
            scope.decorDrawable(
                "candidate_background",
                "candidate_border_color",
                context.dp(theme.style.candidateBorder),
                context.dp(theme.style.candidateBorderRound),
            )
        alwaysUi.refreshColors()
        candidateUi.refreshColors()
        // the compact candidate rows live inside candidateUi and re-bind via the delegate
        candidate.refreshColors()
        tabUi.refreshColors()
        pinnedHideButton.refreshColors()
    }

    override fun onStartInput(info: EditorInfo) {
        // 新输入会话先清掉上一次留下的建议态：若本次剪贴已超限不会再来回调，不能残留显示。
        // 随后 onStartInputView 的 syncOnKeyboardShown 若放行会重新置 true。
        isClipboardFresh = false
        evalAlwaysUiState()
    }

    /**
     * Binds the bar to the page on screen. The host calls this after a page was
     * shown, so the bar no longer depends on broadcast event ordering.
     */
    fun bindPage(page: InputPage?) {
        // Whether the bar is shown at all is the host's decision; here only its
        // contents are bound, so both happen in the same layout pass.
        val spec = page?.takeIf { it.showsBar }?.barSpec()
        if (spec == null) {
            barStateMachine.push(InputBarStateMachine.TransitionEvent.PageHidden)
            return
        }
        // Another page with a bar may have left its extra view behind; the
        // state machine only clears it when the bar leaves the tab state.
        tabUi.removeExternal()
        tabUi.setTitle(spec.title)
        tabUi.setBackButtonOnClickListener { navigator.back() }
        spec.external?.let { tabUi.addExternal(it, spec.showTitle) }
        barStateMachine.push(InputBarStateMachine.TransitionEvent.PageWithBarShown)
    }

    private val suggestionSize by lazy {
        Size(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(themedHeight))
    }

    private val directExecutor by lazy {
        Executor { it.run() }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean {
        val suggestions = response.inlineSuggestions
        if (suggestions.isEmpty()) {
            isInlineSuggestionPresent = false
            return true
        }
        var pinned: InlineSuggestion? = null
        val scrollable = mutableListOf<InlineSuggestion>()
        var extraPinnedCount = 0
        suggestions.forEach {
            if (it.info.isPinned) {
                if (pinned == null) {
                    pinned = it
                } else {
                    scrollable.add(extraPinnedCount++, it)
                }
            } else {
                scrollable.add(it)
            }
        }
        service.lifecycleScope.launch {
            alwaysUi.inlineSuggestionsUi.setPinnedView(
                pinned?.let { inflateInlineContentView(it) },
            )
        }
        service.lifecycleScope.launch {
            val views = scrollable.map { s ->
                service.lifecycleScope.async {
                    inflateInlineContentView(s)
                }
            }.awaitAll()
            alwaysUi.inlineSuggestionsUi.setScrollableViews(views)
        }
        isInlineSuggestionPresent = true
        evalAlwaysUiState()
        return true
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun inflateInlineContentView(suggestion: InlineSuggestion): InlineContentView? = suspendCancellableCoroutine { c ->
        // callback view might be null
        suggestion.inflate(context, suggestionSize, directExecutor) { v ->
            c.resume(v)
        }
    }

    /**
     * Seed the toolbar toggle buttons with the current value of their rime
     * options. Rime access stays here in the delegate: the buttons themselves
     * are pure views and only react to [updateButtonsStyle].
     */
    private fun syncToolbarOptionStates() {
        val options = alwaysUi.toggleOptions()
        if (options.isEmpty()) return
        rime.launchOnReady { api ->
            val states = options.associateWith { api.getRuntimeOption(it) }
            ContextCompat.getMainExecutor(context).execute {
                states.forEach { (option, enabled) ->
                    alwaysUi.updateButtonsStyle(option, enabled)
                }
            }
        }
    }

    override fun onRimeOptionUpdated(value: RimeMessage.OptionMessage.Data) {
        alwaysUi.updateButtonsStyle(value.option, value.value)
    }
}
