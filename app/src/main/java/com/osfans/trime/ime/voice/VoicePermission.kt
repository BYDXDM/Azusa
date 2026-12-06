/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import timber.log.Timber

private const val TAG = "VoicePermission"

/**
 * 录音权限的查询与「已经提示过」的记账。
 *
 * 输入法服务没法自己拉起系统权限对话框（那必须由 Activity 发起），
 * 所以这里只负责：查权限、记「提示过一次」、把用户送到本应用的权限页。
 * 记「提示过」是为了满足「拒绝之后不要再反复弹」。
 */
object VoicePermission {
    private const val PREFS_NAME = "voice_input"
    private const val KEY_PROMPTED = "record_audio_prompted"

    fun isGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** 是否已经提示过用户去开权限 */
    fun wasPrompted(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PROMPTED, false)

    fun markPrompted(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PROMPTED, true)
            .apply()
    }

    /** 打开本应用的权限详情页。输入法没有 Activity，必须带 NEW_TASK。 */
    fun openAppSettings(context: Context) {
        val intent =
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { Timber.tag(TAG).w(it, "打开应用权限设置页失败") }
    }
}
