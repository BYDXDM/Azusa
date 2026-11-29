/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ai

import android.os.SystemClock
import com.osfans.trime.core.Rime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * AI 联想的上屏入口。
 *
 * 职责：维护最近 [MAX_HISTORY] 条上屏文本；开关关闭或无 API Key 时零网络请求；
 * [DEBOUNCE_MS] 防抖；同一 key 在 [DEDUP_WINDOW_MS] 内不重复请求；成功后在
 * Rime 线程发布 [Rime.publishAiPrediction]；任何失败静默（仅 Timber.w）。
 */
object AiPredictionController {
    private const val MAX_HISTORY = 3
    private const val DEBOUNCE_MS = 700L
    private const val DEDUP_WINDOW_MS = 5 * 60 * 1000L
    private const val DEDUP_CACHE_SIZE = 16

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val recentTexts = ArrayDeque<String>()

    private val recentRequests =
        object : LinkedHashMap<String, Long>(DEDUP_CACHE_SIZE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
                size > DEDUP_CACHE_SIZE
        }

    @Volatile
    private var debounceJob: Job? = null

    /** native 侧的 ai_prediction option 是否已被本次进程打开过。 */
    @Volatile
    private var nativeEnabled = false

    fun onCommit(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return

        synchronized(recentTexts) {
            recentTexts.addLast(trimmed)
            while (recentTexts.size > MAX_HISTORY) recentTexts.removeFirst()
        }

        // 单字上屏不触发：单字联想本地 N-gram 已覆盖，云端请求留给短语，可省约一半请求
        if (trimmed.length < 2) {
            Timber.d("AI predict skip: too short (commit=%s)", trimmed)
            return
        }

        val prefs = AiPredictionPrefs.defaultInstance()
        if (!prefs.enabled.getValue()) {
            Timber.d("AI predict skip: disabled (commit=%s)", trimmed)
            disableNative()
            return
        }
        if (prefs.apiKey.getValue().isBlank()) {
            Timber.d("AI predict skip: blank api key")
            return
        }

        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            requestPrediction(trimmed)
        }
    }

    private suspend fun requestPrediction(key: String) {
        if (isDuplicate(key)) return

        val prefs = AiPredictionPrefs.defaultInstance()
        if (!prefs.enabled.getValue()) return
        val apiKey = prefs.apiKey.getValue()
        if (apiKey.isBlank()) return
        val endpoint = prefs.endpoint.getValue()
        val model = prefs.model.getValue()
        val userText = synchronized(recentTexts) { recentTexts.joinToString("\n") }

        Timber.d("AI predict request: key=%s model=%s", key, model)
        val startedAt = SystemClock.elapsedRealtime()
        val result = runCatching {
            AiPredictionClient.request(endpoint, model, apiKey, userText)
        }.getOrElse {
            Timber.w(it, "AI prediction request failed")
            return
        }
        result.usage?.let { AiUsageStats.record(it) }
        val candidates = result.candidates
        Timber.d(
            "AI predict response in %dms: %s",
            SystemClock.elapsedRealtime() - startedAt,
            candidates.joinToString("|"),
        )
        if (candidates.isEmpty()) {
            // 过滤后为空说明模型没有给出可用联想，把该 key 的旧缓存一并丢掉，
            // 免得过期候选继续被顶到候选栏上。
            runCatching { Rime.clearAiPredictionFor(key) }
            return
        }

        runCatching {
            Rime.publishAiPrediction(key, candidates.toTypedArray())
        }.onFailure {
            Timber.w(it, "AI prediction publish failed")
        }.onSuccess {
            nativeEnabled = true
            Timber.d("AI predict published: %s", key)
        }
    }

    /**
     * 用户关掉开关后把 native option 一起关掉。
     *
     * 只在本次进程确实打开过时才下发，避免每次上屏都多跑一次 Rime 线程调用。
     */
    private fun disableNative() {
        if (!nativeEnabled) return
        nativeEnabled = false
        scope.launch {
            runCatching { Rime.disableAiPrediction() }
                .onFailure { Timber.w(it, "disable ai_prediction failed") }
        }
    }

    private fun isDuplicate(key: String): Boolean = synchronized(recentRequests) {
        val now = SystemClock.elapsedRealtime()
        val last = recentRequests[key]
        if (last != null && now - last < DEDUP_WINDOW_MS) {
            true
        } else {
            recentRequests[key] = now
            false
        }
    }
}
