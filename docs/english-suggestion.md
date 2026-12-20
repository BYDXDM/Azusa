# 英文联想（前缀补全）

英文模式（`ascii_mode`）下打字时，候选栏给出当前前缀能补全的英文单词，点候选把剩下的字母补上屏。

例如输入 `hel` → 候选 `hello` `help` `helpful` `held` `hell`，点 `hello` 即补上 `lo`。

---

## 为什么单独做

英文模式走 Rime 的 `ascii_composer`，对每个字母直接 `CommitText`，**不经过任何
translator**，所以 librime 这一侧没有候选可出。联想只能在 Kotlin 侧做：

| 文件 | 职责 |
|---|---|
| `ime/text/EnglishSuggestion.kt` | 前缀状态、词表查询、候选生成与替换 |
| `assets/english/words.txt` | 词表，按词频从高到低（google-10000-english + 词汇表 + 技术词，约 1.17 万条） |
| `TrimeInputMethodService` | 在 `commitText` 收口处喂字符；退格、回车、切框时清前缀 |

## 判定规则

- 前缀长度 ≥ 2 才出候选（单个字母候选太多没意义）
- 词表按词频排序，取**前 8 个**前缀匹配
- 与前缀完全相同的词不列出（已经打完了）
- 大小写跟随已输入的前缀：`Hel` → `Hello`，`HEL` → `HELLO`
- 空格/标点/中文候选/回车/切输入框/切中英模式 → 前缀清空
- 退格 → 前缀缩短一位
- 点过一次候选后，直到下一个词边界前不再联想（避免在词中间又弹候选）

## 候选怎么进候选栏

Rime 在英文模式下发出的是空候选。`EnglishSuggestion.overrideBulk` /
`overridePaged` 在 UI 侧把空候选替换成本次联想结果：

- `InputView.handleRimeMessage(BulkCandidatesMessage)` → `overrideBulk`
- `CandidatesView.handleRimeMessage(PagedCandidatesMessage)` → `overridePaged`
- 展开页 `CandidatesPagingSource` 在联想生效时直接返回联想候选，不读 librime

前缀变化后调用 `rime.runIfReady { refreshCandidates() }`（`RimeApi.refreshCandidates`
= `emitResponse()`）让候选栏收到新消息。

点候选：`TrimeInputMethodService.completeEnglishSuggestion(index)` 把后缀
`commitText` 上屏，同时清掉 `englishBuffer`（纠错缓冲里还留着已输入的前缀字母）。

## 已移除：英文自动学习

原来的 `AutoLearnEnglish` 会把每次上屏的英文词写进 `custom_phrase.txt`
（`code=text`、`weight=100`）。实测（2026-12-20）该文件被塞了 141 条：API key
（`sk-…`、`cfk_…`、`cfut_…`）、MD5 哈希、拼错的词（`realse`、`workbuddu`），
并且在中文拼音候选里混入这些英文词条。

已删除该功能及两处调用（`Rime.processKeyInner`、`TrimeInputMethodService.commitText`）。
手机上的 `custom_phrase.txt` 已清空（原文件备份为 `custom_phrase.txt.bak-autolearn`）。
