# DELETED.md — 死代码判定与证据（分支 feat/perf-clean）

## 2026-12-24 空格触控板重做连带删除（fix/ime-four-ux）

用户拍板改为「纯 iPhone 触控板」（键帽平滑淡出露出键盘背景，去掉放大镜气泡，不再盖纯色矩形）。
三查在改动前实跑：代码引用仅 `KeyView` / `KeyboardView` / `KeyboardPage` / `InputView` 的字段、DI 绑定与参数传递（已全部同步拆除）；
`fitSuffix` / `FittedTextCache` 仅被自身与 `CursorLoupeFitSuffixTest` 引用；`res/`、Manifest、`jni`、`assets`、proguard、`tools`、`script`、`codegen` 命中均为 0。

| 删除文件 | 原因 |
|---|---|
| `app/src/main/java/com/osfans/trime/ime/keyboard/TrackpadUi.kt` | 纯色矩形遮盖层移除，改由 `KeyboardView.setTrackpadMode` 对子键做 alpha 淡出 |
| `app/src/main/java/com/osfans/trime/ime/keyboard/CursorLoupeUi.kt` | 空格触控板放大镜气泡移除（不再走 Rime/光标锚点气泡） |
| `app/src/test/java/com/osfans/trime/ime/keyboard/CursorLoupeFitSuffixTest.kt` | 仅测试上述被删 `CursorLoupeUi.kt` 内私有排版辅助函数 |

判定标准：**三处检查同时为空**才判死并删除；任何一处有命中就转「存疑保留」。
- 查一（符号/类名）：`git grep -n -I <名字> -- .`（全仓：app / build-logic / codegen / tools / docs）。
- 查二（字符串形式引用）：同一条 grep 覆盖反射调用名、intent action、XML/主题里按名字写死的注册名；本仓库主题与布局是 `*.yaml`/`res/xml`，本次所有目标在这两处均 0 命中。
- 查三（打包/平台引用）：`app/src/main/res`、`app/src/main/AndroidManifest.xml`、`app/src/main/jni`（JNI 符号形如 `Java_com_osfans_trime_*`）、`app/src/main/assets`、`app/proguard-rules.pro`，外加 `tools/`、`script/`、`codegen/` 里按名字扫描源码的脚本。

命令模板（以 `getNearestKeys` 为例，逐条实跑）：
```
git grep -n -I getNearestKeys -- .                                  # 查一+查二
git grep -n -I getNearestKeys -- app/src/main/res app/src/main/AndroidManifest.xml app/src/main/jni app/src/main/assets app/proguard-rules.pro
git grep -n -I getNearestKeys -- tools script codegen
```

## 一、判定为死代码并已删除（三查皆空）

| 位置 | 符号 | 查一（全仓命中） | 查二（字符串/反射/xml） | 查三（res/Manifest/jni/assets/tools） |
|---|---|---|---|---|
| `app/src/main/java/com/osfans/trime/ime/keyboard/Keyboard.kt:540` | `fun getNearestKeys(x: Int, y: Int): IntArray?` | 1（仅声明） | 0 | 0 |
| 同上 `Keyboard.kt:493` | `private fun computeNearestNeighbors()` | 2（声明 + getNearestKeys 内调用） | 0 | 0 |
| 同上 `Keyboard.kt:115-120` | `mCellWidth` / `mCellHeight` / `gridNeighbors` / `proximityThreshold` / `keyWidth` | 仅上述两函数体内使用 | 0 | 0 |
| 同上 companion | `GRID_WIDTH` / `GRID_HEIGHT` / `GRID_SIZE` / `SEARCH_DISTANCE` | 仅上面这些成员使用 | 0 | 0 |
| `app/src/main/java/com/osfans/trime/daemon/RimeDaemon.kt:235` | `fun restartRime(fullCheck: Boolean = false)` | 2（声明 + CHANGELOG.md:188 记的是**已被替换掉的旧名** RestartRime，非引用） | 0 | 0 |
| 同上 `RimeDaemon.kt:176` | `private var restartId` | 2（声明 + restartRime 内自增） | 0 | 0 |
| `app/src/main/java/com/osfans/trime/ime/core/InputView.kt:430-440` | `showCursorLoupe()` / `hideCursorLoupe()` / `refreshCursorLoupe()` | 3（三条都只有声明） | 0 | 0 |
| `app/src/main/java/com/osfans/trime/util/Drawable.kt:42` | `borderlessRippleDrawable` | 1（仅声明） | 0 | 0 |
| 同上 `Drawable.kt:49` | `pressHighlightDrawable` | 2（声明 + 名字是 `circlePressHighlightDrawable` 的子串） | 0 | 0 |
| 同上 `Drawable.kt:55` | `circlePressHighlightDrawable` | 1（仅声明） | 0 | 0 |
| 同上 `Drawable.kt:64,73` | `borderDrawable`（两个重载） | 2（两条都是声明） | 0 | 0 |
| `app/src/main/java/com/osfans/trime/util/Exception.kt:29` | `errorArg` | 1（仅声明） | 0 | 0 |
| 同上 `Exception.kt:34` | `errorRuntime` | 1（仅声明） | 0 | 0 |

连带清掉的 import（删完即无引用，留着会被 ktlint 的 no-unused-imports 判死）：
`Keyboard.kt` 的 `kotlin.math.pow`；`Drawable.kt` 的 `ShapeDrawable`、`StateListDrawable`、`OvalShape`、`Build`、`RequiresApi`。

### 删完发现的一处「测试即引用」（已回退，属于存疑保留）

`RimeDaemon.kt:220` 的 `private inline fun sendNotification` 原本随 `restartRime` 一起删掉了（它确实只被 `restartRime` 调用），
但 `app/src/test/java/com/osfans/trime/daemon/DeferredStopPolicyTest.kt:108-115` 是**扫源码文本**的结构测试：
它从 `init {` 切到 `private inline fun sendNotification` 再断言片段内容，删掉这个函数后 `indexOf` 返回 -1，
`substring` 直接抛 `java.lang.StringIndexOutOfBoundsException`（实测 `DeferredStopPolicyTest.kt:112`，全套 507 用例里唯一失败）。
结论：这个符号被测试当锚点引用，属于「走了第三种检查也查不到的引用」，按「宁可少删」回退保留，
只删 `restartRime` 与 `restartId`（`git diff` 净删 40 行、0 行新增），import 也不动。
## 二、判为「存疑保留」（三查有命中，一律不动）

| 位置 | 命中在哪 | 判定 |
|---|---|---|
| `app/src/main/java/com/osfans/trime/api/LocalApiServer.kt` | `TrimeInputMethodService.kt:40,106,281,413` | 活 |
| `app/src/main/java/com/osfans/trime/ime/text/EnglishCorrector.kt` | `Rime.kt:472`、`TrimeInputMethodService.kt:702,750,756,897`、`EnglishInputBuffer.kt`、单测 `CorrectionPolicyTest` | 活 |
| `app/src/main/java/com/osfans/trime/core/RimeMaintenanceMutex.kt` | `Rime.kt:106,160` | 活 |
| `app/src/main/java/com/osfans/trime/data/sync/RimeDataSync.kt` | 十余处调用 + `build-logic` 的 `RimeDataSyncPlugin`（Gradle 任务直接调它） | 活 |
| `app/src/main/java/com/osfans/trime/data/sync/SafPathCache.kt` | `RimeDataSync.kt:240,345,487`、`AtomicSafFileCopy.kt:26` | 活 |
| `app/src/main/java/com/osfans/trime/data/opencc/OpenCCDictManager.kt` | `Rime.kt:478`、`OpenCCDictionary.kt:32`、`TextDictionary.kt:33`，且 `app/src/main/jni/librime_jni/opencc.cc:16,28` 有 JNI 符号 `Java_com_osfans_trime_data_opencc_OpenCCDictManager_*` | 活（查三救命：删了 JNI 才对不上） |
| `app/src/main/java/com/osfans/trime/util/Logcat.kt` | `DeveloperFragment.kt:15,45`、`LogActivity.kt:27,107,118`、`LogView.kt:17,41,71` | 活 |
| `app/src/main/java/com/osfans/trime/util/NinePatchBitmapFactory.kt` | `ColorManager.kt` 两处 | 活 |
| `app/src/main/java/com/osfans/trime/ime/window/BoardWindowManager.kt` | 8 处 | 活 |
| `app/src/main/java/com/osfans/trime/util/NaiveDustman.kt` | `SchemaListFragment.kt:15,27`（直接 new） | 活（拿它做反向验证） |
| `app/src/main/java/com/osfans/trime/data/userdict/CustomPhraseStore.kt` | `ai/AutoLearnEnglish.kt:4`、`BlacklistStore.kt`、`CustomPhraseFragment.kt`、`CustomPhraseStoreTest` 13 处 | 活 |
| `app/src/main/java/com/osfans/trime/core/RimeProto.kt` | 文件内 `CommitProto`/`CandidateProto`/`CompositionProto`/`ContextProto`/`StatusProto`/`Candidates`，被 `Rime.kt` 等大量使用 | 活（文件名误导：不是死类） |
| `app/src/main/java/com/osfans/trime/data/opencc/dict/OpenCCDictionary.kt` | `OpenCCDictManager` / `Dictionary` / `TextDictionary` 共用 | 活 |
| `app/src/main/java/com/osfans/trime/util/Drawable.kt:19,23` | `rippleDrawable`/`roundedRippleDrawable` 被 `ClipboardSuggestionUi.kt:12,93,116`、`CandidateItemUi.kt:23,192`、`LiquidTabsUi.kt:17,59,73` 使用 | 活（只删同文件的另外五个） |
| `app/src/main/java/com/osfans/trime/util/Exception.kt:12,24` | `errorT` 被 `errorState` 内部调用；`errorState` 被 `Logcat.kt:56` 使用 | 活 |

## 三、反向验证（证明上面这套检查真的会报错，不是自说自话）

见 PROGRESS.md 的「反向验证」一节：临时删掉上表里判为「活」的 `util/NaiveDustman.kt`（`SchemaListFragment.kt:27` 直接 new），
`compileDebugKotlin` 必须报未解析引用；贴出报错后立即 `git checkout --` 还原。
