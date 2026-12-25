/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

import com.osfans.trime.BuildConfig
import com.osfans.trime.core.data.DataManager
import com.osfans.trime.core.data.UserDataManager
import com.osfans.trime.data.opencc.OpenCCDictManager
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.ime.core.InlinePreeditMode
import com.osfans.trime.ime.text.EnglishCorrector
import com.osfans.trime.ime.text.EnglishSuggestion
import com.osfans.trime.util.appContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes

/**
 * Rime JNI and instance methods
 *
 * @see [librime](https://github.com/rime/librime)
 */
class Rime :
    RimeApi,
    RimeLifecycleOwner {
    private val lifecycleRegistry = RimeLifecycleRegistry()
    override val lifecycle get() = lifecycleRegistry

    override val messageFlow = messageFlow_.asSharedFlow()

    override val isReady: Boolean
        get() = lifecycle.currentState == RimeLifecycle.State.READY

    override var schemaCached = RimeSchema(".default")
        private set

    override var statusCached = StatusProto()
        private set

    override var compositionCached = CompositionProto()
        private set

    override var hasMenu: Boolean = false
        private set

    override var paging: Boolean = false
        private set

    private val sharedInputState by AppPrefs.defaultInstance().general.sharedInputState

    /** Input context requested by the IME, kept across maintenance for restoration. */
    private var requestedContext = InputContextRequest(pkgName = null, privateMode = false)

    /**
     * Session active in the native pool, or null when the native sessions were
     * dropped. A null [ActiveSession.target] is the shared session.
     */
    @Volatile
    private var activeSession: ActiveSession? = null

    /** ASCII mode to put back when the forced one is released. */
    private var asciiBeforeForce: Boolean? = null

    /** `app_options` of the deployed `default` config, loaded on first use. */
    private var appOptions: Map<String, Map<String, Boolean>>? = null

    private val dispatcher =
        RimeDispatcher(
            object : RimeDispatcher.RimeController {
                override fun nativeStartup() {
                    startRime(false)
                    lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_READY)
                }

                override fun nativeFinalize() {
                    exitRimeAndDropSessions()
                }
            },
        )

    private val lock = Mutex()

    private val inlinePreeditMode by AppPrefs.defaultInstance().general.inlinePreeditMode
    private val showAsciiSwitchTips by AppPrefs.defaultInstance().general.asciiSwitchTips

    private var asciiSwitchTipsJob: Job? = null

    // R1: finalize() 会在非 rime-main 线程自增，延迟任务必须读到最新值。
    @Volatile
    private var asciiTipsGeneration = 0L
    private var isNullInputType = true
    private var lastAsciiTipsText = ""
    private var pagingMode = false

    init {
        if (lifecycle.currentState != RimeLifecycle.State.STOPPED) {
            throw IllegalStateException("Rime has already been created!")
        }
        // 供 AI 联想等非 Rime 会话持有者通过伴生对象把任务送回 Rime 线程。
        currentInstance = this
    }

    private suspend inline fun <T> withRimeContext(crossinline block: suspend () -> T): T = withContext(dispatcher) {
        block()
    }

    /**
     * Runs [block] on the rime thread with an active session, recreating the
     * requested one if a maintenance round dropped it. Returns [default] when
     * activation fails.
     */
    private suspend inline fun <T> withInputSession(default: T, crossinline block: suspend () -> T): T = withRimeContext {
        if (ensureInputSession()) block() else default
    }

    override suspend fun isEmpty(): Boolean = withInputSession(true) {
        getCurrentRimeSchema() == ".default" // 無方案
    }

    override suspend fun deploy() = lock.withLock {
        UserDataManager.sync()
        val deployFinished = CompletableDeferred<Boolean>()
        val deployHandler: (RimeMessage<*>) -> Unit = { message ->
            if (message is RimeMessage.DeployMessage) {
                when (message.data) {
                    RimeMessage.DeployMessage.State.Start -> Unit

                    RimeMessage.DeployMessage.State.Success -> {
                        deployFinished.complete(true)
                    }

                    RimeMessage.DeployMessage.State.Failure -> {
                        deployFinished.complete(false)
                    }
                }
            }
        }
        registerRimeMessageHandler(deployHandler)
        var engineRunning = false
        try {
            withRimeContext {
                exitRimeAndDropSessions()
                startRime(true)
                engineRunning = true
            }
            val success =
                withContext(Dispatchers.IO) {
                    withTimeout(5.minutes) {
                        deployFinished.await()
                    }
                }
            check(success) { "Rime deploy failed" }
        } finally {
            if (engineRunning) withRimeContext { restoreRequestedSession() }
            unregisterRimeMessageHandler(deployHandler)
        }
    }

    override suspend fun updateConfig() = withRimeContext {
        exitRimeAndDropSessions()
        startRime(false)
        restoreRequestedSession()
    }

    override suspend fun syncUserData(): Boolean = lock.withLock {
        UserDataManager.sync()
        // RimeSyncUserData schedules maintenance asynchronously and returns once the
        // worker is started. Wait for DeployMessage so callers (e.g. export) only
        // proceed after sync/<installation_id>/ has been written.
        val syncFinished = CompletableDeferred<Boolean>()
        val syncHandler: (RimeMessage<*>) -> Unit = { message ->
            if (message is RimeMessage.DeployMessage) {
                when (message.data) {
                    RimeMessage.DeployMessage.State.Success -> syncFinished.complete(true)
                    RimeMessage.DeployMessage.State.Failure -> syncFinished.complete(false)
                    else -> {}
                }
            }
        }
        registerRimeMessageHandler(syncHandler)
        val syncOk =
            try {
                val started = withRimeContext { syncAndDropSessions() }
                started && withContext(Dispatchers.IO) {
                    withTimeout(5.minutes) {
                        syncFinished.await()
                    }
                }
            } finally {
                unregisterRimeMessageHandler(syncHandler)
                withRimeContext { restoreRequestedSession() }
            }
        // Mirror the local user data dir back to the external tree, so the
        // userdb dumps written by the maintenance above are pushed out.
        return syncOk && UserDataManager.sync()
    }

    override suspend fun processKey(
        value: Int,
        modifiers: UInt,
        isVirtual: Boolean,
    ): Boolean = withInputSession(false) {
        processKeyInner(value, modifiers.toInt(), isVirtual)
    }

    override suspend fun processKey(
        value: KeyValue,
        modifiers: KeyModifiers,
        isVirtual: Boolean,
    ): Boolean = withInputSession(false) {
        processKeyInner(value.value, modifiers.toInt(), isVirtual)
    }

    override suspend fun simulateKeySequence(sequence: String): Boolean = withInputSession(false) {
        Timber.d("simulateKeySequence: $sequence")
        if (simulateRimeKeySequence(sequence)) {
            val commit = getRimeCommit()
            val input = getRimeRawInput()
            if (!commit.text.isNullOrEmpty() || input.isNotEmpty()) {
                emitResponse(commit)
                true
            } else {
                emitResponse(CommitProto(sequence))
                false
            }
        } else {
            false
        }.also { Timber.d("simulateKeySequence ${if (it) "success" else "failed"}") }
    }

    override suspend fun selectCandidate(idx: Int, global: Boolean): Boolean = withInputSession(false) {
        selectRimeCandidate(idx, global).also { emitResponse() }
    }

    override suspend fun deleteCandidate(idx: Int, global: Boolean): Boolean = withInputSession(false) {
        deleteRimeCandidate(idx, global).also { emitResponse() }
    }

    override suspend fun changeCandidatePage(backward: Boolean): Boolean = withInputSession(false) {
        changeRimeCandidatePage(backward).also { emitResponse() }
    }

    override suspend fun refreshCandidates() = withRimeContext {
        emitResponse()
    }

    override suspend fun moveCursorPos(position: Int) = withInputSession(Unit) {
        setRimeCaretPos(position)
        emitResponse()
    }

    override suspend fun availableSchemata(): Array<SchemaItem> = withInputSession(emptyArray()) {
        getAvailableRimeSchemaList()
    }

    override suspend fun enabledSchemata(): Array<SchemaItem> = withInputSession(emptyArray()) {
        getSelectedRimeSchemaList()
    }

    override suspend fun setEnabledSchemata(schemaIds: Array<String>) = withInputSession(false) {
        selectRimeSchemas(schemaIds)
    }

    override suspend fun selectedSchemata(): Array<SchemaItem> = withInputSession(emptyArray()) {
        getRimeSchemaList()
    }

    override suspend fun selectedSchemaId(): String = withInputSession("") {
        getCurrentRimeSchema()
    }

    override suspend fun selectSchema(schemaId: String) = withInputSession(false) {
        selectRimeSchema(schemaId)
    }

    override suspend fun currentSchema(): RimeSchema = withInputSession(RimeSchema(".default")) {
        RimeSchema(getCurrentRimeSchema())
    }

    override suspend fun commitComposition(): Boolean = withInputSession(false) {
        // 预测插件（librime-predict）在组合段为空时会塞一个 rawInput 为空的「联想」伪组合段
        // （predictor.cc:56-90 的 OnContextUpdate）。它不是用户正在输入的内容，不能提交：
        // 切符号页会先 commitComposition（KeyboardWindow.kt:275），一提交就把「请问」「我们」
        // 这类联想词写进编辑框 —— 用户报的「第一次点输入框打 ? 带出我们」正是这条路径。
        if (statusCached.isComposing && getRimeRawInput().isEmpty()) {
            discardCompositionInner()
            false
        } else {
            commitRimeComposition().also { if (it) emitResponse() }
        }
    }

    override suspend fun clearComposition() = withInputSession(Unit) {
        clearRimeComposition()
        emitResponse()
    }

    override suspend fun discardComposition() = withInputSession(Unit) {
        discardCompositionInner()
    }

    /**
     * 丢弃当前组合段。先发 Escape 让 predictor 置 last_action_ = kDelete（predictor.cc:37-38）再清，
     * 否则 clear 会触发 update 通知，predictor 见组合段为空又立刻把联想段重建回来。
     *
     * 这条 Escape 只在 Rime 内部生效（`forwardToClient = false`）。转发出去它会变成客户端应用收到的
     * 一记真实 ESC 键：把 ESC 当「退出」的应用会自己 finish —— 华为文件管理一获得输入焦点就弹回桌面
     * 正是这条路径（见 HANDOFF-20261122.md）。
     */
    private fun discardCompositionInner() {
        processKeyInner(RimeKeyMapping.RimeKey_Escape, 0, true, forwardToClient = false)
        clearRimeComposition()
        emitResponse()
    }

    override suspend fun getRawInput(): String = withInputSession("") {
        getRimeRawInput()
    }

    override suspend fun setRuntimeOption(
        option: String,
        value: Boolean,
    ): Unit = withInputSession(Unit) {
        setRimeOption(option, value)
    }

    override suspend fun getRuntimeOption(option: String): Boolean = withInputSession(false) {
        getRimeOption(option)
    }

    override suspend fun activateSession(request: InputContextRequest) {
        withRimeContext { activateSessionInternal(request) }
    }

    override fun isSessionPending(pkgName: String?): Boolean {
        val active = activeSession
        return active == null || active.target != targetSessionOf(pkgName)
    }

    override suspend fun forceAsciiMode() = withInputSession(Unit) {
        if (asciiBeforeForce == null) asciiBeforeForce = getRimeOption(ASCII_MODE)
        if (!getRimeOption(ASCII_MODE)) setRimeOption(ASCII_MODE, true)
    }

    override suspend fun restoreAsciiMode(): Boolean = withInputSession(false) { restoreAsciiModeInternal() }

    override suspend fun setNullInputType(value: Boolean) = withRimeContext {
        isNullInputType = value
    }

    override suspend fun getCandidates(
        startIndex: Int,
        limit: Int,
    ): Array<CandidateProto> = withInputSession(emptyArray()) {
        getRimeCandidates(startIndex, limit)
    }

    override suspend fun <T> readCandidatesAtomically(
        block: (fetch: (startIndex: Int, limit: Int) -> Array<CandidateProto>) -> T,
    ): T = withRimeContext {
        // Direct native reads cannot yield to another queued Rime operation between batches.
        block { startIndex, limit -> getRimeCandidates(startIndex, limit) }
    }

    override suspend fun setCandidatePagingMode(enabled: Boolean) = withInputSession(Unit) {
        pagingMode = enabled
        emitResponse()
    }

    /**
     * 把一次 AI 联想结果交给 native predictor（必须切到 Rime 线程）。
     *
     * setAiPrediction/refreshAiPrediction 由 C++ 侧实现；此处用 runCatching 兜底，
     * 避免 native 尚未实现时抛 UnsatisfiedLinkError 崩溃。
     */
    internal suspend fun publishAiPredictionToRime(
        key: String,
        candidates: Array<String>,
    ) {
        // 未就绪时 native 侧尚未初始化，直接丢弃结果，避免在 STOPPING/STOPPED 上打 JNI。
        if (lifecycle.currentState != RimeLifecycle.State.READY) return
        withRimeContext {
            // schema 里 ai_prediction 开关 reset: 0，每次会话都是关闭的；
            // 没有这次显式开启，native predictor 会直接跳过出候选。
            runCatching { setRimeOption("ai_prediction", true) }
                .onFailure { Timber.w(it, "enable ai_prediction failed") }
            runCatching { setAiPrediction(key, candidates) }
                .onFailure { Timber.w(it, "setAiPrediction failed") }
            runCatching { refreshAiPrediction() }
                .onFailure { Timber.w(it, "refreshAiPrediction failed") }
            // update_notifier 只通知 librime 内部订阅者，不会触发 Trime 的
            // notification_handler；不主动拉一次候选，UI 还停在本地联想上。
            emitResponse()
        }
    }

    // client app sessions

    private data class ActiveSession(val target: String?)

    /** Only per-app mode tells apps apart; otherwise every app shares a session. */
    private fun targetSessionOf(pkgName: String?): String? = if (sharedInputState.isPerApp()) pkgName else null

    private fun activateSessionInternal(request: InputContextRequest): Boolean {
        requestedContext = request
        val target = targetSessionOf(request.pkgName)
        val active = activeSession
        if (active != null && active.target == target) {
            applyPrivateMode()
            return true
        }

        // The mode was forced for an editor of the session being left; undo it
        // there, before that session stops being the active one.
        restoreAsciiModeInternal()

        val label = target ?: "shared state"
        val result = activateRimeSession(target)
        if (result < 0) {
            // The previous session stays active, so the next focus tries again.
            Timber.w("Failed to activate session for $label")
            return false
        }
        activeSession = ActiveSession(target)
        if (result == SESSION_CREATED && target != null) {
            // A new session starts from what librime restored (user.yaml), so
            // the app's static overrides are all that is left to apply.
            setRimeProperty("client_app", target)
            appOptionsOf(target).forEach { (name, value) -> setRimeOption(name, value) }
        }
        applyPrivateMode()
        val action = if (result == SESSION_CREATED) "created" else "reused"
        Timber.d("Session for $label $action, pool=${rimeSessionCount()}")
        // Refresh the cached status the UI reads, and keep the mode-switch tip
        // from firing for something the user did not do.
        asciiSwitchTipsJob?.cancel()
        lastAsciiTipsText = asciiTipsText(getRimeStatus())
        emitResponse()
        return true
    }

    /**
     * Reads all of `app_options` once, when the first session needs it. A
     * deployed config is only rewritten while no session is alive, so it can be
     * kept until the sessions are dropped; a live session also pins librime's
     * own copy of the config anyway.
     */
    private fun appOptionsOf(pkgName: String): Map<String, Boolean> {
        val all = appOptions ?: loadAppOptions().also { appOptions = it }
        return all[pkgName].orEmpty()
    }

    private fun loadAppOptions(): Map<String, Map<String, Boolean>> = RimeConfig.openConfig("default").use { config ->
        config.getMap("app_options") { appPath ->
            config.getMap(appPath) { optionPath -> getBool(optionPath) }
        }
    }

    private fun restoreAsciiModeInternal(): Boolean {
        val restore = asciiBeforeForce ?: return false
        asciiBeforeForce = null
        if (getRimeOption(ASCII_MODE) != restore) setRimeOption(ASCII_MODE, restore)
        return true
    }

    private fun applyPrivateMode() {
        if (getRimeOption(PRIVATE_MODE) != requestedContext.privateMode) {
            setRimeOption(PRIVATE_MODE, requestedContext.privateMode)
        }
    }

    private fun exitRimeAndDropSessions() {
        exitRime()
        onSessionsDropped()
    }

    private fun syncAndDropSessions(): Boolean = try {
        syncRimeUserData()
    } finally {
        onSessionsDropped()
    }

    private fun onSessionsDropped() {
        activeSession = null
        // The sessions are gone, so there is nothing left to restore into; the
        // deployed configuration may have changed with them.
        asciiBeforeForce = null
        appOptions = null
    }

    private fun restoreRequestedSession() {
        activateSessionInternal(requestedContext)
    }

    private fun ensureInputSession(): Boolean {
        val active = activeSession
        if (active != null && active.target == targetSessionOf(requestedContext.pkgName)) return true
        return activateSessionInternal(requestedContext)
    }

    private fun startRime(fullCheck: Boolean) {
        // sync() 里同时完成默认方案列表补丁与随包资源镜像（见 DataManager）。
        DataManager.sync()
        val sharedDataDir = DataManager.sharedDataDir.absolutePath
        val userDataDir = UserDataManager.userDataDir.absolutePath
        Timber.d(
            """
            Starting rime with:
            sharedDataDir: $sharedDataDir
            userDataDir: $userDataDir
            fullCheck: $fullCheck
            """.trimIndent(),
        )
        startupRime(
            sharedDataDir,
            userDataDir,
            BuildConfig.BUILD_VERSION_NAME,
            fullCheck,
        )
    }

    private fun processKeyInner(
        value: Int,
        modifiers: Int,
        isVirtual: Boolean,
        forwardToClient: Boolean = true,
    ): Boolean {
        lastAsciiTipsText = asciiTipsText(getRimeStatus())
        val handled = processRimeKey(value, modifiers)
        emitResponse()
        if (!handled && forwardToClient) {
            handleRimeMessage(
                10, // RimeMessage.MessageType.Key,
                arrayOf(value, modifiers, isVirtual),
            )
        }
        return handled
    }

    private fun asciiTipsText(status: StatusProto): String = when {
        status.isAsciiMode -> "En"

        status.schemaName.isNotEmpty() && !status.schemaName.startsWith('.') ->
            status.schemaName.take(2)

        else -> ""
    }

    private fun emitResponse(commit: CommitProto? = null) {
        val response = getRimeResponse(pagingMode)
        handleRimeMessage(4, arrayOf(commit ?: response.commit))
        handlePreedit(response.composition)
        if (response.composition.length <= 0 && lastAsciiTipsText != asciiTipsText(response.status)) {
            showAsciiSwitchTips(response.status)
        }
        when (val candidates = response.candidates) {
            is Candidates.Paged -> handleRimeMessage(7, arrayOf(candidates))
            is Candidates.Bulk -> handleRimeMessage(9, arrayOf(candidates))
        }
        handleRimeMessage(8, arrayOf(response.status))
    }

    private fun handlePreedit(composition: CompositionProto) {
        val mode = if (isNullInputType) {
            InlinePreeditMode.DISABLE
        } else {
            inlinePreeditMode
        }
        val inlinePreedit = when (mode) {
            InlinePreeditMode.DISABLE -> ""
            InlinePreeditMode.COMPOSING_TEXT -> composition.preedit ?: ""
            InlinePreeditMode.COMMIT_TEXT_PREVIEW -> composition.commitTextPreview ?: ""
        }
        val composition = if (mode == InlinePreeditMode.COMPOSING_TEXT) {
            CompositionProto()
        } else {
            composition
        }
        handleRimeMessage(5, arrayOf(inlinePreedit))
        handleRimeMessage(6, arrayOf(composition))
    }

    private fun handleRimeMessage(it: RimeMessage<*>) {
        when (it) {
            is RimeMessage.SchemaMessage -> {
                statusCached = getRimeStatus()
                schemaCached = RimeSchema(it.data.id)
            }

            is RimeMessage.OptionMessage -> {
                // Option change won't trigger response update
                val status = getRimeStatus()
                statusCached = status
                updateSchemaCached(status)
                if (it.data.option == "ascii_mode") {
                    showAsciiSwitchTips(status)
                    // 英文纠错只在英文模式生效。
                    // 这里跟着 ascii_mode 走，是唯一可靠的同步点：
                    // 用户按中英切换键时 Rime 必然发 OptionMessage。
                    EnglishCorrector.enabled = status.isAsciiMode
                    EnglishSuggestion.setAsciiMode(status.isAsciiMode)
                }
            }

            is RimeMessage.DeployMessage -> {
                if (it.data == RimeMessage.DeployMessage.State.Start) {
                    OpenCCDictManager.buildOpenCCDict()
                }
            }

            is RimeMessage.CompositionMessage -> {
                val composition = it.data
                compositionCached = composition
            }

            is RimeMessage.PagedCandidatesMessage -> {
                val paged = it.data
                paging = paged.hasPrevPage
                hasMenu = paged.candidates.isNotEmpty()
            }

            is RimeMessage.BulkCandidatesMessage -> {
                hasMenu = it.data.candidates.isNotEmpty()
            }

            is RimeMessage.StatusMessage -> {
                statusCached = it.data
                updateSchemaCached(it.data)
            }

            else -> {}
        }
    }

    private fun updateSchemaCached(status: StatusProto) {
        val (schemaId, schemaName) = status
        // Engine response update won't send SchemaMessage, but usually update RimeStatus
        if (schemaId != schemaCached.schemaId) {
            schemaCached = RimeSchema(schemaId)
            // notify downstream consumers that schema has changed
            messageFlow_.tryEmit(
                RimeMessage.SchemaMessage(
                    SchemaItem(schemaId, schemaName),
                ),
            )
        }
    }

    private fun showAsciiSwitchTips(status: StatusProto) {
        if (!showAsciiSwitchTips) return
        val tipsText = asciiTipsText(status)
        if (tipsText.isEmpty()) return

        lastAsciiTipsText = tipsText

        val tips = CompositionProto(tipsText)
        messageFlow_.tryEmit(RimeMessage.CompositionMessage(tips))
        compositionCached = tips
        asciiSwitchTipsJob?.cancel()
        val generation = ++asciiTipsGeneration
        asciiSwitchTipsJob = lifecycleScope.launch {
            delay(1000L)
            // The delay above runs on Dispatchers.Default; the native context may only be
            // read on rime-main, and only while the request is still the current one.
            try {
                withRimeContext {
                    val apply = AsciiTipsGuard.shouldApply(
                        requestedGeneration = generation,
                        currentGeneration = asciiTipsGeneration,
                        ready = lifecycle.currentState == RimeLifecycle.State.READY,
                        requestedTips = tipsText,
                        currentTips = lastAsciiTipsText,
                    )
                    if (!apply) {
                        Timber.d("Drop stale ascii tips restore: $tipsText")
                        return@withRimeContext
                    }
                    handleRimeMessage(6, arrayOf(getRimeContext().composition))
                }
            } catch (e: IllegalStateException) {
                Timber.d("Skip ascii tips restore, rime is not running: " + e.message)
            }
        }
    }

    /**
     * Start the native Rime dispatcher when storage is ready and the lifecycle is stopped.
     *
     * @return true when startup was accepted; false when storage is unavailable or the
     * lifecycle was not stopped.
     */
    fun startup(): Boolean {
        if (!UserDataManager.isStorageAvailable()) {
            Timber.w(
                "Skip starting rime: storage not available! (${UserDataManager.storageStateDescription()})",
            )
            return false
        }
        if (lifecycle.currentState != RimeLifecycle.State.STOPPED) {
            Timber.w("Skip starting rime: not at stopped state!")
            return false
        }
        registerRimeMessageHandler(::handleRimeMessage)
        lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_START)
        dispatcher.start()
        return true
    }

    fun finalize() {
        if (lifecycle.currentState != RimeLifecycle.State.READY) {
            Timber.w("Skip stopping rime: not at ready state!")
            return
        }
        // Invalidate any pending tips restore before the engine goes away.
        asciiTipsGeneration++
        asciiSwitchTipsJob?.cancel()
        asciiSwitchTipsJob = null
        lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_STOP)
        Timber.i("Rime finalize()")
        dispatcher.stop().let {
            if (it.isNotEmpty()) {
                Timber.w("${it.size} job(s) didn't get a chance to run!")
            }
        }
        lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_STOPPED)
        unregisterRimeMessageHandler(::handleRimeMessage)
    }

    companion object {
        /** `SessionPool::kActivateCreated` */
        private const val SESSION_CREATED = 2

        private const val ASCII_MODE = "ascii_mode"

        /** Runtime option checked by librime's memory gear to skip learning. */
        private const val PRIVATE_MODE = "private_mode"

        private val messageFlow_ =
            MutableSharedFlow<RimeMessage<*>>(
                extraBufferCapacity = 15,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )

        private val rimeMessageHandlers = CopyOnWriteArrayList<(RimeMessage<*>) -> Unit>()

        // 进程内唯一的 Rime 实例，由 init 赋值。
        @Volatile
        private var currentInstance: Rime? = null

        /**
         * 供 [com.osfans.trime.ai.AiPredictionController] 从任意线程调用，
         * 内部转发到实例并在 Rime 线程执行。
         */
        internal suspend fun publishAiPrediction(
            key: String,
            candidates: Array<String>,
        ) {
            currentInstance?.publishAiPredictionToRime(key, candidates)
        }

        /**
         * 关闭 native 侧的 ai_prediction 开关。
         *
         * schema 里 reset: 0 只在会话重建时生效；用户中途关掉设置页的开关时
         * 这个 option 仍是 true，native predictor 会继续拿缓存里的旧候选出联想。
         */
        internal suspend fun disableAiPrediction() {
            val instance = currentInstance ?: return
            if (instance.lifecycle.currentState != RimeLifecycle.State.READY) return
            instance.withRimeContext {
                runCatching { setRimeOption("ai_prediction", false) }
                    .onFailure { Timber.w(it, "disable ai_prediction failed") }
            }
        }

        /**
         * 丢弃某个 key 的 AI 候选缓存。
         *
         * 请求成功但结果被过滤成空（模型只复读了输入）时必须调用，否则上一次
         * 留下的旧候选会继续挂在这个 key 上，用户看到的是过期联想。
         */
        internal suspend fun clearAiPredictionFor(key: String) {
            val instance = currentInstance ?: return
            if (instance.lifecycle.currentState != RimeLifecycle.State.READY) return
            instance.withRimeContext {
                runCatching { clearAiPrediction(key) }
                    .onFailure { Timber.w(it, "clearAiPrediction failed") }
            }
        }

        init {
            System.loadLibrary("rime_jni")
        }

        // init
        @JvmStatic
        external fun startupRime(
            sharedDir: String,
            userDir: String,
            versionName: String,
            fullCheck: Boolean,
        )

        @JvmStatic
        external fun exitRime()

        /**
         * 在设备上把联想训练数据（predict.txt 的内容）编译成 predict.db。
         *
         * 放在 native 侧而不是只留宿主工具 build_predict：宿主工具要完整
         * 编译 librime，CI 与开发机未必有 C++ 环境；predict 插件本就静态
         * 链进本库，设备上直接生成最省事。
         */
        @JvmStatic
        external fun buildPredictDb(
            text: String,
            dbPath: String,
        ): Boolean

        // AI 联想：key 为触发预测时最近一次上屏的纯文本，candidates 最多 3 条。
        // 由 native predictor 在上屏后以 commit_history().back().text 为 key 查缓存。
        @JvmStatic
        external fun setAiPrediction(
            key: String,
            candidates: Array<String>,
        )

        @JvmStatic
        external fun clearAiPrediction(key: String)

        @JvmStatic
        external fun refreshAiPrediction()

        @JvmStatic
        external fun deployRimeSchemaFile(schemaFile: String): Boolean

        @JvmStatic
        external fun deployRimeConfigFile(
            fileName: String,
            versionKey: String,
        ): Boolean

        @JvmStatic
        external fun syncRimeUserData(): Boolean

        // session pool
        @JvmStatic
        external fun activateRimeSession(packageName: String?): Int

        @JvmStatic
        external fun rimeSessionCount(): Int

        // input
        @JvmStatic
        external fun processRimeKey(
            keycode: Int,
            mask: Int,
        ): Boolean

        @JvmStatic
        external fun commitRimeComposition(): Boolean

        @JvmStatic
        external fun clearRimeComposition()

        // output
        @JvmStatic
        external fun getRimeCommit(): CommitProto

        @JvmStatic
        external fun getRimeContext(): ContextProto

        @JvmStatic
        external fun getRimeStatus(): StatusProto

        // runtime options
        @JvmStatic
        external fun setRimeOption(
            option: String,
            value: Boolean,
        )

        @JvmStatic
        external fun getRimeOption(option: String): Boolean

        @JvmStatic
        external fun setRimeProperty(
            name: String,
            value: String,
        )

        @JvmStatic
        external fun getRimeSchemaList(): Array<SchemaItem>

        @JvmStatic
        external fun getCurrentRimeSchema(): String

        @JvmStatic
        external fun selectRimeSchema(schemaId: String): Boolean

        // testing
        @JvmStatic
        external fun simulateRimeKeySequence(keySequence: String): Boolean

        @JvmStatic
        external fun getRimeRawInput(): String

        @JvmStatic
        external fun getRimeCaretPos(): Int

        @JvmStatic
        external fun setRimeCaretPos(caretPos: Int)

        @JvmStatic
        external fun selectRimeCandidate(index: Int, global: Boolean): Boolean

        @JvmStatic
        external fun deleteRimeCandidate(index: Int, global: Boolean): Boolean

        @JvmStatic
        external fun changeRimeCandidatePage(backward: Boolean): Boolean

        @JvmStatic
        external fun getAvailableRimeSchemaList(): Array<SchemaItem>

        @JvmStatic
        external fun getSelectedRimeSchemaList(): Array<SchemaItem>

        @JvmStatic
        external fun selectRimeSchemas(schemaIds: Array<String>): Boolean

        @JvmStatic
        external fun getRimeCandidates(
            startIndex: Int,
            limit: Int,
        ): Array<CandidateProto>

        @JvmStatic
        external fun getRimeResponse(pagingMode: Boolean): RimeResponse

        @JvmStatic
        fun handleRimeMessage(
            type: Int,
            params: Array<Any>,
        ) {
            val message = RimeMessage.nativeCreate(type, params)
            Timber.d("Handling $message")
            rimeMessageHandlers.forEach { it.invoke(message) }
            messageFlow_.tryEmit(message)
        }

        private fun registerRimeMessageHandler(handler: (RimeMessage<*>) -> Unit) {
            if (rimeMessageHandlers.contains(handler)) return
            rimeMessageHandlers.add(handler)
        }

        private fun unregisterRimeMessageHandler(handler: (RimeMessage<*>) -> Unit) {
            rimeMessageHandlers.remove(handler)
        }
    }
}
