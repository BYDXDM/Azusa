/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.core

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.RectF
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.osfans.trime.R
import com.osfans.trime.ai.AiPredictionController
import com.osfans.trime.ai.AiTextActions
import com.osfans.trime.ai.AiWritingGateway
import com.osfans.trime.ai.AiWritingPrefs
import com.osfans.trime.api.LocalApiServer
import com.osfans.trime.core.InputContextRequest
import com.osfans.trime.core.KeyModifiers
import com.osfans.trime.core.KeyValue
import com.osfans.trime.core.RimeApi
import com.osfans.trime.core.RimeKeyMapping
import com.osfans.trime.core.RimeMessage
import com.osfans.trime.daemon.RimeConnection
import com.osfans.trime.daemon.RimeDaemon
import com.osfans.trime.data.clip.ClipboardHelper
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.prefs.PreferenceDelegate
import com.osfans.trime.data.prefs.PreferenceDelegateProvider
import com.osfans.trime.data.stats.TypedCharCounter
import com.osfans.trime.data.theme.ColorManager
import com.osfans.trime.data.theme.ThemeManager
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.ime.composition.CandidatesView
import com.osfans.trime.ime.feedback.InputFeedbackManager
import com.osfans.trime.ime.text.CorrectionPolicy
import com.osfans.trime.ime.text.EnglishCorrector
import com.osfans.trime.ime.text.EnglishInputBuffer
import com.osfans.trime.ime.text.EnglishSuggestion
import com.osfans.trime.ime.voice.VoiceInputController
import com.osfans.trime.ime.voice.VoicePermission
import com.osfans.trime.ime.voice.VoiceStartResult
import com.osfans.trime.receiver.RimeIntentReceiver
import com.osfans.trime.util.PackageNameCache
import com.osfans.trime.util.any
import com.osfans.trime.util.findSectionFrom
import com.osfans.trime.util.forceShowSelf
import com.osfans.trime.util.isLandscapeBySize
import com.osfans.trime.util.monitorCursorAnchor
import com.osfans.trime.util.styledFloat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import splitties.systemservices.clipboardManager
import splitties.systemservices.inputMethodManager
import timber.log.Timber

private const val SEND_ACTION_VERIFY_MS = 250L
private const val RETURN_AS_ENTER_MIGRATED_KEY = "return_key_as_enter_legacy_cleared_v2"

/** [輸入法][InputMethodService]主程序  */

open class TrimeInputMethodService : LifecycleInputMethodService() {
    private lateinit var rime: RimeConnection
    private val jobs = Channel<Job>(capacity = Channel.UNLIMITED)
    private var returnActionSeq = 0L
    private val virtualKeyCharacterMap by lazy { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD) }

    private val prefs = AppPrefs.defaultInstance()
    private lateinit var decorView: View
    private lateinit var contentView: FrameLayout
    private lateinit var lastKnownConfig: Configuration
    private var inputView: InputView? = null
    private var candidatesView: CandidatesView? = null

    /**
     * Set when the framework asked for the input view before the theme was ready.
     * [onCreateInputView] returned null then, and the window can stay up for the whole
     * session without asking again, which is exactly how the IME comes up after a reboot.
     */
    private var inputViewDeferred = false

    /** Bumped per editor; a view start queued for an older editor is dropped. */
    private var editorGeneration = 0

    /**
     * Editor state that [onStartInputView] could not hand to [InputView.startInput]
     * because the view did not exist yet. Replayed once the deferred view is built.
     */
    private var pendingEditorInfo: EditorInfo? = null
    private val navBarManager = NavigationBarManager()
    private val inputDeviceManager = InputDeviceManager { useVirtualKeyboard, useCandidatesView ->
        postRimeJob {
            setCandidatePagingMode(useCandidatesView)
        }
        currentInputConnection?.monitorCursorAnchor(useCandidatesView)
        val scope = themeScope ?: return@InputDeviceManager
        window.window?.let {
            navBarManager.evaluate(it, useVirtualKeyboard, scope.colors)
        }
    }
    private val rimeIntentReceiver = RimeIntentReceiver()

    private val pkgNameCache = PackageNameCache(this)

    private var lastCommittedText: String = ""

    /** 本地 HTTP API 服务；启动失败时为 null，不影响输入法本体。 */
    private var localApiServer: LocalApiServer? = null

    /**
     * 英文纠错缓冲。
     *
     * 英文模式下 Rime 对每个字母单独 CommitText（ascii_composer.cc:179），
     * commitText() 一次只拿到一个字符，所以需要攒成单词、到词边界再判断。
     * 逻辑见 EnglishInputBuffer。
     */
    private val englishBuffer = EnglishInputBuffer()

    private var composingText: String = ""

    /**
     * 输入会话代际：每次输入目标开始/结束都自增。
     *
     * 供延迟动作（删除键上滑「清空」等）在挂起返回后复核目标是否还是原来那个编辑框——
     * 延迟窗口内用户可能已经切到别的编辑框，此时继续操作 [currentInputConnection]
     * 会改到另一个编辑框的内容。
     */
    @Volatile
    var inputSessionId: Long = 0L
        private set

    private fun beginNewInputSession() {
        inputSessionId += 1L
    }

    /**
     * 语音输入控制器：按住语音键说话，松手把识别结果交给 [commitText] 上屏。
     *
     * 懒建：不用语音键的会话不会创建 Handler 和 SpeechRecognizer。
     */
    private var voiceInputController: VoiceInputController? = null

    private fun voiceController(): VoiceInputController = voiceInputController ?: VoiceInputController(
        context = this,
        // 识别结果走 commitText：不新起界面、不抢焦点，原地插进当前输入框
        onText = { text -> commitText(text) },
        onHint = { message -> showVoiceHint(message) },
    ).also { voiceInputController = it }

    /** 语音键按下：开始收音，并按结果给出可见提示。 */
    fun startVoiceInput() {
        val controller = voiceController()
        // 上一次是点按（免提模式）：这一次按下就是「结束」，不是开始新一轮
        if (controller.isHandsFree) {
            controller.stop()
            return
        }
        when (controller.start()) {
            VoiceStartResult.Started -> Unit

            VoiceStartResult.NoPermission -> promptVoicePermission()

            VoiceStartResult.Unavailable -> showVoiceHint("当前系统没有可用的语音识别引擎")

            // 上一轮还没收完：静默忽略，免得每按一下都弹一次提示
            VoiceStartResult.Busy -> Unit
        }
    }

    /** 语音键松手：停止收音，等最终结果上屏。长按说话路径传 allowHandsFree=false 避免误入免提。 */
    fun stopVoiceInput(allowHandsFree: Boolean = true) {
        voiceInputController?.stop(allowHandsFree)
    }

    /** 没有按压事件的转发路径（浮动窗口/符号面板）走这里：按下与松开的切换。 */
    fun toggleVoiceInput() {
        val controller = voiceController()
        if (controller.isActive) controller.stop() else startVoiceInput()
    }

    private fun showVoiceHint(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    /**
     * 没有录音权限时给一次可见提示。
     *
     * 输入法服务不能自己拉起系统运行时权限对话框（那必须由 Activity 发起），
     * 所以首次提示后直接跳到本应用的权限页；已经提示过就不再跳转、只留一句 Toast，
     * 满足「拒绝之后不要反复弹」。
     */
    private fun promptVoicePermission() {
        if (VoicePermission.wasPrompted(this)) {
            showVoiceHint("语音输入需要麦克风权限")
            return
        }
        VoicePermission.markPrompted(this)
        showVoiceHint("语音输入需要麦克风权限，正在打开设置")
        VoicePermission.openAppSettings(this)
    }

    private var cursorUpdateIndex = 0

    private val recreateInputViewPrefs: Array<PreferenceDelegate<*>> = arrayOf(
        prefs.keyboard.expandKeypressArea,
        prefs.keyboard.hideKeySymbol,
        prefs.keyboard.hideKeyHint,
        prefs.keyboard.hideInputBar,
        // 几何三件套：Keyboard 的几何量全是构造时的 val 快照，候选栏高度也只在建视图时
        // 读一次，所以改完必须整体重建 InputView + CandidatesView 才看得见。
        prefs.keyboard.keyboardHeightOverride,
        prefs.keyboard.keyGapOverride,
        prefs.keyboard.candidateBarHeightOverride,
        prefs.advanced.ignoreSystemGestureInsets,
    )

    private val themeScope: ThemeScope?
        get() = ColorManager.currentScope()

    @Keep
    private val recreateInputViewListener =
        PreferenceDelegate.OnChangeListener<Any> { _, _ ->
            themeScope?.let {
                replaceInputView(it)
                // 候选栏高度同时决定悬浮候选窗里每个候选的高度，那一份在
                // CandidatesView 里，不跟着换就只变一半。
                replaceCandidateView(it)
            }
        }

    @Keep
    private val recreateCandidatesViewListener =
        PreferenceDelegateProvider.OnChangeListener {
            themeScope?.let { replaceCandidateView(it) }
        }

    /**
     * The floating keyboard is switched in place, so the view does not have to
     * be rebuilt when the portrait preference changes.
     */
    @Keep
    private val floatingKeyboardListener =
        PreferenceDelegate.OnChangeListener<Boolean> { _, _ ->
            ContextCompat.getMainExecutor(this).execute {
                inputView?.updateFloatingMode()
            }
        }

    @Keep
    private val onThemeChangeListener =
        ThemeManager.OnThemeChangeListener {
            themeScope?.let { replaceInputViews(it) }
        }

    @Keep
    private val onColorChangeListener =
        ColorManager.OnColorChangeListener {
            ContextCompat.getMainExecutor(this).execute {
                // A scheme-only change restyles the tree in place; theme
                // switches rebuild it through onThemeChangeListener.
                val scope = themeScope ?: return@execute
                inputView?.refreshColors()
                candidatesView?.refreshColors()
                window.window?.let {
                    navBarManager.evaluate(it, inputDeviceManager.useVirtualKeyboard, scope.colors)
                }
            }
        }

    private fun postJob(
        scope: CoroutineScope,
        block: suspend () -> Unit,
    ): Job {
        val job = scope.launch(start = CoroutineStart.LAZY) { block() }
        jobs.trySend(job)
        return job
    }

    /**
     * Post a rime operation to [jobs] to be executed
     *
     * Unlike `rime.runOnReady` or `rime.launchOnReady` where
     * subsequent operations can start if the prior operation is not finished (suspended),
     * [postRimeJob] ensures that operations are executed sequentially.
     */
    fun postRimeJob(block: suspend RimeApi.() -> Unit) = postJob(rime.lifecycleScope) { rime.runOnReady(block) }

    /** 本地 HTTP API 用：当前输入视图（未创建时为 null）。 */
    val apiInputView: InputView?
        get() = inputView

    /** 本地 HTTP API 用：最近一次上屏文本的只读副本（只在主线程写）。 */
    val apiLastCommittedText: String
        get() = lastCommittedText

    /** 本地 HTTP API 用：Rime 是否已就绪；会话已销毁时按未就绪处理。 */
    val apiRimeReady: Boolean
        get() = runCatching { rime.run { isReady } }.getOrDefault(false)

    /**
     * Client app of an editor, or null while the state is shared: no session
     * then belongs to an app, so nothing about the editor is inspected.
     */
    private fun resolvePackageName(info: EditorInfo): String? {
        if (!prefs.general.sharedInputState.getValue().isPerApp()) return null
        val uid = currentInputBinding?.uid ?: 0
        val pkgName = info.packageName?.takeIf { it.isNotEmpty() }
            ?: pkgNameCache.forUid(uid)?.takeIf { it.isNotEmpty() }
            ?: "uid:$uid"
        return pkgName
    }

    private fun startInputView(
        info: EditorInfo,
        restarting: Boolean,
    ) {
        val view = inputView
        if (view != null) {
            view.startInput(info, restarting)
        } else {
            // The deferred view is still missing; keep the state so the editor
            // layout can be replayed once it exists.
            pendingEditorInfo = info
        }
    }

    private suspend fun updateRimeOption(api: RimeApi) {
        try {
            api.setRuntimeOption("soft_cursor", prefs.keyboard.useSoftCursor.getValue()) // 軟光標
        } catch (e: Exception) {
            Timber.e(e)
        }
    }

    private fun privateModeOf(capabilities: EditorCapabilities): Boolean = capabilities.shouldSkipLearning(prefs.general.respectPrivateInput.getValue())

    private fun registerReceiver() {
        val intentFilter =
            IntentFilter().apply {
                addAction(RimeIntentReceiver.ACTION_DEPLOY)
                addAction(RimeIntentReceiver.ACTION_SYNC_USER_DATA)
            }
        ContextCompat.registerReceiver(
            this,
            rimeIntentReceiver,
            intentFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onCreate() {
        rime = RimeDaemon.connect(javaClass.name)
        EnglishSuggestion.ensureLoaded(this)
        lifecycleScope.launch {
            jobs.consumeEach { it.join() }
        }
        lifecycleScope.launch {
            rime.run { messageFlow }.collect {
                handleRimeMessage(it)
            }
        }
        recreateInputViewPrefs.forEach {
            it.registerOnChangeListener(recreateInputViewListener)
        }
        prefs.floatingKeyboard.portraitFloat.registerOnChangeListener(floatingKeyboardListener)
        prefs.candidates.registerOnChangeListener(recreateCandidatesViewListener)
        // ensure theme and color managers are initialized after rime is ready
        lifecycleScope.launch {
            rime.runOnReady {
                ThemeManager.init(resources.configuration, resources.isLandscapeBySize())
                ThemeManager.addOnChangedListener(onThemeChangeListener)
                ColorManager.addOnChangedListener(onColorChangeListener)
                // Views must be created on the main thread; whenReady runs on the Rime scope.
                withContext(Dispatchers.Main.immediate) {
                    createDeferredInputViewIfNeeded()
                }
                // Rime 就绪后 ThemeScope 才可用。若 onCreateInputView 当时因
                // “ThemeScope is not ready yet”而推迟过（首次启用输入法即进入
                // 输入场景时必现），必须在这里补建输入视图，否则键盘永远空白。
                withContext(Dispatchers.Main.immediate) {
                    themeScope?.let { scope -> if (inputView == null) replaceInputViews(scope) }
                }
                // Rime 就绪意味着随包音效已同步到用户目录，此时才可安全激活
                InputFeedbackManager.ensureBundledPianoEffect()
            }
        }
        InputFeedbackManager.init(this)
        registerReceiver()
        super.onCreate()
        migrateLegacyReturnKeyAsEnterOnce()
        Timber.d("onCreate")
        decorView = window.window!!.decorView
        contentView = decorView.findViewById(android.R.id.content)
        // Rime 已就绪时 runOnReady 会同步回调，上面那次 replaceInputViews 早于
        // super.onCreate()、窗口还不存在而被推迟，这里窗口已就绪，补建输入视图。
        createDeferredInputViewIfNeeded()
        lastKnownConfig = Configuration(resources.configuration)
        localApiServer = LocalApiServer(this).also { it.start() }
    }

    private fun handleRimeMessage(it: RimeMessage<*>) {
        when (it) {
            is RimeMessage.CommitTextMessage -> {
                val text = it.data.text
                if (!text.isNullOrEmpty()) {
                    commitText(text)
                    // 上屏后交给 AI 联想；内部自带开关/Key 判断与防抖，不阻塞上屏。
                    AiPredictionController.onCommit(text)
                }
            }

            is RimeMessage.InlinePreeditMessage -> {
                updateComposingText(it.data)
            }

            is RimeMessage.KeyMessage ->
                it.data.let msg@{
                    if (it.isVirtual) {
                        when (it.value.value) {
                            RimeKeyMapping.RimeKey_Return -> {
                                val modifiers = it.modifiers
                                if (modifiers.shift || modifiers.ctrl || modifiers.alt || modifiers.meta) {
                                    sendDownUpKeyEvent(
                                        it.value.keyCode,
                                        modifiers.metaState or meta(
                                            alt = modifiers.alt,
                                            shift = modifiers.shift,
                                            ctrl = modifiers.ctrl,
                                            meta = modifiers.meta,
                                        ),
                                    )
                                } else {
                                    handleReturnKey()
                                }
                            }

                            else -> {
                                val keyCode = it.value.keyCode
                                // ASCII 可打印键（数字/字母/标点/空格）：Rime 不处理说明
                                // 当前没有候选可选（有候选时 selector 会消费数字键选词，
                                // 根本走不到这里），英文模式下 librime 也不处理字母键。
                                // 此时若把 KEYCODE_x 原样转发给目标 app，部分应用会整个
                                // 吞掉（MuMu 桌面搜索框实测数字键；UU 远程等串流应用拒收
                                // 真实按键事件，中文候选能发、数字英文打不进去）。
                                // 直接 commitText 走与中文相同的上屏通道更可靠，并顺带
                                // 进入字数统计与英文缓冲。判定逻辑见 AsciiKeyCommit。
                                val metaState =
                                    it.modifiers.metaState or meta(
                                        alt = it.modifiers.alt,
                                        shift = it.modifiers.shift,
                                        ctrl = it.modifiers.ctrl,
                                        meta = it.modifiers.meta,
                                    )
                                val inputType = currentInputEditorInfo?.inputType ?: InputType.TYPE_NULL
                                val resolvedText =
                                    resolveVirtualKeyCommitText(
                                        it.value.value,
                                        keyCode,
                                        it.modifiers,
                                        metaState,
                                        inputType,
                                    ) { code, meta ->
                                        virtualKeyCharacterMap.get(code, meta)
                                    }
                                val asciiFallback =
                                    if (inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL) {
                                        null
                                    } else {
                                        AsciiKeyCommit.charOrNull(
                                            value = it.value.value,
                                            ctrl = it.modifiers.ctrl,
                                            alt = it.modifiers.alt,
                                            meta = it.modifiers.meta,
                                        )?.toString()
                                    }
                                val commitStr = resolvedText ?: asciiFallback
                                if (commitStr != null) {
                                    commitText(commitStr)
                                } else if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                                    // recognized keyCode
                                    // 无修饰键的退格在远程桌面/串流类应用里会静默失效：它们的
                                    // InputConnection 收下按键事件（返回 true）却什么也不做。
                                    // 因此发送前先记下光标位置，发送后再读一次——位置没后退
                                    // 就说明「投递成功但没人处理」，改走文本接口。
                                    val ic = currentInputConnection
                                    val checkBackspace =
                                        keyCode == KeyEvent.KEYCODE_DEL && it.modifiers.metaState == 0
                                    val cursorBefore = if (checkBackspace) cursorPosition(ic) else -1
                                    val textBefore = if (checkBackspace && cursorBefore < 0) {
                                        ic?.getTextBeforeCursor(1, 0)?.toString()
                                    } else {
                                        null
                                    }
                                    // 无修饰键的退格只做一件事，绝不叠加：
                                    // 能读回光标或文本的 App 执行真实按键（这是它们的常规通道）；
                                    // 读不回来的正是远程桌面/串流（如 UU 远程）的转发输入框，
                                    // 它们的 sendKeyEvent 收下事件却不执行，只能走文本接口。
                                    // ⚠ 不能「先删再校验、没删掉就补按键」：deleteSurroundingText
                                    // 跨进程是异步的，紧接着读到的还是旧状态，会被误判成没删掉，
                                    // 于是又补一次按键——一次退格删掉两个字符。
                                    if (checkBackspace && EnglishSuggestion.onBackspace()) {
                                        refreshEnglishCandidates()
                                    }
                                    if (checkBackspace) {
                                        if (cursorBefore >= 0 || textBefore != null) {
                                            sendDownUpKeyEvent(
                                                keyCode,
                                                it.modifiers.metaState or meta(
                                                    alt = it.modifiers.alt,
                                                    shift = it.modifiers.shift,
                                                    ctrl = it.modifiers.ctrl,
                                                    meta = it.modifiers.meta,
                                                ),
                                            )
                                        } else {
                                            ic?.deleteSurroundingText(1, 0)
                                        }
                                    } else {
                                        sendDownUpKeyEvent(
                                            keyCode,
                                            it.modifiers.metaState or meta(
                                                alt = it.modifiers.alt,
                                                shift = it.modifiers.shift,
                                                ctrl = it.modifiers.ctrl,
                                                meta = it.modifiers.meta,
                                            ),
                                        )
                                    }
                                    if (it.modifiers.ctrl && keyCode == KeyEvent.KEYCODE_C) clearTextSelection()
                                } else {
                                    if (it.value.value > 0) {
                                        runCatching {
                                            commitText(Character.toString(it.value.value))
                                        }.getOrElse { t -> Timber.w(t, "Unhandled Virtual KeyEvent: $it") }
                                    } else {
                                        Timber.w("Unhandled Virtual KeyEvent: $it")
                                    }
                                }
                            }
                        }
                    } else {
                        // 硬件/实体按键路径（isVirtual = false，见 forwardKeyEvent）。
                        // 软键盘走 isVirtual = true 的分支，两者必须给出一致的上屏行为，
                        // 否则同一个字母在「点键盘」和「串流里敲键盘」下表现不同。
                        // Rime 没处理的可打印 ASCII 键同样改走 commitText：串流应用
                        // （UU 远程等）的 InputConnection 拒收真实按键事件，中文候选能发、
                        // 数字和英文却被吞掉，而 commitText 与中文走同一条通道。
                        val asciiChar = AsciiKeyCommit.charOrNull(
                            value = it.value.value,
                            ctrl = it.modifiers.ctrl,
                            alt = it.modifiers.alt,
                            meta = it.modifiers.meta,
                        )
                        val keyCode = it.value.keyCode
                        when {
                            asciiChar != null -> {
                                // 只在上屏时提交一次；release 事件不再重复插入。
                                if (!it.modifiers.release) commitText(asciiChar.toString())
                            }

                            keyCode != KeyEvent.KEYCODE_UNKNOWN -> {
                                // 无修饰键的退格与虚拟键分支保持同一套取舍：只做一件事。
                                // 能读回状态的 App 执行真实按键，读不回来的串流转发输入框
                                // 走文本接口。release 事件不再重复处理。
                                if (keyCode == KeyEvent.KEYCODE_DEL && it.modifiers.metaState == 0) {
                                    if (!it.modifiers.release) {
                                        if (EnglishSuggestion.onBackspace()) refreshEnglishCandidates()
                                        val delIc = currentInputConnection
                                        if (delIc?.getTextBeforeCursor(1, 0) != null) {
                                            sendDownKeyEvent(
                                                SystemClock.uptimeMillis(),
                                                keyCode,
                                                it.modifiers.metaState,
                                            )
                                        } else {
                                            delIc?.deleteSurroundingText(1, 0)
                                        }
                                    }
                                } else {
                                    val eventTime = SystemClock.uptimeMillis()
                                    if (it.modifiers.release) {
                                        sendUpKeyEvent(eventTime, keyCode, it.modifiers.metaState)
                                    } else {
                                        sendDownKeyEvent(eventTime, keyCode, it.modifiers.metaState)
                                    }
                                }
                            }

                            !it.modifiers.release && it.value.value > 0 -> {
                                runCatching {
                                    commitText(Character.toString(it.value.value))
                                }.getOrElse { t -> Timber.w(t, "Unhandled Rime KeyEvent: $it") }
                            }

                            else -> Timber.w("Unhandled Rime KeyEvent: $it")
                        }
                    }
                }

            is RimeMessage.DeployMessage -> {
                if (it.data == RimeMessage.DeployMessage.State.Success) {
                    // The deployment may have refreshed the current theme's artifact.
                    val themeId = ThemeManager.prefs.selectedTheme.getValue()
                    lifecycleScope.launch { ThemeManager.selectTheme(themeId) }
                }
            }

            else -> {}
        }
    }

    private fun replaceInputView(scope: ThemeScope): InputView {
        val newInputView = InputView(this, rime, scope)
        setInputView(newInputView)
        inputDeviceManager.setInputView(newInputView)
        inputView = newInputView
        return newInputView
    }

    private fun replaceCandidateView(scope: ThemeScope): CandidatesView {
        val newCandidatesView = CandidatesView(this, rime, scope)
        contentView.removeView(candidatesView)
        contentView.addView(newCandidatesView)
        inputDeviceManager.setCandidatesView(newCandidatesView)
        candidatesView = newCandidatesView
        if (decorLocationUpdated) {
            candidatesView?.updateCursorAnchor(anchorPosition, contentSize)
        } else {
            candidatesView?.updateCursorAnchor(contentSize)
        }
        return newCandidatesView
    }

    private fun replaceInputViews(scope: ThemeScope) {
        // ★ 服务窗口（SoftInputWindow）与 mInputFrame 都是 super.onCreate() 里才建好的。
        //   Rime 已就绪时 runOnReady 会**同步**回调，可能早于 super.onCreate()，
        //   此时 window 为 null，继续往下走会在「再次启用输入法」时崩溃：
        //     NullPointerException: Attempt to invoke virtual method
        //     'android.view.Window android.app.Dialog.getWindow()' on a null object reference
        //       at TrimeInputMethodService.replaceInputViews
        //   （setInputView 里的 contentView 也还是 lateinit 未初始化。）
        //   所以整个建视图流程推迟到 onCreate 末尾的 createDeferredInputViewIfNeeded()。
        val serviceWindow = window?.window
        if (serviceWindow == null) {
            Timber.d("window is not ready yet, deferring input view creation")
            inputViewDeferred = true
            return
        }
        navBarManager.evaluate(serviceWindow, inputDeviceManager.useVirtualKeyboard, scope.colors)
        replaceInputView(scope)
        replaceCandidateView(scope)
        // ★ currentInputEditorInfo 是框架属性，**在 onStartInput 之前为 null**。
        //   「Rime 就绪后补建输入视图」的时机可能早于 onStartInput（首次启用输入法
        //   即进入输入场景时），此时读 imeOptions 会 NPE。真机实测
        //   （HUAWEI ANA-TN00 / HarmonyOS 4.2 / API 31）直接进入崩溃循环：
        //     NullPointerException: Attempt to read from field
        //     'int android.view.inputmethod.EditorInfo.imeOptions' on a null object reference
        //       at InputView.updateEnterKeyLabel
        //       at TrimeInputMethodService.replaceInputViews
        //   回车键标签稍后由 onStartInput → InputView.startInput 补上，这里跳过即可。
        currentInputEditorInfo?.let { inputView?.updateEnterKeyLabel(it) }
    }

    /**
     * Builds the input view that [onCreateInputView] had to skip because the theme was
     * still loading. The framework already believes the input view is shown, so it will
     * not ask again while the window stays up — without this the window stays empty.
     */
    private fun createDeferredInputViewIfNeeded() {
        if (!inputViewDeferred) return
        val scope = themeScope ?: return
        inputViewDeferred = false
        Timber.d("Theme is ready, creating the deferred input view")
        replaceInputViews(scope)
        // An editor was already focused while the view was missing, so its state never
        // reached the view: without replaying it the keyboard would keep the default
        // layout instead of the one the editor asks for.
        pendingEditorInfo?.let { info ->
            pendingEditorInfo = null
            Timber.d("Replaying the editor state skipped while the view was missing")
            inputView?.startInput(info, restarting = false)
        }
        // The framework may have already laid the window out while the view was
        // missing, so ask it to re-evaluate instead of waiting for the next focus change.
        updateInputViewShown()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Built keyboards are rebuildable at any time, so any memory pressure is a good
        // moment to drop the ones that are not currently shown.
        inputView?.trimMemory()
    }

    override fun onDestroy() {
        localApiServer?.stop()
        localApiServer = null
        beginNewInputSession()
        InputFeedbackManager.destroy()
        inputView = null
        pendingEditorInfo = null
        recreateInputViewPrefs.forEach {
            it.unregisterOnChangeListener(recreateInputViewListener)
        }
        prefs.floatingKeyboard.portraitFloat.unregisterOnChangeListener(floatingKeyboardListener)
        prefs.candidates.unregisterOnChangeListener(recreateCandidatesViewListener)
        ThemeManager.removeOnChangedListener(onThemeChangeListener)
        ColorManager.removeOnChangedListener(onColorChangeListener)
        // 服务销毁是最后一道兜底：识别器若还活着，麦克风就仍被占着
        voiceInputController?.release()
        super.onDestroy()
        unregisterReceiver(rimeIntentReceiver)
        RimeDaemon.disconnect(javaClass.name)
    }

    /**
     * 一次性清理旧版本为 UU 远程引导开启的全局 raw Enter 偏好。
     * 只迁移一次：之后若用户主动再开该开关，显示侧与行为侧仍同步尊重它。
     */
    private fun migrateLegacyReturnKeyAsEnterOnce() {
        val sp = PreferenceManager.getDefaultSharedPreferences(this)
        val migrated = sp.getBoolean(RETURN_AS_ENTER_MIGRATED_KEY, false)
        if (EditorEnterAction.shouldClearLegacyReturnAsEnter(migrated, prefs.keyboard.returnKeyAsEnter.getValue())) {
            prefs.keyboard.returnKeyAsEnter.setValue(false)
        }
        if (!migrated) sp.edit().putBoolean(RETURN_AS_ENTER_MIGRATED_KEY, true).apply()
    }

    /**
     * 派发 SEND：performEditorAction 返回 true 不代表 App 真处理了（串流会假返回 true），
     * 但返回 true 后立刻同步读文本又会把异步清空输入框的正常 App 误判成「被吞」。
     * 因此只在返回 false 时立即回退；返回 true 时延迟 [SEND_ACTION_VERIFY_MS] 再核对文本。
     * 期间若有新输入（returnActionSeq 自增）或切换了 InputConnection，则放弃回退。
     */
    private fun dispatchSendAction(action: Int) {
        val ic = currentInputConnection
        if (ic == null) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            return
        }
        val seq = ++returnActionSeq
        val before = ic.getTextBeforeCursor(1, 0)?.toString()
        val handled = ic.performEditorAction(action)
        Timber.i("returnKey: send action=$action handled=$handled seq=$seq")
        if (!handled) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            return
        }
        lifecycleScope.launch {
            delay(SEND_ACTION_VERIFY_MS)
            if (seq != returnActionSeq || currentInputConnection !== ic) return@launch
            val after = ic.getTextBeforeCursor(1, 0)?.toString()
            val fallback = EditorEnterAction.shouldFallbackToEnter(true, before, after)
            Timber.i("returnKey: deferred send check seq=$seq before=[$before] after=[$after] fallback=$fallback")
            if (fallback) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
        }
    }

    /**
     * 发送不带 FLAG_SOFT_KEYBOARD、且 deviceId != -1 的 Enter，用于 Muse 只认硬件键盘回车发送的输入框。
     */
    /**
     * 发送不带 FLAG_SOFT_KEYBOARD、且 deviceId != -1 的 Enter，用于 Muse 只认硬件键盘回车发送的输入框。
     * （与 571957a 真机实测通过实现保持逐字节一致：设备 id 默认 0、只排除 VIRTUAL_KEYBOARD。）
     */
    private fun sendHardwareStyleEnter(ic: InputConnection): Boolean {
        var deviceId = 0
        for (id in InputDevice.getDeviceIds()) {
            if (id == KeyCharacterMap.VIRTUAL_KEYBOARD) continue
            val device = InputDevice.getDevice(id) ?: continue
            if (device.supportsSource(InputDevice.SOURCE_KEYBOARD)) {
                deviceId = id
                break
            }
        }
        val downTime = SystemClock.uptimeMillis()
        val down =
            KeyEvent(
                downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER,
                0, 0, deviceId, 28, 0, InputDevice.SOURCE_KEYBOARD,
            )
        val up =
            KeyEvent(
                downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER,
                0, 0, deviceId, 28, 0, InputDevice.SOURCE_KEYBOARD,
            )
        val downSent = ic.sendKeyEvent(down)
        val upSent = ic.sendKeyEvent(up)
        Timber.i("returnKey: hardware-style enter down=$downSent up=$upSent deviceId=$deviceId")
        return downSent && upSent
    }

    private fun handleReturnKey() {
        // 回车结束当前英文词：清掉英文联想的前缀与候选。
        val hadSuggestions = EnglishSuggestion.isActive
        EnglishSuggestion.reset()
        if (hadSuggestions) refreshEnglishCandidates()
        val info =
            currentInputEditorInfo ?: run {
                Timber.i("returnKey: no EditorInfo -> raw ENTER")
                sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                return
            }
        val spec =
            EditorEnterAction.resolve(
                inputType = info.inputType,
                imeOptions = info.imeOptions,
                actionId = info.actionId,
                actionLabel = info.actionLabel,
                returnAsEnter = prefs.keyboard.returnKeyAsEnter.getValue(),
            )
        Timber.i(
            "returnKey: spec=$spec inputType=0x${info.inputType.toString(16)}" +
                " imeOptions=0x${info.imeOptions.toString(16)} actionId=${info.actionId}",
        )
        val action = spec.editorAction
        if (action == null) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            return
        }
        val ic = currentInputConnection
        if (ic == null) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            return
        }
        if (EditorEnterAction.shouldSendHardwareEnter(info.packageName, spec.isSendAttempt)) {
            if (!sendHardwareStyleEnter(ic)) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
            return
        }
        if (spec.isSendAttempt) {
            dispatchSendAction(action)
        } else {
            val handled = ic.performEditorAction(action)
            if (!handled) {
                Timber.i("returnKey: action $action rejected -> raw ENTER")
                sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
        }
    }

    /**
     * https://github.com/fcitx5-android/fcitx5-android/blob/fe3a618c8fd18842305d2f8ec2880fcc67ec1679/app/src/main/java/org/fcitx/fcitx5-android/input/FcitxInputMethodService.kt#L523-#L547
     */
    
    override fun onConfigurationChanged(newConfig: Configuration) {
        // 用 discardComposition 而不是 clearComposition：后者只清 Rime 内部组合段，
        // predictor 会在旋转后把「联想伪组合段」重建出来；前者才是彻底丢弃，且它
        // 带 forwardToClient = false，不会把 Escape 发给客户端。
        postRimeJob { discardComposition() }
        // 旋转后必须重建配色表，否则横屏仍用竖屏那张背景图。
        // 这里也调一次而不只依赖 Application 的回调：输入法服务一定收得到，
        // 重复调用由 ColorManager 内部的方向比较挡掉。
        ColorManager.onConfigurationChanged(newConfig, resources.isLandscapeBySize())
        val keyboardUiModeMask = ActivityInfo.CONFIG_KEYBOARD or
            ActivityInfo.CONFIG_KEYBOARD_HIDDEN or
            ActivityInfo.CONFIG_UI_MODE
        val diff = lastKnownConfig.diff(newConfig)
        Timber.d("onConfigurationChanged diff=$diff")
        if (diff and keyboardUiModeMask != diff) {
            super.onConfigurationChanged(newConfig)
        }
        lastKnownConfig.setTo(newConfig)
    }

    private val contentSize = floatArrayOf(0f, 0f)
    private val decorLocation = floatArrayOf(0f, 0f)
    private val decorLocationInt = intArrayOf(0, 0)
    private var decorLocationUpdated = false

    /** The back key collapsed the expanded candidates, so its release is ours too. */
    private var backKeyConsumed = false

    private fun updateDecorLocation() {
        contentSize[0] = contentView.width.toFloat()
        contentSize[1] =
            if (inputDeviceManager.useVirtualKeyboard && inputView?.isFloatingKeyboardActive != true) {
                inputViewLocation[1].toFloat()
            } else {
                contentView.height.toFloat()
            }
        decorView.getLocationOnScreen(decorLocationInt)
        decorLocation[0] = decorLocationInt[0].toFloat()
        decorLocation[1] = decorLocationInt[1].toFloat()
        // contentSize and decorLocation can be completely wrong,
        // when measuring right after the very first onStartInputView() of an IMS' lifecycle
        if (contentSize[0] > 0 && contentSize[1] > 0) {
            decorLocationUpdated = true
        }
    }

    private val anchorPosition = RectF()

    override fun onUpdateCursorAnchorInfo(info: CursorAnchorInfo) {
        val bounds = info.getCharacterBounds(0)
        // update anchorPosition
        if (bounds == null) {
            // composing is disabled in target app or trime settings
            // use the position of the insertion marker instead
            anchorPosition.top = info.insertionMarkerTop
            anchorPosition.left = info.insertionMarkerHorizontal
            anchorPosition.bottom = info.insertionMarkerBottom
            anchorPosition.right = info.insertionMarkerHorizontal
        } else {
            // for different writing system (e.g. right to left languages),
            // we have to calculate the correct RectF
            val horizontal = if (candidatesView?.layoutDirection == View.LAYOUT_DIRECTION_RTL) bounds.right else bounds.left
            anchorPosition.top = bounds.top
            anchorPosition.left = horizontal
            anchorPosition.bottom = bounds.bottom
            anchorPosition.right = horizontal
        }
        if (!decorLocationUpdated) {
            updateDecorLocation()
        }
        if (anchorPosition.any(Float::isNaN)) {
            candidatesView?.updateCursorAnchor(contentSize)
            return
        }
        info.matrix.mapRect(anchorPosition)
        val (dX, dY) = decorLocation
        anchorPosition.offset(-dX, -dY)
        candidatesView?.updateCursorAnchor(anchorPosition, contentSize)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(
            oldSelStart,
            oldSelEnd,
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd,
        )
        cursorUpdateIndex += 1
        handleCursorUpdate(newSelStart, newSelEnd, candidatesStart, candidatesEnd, cursorUpdateIndex)
        inputView?.updateSelection(newSelStart, newSelEnd)
    }

    private fun handleCursorUpdate(
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
        updateIndex: Int,
    ) {
        if (newSelStart != newSelEnd) return
        if (candidatesStart == candidatesEnd) return
        if (newSelStart in candidatesStart..candidatesEnd) {
            val position = newSelStart - candidatesStart
            if (position != composingText.length) {
                postRimeJob {
                    if (updateIndex != cursorUpdateIndex) return@postRimeJob
                    Timber.d("handleCursorUpdate: move rime cursor to $position")
                    moveCursorPos(position)
                }
            }
        } else {
            Timber.d("handleCursorUpdate: clear composition")
            postRimeJob {
                clearComposition()
            }
        }
    }

    private val inputViewLocation = intArrayOf(0, 0)
    private val floatingKeyboardBounds = Rect()

    val isFloatingKeyboardActive: Boolean
        get() = inputView?.isFloatingKeyboardActive == true

    /**
     * Re-evaluates the IME window insets. A floating keyboard moves without
     * changing the window size, so a layout pass is needed for the system to
     * pick up the new touchable region.
     */
    fun requestInputViewInsetsUpdate() {
        decorLocationUpdated = false
        inputView?.requestLayout()
    }

    fun requestFloatingMode(floating: Boolean) {
        inputView?.setFloatingMode(floating)
    }

    override fun onComputeInsets(outInsets: Insets) {
        val view = inputView
        val hasFloatingBounds =
            inputDeviceManager.useVirtualKeyboard &&
                view?.getFloatingKeyboardBounds(floatingKeyboardBounds) == true &&
                !floatingKeyboardBounds.isEmpty
        if (hasFloatingBounds) {
            // The card is an overlay: reporting no covered area keeps the app
            // from panning while the card is dragged. Only the card and any
            // visible popup are touchable.
            outInsets.apply {
                contentTopInsets = decorView.height
                visibleTopInsets = decorView.height
                touchableInsets = Insets.TOUCHABLE_INSETS_REGION
                touchableRegion.set(floatingKeyboardBounds)
            }
        } else if (inputDeviceManager.useVirtualKeyboard) {
            view?.keyboardView?.getLocationInWindow(inputViewLocation)
            outInsets.apply {
                contentTopInsets = inputViewLocation[1]
                visibleTopInsets = inputViewLocation[1]
                touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
            }
        } else {
            val n = decorView.findViewById<View>(android.R.id.navigationBarBackground)?.height ?: 0
            val h = decorView.height - n
            outInsets.apply {
                contentTopInsets = h
                visibleTopInsets = h
                touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
            }
        }
    }

    // always show InputView since we delegate CandidatesView's visibility to it
    @SuppressLint("MissingSuperCall")
    override fun onEvaluateInputViewShown() = true

    fun superEvaluateInputViewShown() = super.onEvaluateInputViewShown()

    override fun onCreateInputView(): View? {
        Timber.d("onCreateInputView")
        val scope = themeScope
        if (scope == null) {
            Timber.w("ThemeScope is not ready yet; deferring input view creation")
            inputViewDeferred = true
            return null
        }
        replaceInputViews(scope)
        // We will call `setInputView` by ourselves. This is fine.
        return null
    }

    override fun setInputView(view: View) {
        super.setInputView(view)
        val inputArea = contentView.findViewById<FrameLayout>(android.R.id.inputArea)
        inputArea.updateLayoutParams<ViewGroup.LayoutParams> {
            height = ViewGroup.LayoutParams.MATCH_PARENT
        }
        view.updateLayoutParams<ViewGroup.LayoutParams> {
            height = ViewGroup.LayoutParams.MATCH_PARENT
        }
    }

    override fun onConfigureWindow(
        win: Window,
        isFullscreen: Boolean,
        isCandidatesOnly: Boolean,
    ) {
        win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onStartInput(
        attribute: EditorInfo,
        restarting: Boolean,
    ) {
        composingText = ""
        beginNewInputSession()
        // 进入编辑框先丢弃上一个编辑框残留的缓冲，**不 flush**：
        // 一 flush 就会把 A 编辑框里打了一半的词改写进 B（跨框误改）。
        englishBuffer.clear()
        EnglishSuggestion.reset()
        // 纠错许可随编辑框走：密码、可见密码、Web/数字密码及禁止建议的字段一律关闭。
        EnglishCorrector.inputAllowsCorrection =
            CorrectionPolicy.allowsCorrection(attribute.inputType, attribute.imeOptions)
        Timber.d("onStartInput: restarting=$restarting")
        editorGeneration++
        val capabilities = EditorCapabilities.fromEditorInfo(attribute)
        val isNullType = capabilities.isNullInputType
        val pkgName = resolvePackageName(attribute)
        val privateMode = privateModeOf(capabilities)
        postRimeJob {
            // 新编辑框一律丢弃上一轮残留（含预测插件造的「联想」伪组合段），
            // 否则候选栏会挂着上一处的「请问」「我们」。
            // 必须走 discardComposition 而不是 processKey(Escape)：后者会把 ESC 转发成客户端按键，
            // 华为文件管理收到 ESC 当「退出」，一获得输入焦点就自己 finish 弹回桌面。
            discardComposition()
            activateSession(InputContextRequest(pkgName, privateMode))
            if (restarting) {
                // when input restarts in the same editor, clear previous composition
                clearComposition()
            }
            setNullInputType(isNullType)
        }
    }

    override fun onFinishInput() {
        beginNewInputSession()
        super.onFinishInput()
    }

    private val inlineSuggestions by prefs.general.inlineSuggestions

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        if (!inlineSuggestions || !inputDeviceManager.useVirtualKeyboard) return null
        val colors = themeScope?.colors ?: return null
        return InlineSuggestions.createRequest(this, colors)
    }

    @SuppressLint("NewApi")
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (!inputDeviceManager.useVirtualKeyboard) return false
        return inputView?.handleInlineSuggestions(response) == true
    }

    override fun onStartInputView(
        attribute: EditorInfo,
        restarting: Boolean,
    ) {
        Timber.d("onStartInputView: restarting=$restarting")

        // 用户从别的输入法切回来 → 给一次切换引导（用户要求每次都给，不节流）
        if (ImeSwitchHint.consumeSwitchedAway()) {
            android.widget.Toast.makeText(this, getString(R.string.ime_switch_hint), android.widget.Toast.LENGTH_LONG).show()
        }
        // A previous startup may have been refused before the storage became reachable
        // (for example right after a reboot); this is the point where trying again is
        // both cheap and most likely to succeed.
        RimeDaemon.ensureRimeStarted()
        InputFeedbackManager.startInput()
        // 切换输入目标：丢掉上一个编辑框残留的英文缓冲，
        // 否则 A 应用里打了一半的词会跑到 B 应用里去纠错。
        englishBuffer.clear()
        EnglishSuggestion.reset()
        EnglishCorrector.inputAllowsCorrection =
            CorrectionPolicy.allowsCorrection(attribute.inputType, attribute.imeOptions)
        val pkgName = resolvePackageName(attribute)
        val privateMode = privateModeOf(EditorCapabilities.fromEditorInfo(attribute))
        val request = InputContextRequest(pkgName, privateMode)
        postRimeJob {
            activateSession(request)
            updateRimeOption(this)
            // 覆盖"进入输入框时已经是英文模式"的场景：
            // 此时不会触发 OptionMessage，得主动查一次。
            EnglishCorrector.enabled = statusCached.isAsciiMode
            EnglishSuggestion.setAsciiMode(statusCached.isAsciiMode)
        }
        val (useVirtualKeyboard, useCandidatesView) =
            inputDeviceManager.evaluateOnStartInputView(attribute, this)
        if (useVirtualKeyboard) {
            if (rime.run { isSessionPending(pkgName) && isReady }) {
                // [InputView.startInput] reads the active session (it picks the
                // keyboard by schema), so it must not run before the switch. The
                // switch is repeated here because [attribute] need not name the
                // same app as the one [onStartInput] saw, especially in browsers.
                // While rime is not ready the queue is parked, so start now
                // instead of leaving the window empty.
                val generation = editorGeneration
                postRimeJob {
                    activateSession(request)
                    withContext(Dispatchers.Main) {
                        if (generation == editorGeneration) startInputView(attribute, restarting)
                    }
                }
            } else {
                startInputView(attribute, restarting)
            }
            // 复制通常发生在键盘收起时，只靠 onPrimaryClipChanged 的回调会因建议条超时、
            // 或输入法进程当时没起来而漏掉；键盘一出现就补读一次系统剪贴板。
            ClipboardHelper.syncOnKeyboardShown()
        }
        if (useCandidatesView) {
            if (currentInputConnection?.monitorCursorAnchor() != true) {
                if (!decorLocationUpdated) {
                    updateDecorLocation()
                }
                // anchor CandidatesView to bottom-left corner in case InputConnection does not
                // support monitoring CursorAnchorInfo
                candidatesView?.updateCursorAnchor(contentSize)
            }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        Timber.d("onFinishInputView: finishingInput=$finishingInput")
        beginNewInputSession()
        returnActionSeq++
        // 键盘收起时语音不能还在后台录音：取消本次识别并释放识别器
        voiceInputController?.cancel()
        ClipboardHelper.onKeyboardHidden()
        // 没有空格/标点收尾的最后一个词，也要在离开输入框前结算。
        englishBuffer.flush()?.let { applyCorrection(it) }
        englishBuffer.clear()
        editorGeneration++
        decorLocationUpdated = false
        inputView?.onInputViewHidden()
        inputView?.dismissCandidateActionMenu()
        candidatesView?.dismissCandidateActionMenu()
        inputDeviceManager.onFinishInputView()
        currentInputConnection?.apply {
            finishComposingText()
            monitorCursorAnchor(false)
        }
        composingText = ""
        postRimeJob {
            // 与 onStartInput 同理：先 Escape 再 clear，否则 predictor 见组合段为空会用
            // commit_history 重建「联想」伪组合段，键盘收起后候选栏仍挂着「请问」「我们」。
            // 同样不能把 ESC 转发给客户端，见 onStartInput 的注释。
            discardComposition()
        }
        InputFeedbackManager.finishInput()
    }

    /**
     * 当前是否有未上屏的预编辑（拼音编码）。
     * 供退格「未上屏时一次清空全部拼音」判断用。
     */
    fun hasComposition(): Boolean = composingText.isNotEmpty()

    fun commitText(text: String) {
        returnActionSeq++
        val ic = currentInputConnection ?: return

        // 英文纠错必须在词边界字符上屏前执行：
        // 空格/标点一旦先提交，光标左侧就会变成「原词 + 边界字符」，
        // 光标安全校验无法再确认原词，纠错会被跳过。
        // 字母本身只会让缓冲增长，不会立即产生 correction。
        englishBuffer.onCommit(text)?.let { applyCorrection(it) }

        // when composing text equals commit content, finish composing text as-is
        if (composingText.isNotEmpty() && composingText == text) {
            ic.finishComposingText()
        } else {
            ic.commitText(text, 1)
        }
        lastCommittedText = text
        composingText = ""
        // 每日字数统计：commitText 是所有上屏文本的唯一收口点
        // （拼音候选、直接上屏的标点、成对符号都从这里过）。
        TypedCharCounter.record(this, text)
        InputFeedbackManager.textCommitSpeak(text)
        // 符号面板里「, . ? !」这类键在主题里是 send 值，会被解析成 10000+ 的符号码
        // （KeyAction.kt:210-216 只填 code、text 留空），既不进 onText 也不是标准键码，
        // 两条返回钩子都到不了。commitText 是所有上屏文本的唯一收口点，这里补一次；
        // 非符号页时 returnFromSymbolsAfterCommit 的守卫直接返回 false。
        inputView?.returnFromSymbolsAfterCommit(text)
        // 英文联想：按已上屏的字母累积前缀；候选列表变了就刷新候选栏。
        if (EnglishSuggestion.onCommitted(text)) refreshEnglishCandidates()
    }

    /** 刷新候选栏（英文联想候选在 UI 侧替换 Rime 给出的候选列表）。 */
    private fun refreshEnglishCandidates() {
        rime.runIfReady { refreshCandidates() }
    }

    /**
     * 英文联想候选被点击：把补全的后缀补上屏。返回 true 表示这次点击是英文联想候选。
     */
    fun completeEnglishSuggestion(index: Int): Boolean {
        val suffix = EnglishSuggestion.pick(index) ?: return false
        val ic = currentInputConnection ?: return false
        ic.commitText(suffix, 1)
        lastCommittedText = suffix
        TypedCharCounter.record(this, suffix)
        // 纠错缓冲里还留着已输入的前缀字母；补全后这个词已经完整，清掉免得词边界时误改。
        englishBuffer.clear()
        refreshEnglishCandidates()
        return true
    }

    /**
     * AI 润色 / 续写的输入法侧实现：这里只碰 [android.view.inputmethod.InputConnection]，
     * 文本判定与网络请求都在 [AiTextActions]（纯逻辑，有 JVM 单测）。
     */
    private val aiTextHost = object : AiTextActions.Host {
        override fun readBeforeCursor(maxChars: Int): String? = currentInputConnection?.getTextBeforeCursor(maxChars, 0)?.toString()

        override fun replaceBeforeCursor(expected: String, replacement: String) {
            val ic = currentInputConnection ?: return
            // 二次确认光标前仍是请求时那段文本，绝不覆盖用户新打的字。
            if (ic.getTextBeforeCursor(expected.length, 0)?.toString() != expected) {
                Timber.d("AI polish: text changed before apply, skip")
                return
            }
            ic.beginBatchEdit()
            ic.deleteSurroundingText(expected.length, 0)
            ic.commitText(replacement, 1)
            ic.endBatchEdit()
        }
    }

    /** 长按候选栏空白处触发：把光标前这段话交给 AI 改写，成功则原地替换。 */
    fun runAiPolish() {
        if (hasComposition()) return
        lifecycleScope.launch {
            AiTextActions.polish(aiTextHost, AiWritingPrefs.polishEntranceVisible(), AiWritingGateway)
        }
    }

    /**
     * 长按候选词触发续写：候选回主线程交给调用方列出来，用户点了才上屏。
     * 空结果（失败 / 没内容）时什么都不做。
     */
    fun runAiContinuation(onSuggestions: (List<String>) -> Unit) {
        if (hasComposition()) return
        lifecycleScope.launch {
            val suggestions = AiTextActions.continuation(
                aiTextHost,
                AiWritingPrefs.continuationEntranceVisible(),
                AiWritingGateway,
            )
            if (suggestions.isNotEmpty()) onSuggestions(suggestions)
        }
    }

    /**
     * 快捷符号（键帽滑动出的 ASCII 标点，如 B 键上滑的 ':'）直接上屏半角单字符。
     *
     * 不能把这些键码发给 Rime 的标点处理器：Punctuator 收键后 PushInput 把符号塞进
     * 原始输入，再靠「末段已是翻译完的 punct 段」才自动提交；在句首预测条、组词中
     * 等瞬态下该条件不成立，符号就滞留在组词里——表现为挂在候选栏末尾等二次确认
     * （打 ： 有概率不上屏）。与全角符号的 onText 路径同款待遇：先结清组词再上屏。
     */
    fun commitQuickSymbol(text: String) {
        postRimeJob {
            if (statusCached.isComposing) commitComposition()
            this@TrimeInputMethodService.commitText(text)
            inputView?.returnFromSymbolsAfterCommit(text)
        }
    }

    /**
     * 成对符号提交：一次上屏 open+close，并把光标移到两者之间。
     * 仅在「没有未上屏的预编辑、没有选区、光标后没有内容」时使用；
     * 任一条件不满足就返回 false，调用方回退为普通单字上屏。
     */
    fun commitPairedText(
        open: String,
        close: String,
    ): Boolean {
        val ic = currentInputConnection ?: return false
        // 还有未上屏的预编辑时不能插：commitText 会把括号压到组词串前面，
        // 拼音随后上屏就成了「（）汉字」这种错位结果。调用方已拦一次，这里是兜底。
        if (hasComposition()) return false
        // 有选区时也不能插：commitText 会用 "()" 顶掉用户选中的内容，等于删字。
        if (!ic.getSelectedText(0).isNullOrEmpty()) return false
        val after = ic.getTextAfterCursor(1, 0)
        if (!after.isNullOrEmpty()) return false
        // 一次提交整对再显式 setSelection：不依赖会被吞的 DPAD 按键，也不在 batch 里连写两次。
        return PairedTextCommit.commit(
            open = open,
            close = close,
            beginBatch = { ic.beginBatchEdit() },
            endBatch = { ic.endBatchEdit() },
            commitText = { text, ncp -> ic.commitText(text, ncp) },
            setSelection = { start, end -> ic.setSelection(start, end) },
            currentAbsCursor = { currentAbsCursor(ic) },
        )
    }

    /** 绝对光标位置：按 AOSP ExtractedText 定义真实位置是 startOffset + selectionStart。 */
    private fun currentAbsCursor(ic: InputConnection): Int? = runCatching {
        val et = ic.getExtractedText(ExtractedTextRequest(), 0)
        if (et != null && et.selectionStart >= 0) et.startOffset + et.selectionStart else null
    }.getOrNull()

    /**
     * 执行一次英文纠错：删掉已上屏的原词，重新输入正确的。
     *
     * 用 deleteSurroundingText 而非循环发退格键，避免触发编辑器
     * 的按键监听、也快得多。
     *
     * 安全前提：deleteSurroundingText 删的是**光标左侧**的字符。
     * 如果用户中途移动了光标（或点了别处），删掉的可能不是我们想删的词。
     * 所以这里先确认原词位于光标左侧末尾，且原词前不是 ASCII 字母；
     * 对不上就放弃纠错。宁可漏纠，绝不能删错用户的内容。
     */
    private fun applyCorrection(result: EnglishInputBuffer.Result) {
        // 兜底复核：任何路径把纠错动作送到这里，只要当前编辑框不允许就原地放弃，
        // 既不改写内容，也不会把密码/敏感字段的内容写进日志。
        if (!EnglishCorrector.active) return
        val ic = currentInputConnection ?: return
        val original = result.original
        // 多取一个字符，检查原词前面是否仍在一个更长的英文单词中。
        val before = getTextAroundCursor(original.length + 1, before = true) ?: return
        val preceding = before.dropLast(original.length).lastOrNull()
        if (!before.endsWith(original) || preceding?.isLetter() == true) {
            Timber.d("English corrector skipped: cursor context mismatch (%s != %s)", before, original)
            return
        }
        ic.beginBatchEdit()
        try {
            ic.deleteSurroundingText(result.backspaces, 0)
            ic.commitText(result.replacement, 1)
        } finally {
            ic.endBatchEdit()
        }
        lastCommittedText = result.replacement
        Timber.d("English corrector applied: -%d +%s", result.backspaces, result.replacement)
    }

    /**
     * Constructs a meta state integer flag which can be used for setting the `metaState` field when sending a KeyEvent
     * to the input connection. If this method is called without a meta modifier set to true, the default value `0` is
     * returned.
     *
     * @param ctrl Set to true to enable the CTRL meta modifier. Defaults to false.
     * @param alt Set to true to enable the ALT meta modifier. Defaults to false.
     * @param shift Set to true to enable the SHIFT meta modifier. Defaults to false.
     *
     * @return An integer containing all meta flags passed and formatted for use in a [KeyEvent].
     */
    fun meta(
        alt: Boolean = false,
        ctrl: Boolean = false,
        shift: Boolean = false,
        meta: Boolean = false,
        sym: Boolean = false,
    ): Int {
        var metaState = 0
        if (alt) metaState = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        if (ctrl) metaState = metaState or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        if (shift) metaState = metaState or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        if (meta) metaState = metaState or KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
        if (sym) metaState = metaState or KeyEvent.META_SYM_ON
        return metaState
    }

    /**
     * 目标编辑框的光标位置，拿不到时返回 -1。
     *
     * 用于判断一次按键是否真的产生了效果：远程桌面/串流类应用的 InputConnection
     * 会收下按键事件并返回 true，却不做任何修改，只看返回值无法区分。
     */
    private fun cursorPosition(ic: InputConnection?): Int = runCatching { ic?.getExtractedText(ExtractedTextRequest(), 0)?.selectionStart ?: -1 }
        .getOrDefault(-1)

    private fun sendDownKeyEvent(
        eventTime: Long,
        keyEventCode: Int,
        metaState: Int = 0,
    ): Boolean {
        val ic = currentInputConnection ?: return false
        return ic.sendKeyEvent(
            KeyEvent(
                eventTime,
                eventTime,
                KeyEvent.ACTION_DOWN,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                InputDevice.SOURCE_KEYBOARD,
            ),
        )
    }

    private fun sendUpKeyEvent(
        eventTime: Long,
        keyEventCode: Int,
        metaState: Int = 0,
    ): Boolean {
        val ic = currentInputConnection ?: return false
        return ic.sendKeyEvent(
            KeyEvent(
                eventTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                InputDevice.SOURCE_KEYBOARD,
            ),
        )
    }

    /**
     * Same as [InputMethodService.sendDownUpKeyEvents] but also allows to set meta state.
     *
     * @param keyEventCode The key code to send, use a key code defined in Android's [KeyEvent].
     * @param metaState Flags indicating which meta keys are currently pressed.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun sendDownUpKeyEvent(
        keyEventCode: Int,
        metaState: Int = meta(),
    ): Boolean {
        val eventTime = SystemClock.uptimeMillis()
        if (metaState and KeyEvent.META_ALT_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT)
        }
        if (metaState and KeyEvent.META_CTRL_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT)
        }
        if (metaState and KeyEvent.META_SHIFT_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT)
        }
        if (metaState and KeyEvent.META_META_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_META_LEFT)
        }
        if (metaState and KeyEvent.META_SYM_ON != 0) {
            sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SYM)
        }
        // 主键 down 事件的投递结果必须如实返回：远程桌面/串流类应用（如 UU 远程）的
        // InputConnection 会拒收真实按键事件，调用方只有拿到 false 才能退回到
        // deleteSurroundingText 这类文本接口（见 handleRimeMessage 的 KEYCODE_DEL 分支）。
        val delivered = sendDownKeyEvent(eventTime, keyEventCode, metaState)
        sendUpKeyEvent(eventTime, keyEventCode, metaState)
        if (metaState and KeyEvent.META_SYM_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SYM)
        }
        if (metaState and KeyEvent.META_META_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_META_LEFT)
        }
        if (metaState and KeyEvent.META_SHIFT_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT)
        }
        if (metaState and KeyEvent.META_CTRL_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT)
        }
        if (metaState and KeyEvent.META_ALT_ON != 0) {
            sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT)
        }
        return delivered
    }

    private fun forwardKeyEvent(event: KeyEvent): Boolean {
        val keyVal = KeyValue.fromKeyEvent(event)
        if (keyVal.value != RimeKeyMapping.RimeKey_VoidSymbol) {
            val modifiers = KeyModifiers.fromKeyEvent(event)
            postRimeJob {
                processKey(keyVal, modifiers, isVirtual = false)
            }
            return true
        }
        Timber.d("Skipped KeyEvent: $event")
        return false
    }

    override fun onKeyDown(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && inputView?.handleBackPressed() == true) {
            backKeyConsumed = true
            return true
        }
        if (inputDeviceManager.evaluateOnKeyDown(event, this)) {
            decorLocationUpdated = false
            forceShowSelf()
        }
        return forwardKeyEvent(event) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean {
        // Rime must not see a release whose press was consumed above.
        if (keyCode == KeyEvent.KEYCODE_BACK && backKeyConsumed) {
            backKeyConsumed = false
            return true
        }
        return forwardKeyEvent(event) || super.onKeyUp(keyCode, event)
    }

    // Added in API level 14, deprecated in 29
    // it's needed because editors still use it even on API 36
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onViewClicked(focusChanged: Boolean) {
        super.onViewClicked(focusChanged)
        inputDeviceManager.evaluateOnViewClicked(this)
    }

    @RequiresApi(34)
    override fun onUpdateEditorToolType(toolType: Int) {
        super.onUpdateEditorToolType(toolType)
        inputDeviceManager.evaluateOnUpdateEditorToolType(toolType, this)
    }

    fun switchToPrevIme() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                switchToPreviousInputMethod()
            } else {
                @Suppress("DEPRECATION")
                inputMethodManager.switchToLastInputMethod(window.window!!.attributes.token)
            }
        } catch (e: Exception) {
            Timber.e(e, "Unable to switch to the previous IME.")
            inputMethodManager.showInputMethodPicker()
        }
    }

    fun switchToNextIme() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                switchToNextInputMethod(false)
            } else {
                @Suppress("DEPRECATION")
                inputMethodManager.switchToNextInputMethod(window.window!!.attributes.token, false)
            }
        } catch (e: Exception) {
            Timber.e(e, "Unable to switch to the next IME.")
            inputMethodManager.showInputMethodPicker()
        }
    }

    fun shareText(): Boolean {
        val ic = currentInputConnection ?: return false
        val cs = ic.getSelectedText(0)
        if (cs == null) ic.performContextMenuAction(android.R.id.selectAll)
        return ic.performContextMenuAction(android.R.id.shareText)
    }

    /** 編輯操作 */
    fun hookKeyboard(
        code: Int,
        mask: Int,
    ): Boolean {
        val ic = currentInputConnection ?: return false
        // 没按下 Ctrl 键
        if (mask != KeyEvent.META_CTRL_ON) {
            return false
        }

        if (prefs.keyboard.hookCtrlZY.getValue()) {
            when (code) {
                KeyEvent.KEYCODE_Y -> return ic.performContextMenuAction(android.R.id.redo)
                KeyEvent.KEYCODE_Z -> return ic.performContextMenuAction(android.R.id.undo)
            }
        }

        when (code) {
            KeyEvent.KEYCODE_A -> {
                // 全选
                return if (prefs.keyboard.hookCtrlA.getValue()) {
                    ic.performContextMenuAction(android.R.id.selectAll)
                } else {
                    false
                }
            }

            KeyEvent.KEYCODE_X -> {
                // 剪切
                if (prefs.keyboard.hookCtrlCV.getValue()) {
                    val etr = ExtractedTextRequest()
                    etr.token = 0
                    val et = ic.getExtractedText(etr, 0)
                    if (et != null) {
                        if (et.selectionStart != et.selectionEnd) return ic.performContextMenuAction(android.R.id.cut)
                    }
                }
                Timber.w("hookKeyboard cut fail")
                return false
            }

            KeyEvent.KEYCODE_C -> {
                // 复制
                if (prefs.keyboard.hookCtrlCV.getValue()) {
                    val etr = ExtractedTextRequest()
                    etr.token = 0
                    val et = ic.getExtractedText(etr, 0)
                    if (et != null) {
                        if (et.selectionStart != et.selectionEnd) {
                            ic.performContextMenuAction(android.R.id.copy).also { result ->
                                if (result) {
                                    clearTextSelection()
                                }
                                return result
                            }
                        }
                    }
                }
                Timber.w("hookKeyboard copy fail")
                return false
            }

            KeyEvent.KEYCODE_V -> {
                // 粘贴
                if (prefs.keyboard.hookCtrlCV.getValue()) {
                    val etr = ExtractedTextRequest()
                    etr.token = 0
                    val et = ic.getExtractedText(etr, 0)
                    if (et == null) {
                        Timber.d("hookKeyboard paste, et == null, try commitText")
                        val clipboardText = clipboardManager.primaryClip?.getItemAt(0)?.coerceToText(this)
                        if (ic.commitText(clipboardText, 1)) {
                            return true
                        }
                    } else if (ic.performContextMenuAction(android.R.id.paste)) {
                        return true
                    }
                    Timber.w("hookKeyboard paste fail")
                }
                return false
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (prefs.keyboard.hookCtrlLR.getValue()) {
                    val etr = ExtractedTextRequest()
                    etr.token = 0
                    val et = ic.getExtractedText(etr, 0)
                    if (et != null) {
                        val moveTo = et.text.findSectionFrom(et.startOffset + et.selectionEnd)
                        ic.setSelection(moveTo, moveTo)
                        return true
                    }
                }
            }

            KeyEvent.KEYCODE_DPAD_LEFT ->
                if (prefs.keyboard.hookCtrlLR.getValue()) {
                    val etr = ExtractedTextRequest()
                    etr.token = 0
                    val et = ic.getExtractedText(etr, 0)
                    if (et != null) {
                        val moveTo = et.text.findSectionFrom(et.startOffset + et.selectionStart, true)
                        ic.setSelection(moveTo, moveTo)
                        return true
                    }
                }
        }
        return false
    }

    fun clearTextSelection() {
        val ic = currentInputConnection ?: return
        val etr = ExtractedTextRequest().apply { token = 0 }
        val et = currentInputConnection.getExtractedText(etr, 0)
        et?.let {
            if (it.selectionStart != it.selectionEnd) {
                ic.setSelection(it.selectionEnd, it.selectionEnd)
            }
        }
    }

    /** Returns false when there is no editor to write to, so a caller can retry later. */
    internal fun updateComposingText(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        ic.beginBatchEdit()
        if (composingText.isNotEmpty() || text.isNotEmpty()) {
            if (!ic.getSelectedText(0).isNullOrEmpty()) {
                ic.deleteSurroundingText(1, 0)
            }
            ic.setComposingText(text, 1)
            if (text.isEmpty()) {
                ic.finishComposingText()
            }
        }
        composingText = text
        ic.endBatchEdit()
        return true
    }

    fun getActiveText(type: Int): String {
        val rimeComposition = rime.run { compositionCached }
        val selected = currentInputConnection?.getSelectedText(0)?.toString()
        val commitPreview = rimeComposition.commitTextPreview
        val preedit = rimeComposition.preedit ?: ""
        val beforeCursor = getTextAroundCursor(1024, before = true) ?: ""
        val afterCursor = getTextAroundCursor(before = false) ?: ""
        val lastCommitted = lastCommittedText

        return sequenceOf(
            when (type) {
                2 -> preedit
                3 -> selected
                4 -> beforeCursor
                1 -> lastCommitted
                else -> null
            },
            commitPreview,
            selected,
            lastCommitted,
            beforeCursor,
            afterCursor,
        )
            .firstOrNull { it?.isNotEmpty() == true } ?: ""
    }

    private fun getTextAroundCursor(
        initialStep: Int = 1024,
        before: Boolean,
    ): String? {
        val ic = currentInputConnection ?: return null
        var step = initialStep
        while (true) {
            val text = (if (before) ic.getTextBeforeCursor(step, 0) else ic.getTextAfterCursor(step, 0)) ?: return ""
            if (text.length < step) return text.toString()
            step *= 2
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    private var showingDialog: Dialog? = null

    fun showDialog(dialog: Dialog) {
        showingDialog?.dismiss()
        dialog.window?.also {
            it.attributes.apply {
                token = decorView.windowToken
                type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            }
            it.addFlags(
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            )
            it.setDimAmount(styledFloat(android.R.attr.backgroundDimAmount))
        }
        dialog.setOnDismissListener {
            showingDialog = null
        }
        dialog.show()
        showingDialog = dialog
    }
}

/**
 * Resolves an unhandled virtual keyboard key event into printable text for
 * `InputConnection.commitText`, or returns `null` when it must be forwarded via
 * `InputConnection.sendKeyEvent` (`TYPE_NULL` editors, control keys, navigation keys,
 * modifier shortcuts, or combining dead keys).
 */
internal fun resolveVirtualKeyCommitText(
    value: Int,
    keyCode: Int,
    modifiers: KeyModifiers,
    metaState: Int,
    inputType: Int = InputType.TYPE_CLASS_TEXT,
    unicodeLookup: (keyCode: Int, metaState: Int) -> Int,
): String? {
    if (inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL) return null
    if (modifiers.ctrl || modifiers.alt || modifiers.meta) return null

    val needsMapLookup =
        keyCode != KeyEvent.KEYCODE_UNKNOWN &&
            (
                ((modifiers.shift || modifiers.capsLock) && value !in 'A'.code..'Z'.code) ||
                    (modifiers.numLock && keyCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_EQUALS)
                )
    if (needsMapLookup) {
        val mapped = unicodeLookup(keyCode, metaState)
        val isCombining = mapped and KeyCharacterMap.COMBINING_ACCENT != 0
        return if (!isCombining &&
            mapped > 0 &&
            !Character.isISOControl(mapped) &&
            mapped != KeyCharacterMap.HEX_INPUT.code &&
            mapped != KeyCharacterMap.PICKER_DIALOG_INPUT.code
        ) {
            Character.toString(mapped)
        } else {
            null
        }
    }

    return if (value in 0x20..0x7E) Character.toString(value) else null
}
