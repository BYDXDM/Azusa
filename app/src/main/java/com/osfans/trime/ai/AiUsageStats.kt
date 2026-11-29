/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ai

import com.osfans.trime.util.appContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * AI 联想的用量统计。
 *
 * 网关的 /v1/chat/completions 响应里带 `usage`（prompt/completion/total_tokens）与
 * `quota`（模型、已用百分比、重置时间），这里按天聚合写入独立的 SharedPreferences，
 * 避免污染 AppPrefs 那份全局配置。
 *
 * 每天一个 key，值用逗号分隔的四元组 `requests,prompt,completion,total`；
 * 只保留最近 [KEEP_DAYS] 天，写入时顺手清掉更早的。
 */
object AiUsageStats {
    private const val PREFS_NAME = "ai_usage"
    private const val KEY_PREFIX = "day/"
    private const val KEY_QUOTA_PERCENT = "quota/percent"
    private const val KEY_QUOTA_RESET_AT = "quota/reset_at"
    private const val KEY_QUOTA_MODEL = "quota/model"
    private const val KEEP_DAYS = 30

    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    /** 一段时间内的累计用量。 */
    data class Day(
        val requests: Int = 0,
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
        val totalTokens: Int = 0,
    ) {
        operator fun plus(other: Day): Day =
            Day(
                requests + other.requests,
                promptTokens + other.promptTokens,
                completionTokens + other.completionTokens,
                totalTokens + other.totalTokens,
            )
    }

    /** 网关回报的配额信息，与具体某次请求无关，取最后一次。 */
    data class Quota(
        val percent: Int,
        val resetAtSeconds: Long,
        val model: String,
    )

    private fun prefs() = appContext.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)

    private fun keyOf(day: String) = KEY_PREFIX + day

    private fun dayOf(millis: Long) = dayFormat.format(Date(millis))

    fun record(usage: AiPredictionClient.Usage) {
        val editor = prefs().edit()
        val today = dayOf(System.currentTimeMillis())
        val old = readDay(today)
        val merged =
            old.copy(
                requests = old.requests + 1,
                promptTokens = old.promptTokens + usage.promptTokens,
                completionTokens = old.completionTokens + usage.completionTokens,
                totalTokens = old.totalTokens + usage.totalTokens,
            )
        editor.putString(keyOf(today), serialize(merged))
        usage.quotaPercent?.let { editor.putInt(KEY_QUOTA_PERCENT, it) }
        usage.quotaResetAt?.let { editor.putLong(KEY_QUOTA_RESET_AT, it) }
        usage.quotaModel?.let { editor.putString(KEY_QUOTA_MODEL, it) }
        editor.apply()
        prune(today)
    }

    fun today(): Day = readDay(dayOf(System.currentTimeMillis()))

    /** 最近 [days] 天（含今天）的累计。 */
    fun recent(days: Int): Day {
        val now = System.currentTimeMillis()
        var sum = Day()
        for (i in 0 until days) {
            sum += readDay(dayOf(now - i * 24L * 60L * 60L * 1000L))
        }
        return sum
    }

    /** 全部留存日期的累计。 */
    fun total(): Day =
        prefs().all.entries
            .filter { it.key.startsWith(KEY_PREFIX) }
            .map { deserialize(it.value as? String) }
            .fold(Day()) { acc, day -> acc + day }

    fun lastQuota(): Quota? {
        val p = prefs()
        if (!p.contains(KEY_QUOTA_PERCENT)) return null
        return Quota(
            percent = p.getInt(KEY_QUOTA_PERCENT, 0),
            resetAtSeconds = p.getLong(KEY_QUOTA_RESET_AT, 0L),
            model = p.getString(KEY_QUOTA_MODEL, "").orEmpty(),
        )
    }

    private fun readDay(day: String): Day = deserialize(prefs().getString(keyOf(day), null))

    private fun serialize(day: Day): String =
        "${day.requests},${day.promptTokens},${day.completionTokens},${day.totalTokens}"

    private fun deserialize(raw: String?): Day {
        if (raw.isNullOrBlank()) return Day()
        val parts = raw.split(',')
        if (parts.size != 4) return Day()
        val nums = parts.map { it.toIntOrNull() ?: 0 }
        return Day(nums[0], nums[1], nums[2], nums[3])
    }

    /** 清掉超过 [KEEP_DAYS] 的旧记录。 */
    private fun prune(today: String) {
        val p = prefs()
        val oldest = dayOf(System.currentTimeMillis() - (KEEP_DAYS - 1) * 24L * 60L * 60L * 1000L)
        val stale = p.all.keys.filter { it.startsWith(KEY_PREFIX) && it.removePrefix(KEY_PREFIX) < oldest }
        if (stale.isEmpty()) return
        val editor = p.edit()
        stale.forEach { editor.remove(it) }
        editor.apply()
    }
}
