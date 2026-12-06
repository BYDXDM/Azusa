/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import timber.log.Timber

private const val TAG = "VoiceInput"

/**
 * 松手后等最终结果的兜底时限（毫秒）。
 *
 * 部分机型的 stopListening 之后一个回调都不给，识别器就那样挂着。
 * 到点强制销毁，宁可丢这一次结果，也不能让麦克风一直被占。
 */
private const val STOP_TIMEOUT_MS = 3_000L

/**
 * 按住说话：按下 [start] 开始收音，松手 [stop] 停止并等结果，结果走 [onText] 上屏。
 *
 * 生命周期铁律：任何一条结束路径（拿到结果、出错、超时兜底、取消、服务销毁）
 * 都必须走到 [finish]，由它 destroy 掉 SpeechRecognizer。
 * 少了这一步识别器会一直占着麦克风录音，别的应用连电话都拿不到麦克风。
 */
class VoiceInputController(
    private val context: Context,
    private val onText: (String) -> Unit,
    private val onHint: (String) -> Unit,
) : RecognitionListener {
    private val gate = VoiceSessionGate()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var stopTimeout: Runnable? = null

    /** 本次按压按下的时刻，松手时用来判断是「点一下」还是「按住说话」 */
    private var pressedAt = 0L

    /** 点按进入的免提模式：松手后继续收音，等用户再点一下才结束 */
    private var handsFree = false

    val isActive: Boolean
        get() = gate.state != VoiceState.Idle

    /** 正在免提收音：此时再按一次语义是「结束」，不是「开始新一轮」 */
    val isHandsFree: Boolean
        get() = handsFree && gate.state == VoiceState.Listening

    fun start(): VoiceStartResult {
        val result =
            VoiceInputRules.startResultFor(
                permissionGranted = VoicePermission.isGranted(context),
                recognizerAvailable = SpeechRecognizer.isRecognitionAvailable(context),
                state = gate.state,
            )
        if (result != VoiceStartResult.Started) {
            Timber.tag(TAG).i("start 拒绝: result=$result state=${gate.state}")
            return result
        }
        if (!gate.tryStart()) return VoiceStartResult.Busy
        return try {
            val rec = recognizer ?: createRecognizer()
            rec.startListening(buildIntent())
            pressedAt = SystemClock.elapsedRealtime()
            handsFree = false
            Timber.tag(TAG).i("startListening: 开始收音")
            VoiceStartResult.Started
        } catch (e: SecurityException) {
            Timber.tag(TAG).w(e, "startListening 缺少麦克风权限")
            finish()
            VoiceStartResult.NoPermission
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "startListening 失败")
            finish()
            VoiceStartResult.Unavailable
        }
    }

    /**
     * 松手：正常情况下 stopListening 让识别器立刻停止收音，等最终结果后释放。
     *
     * 例外是「点一下」——按住不到 [VoiceInputRules.TAP_MAX_MS] 就松手，这时若也停止，
     * 用户得到的是「按了没反应」。改为进入免提模式继续收音，再点一下（[isHandsFree]）结束。
     */
    fun stop() {
        if (gate.state == VoiceState.Listening && !handsFree) {
            val pressedMs = if (pressedAt > 0) SystemClock.elapsedRealtime() - pressedAt else Long.MAX_VALUE
            pressedAt = 0L
            if (VoiceInputRules.keepListeningOnRelease(pressedMs)) {
                handsFree = true
                Timber.tag(TAG).i("release: 点按（${pressedMs}ms）→ 免提模式保持收音，再点一下结束")
                return
            }
        }
        handsFree = false
        if (!gate.tryStop()) {
            Timber.tag(TAG).i("stop 忽略: state=${gate.state}")
            return
        }
        val rec = recognizer
        if (rec == null) {
            finish()
            return
        }
        try {
            rec.stopListening()
            Timber.tag(TAG).i("stopListening: 停止收音，等待最终结果")
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "stopListening 抛异常，直接释放")
            finish()
            return
        }
        scheduleStopTimeout()
    }

    /** 手势取消或键盘收起：本次结果全部丢弃，但同样要释放识别器。 */
    fun cancel() {
        if (!isActive) return
        Timber.tag(TAG).i("cancel: 丢弃本次识别")
        finish()
    }

    /** 输入法服务销毁时兜底释放 */
    fun release() {
        if (recognizer != null || isActive) {
            Timber.tag(TAG).i("release: 服务销毁，释放识别器")
            finish()
        }
    }

    private fun createRecognizer(): SpeechRecognizer =
        SpeechRecognizer.createSpeechRecognizer(context).also {
            it.setRecognitionListener(this)
            recognizer = it
            Timber.tag(TAG).i("createRecognizer: 识别器已创建")
        }

    private fun buildIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // 不要中间结果：中间结果上屏会在输入框里越写越乱
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

    private fun scheduleStopTimeout() {
        stopTimeout?.let { mainHandler.removeCallbacks(it) }
        val runnable =
            Runnable {
                Timber.tag(TAG).w("stopListening 后 ${STOP_TIMEOUT_MS}ms 无回调，强制释放识别器")
                finish()
            }
        stopTimeout = runnable
        mainHandler.postDelayed(runnable, STOP_TIMEOUT_MS)
    }

    private fun finish() {
        stopTimeout?.let { mainHandler.removeCallbacks(it) }
        stopTimeout = null
        handsFree = false
        pressedAt = 0L
        val rec = recognizer
        recognizer = null
        if (rec != null) {
            runCatching { rec.cancel() }
            runCatching { rec.destroy() }
            Timber.tag(TAG).i("destroy: SpeechRecognizer 已释放，麦克风归还系统")
        }
        gate.finish()
    }

    override fun onReadyForSpeech(params: Bundle?) {
        Timber.tag(TAG).i("onReadyForSpeech: 可以说话")
    }

    override fun onBeginningOfSpeech() {
        Timber.tag(TAG).i("onBeginningOfSpeech: 检测到说话")
    }

    // 音量回调每帧都来，打日志会把 logcat 刷满
    override fun onRmsChanged(rmsdB: Float) = Unit

    override fun onBufferReceived(buffer: ByteArray?) = Unit

    override fun onEndOfSpeech() {
        Timber.tag(TAG).i("onEndOfSpeech: 说完一句，识别器停止收音")
    }

    override fun onError(error: Int) {
        val hint = VoiceInputRules.describeError(error)
        Timber.tag(TAG).w("onError: code=$error hint=$hint")
        onHint(hint)
        finish()
    }

    override fun onResults(results: Bundle?) {
        val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val text = VoiceInputRules.pickResultText(candidates)
        Timber.tag(TAG).i("onResults: 候选数=${candidates?.size ?: 0} 上屏=${text?.length ?: 0}字")
        if (!text.isNullOrEmpty()) onText(text)
        finish()
    }

    override fun onPartialResults(partialResults: Bundle?) = Unit

    override fun onEvent(
        eventType: Int,
        params: Bundle?,
    ) = Unit
}
