/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.data.rime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain
import java.io.File

class LibrimeBackspacePatchTest :
    StringSpec({
        val patchPath = "src/main/jni/patches/librime-0001-express-editor-backspace.patch"

        "退格补丁包含已选部分词后只删剩余输入的保护条件" {
            val patch = File(patchPath).readText(Charsets.UTF_8)
            patch shouldContain "confirmed_pos > 0 && confirmed_pos < ctx->caret_pos()"
            patch shouldContain "ctx->PopInput()"
        }

        "CMake 配置阶段自动补打 librime 退格补丁，子模块重置或重装后不会静默丢失" {
            val rimeCmake = File("src/main/jni/cmake/Rime.cmake").readText(Charsets.UTF_8)
            rimeCmake shouldContain "librime-0001-express-editor-backspace.patch"
            rimeCmake shouldContain "git apply"
            // Windows 工作区补丁常为 CRLF，子模块源码可能为 LF（或反过来），必须忽略行尾空白才能双向幂等
            rimeCmake shouldContain "--ignore-whitespace"
            val applyIndex = rimeCmake.indexOf("librime-0001-express-editor-backspace.patch")
            val addSubdirIndex = rimeCmake.indexOf("add_subdirectory(librime)")
            check(applyIndex >= 0 && addSubdirIndex > applyIndex) {
                "补丁必须在 add_subdirectory(librime) 之前应用"
            }
        }

        "Makefile 的 patch-apply 目标也包含该补丁" {
            val makefile = File("../Makefile").readText(Charsets.UTF_8).replace("\r\n", "\n")
            val target = makefile.substringAfter("patch-apply:").substringBefore("\ndebug:")
            target shouldContain patchPath
        }

        "native 缓存哈希纳入补丁目录，补丁变更不会复用旧 so 缓存" {
            val hashPlugin =
                File("../build-logic/convention/src/main/kotlin/NativeCacheHashPlugin.kt").readText(Charsets.UTF_8)
            hashPlugin shouldContain "src/main/jni/patches"
        }
    })
