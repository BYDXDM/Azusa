/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.data.rime

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.io.File

private fun readRepo(rel: String): String = File(rel).readText(Charsets.UTF_8)

/** 提取 patch 下缩进两空格的指定键值块（到下一个两空格键或文件尾），去掉注释与空白以便跨文件比较。 */
private fun yamlBlock(text: String, key: String): String {
    val lines = text.lines()
    val start = lines.indexOfFirst { line ->
        val t = line.trimStart()
        val indent = line.length - t.length
        indent == 2 && (t == "$key:" || t == "\"$key\":" || t == "'$key':")
    }
    if (start < 0) return ""
    val rest = lines.drop(start + 1)
    val nextKey = rest.indexOfFirst { l ->
        val t = l.trimStart()
        (l.length - t.length) == 2 && t.isNotEmpty() && !t.startsWith("-") && !t.startsWith("#")
    }
    val block = if (nextKey < 0) lines.subList(start + 1, lines.size) else lines.subList(start + 1, start + 1 + nextKey)
    return block.filter { it.trim().isNotEmpty() && !it.trim().startsWith("#") }
        .joinToString("\n") { it.trim().replace(Regex("\\s+"), " ") }
}

private fun yamlSectionOfSchema(text: String, key: String): String {
    // schema 顶层（缩进 0）块：mydomain_abbrev: / mymain:
    val lines = text.lines()
    val start = lines.indexOfFirst { it == "$key:" }
    if (start < 0) return ""
    val rest = lines.drop(start + 1)
    val nextTop = rest.indexOfFirst { l ->
        val t = l.trimStart()
        (l.length - t.length) == 0 && t.isNotEmpty() && !t.startsWith("#")
    }
    val end = if (nextTop < 0) lines.size else start + 1 + nextTop
    return lines.subList(start, end).filter { it.trim().isNotEmpty() && !it.trim().startsWith("#") }.joinToString("\n")
}

class PinyinAndPredictionConfigTest :
    StringSpec({
        "关闭口音模糊音与邻键字母互换，只保留标准简拼与轻度拼写纠错" {
            val custom = readRepo("data/rime/myvocab/mydomain.custom.yaml")
            for (bad in listOf(
                "pinyin:/zh_z_bufen",
                "pinyin:/n_l_bufen",
                "pinyin:/r_l_bufen",
                "pinyin:/hu_f_buhun",
                "pinyin:/eng_ong_bufen",
                "pinyin:/en_eng_bufen",
            )) {
                custom.contains(bad) shouldBe false
            }
            Regex("derive/\\^\\[?\\w\\]?/[a-z]/").containsMatchIn(custom) shouldBe false
            custom.contains("derive/^q/w/") shouldBe false
            custom.contains("pinyin:/abbreviation") shouldBe true
        }

        "mydomain 与 luna_pinyin 的 algebra 保持一致，避免 speller 与 luna_pinyin.prism 错位" {
            val a = yamlBlock(readRepo("data/rime/myvocab/mydomain.custom.yaml"), "speller/algebra")
            val b = yamlBlock(readRepo("data/rime/myvocab/luna_pinyin.custom.yaml"), "speller/algebra")
            a.isEmpty() shouldBe false
            a shouldBe b
        }

        "不同词典/prism 的翻译器不得共写主用户词库，主用户词库换新干净名" {
            val schema = readRepo("data/rime/myvocab/mydomain.schema.yaml")
            val mainSec = yamlSectionOfSchema(schema, "mymain")
            val abbrevSec = yamlSectionOfSchema(schema, "mydomain_abbrev")
            mainSec.contains("user_dict:") shouldBe true
            mainSec.contains("user_dict: mydomain.user") shouldBe false
            abbrevSec.contains("enable_user_dict: false") shouldBe true
            abbrevSec.contains("user_dict: mydomain.user") shouldBe false

            val custom = readRepo("data/rime/myvocab/mydomain.custom.yaml")
            yamlBlock(custom, "mydomain_latin").contains("enable_user_dict: false") shouldBe true
        }

        "联想只猜一步且 predict.txt 是大规模带拼音码的真实搭配源、不含 \$ 占位词根" {
            val custom = readRepo("data/rime/myvocab/mydomain.custom.yaml")
            custom.contains("max_iterations: 3") shouldBe false
            custom.contains("max_iterations: 1") shouldBe true

            val txt = readRepo("data/rime/myvocab/predict.txt")
            val rows = txt.lines().map { it.trimEnd('\r') }.filter { it.isNotEmpty() && !it.startsWith("#") }
            (rows.size > 30000) shouldBe true
            val heads = HashSet<String>()
            for (r in rows) {
                val cols = r.split("\t")
                (cols.size == 4) shouldBe true
                ((cols[2].toDoubleOrNull() ?: 0.0) > 0.0) shouldBe true
                (cols[0].isNotEmpty() && cols[0] != "\$") shouldBe true
                cols[1].isNotEmpty() && cols[3].isNotEmpty() shouldBe true
                heads += cols[0]
            }
            ("今天" in heads) shouldBe true
            ("我们" in heads) shouldBe true
        }

        "小词典不再把零汉字域名/英文词挂到中文拼音下，也不含残缺拼音错码" {
            val dict = readRepo("data/rime/myvocab/mydomain.dict.yaml")
            val body = dict.substringAfter("...\n").lines().filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
            val badBindings = mutableListOf<String>()
            for (line in body) {
                val p = line.split("\t")
                if (p.size < 2) continue
                val word = p[0]
                val code = p[1]
                val hasHan = word.any { it in '一'..'鿿' }
                if (!hasHan && code.contains(' ')) badBindings += line
            }
            badBindings shouldBe emptyList()
            dict.contains("\nwork\two r\t") shouldBe false
            dict.contains("\nDeepSeek\tde e p\t") shouldBe false
        }

        "BA 权重按白霜刻度保留在首页且软件名短别名已删除，Lua 过滤器会丢弃拉丁缩写乱候选" {
            val dict = readRepo("data/rime/myvocab/mydomain.dict.yaml")
            val baLine = dict.lines().firstOrNull { it.startsWith("BA\tba\t") }
            baLine shouldBe "BA\tba\t60000"
            for (alias in listOf("Clash\tcl\t", "Shadowsocks\tss\t", "DeepSeek\tds\t", "GitHub\tgh\t")) {
                dict.contains(alias) shouldBe false
            }
            val lua = readRepo("src/main/assets/shared/lua/mydomain_candidate_order.lua")
            lua.contains("should_drop") shouldBe true
            lua.contains("env.engine.context.input") shouldBe true
            lua.contains("has_latin") shouldBe true

            val schema = readRepo("data/rime/myvocab/mydomain.schema.yaml")
            val terms = yamlSectionOfSchema(schema, "mydomain_terms")
            terms.contains("initial_quality: 1.0") shouldBe true

            val custom = readRepo("data/rime/myvocab/mydomain.custom.yaml")
            yamlBlock(custom, "mydomain_latin").contains("initial_quality: 2.0") shouldBe true
        }
    })
