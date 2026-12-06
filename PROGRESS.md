# 上游合并侦察报告

- 状态：**hand_back** —— 等 `develop` 合入 A–E 五本成果后重派
- 日期：2026-12-06
- 现场：worktree `D:\ai\work\wt-merge`，分支 `feat/merge-upstream`，基点 `develop` @ `ab82f787`
- 本次范围：**只做侦察与预算，未执行任何写历史操作**（无 merge / rebase / cherry-pick / merge --no-commit / push）

---

## 1. 为什么此刻停下

`develop` 仍是 `ab82f787`。同仓库另外五条分支全部停在同一 commit：

| worktree | 分支 | HEAD |
|---|---|---|
| trime-build | develop | ab82f787 |
| wt-ai | feat/ai-polish | ab82f787 |
| wt-clean | feat/perf-clean | ab82f787 |
| wt-contrast | feat/adaptive-contrast | ab82f787 |
| wt-data | feat/data-layer | ab82f787 |
| wt-voice | feat/voice | ab82f787 |

任务书第 1 步的前置条件（「develop 已包含前面几本任务的成果」）不成立，因此按任务书停下，只保留本次量出的规模数据，供五本落地后直接开工。

## 2. 基线测试（在本分支 ab82f787 上跑）

| 项 | 值 |
|---|---|
| 命令 | `.\gradlew.bat :app:testDebugUnitTest --no-daemon` |
| 结果 | BUILD SUCCESSFUL in 1m45s，39 actionable tasks: 39 executed |
| 用例数 | **502** |
| skipped | **0** |
| failures / errors | 0 / 0 |
| 测试类 | 51 个 XML（`app\build\test-results\testDebugUnitTest`） |
| 纯执行耗时 | 5.1 s（不含 Gradle 配置与编译） |
| 日志 | `D:\ai\work\ime-goals\merge-baseline-test.log` |

用例数与 skipped 由 `app\build\test-results\testDebugUnitTest\*.xml` 的 `tests=` / `skipped=` 属性累加得出；跑前先记录目录 mtime，跑后确认 mtime 已变（`2026-12-06T02:04:57Z` = 本地 10:04:57），确保读的是本次结果而不是历史残留。

**合并后的验收基线就是这 502 / 0 / 0。**

## 3. 上游未合提交数

| 项 | 值 |
|---|---|
| 上游远端 | `https://github.com/osfans/trime.git` |
| 上游默认分支 | **`develop`**（不是 master / main，由 `git ls-remote --symref` 实测） |
| `upstream/develop` | `93cd488fdbdefb7d4ecdd3b9520645d264c07885` |
| 合并基点 | `411ed71653769849d73c90fada5c4226e943497c` |
| **未合提交数** `git rev-list --count develop..upstream/develop` | **127**（与任务书的 127 一致，说明任务书写就时上游也停在这个位置） |
| 本地领先 `git rev-list --count upstream/develop..develop` | 115 |

## 4. 冲突规模（只读估算）

| 指标 | 数值 | 来源命令 |
|---|---|---|
| 上游自基点改动文件 | 302 | `git diff --name-only 411ed716..upstream/develop` |
| 本地自基点改动文件 | 353 | `git diff --name-only 411ed716..develop` |
| 两侧**都碰过**的文件 | 78 | 对上两条清单排序后求交集（`Sort-Object` + `Compare-Object`） |
| **精确冲突文件** | **71** | `git merge-tree --write-tree --name-only develop upstream/develop` |
| ├ 内容冲突（双方改同一块） | 42 | 同上 |
| ├ modify/delete（一方改、一方删） | 25 | 同上 |
| └ file location（本地新增，上游要挪目录） | 4 | 同上 |

`git merge-tree --write-tree` 是本仓库估规模的关键命令：**它只读，不写工作区、不产生 MERGE_HEAD、不需要干净的树**，直接给出三方合并后的树与冲突清单，正是任务书禁止 `merge --no-commit` 试算时唯一安全的替代。退出码 1 即代表有冲突（正常现象，不是命令失败）；result tree `3d886159a2fda88496fac25591cc99af6dba7eb1`。

**注意 78 → 71 的落差**：78 个文件两侧都碰过，但其中 7 个能自动合并（改动落在不同区域），真正需要人手的只有 71 个。

逐文件明细见 `MERGE_LOG.md`。

## 5. 只读估算方法（可复现）

```powershell
# 上游默认分支（别假设 master/main）
git ls-remote --symref upstream HEAD

# 取上游
git -c http.proxy=http://127.0.0.1:7890 fetch upstream develop

# 规模
git rev-list --count develop..upstream/develop     # 127 未合
git rev-list --count upstream/develop..develop     # 115 本地领先
git merge-base develop upstream/develop            # 411ed716

# 两侧改动文件 + 交集
git diff --name-only 411ed716..upstream/develop    # 302
git diff --name-only 411ed716..develop             # 353

# 精确冲突（只读，唯一安全的"试算"）
git merge-tree --write-tree --name-only develop upstream/develop

# 重命名映射（判断 rename+modify 这类最难的冲突）
git diff --name-status -M40% 411ed716 upstream/develop | Select-String "^R"

# 单个文件的本地改动规模
git diff --numstat 411ed716 develop -- <path>
```

## 6. 上游这 127 个提交做了什么（结构性变更）

这部分决定了合并的难度——**不是逐行改代码，而是整套包结构换了名**：

| 上游变更 | 本地对应 | 影响 |
|---|---|---|
| `daemon/RimeSession.kt` → `daemon/RimeConnection.kt`（R097） | 本地大量代码持有 `RimeSession` | 全仓库 import 与类型改名 |
| `data/base/{DataChecksums,DataDiff,DataManager}.kt` → `core/data/`（R087/R098…） | 本地 `core/data` 是空包 | 数据层整体搬家 |
| `data/db/*` → `data/clip/*`（`ClipDatabase`/`ClipboardDao`/`FavoriteDao`…） | 本地 `data/db` 有定制 | 剪贴板/收藏库整体重写 + 新 `LegacyClipMigrator` |
| `data/sync/` 整包 16 文件删除 | 本地有 `RimeStartupGate`、`SyncPathMap` 定制 | 外部同步功能被上游移除或改写，本地定制要重新找落点 |
| `ime/window/BoardWindow` 体系 → `ime/page/InputPage` + `InputNavigator` + `InputHost` | 本地 `KeyboardWindow` 有 +324 行定制 | **最重的一处**：窗口体系换成语义不同的页面栈 |
| `*Window.kt` → `*Page.kt`（Keyboard/Segments/SwitchOption/Liquid/Clipboard） | 本地各有一到数百行定制 | 6 个 rename+modify |
| `data/theme/{FontManager,KeyActionManager,LiquidData}.kt` 删除，新增 `ThemeFonts`/`ColorScheme`/`ThemeYaml` | 本地引用旧类 | 主题层改名 |
| `theme.generalStyle` → `theme.style` | 本地新增 `effectiveCandidateBarHeight` 扩展挂在这里 | 扩展函数的接收者要跟着改 |
| `GeneralStyle` 等模型改 `kotlinx.serialization @Serializable`，新增 `MaybeStringList`/`KeyActionToken` | 本地用 `stringList()` 手写容错 | 上游从框架层解决了本地补丁要解决的问题 |
| 新增 `trime-reproducible-build` CMake target、`-ffile-prefix-map`、`--build-id=none` | 本地改了同一批 CMake 文件 | 可叠加，但顺序有讲究 |
| `assets/shared` 9 文件（本地内联 42 文件） | 本地把 luna/stroke/essay 全量内联 | **架构分歧**，见下 |

### 6.1 assets 是架构分歧，不是普通冲突

| 时点 | `assets/shared` 文件数 |
|---|---|
| 合并基点 411ed716 | 16 |
| 上游 develop | 9（删 `luna-pinyin`/`stroke`/`essay` 三个 submodule，加 `pinyin-simp`） |
| 本地 develop | 42（把三个 submodule 的内容全量内联进仓库） |

本地对 `assets/shared` 的改动是 `+1227334 / -1684`（`essay.txt` +442721、`luna_pinyin.dict.yaml` +669073、`stroke.dict.yaml` +111510）。上游则往相反方向走：把内置方案从仓库里移出去。

这一条**没法用「保留哪一边」解决**，必须在合并前定一个原则（我倾向保留本地：内联是这个 fork 的既有交付形态，改回 submodule 会动打包与首启部署流程）。已在 MERGE_LOG 标为待定。

## 7. 本地定制集中在哪（合并时必须守住）

按「丢了就回归」的程度排：

1. **键盘空白类修复**（`KeyboardWindow`/现在是 `KeyboardPage`，本地 +324 行）
   - `selectKeyboardName` 兜底必须返回**主题里真实存在的**键盘名，不能返回字面量 `"default"`——fork 主题没有 `default`，返回它就构造出零按键键盘，首次进输入法整块空白。
   - 符号面板翻页动画后视图必须归位，否则下次挂载跑出屏幕（同样表现为空白）。
2. **中英切换的记忆污染修复**（`mountKeyboard`/`unmountKeyboard` 的 `syncAsciiMode` / `recordAsciiMode` 参数）：由 `ascii_mode` 变化驱动的换键盘必须传 `false`，否则用户刚切到的状态被打回去，表现为「按了没反应」。
3. **候选栏字号与高度**：`effectiveCandidateBarHeight` 扩展 + 候选文字不缩放（`scaleMode=None`）+ 18sp 配 32dp 框（`candidatePadding=8`、`candidateSpacing=6f`）。框比字矮会把字上下裁掉。
4. **回车键直发 Enter**（`returnKeyAsEnter`）：键面显示与行为必须同步（`EnterKeyDisplayDelegate` + `TrimeInputMethodService`）。
5. **剪贴板**：非法正则容错（`PatternSyntaxException` 不能让协程崩）、去重键 = 时间戳 + 内容（部分应用连续复制时间戳不变）、建议条点击读**实时**剪贴板而非 `lastBean`、键盘显示时补读一次。
6. **黑名单**（`BlacklistStore` + 分页源过滤 + 候选栏菜单项）。
7. **键盘背景/横竖屏**（`ColorManager` 的 ImageDecoder/AnimatedImageDrawable、`LandscapeOverlay`）。
8. **键距用户覆盖**（`resolveUserOverride` + `keyGapOverride`）。
9. **F07 文档 ID 越界**：`RimeDataProvider.isChildDocumentId` 必须按路径段判定，裸 `startsWith` 会把 `files/folder-sibling/file` 误认成 `files/folder/file` 的子文档。
10. **用户词典页 launcher 注册时机**：必须在 Fragment `STARTED` 前注册，放在字段初始化而不是 `onCreateView`。
11. **签名配置 UTF-8 读取**（`ProjectExtensions.kt`）：`Properties.load(InputStream)` 按 ISO-8859-1 解码，仓库路径含中文时 `storeFile` 乱码 → 签名静默失效 → 产物变 `-unsigned.apk`。
12. **AI 联想 / 本地 HTTP API / TypedCharCounter / EnglishCorrector**（`TrimeInputMethodService` 的大块新增）。
13. **CMake 插件链**：`RIME_PLUGINS` 含 `librime-predict` + `librime-ai-predict`，且带 Windows 无 Developer Mode 时的软链兜底逻辑。

## 8. 给重派后的施工顺序建议

1. 先合 `assets/shared` 与 `.github` 的 modify/delete（先定原则，后做）；`assets` 若定「保留本地」，把上游新增的 `pinyin-simp` 一并收下。
2. 再做上游单向删除类的 modify/delete 与 file location（`data/base`→`core/data`、`data/db`→`data/clip`、`*Window`→`*Page`、`window`→`page`），这些是把本地代码**搬位置**，先做完能让后面 42 个内容冲突少一半噪音。
3. 然后 `RimeSession`→`RimeConnection`、`theme.generalStyle`→`theme.style`、`FontManager`→`theme.fonts` 的机械改名（可批量 sed，但每批之后必须编译）。
4. 最后才动 6 个 rename+modify（`ClipboardHelper`、`InputFeedbackManager`、`KeyboardPage`、`SegmentsPage`、`SwitchOptionPage`、`LiquidPage`）与 `TrimeInputMethodService`/`InputView` 这类大改，逐个「以上游为骨架、回贴本地定制」。
5. 全程每批之后跑 `:app:testDebugUnitTest`，以 **502 / 0 skipped / 0 failure** 为不退化的硬线；测试代码本身也在冲突清单里（4 个 theme 测试），改测试之前先确认是「断言过时」还是「行为回归」。

## 9. 环境与坑（本次踩到的）

- **构建槽位**：六路并行只剩约 3–6 GB 空闲内存，`gradle.properties:10` 是 `-Xmx4096M`，第三路必爆。跑 Gradle 前必须抢 `D:\ai\work\ime-goals\.build-slots\slot-{1,2}`，跑完删除；槽 mtime 超 60 分钟视为死锁可直接删。本次实测 10:03:16 抢到 slot-1、10:05:01 释放。
- **`git fetch` 的退出码**：pwsh 里 `git fetch upstream develop` 即使成功也可能返回 exit 1（git 把进度写 stderr，PowerShell 按 NativeCommandError 处理）。判断成功看 stdout 有没有 `* branch develop -> FETCH_HEAD`，不要只看退出码。
- **`git merge-tree --write-tree` 退出码 1 = 有冲突，不是失败**，这正是它的正常返回。
- 上游默认分支用 `git ls-remote --symref` 实测，本仓库是 `develop`。


---

## 附：本文件在本次侦察前已有一份内容，被整体替换

本 worktree 的 `PROGRESS.md` 原本是另一份 **37 行**的记录——**「Trime 安装后无法输入中文」修复记录（2026-10-01 ~ 2026-10-05）**，含基线核对、`RimeStartupGate` 卡死的定位过程、干净安装验收结论。本次任务书要求本文件记录合并侦察数据，故整文件被替换。

原文没有丢，可从合并基点取回：

```powershell
git show ab82f787:PROGRESS.md
```

其中一条结论对本任务直接有用，已并入第 7 节：**`data/sync/RimeStartupGate.kt` 的 `if (!storageChoiceDone) return true` 在默认配置下必然成立**（默认 `dataStorageMode = EXTERNAL_SYNC` + 空 tree URI），于是全新安装时 Rime 根本不启动 → `ThemeScope is not ready yet` → 键盘整块空白。这个「从未做过存储选择就按应用内存储直接启动」的语义在合并中必须原样保住，而该文件恰好落在 file-location 冲突里（`data/sync/` → `core/data/`）。

## 10. 本轮合并执行结果（2026-12-06）

| 项 | 值 |
|---|---|
| 合并提交 | `6c7a8700`（父 `be751051` + `93cd488f`；合并过程提交 `4ecd6dde` 因 submodule 指针修正被 amend） |
| MERGE_HEAD | 无（合并已完成） |
| 冲突文件 | 71 个全部逐文件裁决，明细见 `MERGE_LOG.md` 的 E.1–E.14 |
| `:app:assembleDebug` | BUILD SUCCESSFUL |
| `:app:testDebugUnitTest` | **502 用例 / 0 failed / 0 skipped**（43 个 XML；基线 502 / 0 / 0，用例数持平、skipped 未增） |
| 构建命令 | `cd D:\ai\work\wt-merge`，`GRADLE_USER_HOME=D:\Android\gradle-home`、`JAVA_HOME=jdk-17.0.17.10-hotspot`，`.\gradlew.bat --no-daemon :app:assembleDebug :app:testDebugUnitTest -PbuildABI=arm64-v8a` |
| 工作树 | 干净（`syncRimeSharedData` 重写的 `assets/shared/luna_pinyin.dict.yaml` 已 `git checkout --` 还原） |
| 交付补丁 | 编译/测试修复作为一个补丁提交，不含任何 gradle 配置改动 |

**关键裁决回放**（细节见 MERGE_LOG）：

- fork 救命修复全部保住：`KeyboardWindow` → `KeyboardPage` 的 `selectKeyboardName` 主题真实键盘名兜底、`syncAsciiMode`/`recordAsciiMode` 语义（`attachKeyboard(resetInputState)`）、`TextKey.hideSymbol/slideFixed`、`TextKeyboard.scrollable`、`Key.appearanceType` 对 Shift 的特例、`effectiveCandidateViewHeight/effectiveCandidateBarHeight` 几何、GIF 键盘背景、AI 联想（`Rime.publishAiPredictionToRime` + `rime_jni.cc:refreshAiPrediction`）、`ClipboardHelper` 的 hash 去重/`currentClipText`/`onKeyboardHidden`、`handleReturnKey` 全量动作表、`RimeStartupGate` 的「从未做过存储选择直接启动」语义（改由 `UserDataManager.isStorageAvailable()` 承载）、`SymbolInputRunner` 参数集、`InputFeedbackManager` 钢琴音、展开候选页的分页（黑名单/缺字形过滤 + 从候选栏末尾接着展开 + `unrolledCandidateOffset` 偏移）。
- `assets/shared` 本地优先：保住本地内联的 45 个文件，`git rm --cached` 掉 3 个悬空的 pinyin_simp 符号链接（本地方案实际用 `luna_pinyin_simp`）。
- 上游重构照收：`ime/page` 体系（InputNavigator/InputRoute/InputPage）、`core/data/UserDataManager` 外部同步引擎、`@Serializable` 主题模型 + `ColorKey`/`ColorTable`/`ThemeColors`、`ThemeFonts` 字体 API、`RimeConnection`/`RimeDaemon.connect/disconnect` 会话池、`EditorEnterAction`。
- 环境侧（不入库）：NDK `30.0.16248370`、`platforms;android-37.0`、`build-tools;37.0.0`、`cmake;4.1.2` 按工程声明安装；`app/boost-1.92.0.tar.xz` 预置；**未改任何 gradle 配置**。

**尚未验证的部分（诚实记录）**：本轮的「绿」是 JVM 单测 + `assembleDebug` 的绿，**没有真机/模拟器人工验收**。主题渲染、键盘切换、中英切换、候选展开、剪贴板、AI 联想这些 fork 行为只靠代码等价性与单测覆盖，真机回归仍待做。
