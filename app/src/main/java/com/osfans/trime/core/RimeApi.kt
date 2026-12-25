/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

import kotlinx.coroutines.flow.SharedFlow

/** Input context to activate: client app session (null for shared) and learning privacy. */
data class InputContextRequest(
    val pkgName: String?,
    val privateMode: Boolean,
)

interface RimeApi {
    val messageFlow: SharedFlow<RimeMessage<*>>

    val isReady: Boolean

    val schemaCached: RimeSchema

    val statusCached: StatusProto

    val compositionCached: CompositionProto

    val hasMenu: Boolean

    val paging: Boolean

    suspend fun isEmpty(): Boolean

    /**
     * Makes the session of [InputContextRequest.pkgName] active, creating it
     * when needed, and applies [InputContextRequest.privateMode]. The request
     * is remembered for restoration after maintenance. A failure only logs:
     * the previous session stays active, so the next focus retries.
     */
    suspend fun activateSession(request: InputContextRequest)

    /**
     * Whether the session of [pkgName] still has to be activated, so the state
     * read now would be that of the previous one. Native-free, any thread.
     */
    fun isSessionPending(pkgName: String?): Boolean

    /**
     * Forces ASCII for an editor that requires it, remembering the mode to put
     * back. The saved mode belongs to the current session and is released when
     * that session is left, so it never leaks into another app.
     */
    suspend fun forceAsciiMode()

    /** Puts back the mode [forceAsciiMode] replaced; false when nothing was forced. */
    suspend fun restoreAsciiMode(): Boolean

    suspend fun deploy()

    suspend fun updateConfig()

    suspend fun syncUserData(): Boolean

    suspend fun processKey(
        value: Int,
        modifiers: UInt = 0u,
        isVirtual: Boolean = true,
    ): Boolean

    suspend fun processKey(
        value: KeyValue,
        modifiers: KeyModifiers,
        isVirtual: Boolean = true,
    ): Boolean

    suspend fun simulateKeySequence(
        sequence: String,
    ): Boolean

    suspend fun selectCandidate(idx: Int, global: Boolean): Boolean

    suspend fun deleteCandidate(idx: Int, global: Boolean): Boolean

    suspend fun changeCandidatePage(backward: Boolean): Boolean

    /** 重新读取一次 Rime 的响应并广播出去（不改输入状态）。 */
    suspend fun refreshCandidates()

    suspend fun moveCursorPos(position: Int)

    suspend fun availableSchemata(): Array<SchemaItem>

    suspend fun enabledSchemata(): Array<SchemaItem>

    suspend fun setEnabledSchemata(schemaIds: Array<String>): Boolean

    suspend fun selectedSchemata(): Array<SchemaItem>

    suspend fun selectedSchemaId(): String

    suspend fun selectSchema(schemaId: String): Boolean

    suspend fun currentSchema(): RimeSchema

    suspend fun commitComposition(): Boolean

    suspend fun clearComposition()

    /**
     * 丢弃当前组合段（含预测插件造的 rawInput 为空的「联想」伪组合段）。
     *
     * 与 [clearComposition] 的区别：这里会先给 Rime 发一个 Escape 让预测插件收手，
     * 但那条 Escape **不会**被转发成客户端按键事件 —— 转发会让把 ESC 当「退出」的应用
     * 自己 finish（华为文件管理一获得输入焦点就弹回，见 HANDOFF-20261122.md）。
     */
    suspend fun discardComposition()

    suspend fun getRawInput(): String

    suspend fun setRuntimeOption(
        option: String,
        value: Boolean,
    )

    suspend fun getRuntimeOption(option: String): Boolean

    suspend fun setNullInputType(value: Boolean)

    suspend fun getCandidates(
        startIndex: Int,
        limit: Int,
    ): Array<CandidateProto>

    /**
     * Read candidates within one Rime dispatcher task. Neither block nor fetch may suspend.
     * The fetch function is valid only during block; do not retain it or use it on another thread.
     * This does not retain a snapshot across separate calls.
     */
    suspend fun <T> readCandidatesAtomically(
        block: (fetch: (startIndex: Int, limit: Int) -> Array<CandidateProto>) -> T,
    ): T

    suspend fun setCandidatePagingMode(enabled: Boolean)
}
