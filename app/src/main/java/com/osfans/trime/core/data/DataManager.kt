/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core.data

import android.content.res.AssetManager
import com.osfans.trime.TrimeApplication
import com.osfans.trime.core.Rime
import com.osfans.trime.data.base.PredictDbSwap
import com.osfans.trime.util.FileUtils
import com.osfans.trime.util.appContext
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object DataManager {
    const val CUSTOM_PHRASE_FILE_NAME = "custom_phrase.txt"
    const val BLACKLIST_FILE_NAME = "blacklist.txt"

    private const val DATA_CHECKSUMS_NAME = "checksums.json"
    private const val DEFAULT_CUSTOM_FILE_NAME = "default.custom.yaml"

    /** shared 下随包发布、需镜像到 Rime 用户目录的资源目录（见 [mirrorPackagedDirs]）。 */
    private val PACKAGED_MIRROR_DIRS = arrayOf("backgrounds", "soundeffect", "fonts")

    /** 联想训练数据（随包发布，设备上编译成 [PREDICT_DB_NAME]）。 */
    private const val PREDICT_TEXT_NAME = "predict.txt"

    /** 联想词库（predictor 插件从 Rime 用户目录读这个文件）。 */
    private const val PREDICT_DB_NAME = "predict.db"

    /** 记录 predict.db 是用哪版 predict.txt 编的，避免每次启动重编。 */
    private const val PREDICT_DB_STAMP_NAME = "predict.db.version"

    private const val LEGACY_SCHEMA_LIST_CUSTOM_PATCH = """
      patch:
        schema_list:
          - schema: luna_pinyin
          - schema: luna_pinyin_simp
    """

    private const val SCHEMA_LIST_CUSTOM_PATCH = """
      patch:
        schema_list:
          - schema: mydomain
          - schema: luna_pinyin_simp
          - schema: luna_pinyin
    """

    /** 测试可见：首次干净初始化写入用户目录的默认方案列表补丁内容。 */
    internal fun defaultSchemaListPatch(): String = SCHEMA_LIST_CUSTOM_PATCH.trimIndent()

    private val lock = ReentrantLock()

    private val json by lazy { Json }

    private fun deserializeDataChecksums(raw: String): DataChecksums = json.decodeFromString<DataChecksums>(raw)

    private fun serializeDataChecksums(checksums: DataChecksums): String = json.encodeToString(checksums)

    // The record describes one deployed tree, and the tree's directory changes with the
    // boot mode: the device-protected files dir before the first unlock, the external
    // files dir afterwards. Keep one record per mode in the internal files dir, or a
    // normal-mode run would overwrite the direct-boot record while deploying elsewhere,
    // and the next direct boot would trust it and skip deploying its own copy.
    private val filesDir get() = TrimeApplication.getInstance().directBootAwareContext.filesDir

    private fun AssetManager.dataChecksums(): DataChecksums = open(DATA_CHECKSUMS_NAME)
        .bufferedReader()
        .use { it.readText() }
        .let { deserializeDataChecksums(it) }

    private val externalFilesDir get() = TrimeApplication.getInstance().externalFilesDir

    // 目录用 lazy 求值：JVM 单测里 TrimeApplication 尚未初始化，object 初始化阶段
    // 触碰 getInstance() 会抛 ExceptionInInitializerError，连常量函数都无法调用。
    val sharedDataDir by lazy { File(externalFilesDir, "shared").also { it.mkdirs() } }
    val userDataDir by lazy { File(externalFilesDir, "rime").also { it.mkdirs() } }

    val prebuiltDataDir by lazy { File(sharedDataDir, "build") }
    val stagingDir by lazy { File(userDataDir, "build") }

    /**
     * Return the absolute path of the compiled config file
     * based on given resource id.
     *
     * @param resourceId usually equals the config file name without the extension
     * @return the absolute path of the compiled config file
     */
    @JvmStatic
    fun resolveDeployedResourcePath(resourceId: String): String {
        val defaultPath = File(stagingDir, "$resourceId.yaml")
        if (!defaultPath.exists()) {
            val fallbackPath = File(prebuiltDataDir, "$resourceId.yaml")
            if (fallbackPath.exists()) return fallbackPath.absolutePath
        }
        return defaultPath.absolutePath
    }

    fun sync() = lock.withLock {
        val destChecksumsFile = File(filesDir, DATA_CHECKSUMS_NAME)
        val oldChecksums =
            destChecksumsFile
                .runCatching { deserializeDataChecksums(bufferedReader().use { it.readText() }) }
                .getOrElse { DataChecksums("", emptyMap()) }

        val newChecksums = appContext.assets.dataChecksums()

        DataDiff.diff(oldChecksums, newChecksums).sortedByDescending { it.ordinal }.forEach {
            Timber.d("Diff: $it")
            when (it) {
                is DataDiff.CreateFile,
                is DataDiff.UpdateFile,
                -> appContext.assets.copyFile(it.path)

                is DataDiff.DeleteDir,
                is DataDiff.DeleteFile,
                -> removePath(it.path).getOrThrow()
            }
        }

        destChecksumsFile.bufferedWriter().use {
            it.write(serializeDataChecksums(newChecksums))
        }

        ensureDefaultCustomConfigLocked()
        mirrorPackagedDirs()

        Timber.d("Synced!")
    }

    /** 首次干净初始化写入默认方案列表；调用方需持有 [lock]。 */
    private fun ensureDefaultCustomConfigLocked() {
        val custom = File(userDataDir, DEFAULT_CUSTOM_FILE_NAME)
        val defaultPatch = SCHEMA_LIST_CUSTOM_PATCH.trimIndent()
        val changed =
            when {
                !custom.exists() -> {
                    if (custom.createNewFile()) {
                        custom.writeText(defaultPatch)
                        true
                    } else {
                        false
                    }
                }

                // 旧版本生成的默认补丁不含 mydomain（BA/崩铁/科学上网词库）：
                // 内容与旧默认逐字一致（即用户从未改过）时迁移到新默认；改过的不动。
                custom.readText() == LEGACY_SCHEMA_LIST_CUSTOM_PATCH.trimIndent() -> {
                    custom.writeText(defaultPatch)
                    true
                }

                else -> false
            }

        if (changed) {
            // 方案列表变化后，普通启动（fullCheck=false）不会重编译既有缓存；
            // 升级安装时外置 rime 目录往往整体残留，旧 build 里没有新默认方案
            // （如 mydomain），会话只能落到无方案态。清掉 staging 强制下次启动
            // 全量重部署（一次性的分钟级开销），用户词典不受影响。
            FileUtils.delete(stagingDir)
        }
    }

    /**
     * 把 shared 下随包发布的资源目录镜像到 Rime 用户目录
     * （背景图：ColorManager 从 <userDataDir>/backgrounds/<folder>/ 读图；
     * 按键音效：SoundEffectManager 从 <userDataDir>/soundeffect/ 读包；
     * 字体：FontManager 只从 <userDataDir>/fonts 读）。
     * copy-if-missing / 尺寸变化才覆盖，用户自己放的文件不受影响。
     */
    private fun mirrorPackagedDirs() {
        for (name in PACKAGED_MIRROR_DIRS) {
            val src = File(sharedDataDir, name)
            val dst = File(userDataDir, name)
            if (!src.isDirectory) continue
            src.walkTopDown().filter { it.isFile }.forEach { file ->
                val rel = file.relativeTo(src)
                val target = File(dst, rel.path)
                if (!target.exists() || target.length() != file.length()) {
                    target.parentFile?.mkdirs()
                    file.copyTo(target, overwrite = true)
                }
            }
        }
        buildPredictDb()
    }

    /**
     * 由随包的 predict.txt 在设备上编译联想词库 predict.db。
     *
     * 只在 predict.txt 变化时重编（用长度当版本号，够用且零成本）；
     * 失败不影响启动，只是联想功能不生效。
     */
    private fun buildPredictDb() {
        val src = File(sharedDataDir, PREDICT_TEXT_NAME)
        if (!src.isFile) return
        val target = File(userDataDir, PREDICT_DB_NAME)
        val stamp = File(userDataDir, PREDICT_DB_STAMP_NAME)
        val version = "${src.length()}"
        if (target.isFile && stamp.isFile && stamp.readText() == version) return

        // 先编到同目录的临时文件，校验通过后再原子替换：构建失败或产物损坏时
        // 用户原有的 predict.db 不受影响（见 PredictDbSwap）。
        val scratch = File(userDataDir, "$PREDICT_DB_NAME.building.tmp")
        runCatching {
            val ok = Rime.buildPredictDb(src.readText(), scratch.absolutePath)
            if (!ok) {
                Timber.w("Predict db build returned false")
                return@runCatching
            }
            if (PredictDbSwap.replace(target, scratch)) {
                stamp.writeText(version)
                Timber.i("Predict db built: %d bytes", target.length())
            } else {
                Timber.w("Predict db build rejected, keeping the previous db")
            }
        }.onFailure {
            Timber.w(it, "Failed to build predict db")
        }
        // 失败路径可能留下半成品，不能让它下次被当成新词库。
        if (scratch.exists()) scratch.delete()
    }

    private fun AssetManager.copyFile(filename: String) {
        open(filename).use { i ->
            File(externalFilesDir, filename)
                .also { it.parentFile?.mkdirs() }
                .outputStream()
                .use { o -> i.copyTo(o) }
        }
    }

    private fun removePath(path: String) = FileUtils.delete(externalFilesDir.resolve(path))
}
