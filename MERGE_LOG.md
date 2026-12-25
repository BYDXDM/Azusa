# 预计冲突清单（MERGE_LOG）

- 现场：`feat/merge-upstream` @ `ab82f787`，合并 {`develop`,`upstream/develop`}
- 上游 `upstream/develop` = `93cd488f`（127 个未合提交），合并基点 = `411ed716`
- 冲突总数 **71**：内容冲突 42、modify/delete 25、file location 4
- 来源：`git merge-tree --write-tree --name-only develop upstream/develop`（只读，未产生 MERGE_HEAD）
- **本文件是「预计」，不是裁决。**凡是标注 **待定** 的，都要在真正合并时读过两侧代码再定；标「建议」的也只代表当前的取舍方向。

图例：**本地** = `develop` 相对基点的改动；**上游** = `upstream/develop` 相对基点的改动。

---

## A. 内容冲突（42 个）

### A.1 构建与文档

- **README.md** — 本地：整体替换为 fork 盘点版（trime-build 说明、分支与远程表）。上游：英文措辞、徽章、年份改 2026。**建议**：保留本地（这份 README 描述的是 fork 自己的交付形态），不吸收上游文字修订。
- **build-logic/convention/src/main/kotlin/ProjectExtensions.kt** — 本地：`Properties` 改用 UTF-8 reader 读取 + `isIgnoreExitValue = true`。上游：`setIgnoreExitValue(true)`、新增 `androidSdkDirectory` 属性。**建议**：两边合并；**UTF-8 修复必须保留**（`Properties.load(InputStream)` 按 ISO-8859-1 解码，仓库路径含中文时 `storeFile` 乱码 → 签名静默失效 → 产物变 `-unsigned.apk`）。

### A.2 应用入口与核心

- **TrimeApplication.kt** — 本地：`ImeSwitchHint` 广播接收、`isLandscapeBySize`、`ColorManager.onSystemNightModeChange`。上游：`data.clip.ClipboardHelper` + `FavoriteHelper`、新增 `RimeDaemon`/`ThemeManager`/`userManager`。**建议**：保留本地广播与横竖屏判定，import 改指 `data.clip`。
- **core/Rime.kt** — 本地：`ai.AutoLearnEnglish`、`RimeStartupGate`、`text.EnglishCorrector`、`@Volatile asciiTipsGeneration`、`commitComposition`/`processKeyInner` 定制。上游：`DataManager`→`core.data.DataManager`、新增 `UserDataManager`/`RimeMaintenanceMutex`/`sharedInputState`、删 `ExternalSyncFallback`。**建议**：保留本地定制 + 适配新 import；deploy 的外部同步段 **待定**（取决于 `data/sync` 被删后本地 `SyncPathMap` 的落点）。
- **daemon/RimeDaemon.kt** — 本地：`stopPending` + `requestFinalizeLocked`（引擎启动中收到 finalize 的 F04 处理）。上游：`RimeSession`→`RimeConnection`、`connections`/`establish`/`ensureEstablished`/`tryStartRimeLocked`。**建议**：以上游新 API 为骨架，把本地 `stopPending` 语义移植进去。

### A.3 数据层

- **data/clip/ClipboardHelper.kt**（rename+modify，上游自 `data/db/` R063 63%）— 本地：非法正则容错（`PatternSyntaxException` 不能让复制路径的协程崩）、去重键改为「时间戳 + 内容」（部分应用连续复制 timestamp 不变）、「键盘本次弹出期间已处理内容」集合、建议条点击读**实时**系统剪贴板（`ingest` 是异步的，`lastBean` 会贴出上一条）、键盘收起时标记已见、键盘每次显示时补读一次。上游：整包搬到 `data/clip`，配合新 `ClipDatabase`/`ClipboardDao`/`LegacyClipMigrator`。**建议**：以上游 `data/clip` 版为基线，逐个回贴本地这 6 处；因相似度仅 63%，**逐段核对，标待定**。
- **data/theme/ColorManager.kt** — 本地：`isLandscape`、`ImageDecoder`/`AnimatedImageDrawable`、`init(configuration)`、`activateScheme(notify)`、背景图支持。上游：`maxMemory/8` → `MIN_BITMAP_CACHE_SIZE = 8*1024`、`ceil`、`DataManager`→`core.data`。**建议**：保留本地背景图/横竖屏，吸收上游缓存下限与 `ceil` 修复。
- **data/theme/Theme.kt** — 本地：缺 `name`/`style` 时退化为默认值（防 `No valid theme available` 白屏）。上游：改 `kotlinx.serialization @Serializable`（`style: GeneralStyle = GeneralStyle()`、`preedit`、`window`）。**建议**：本地容错语义必须重写进上游 Serializable 模型——**待定**，属结构性重写，不是行级合并。
- **data/theme/model/GeneralStyle.kt** — 本地：手写 `stringList()` 兼容标量写法（`key_font: latin.ttf`）。上游：`@Serializable` + `MaybeStringList`（`Scalar`/`Empty`）从框架层解决同一问题。**建议**：采上游 `MaybeStringList`，本地 `stringList()` 补丁可弃。
- **data/theme/model/TextKeyboard.kt** — 本地：新增 `scrollable`/`hideSymbol`/`slideFixed` 三字段及解析。上游：`@Serializable`、`asciiMode` 由 `Boolean` 改 `Int = 1`、新增 `hilited*` 颜色。**建议**：保留本地三字段并迁到 Serializable 风格；`asciiMode` 类型变化要连带改所有用法（`Keyboard.kt`、`ThemeGoldenTest`）。

### A.4 输入法界面

- **ime/bar/InputBarDelegate.kt** — 本地：`effectiveCandidateBarHeight`、剪贴板 42 字截断加省略号、优先读实时剪贴板。上游：`RimeSession`→`RimeConnection`、`data.db`→`data.clip`、`BoardWindow`→`InputPage`/`InputNavigator`。**建议**：保留本地截断与实时读取，页面体系采上游——**待定**（页面体系换掉后调用点全部变化）。
- **ime/bar/ui/ButtonsBarUi.kt** — 本地：`theme.generalStyle.effectiveCandidateBarHeight`。上游：`theme.generalStyle`→`theme.style`。**建议**：合成 `theme.style.effectiveCandidateBarHeight`，扩展函数接收者随之迁到 `theme.style`。
- **ime/bar/ui/TabUi.kt** — 本地：同上 + 「`textSize` 已是 sp，不要再包 `sp()`」的注释。上游：`theme.generalStyle`→`theme.style`。**建议**：同上。
- **ime/broadcast/EnterKeyDisplayDelegate.kt** — 本地：`returnKeyAsEnter` 开关（键面显示与行为必须同步）。上游：重构 `updateLabel(inputType, imeOptions, actionId, actionLabel)` + 新类 `ime.core.EditorEnterAction.resolve` + `theme.style.enterLabelMode`。**建议**：保留本地回车直发判定，嵌入上游新 `updateLabel` 结构。
- **ime/candidates/CandidateItemUi.kt** — 本地：候选字号不缩放（`scaleMode = None`）、`effectiveCandidateBarHeight`/`ViewHeight`、「不重复包 sp」。上游：`FontManager`→`theme.fonts`、`theme.style.*`、新增 `candidateTextVerticalBias`/`candidatePadding`。**建议**：保留本地字号规则，其余采上游。
- **ime/candidates/compact/CompactCandidateDelegate.kt** — 本地：`refreshUnrolled(visiblePrefix)` + `adapter.visibleCount` + `unrolledCandidateOffset`/`shouldShowUnrollButton`、去掉 `canScrollHorizontally`。上游：`RimeSession`→`RimeConnection`、`canExpand`、`UnrollButtonStateMachine`。**建议**：保留本地展开按钮算法，适配上游类型名——**待定**。
- **ime/candidates/unrolled/CandidatesPagingSource.kt** — 本地：引入 `IndexedCandidate(index, proto)` + `BlacklistStore` + `CandidateGlyphFilter`（在分页源滤黑名单）。上游：`RimeSession`→`RimeConnection`、`startIndex = params.key ?: 0`（本地是 `?: offset`）。**建议**：保留本地 `IndexedCandidate` 与黑名单过滤；`startIndex` 取值哪个对要实测——**待定**。
- **ime/candidates/unrolled/PagingCandidateViewAdapter.kt** — 本地：适配 `IndexedCandidate`（diff 按 index 比较）。上游：删 `offset`/`refreshWith`，改用 `prepare(highlightedIndex)` 避免展开页闪白。**建议**：保留本地 `IndexedCandidate`，采纳上游 `prepare`——**待定**（两者改的是同一个刷新时机）。
- **ime/clipboard/ClipboardTitleUi.kt** — 本地：`effectiveCandidateBarHeight`。上游：`theme.generalStyle`→`theme.style`。**建议**：同 `TabUi.kt`。
- **ime/core/BaseInputView.kt** — 本地：`BlacklistStore` + `onBlacklistUpdated` 回调 + 菜单「加入黑名单」。上游：`RimeSession`→`RimeConnection`、`InputFeedbackManager` 移到 `ime.feedback`。**建议**：保留本地黑名单菜单，改 import。
- **ime/core/InputView.kt** — 本地：`CursorLoupeUi`、`TrackpadUi`、`CompactCandidateDelegate`、`BaseUnrolledCandidateWindow` 绑定。上游：`BoardWindow` 体系 → `InputPage`/`InputNavigator`/`InputHost`、`FloatingKeyboardDelegate`/`FloatingKeyboardGeometry`、`KeyboardPage`。**建议**：**待定**，这是触控板/光标放大镜与上游页面栈的正面冲突，需要先定「本地这几个 UI 组件怎么挂到 InputPage 上」。
- **ime/core/TrimeInputMethodService.kt** — 本地：`AiPredictionController`、`LocalApiServer`、`TypedCharCounter`、`CorrectionPolicy`、`EnglishCorrector`、`data.db.ClipboardHelper`、回车键处理。上游：`RimeSession`→`RimeConnection`、`RimeDaemon.createSession`→`connect`、`PackageNameCache`、编辑器动作重构。**建议**：保留本地 AI/统计/纠错，API 全换 `RimeConnection`——**待定**，改动量大。

### A.5 键盘与页面

- **ime/feedback/InputFeedbackManager.kt**（rename+modify，上游自 `ime/keyboard/` R058）— 本地：首次启用自动激活随包钢琴音效、历史音量 50% → 20% 一次性下调（只在恰好等于旧值 50 时改）、`import_preset` 最大展开层数防环。上游：包迁移到 `ime/feedback`。**建议**：跟上游包迁移，保留本地音效激活与音量下调。
- **ime/keyboard/CommonKeyboardActionListener.kt** — 本地：`CLEAR_SETTLE_MS = 80` 的「删除键上滑清空」（清完预编辑串等 Rime 推结果再全选删除）、`SystemClock`/`ExtractedTextRequest`/`InputConnection`/`virtualKeyCharacterMap`。上游：`RimeSession`→`RimeConnection`、`KeyActionManager`/`LiquidData` 删除改 `Theme`/`LiquidKeyboard`、`BoardWindow`→`InputPage`/`InputRoute`。**建议**：保留本地清空逻辑，适配新类。
- **ime/keyboard/Key.kt** — 本地：`hideSymbol`/`slideFixed`、`symbolLabel` 回落规则、Shift 三态不靠背景高亮。上游：构造改 `(theme, keyDef)`、`KeyActionToken`、`orAbsent`、`getFirstConnectionOrNull`。**建议**：保留本地三态与 `hideSymbol`，适配构造参数。
- **ime/keyboard/Keyboard.kt** — 本地：`resolveUserOverride` + `AppPrefs.keyboard.keyGapOverride`（键距用户覆盖）、`pickLandscape`。上游：`floating`/`floatingScalePercent`、`theme.style.*`。**建议**：保留本地用户覆盖与横竖屏选择，其余采上游。
- **ime/keyboard/KeyboardPage.kt**（rename+modify，上游自 `ime/keyboard/KeyboardWindow.kt` R052，本地 +324/-28）— 本地：`selectKeyboardName` 兜底必须返回主题里真实存在的键盘名（否则零按键、界面整块空白）、`mountKeyboard`/`unmountKeyboard` 的 `syncAsciiMode`/`recordAsciiMode` 参数（由 `ascii_mode` 变化驱动的换键盘必须传 `false`，否则中英切换「按了没反应」）、`import_preset` 防环 `depth`、符号面板左右拖动翻页、换分组回顶部、翻页动画后视图归位（不归位下次挂载跑出屏幕 = 符号面板空白）、本地 HTTP API 的 `currentKeyboardId` 只读副本。上游：`BoardWindow` 体系 → `InputPage`，类名与生命周期随之改。**建议**：**这是全清单最重的一处**，以上游 `KeyboardPage` 为骨架，把本地上述 7 条逻辑逐条移植，**待定**且需实测回归（空白键盘、中英切换、符号面板空白三个真机现象）。
- **ime/segments/SegmentsPage.kt**（rename+modify，上游自 `SegmentsWindow.kt` R059，本地 +2/-1）— 本地改动极小。上游：重命名 + 页面体系适配。**建议**：直接采上游，回贴那 1–2 行。
- **ime/switches/SwitchOptionPage.kt**（rename+modify，上游自 `SwitchOptionWindow.kt` R088，本地 +2/-1）— 同 `SegmentsPage.kt`。
- **ime/symbol/LiquidPage.kt**（rename+modify，上游自 `LiquidWindow.kt` R064，本地 +8/-6）— 本地：符号分组页序（`SYMBOLS_PAGE_ORDER`，2026-10-25 起每组一张长面板，去掉 `*_p2`，∧/∨ 跳上下组）。上游：重命名 + 页面体系适配。**建议**：采上游结构，回贴本地页序定义。

### A.6 系统接口与设置

- **provider/RimeDataProvider.kt** — 本地：`isChildDocumentId` 按路径段判定（F07：裸 `startsWith` 会把 `files/folder-sibling/file` 误认成 `files/folder/file` 的子文档）、`fileFromDocId`、`docIdPrefix`。上游：`resolveDocumentsRoot(externalFilesDir)`、外部目录未就绪时 `return false`、`FLAG_SUPPORTS_COPY`/`MOVE`。**建议**：保留本地 `isChildDocumentId` 修复，其余采上游。
- **ui/main/settings/userdict/UserDictionaryFragment.kt** — 本地：restore/import/export 的 `ActivityResultLauncher` 改为字段初始化注册（必须在 Fragment `STARTED` 前）+ `merge = true`。上游：改用 `io.github.whiredplanck.storageaccess.StorageAccess.pickFile`。**建议**：保留本地注册时机修复；是否引入上游 StorageAccess **待定**（会换掉整个取文件交互）。

### A.7 原生构建

- **app/src/main/jni/cmake/Rime.cmake** — 本地：`RIME_PLUGINS` 增 `librime-predict`/`librime-ai-predict`，并自写插件目录链接逻辑（Windows 无 Developer Mode 时 `file(CREATE_LINK)` 造真符号链接会失败）。上游：`trime-reproducible-build` target、`-ffile-prefix-map`、`BUILD_TEST` 选项。**建议**：保留本地插件列表与链接修复，吸收上游 reproducible-build；注意上游把 `-ffile-prefix-map` 改成经 target 传递，本地链接逻辑要跟着改成 `target_link_libraries(... trime-reproducible-build)`。
- **app/src/main/jni/librime_jni/CMakeLists.txt** — 本地：加 `librime-predict/src`、`librime-ai-predict/src` 头文件路径。上游：`file(GLOB ... CONFIGURE_DEPENDS)` 取代 `aux_source_directory`、OpenCC 注释、`target_link_libraries(... PRIVATE ...)`、`--build-id=none`。**建议**：保留本地两行 include，吸收上游 glob 与链接选项。
- **app/src/main/jni/librime_jni/rime_jni.cc** — 本地：`ai_predict_store.h`/`predict_db.h`、`rime_require_module_ai_predict()`、候选 `limit` 16 → 64（候选条按整条列表布局，截到 16 时第 17 个起看不到）。上游：session pool（`pool_.releaseAll()`、`setProperty`、`SessionHolder` 重构）。**建议**：保留本地插件与 64 候选，session pool 采上游。

### A.8 资源

- **app/src/main/res/values/strings.xml** — 本地：`app_name` = Azusa、`return_key_as_enter`/`keyboard_background`/`blacklist*` 等新串。上游：文案润色（`privacy_policy`、`build_info_format`、`Theme`/`Color scheme` 改名）、修 `xliff` 命名空间（`urn:oasis:names:en:xliff` → `:tc:`）。**建议**：两边都留——本地新增串全保留，上游文字修订与 `xliff` 修正一并吸收；冲突点集中在同名字符串的文案。
- **app/src/main/res/values-zh-rCN/strings.xml** — 同 `values/strings.xml`（本地 Azusa + AI 联想 + 回车直发 + 键盘背景 vs 上游文案修订）。
- **app/src/main/res/values-zh-rTW/strings.xml** — 同上。

### A.9 测试

- **app/src/test/java/com/osfans/trime/data/theme/GeneralStyleTest.kt** — 本地：断言 fork 主题值（`candidatePadding 8`、`candidateSpacing 6f`、`candidateTextSize 18f`、`candidateViewHeight 28`）。上游：断言 `MaybeStringList.Scalar` 与字体标量解码。**建议**：两者都保留（本地主题数值 + 上游新字体语义）。
- **app/src/test/java/com/osfans/trime/data/theme/ThemeDslExpanderTest.kt** — 本地：fork 删了 `letter`/`scj6` 键盘，改用同文件 fixture 覆盖 `__include`。上游：改用 `ThemeTestSupport.yaml`。**建议**：保留本地 fixture 方案，采上游 `ThemeTestSupport` 支撑类。
- **app/src/test/java/com/osfans/trime/data/theme/ThemeGoldenTest.kt** — 本地：以 fork 主题为基准（`theme.name = "Azusa"`、5 个键盘）、`candidateTextSize 18f`。上游：`theme.style`、`enterLabels`、`asciiMode: Int`、新增「每个 presetKeyboard 至少一键」断言。**建议**：保留本地基准数值，采上游结构性断言。
- **app/src/test/java/com/osfans/trime/data/theme/ThemeScopeTest.kt** — 本地：断言「scheme 缺的键继承主题默认配色」（`backColor 0xF7F8FA`、`textColor 0x1A1A1A`）。上游：`ThemeScope(theme, parseHexColor)` 新签名 + `updateScheme` 异常路径。**建议**：保留本地继承语义断言，适配新构造签名。

---

## B. modify/delete（25 个）

判断原则：**「上游删掉的类」不是简单保留本地版**——多数是搬了家，本地改动要跟着搬到新位置，而不是把旧类从上游那边复活。

### B.1 CI 配置（4 个，本地删 / 上游改）

- **.github/workflows/commit-ci.yml** — 本地：删除。上游：修改。**建议**：保留删除（fork 不在 GitHub Actions 上构建，走 trime-build 自己的流程）；若以后要恢复 CI，单独立项，不要混在合并里。
- **.github/workflows/nightly-ci.yml** — 同上。
- **.github/workflows/pull-request-ci.yml** — 同上。
- **.github/workflows/release-ci.yml** — 同上。
> 另有一个上游新增的 workflow 文件不冲突，可直接采上游。

### B.2 assets/shared（10 个，上游删 / 本地改）

- **app/src/main/assets/shared/essay.txt** — 本地：随 fork 全量内联进仓库（原本是 submodule 内容）。上游：删除，改用 `pinyin-simp`。**建议**：保留本地文件；理由与风险见本节末的拍板项。
- **app/src/main/assets/shared/luna_pinyin.dict.yaml** — 本地：随 fork 全量内联进仓库（原本是 submodule 内容）。上游：删除，改用 `pinyin-simp`。**建议**：保留本地文件；理由与风险见本节末的拍板项。
- **app/src/main/assets/shared/luna_pinyin.schema.yaml** — 本地：随 fork 全量内联进仓库（原本是 submodule 内容）。上游：删除，改用 `pinyin-simp`。**建议**：保留本地文件；理由与风险见本节末的拍板项。
- **app/src/main/assets/shared/luna_pinyin_fluency.schema.yaml** — 本地：随 fork 全量内联进仓库（原本是 submodule 内容）。上游：删除，改用 `pinyin-simp`。**建议**：保留本地文件；理由与风险见本节末的拍板项。
- **app/src/main/assets/shared/luna_pinyin_simp.schema.yaml** — 本地：随 fork 全量内联进仓库（原本是 submodule 内容）。上游：删除，改用 `pinyin-simp`。**建议**：保留本地文件；理由与风险见本节末的拍板项。
- **app/src/main/assets/shared/luna_pinyin_tw.schema.yaml** — 本地：随 fork 全量内联进仓库（原本是 submodule 内容）。上游：删除，改用 `pinyin-simp`。**建议**：保留本地文件；理由与风险见本节末的拍板项。
- **app/src/main/assets/shared/luna_quanpin.schema.yaml** — 本地：随 fork 全量内联进仓库（原本是 submodule 内容）。上游：删除，改用 `pinyin-simp`。**建议**：保留本地文件；理由与风险见本节末的拍板项。
- **app/src/main/assets/shared/pinyin.yaml** — 本地：随 fork 全量内联进仓库（原本是 submodule 内容）。上游：删除，改用 `pinyin-simp`。**建议**：保留本地文件；理由与风险见本节末的拍板项。
- **app/src/main/assets/shared/stroke.dict.yaml** — 本地：随 fork 全量内联进仓库（原本是 submodule 内容）。上游：删除，改用 `pinyin-simp`。**建议**：保留本地文件；理由与风险见本节末的拍板项。
- **app/src/main/assets/shared/stroke.schema.yaml** — 本地：随 fork 全量内联进仓库（原本是 submodule 内容）。上游：删除，改用 `pinyin-simp`。**建议**：保留本地文件；理由与风险见本节末的拍板项。

> **本节 10 个文件是同一个架构决定，必须整体拍板，不能逐个裁。** 本地把 luna/stroke/essay 三个 submodule 的内容全量内联（`assets/shared` 42 文件、+1227334/-1684），上游反向把内置方案移出仓库（.gitmodules 删 luna-pinyin/stroke/essay，加 pinyin-simp）。保留本地 = 维持既有打包与首启部署形态；跟随上游 = `assets/shared` 大清理 + 打包/部署流程改造，工作量远大于本次其余冲突，**必须单独立项**。

### B.3 上游已搬家的类（11 个，上游删 / 本地改）

以下是「上游把类挪走或重写，旧路径被删」——本地改过的旧路径应**跟随迁移**，不复活：

- **data/base/DataManager.kt** — 上游 → `core/data/DataManager.kt`（R090 附近）。本地：改过。**建议**：跟随迁移，本地改动迁进 `core/data/DataManager.kt`。
- **data/db/DatabaseBean.kt** — 上游 → `data/clip/ClipboardEntity.kt` + `FavoriteEntity.kt`。**建议**：跟随迁移，本地字段改动按语义拆到新实体。
- **data/db/DatabaseDao.kt** — 上游 → `data/clip/ClipboardDao.kt` + `FavoriteDao.kt`。**建议**：同上。
- **data/sync/OrphanCleaner.kt** — 上游：`data/sync` 整包删除。本地：改过。**建议**：**待定** —— 先查上游是把孤儿清理并进了 `core/data/`，还是彻底放弃该功能。放弃则本地要么一并删，要么把功能提成 fork 自有类。
- **data/sync/RimeDataSync.kt** — 同上。**建议**：**待定**，且这是外部同步的主类，本地 `SyncPathMap`/`RimeStartupGate` 都挂在它旁边。
- **data/sync/SyncRelativePath.kt** — 同上。**建议**：**待定**。
- **ime/candidates/unrolled/window/BaseUnrolledCandidateWindow.kt** — 上游 → `ime/candidates/unrolled/page/`。**建议**：跟随迁移。
- **ime/candidates/unrolled/window/FlexboxUnrolledCandidateWindow.kt** — 上游 rename 到 `ime/candidates/unrolled/page/FlexboxUnrolledCandidatePage.kt`（R049）。**建议**：跟随迁移。
- **ime/keyboard/KeyboardResolve.kt** — 上游删除。本地：改过（fork 的键盘名解析）。**建议**：**待定** —— fork 对它有真实依赖（`selectKeyboardName` 的兜底逻辑），必须先确认上游把这份能力并进了哪个类。
- **ime/window/BoardWindowManager.kt** — 上游 → `ime/page/InputNavigator.kt`。**建议**：跟随迁移，本地改动迁进 `InputNavigator`。
- **app/src/test/java/com/osfans/trime/ime/keyboard/KeyboardResolveTest.kt** — 上游删除。本地：改过。**建议**：跟随 `KeyboardResolve.kt` 的结论。

---

## C. file location（4 个）

这 4 个都是本地新增文件，上游因为重排包结构建议了目标目录。**建议全部按上游建议移动**——因为它们的旧父目录（`data/base`、`data/sync`、`data/db`）在上游已被删空，留在原地会变成孤立包。

- **data/base/PredictDbSwap.kt**（本地新增 72 行：`predict.db` 落临时文件 + `rename` 原子替换，`FORMAT_PREFIX = "Rime::Predict/"`）→ `core/data/PredictDbSwap.kt`。**建议**：移动，包名同步改。
- **data/sync/RimeStartupGate.kt**（本地新增 50 行：`shouldSkipStartup` 判定是否跳过 `Rime.startup`）→ `core/data/`。**建议**：移动。注意 `core/Rime.kt` 里对它的引用要跟着改。
- **data/sync/SyncPathMap.kt**（本地新增 41 行：外部同步路径映射 + duplicates 处理）→ `core/data/`。**建议**：移动；但**它的语义依赖被删掉的 `data/sync` 包**，落点是否合理 **待定**（上游可能已把外部同步整体移除）。
- **data/db/ClipboardRetention.kt**（本地新增 28 行：`expiredIds` 保留 `limit` 条未固定行）→ `data/clip/`。**建议**：移动，与上游新的 `ClipDatabase`/`ClipboardDao` 对接。

---

## D. 合并前后必须跑的东西

1. 每批改动后 `:app:testDebugUnitTest`，硬线是 **502 用例 / 0 skipped / 0 failure**（本次实测基线）。
2. 12 条「丢了就回归」的本地定制，见 `PROGRESS.md` 第 7 节；其中 3 条只有真机可见（零按键空白、中英切换无反应、符号面板空白），单测覆盖不到，必须手动验证。
3. `jni` 三个构建文件改完必须真跑一次 `assembleDebug`（含 native 编译），单靠 `testDebugUnitTest` 过不了 CMake。

---

## E. 本轮实际裁决（合并已执行，逐个文件）

> 本节取代上文所有「建议 / 待定」。合并提交：`6c7a8700`（父 `be751051` + `93cd488f`）。
> 标签：**本地** = 取本地侧；**上游** = 取上游侧；**手改** = 两侧语义合并、逐行改写。

### E.1 CI 与文档

- **.github/workflows/commit-ci.yml / nightly-ci.yml / pull-request-ci.yml / release-ci.yml**（4 个）— **本地**：保持删除。fork 不走 GitHub Actions 构建，禁改 .github/。
- **README.md** — **本地**：保留 fork 盘点版，不吸收上游英文措辞修订。
- **build-logic/convention/src/main/kotlin/ProjectExtensions.kt** — **手改**：保留本地 UTF-8 `Properties` reader（路径含中文时签名会静默失效），采纳上游 `setIgnoreExitValue(true)` 并保留解释性注释。

### E.2 assets/shared（10 个，同一架构决定整体保持本地）

- **essay.txt / luna_pinyin.dict.yaml / luna_pinyin.schema.yaml / luna_pinyin_fluency.schema.yaml / luna_pinyin_simp.schema.yaml / luna_pinyin_tw.schema.yaml / luna_quanpin.schema.yaml / pinyin.yaml / stroke.dict.yaml / stroke.schema.yaml** — **本地**：`git checkout --ours` 保住 42 文件内联现状（+1227334 行）；上游的 pinyin-simp 方案整目录切换工作量属另一立项，本次不做。同时删除 3 个指向已不存在 submodule 的悬空符号链接 `pinyin_simp.custom.yaml` / `pinyin_simp.dict.yaml` / `pinyin_simp.schema.yaml`（default.custom.yaml 与 default.yaml 引用的都是 `luna_pinyin_simp`）。

### E.3 数据层与同步引擎

- **data/base/DataManager.kt** — **上游（删）**：合并态曾两侧并存，复查全仓 350 个 .kt 后确认 `DataManager` 与 `userDataDir`/`sharedDataDir` 零引用（上游全量换成 `core/data/UserDataManager.kt`），本轮 `git rm`，只留上游搬家后的 `core/data/DataManager.kt`。
- **core/data/DataManager.kt** — **上游**：跟随上游迁移（原 `data/base/DataManager.kt` 路径冲突的另一侧）。
- **data/db/DatabaseBean.kt / data/db/DatabaseDao.kt** — **上游（删）**：语义并入 `data/clip/ClipboardEntity.kt` + `FavoriteEntity.kt` 与 `ClipboardDao.kt` + `FavoriteDao.kt`；本地 `fromClipData` 的「遍历 itemCount 取第一个非空 text」修复已随 `ClipboardHelper` 落到 `ClipboardEntity.fromClipData`。
- **data/sync/RimeDataSync.kt / data/sync/OrphanCleaner.kt** — **上游（删）**：上游用 `core/data/UserDataManager.kt`（StorageAccess + sha256 manifest + mtime 容差）整体重写外部同步，合并后的 SetupPage / ProfileSettingsFragment / SetupActivity / BackgroundSyncWork 全部指向 `UserDataManager.useExternalSync()` / `persistTreeUri()` / `isStorageAvailable()`；两套引擎同时写一棵树会互相覆盖，故不保留本地旧引擎。连带删 `app/src/test/java/com/osfans/trime/data/sync/SyncPathConsistencyTest.kt` 里 2 个 `OrphanCleaner.removeLocalOrphans` 用例（对象已不存在，非放宽断言），其余 3 个 normalize/碰撞映射用例保留。
- **data/sync/SyncRelativePath.kt** — **本地**：纯函数保留（不依赖被删的引擎），其中 `normalize` 的本地修复（不 trim 文件名首尾空格、拒绝 `.` 段、循环去前导 `/` 与 `./`）原样保留。
- **core/data/SyncPathMap.kt**（原 `data/sync/SyncPathMap.kt`）— **本地**：上游删了 `data/sync` 包，git 以改名把本文件搬到 `core/data/`（package 仍是 `data.sync`），内容与 `SyncPathConsistencyTest` 全保留。
- **core/data/RimeStartupGate.kt**（原 `data/sync/RimeStartupGate.kt`）— **本地**：类保留，但 `Rime.startup()` 改用上游 `UserDataManager.isStorageAvailable()` 门禁（已覆盖同样的三条判断），本类不再被调用。
- **core/data/PredictDbSwap.kt** — **本地**：随上游目录重排搬到 `core/data/`，`predict.db` 临时文件 + `rename` 原子替换逻辑不变。
- **data/clip/ClipboardRetention.kt** — **本地**：搬到 `data/clip/`，`expiredIds(rows, limit)` 语义保留；为接上游 dao，在 `data/clip/ClipboardDao.kt` 补 `@Query("DELETE FROM ${ClipboardEntity.TABLE_NAME} WHERE pinned=0 AND id IN (:ids)") suspend fun deleteUnpinnedByIds(ids: List<Int>)`。
- **data/clip/ClipboardHelper.kt** — **手改**：以 `data/clip` 上游版为基线（`ClipDatabaseHolder.init` + `addPrimaryClipChangedListener` + `ClipboardEntity`/`dao`），回贴本地 6 项救命能力：非法正则容错、`lastClipTimestamp + lastClipHash` 去重（部分应用连续复制 timestamp 不变）、`currentClipText()` 读实时剪贴板、`onKeyboardHidden()`、`syncOnKeyboardShown()`、`ingest(clip)`。`removeOutdated()` 用 `database.withTransaction` + `ClipboardRetention.expiredIds(...)` → `dao.deleteUnpinnedByIds(expired)`。

### E.4 主题与几何

- **data/theme/Theme.kt** — **上游**：整体取上游 `@Serializable` 模型（`style` / `presetColorSchemes` / `fonts = ThemeFonts` / `resolveAction()`），上游已删手写 YAML decode。
- **data/theme/model/GeneralStyle.kt** — **上游**：`MaybeStringList` 在框架层覆盖本地「字体名既可能是列表也可能是标量」的 `stringList()` 修复，本地 7 行不再移植。
- **data/theme/model/TextKeyboard.kt** — **手改**：取上游 Serializable 模型（`asciiMode: Int = 1`、`hilited*` 颜色），手工加回本地三字段 `TextKeyboard.scrollable = false`（左右滑动换组）、`TextKey.hideSymbol = false`、`TextKey.slideFixed = false`（右侧功能列滑动不动）。
- **data/theme/ColorManager.kt** — **手改**：吸收上游 `loadBitmap`/`decodeScaledBitmap`/`coverSize`/`calculateSampleSize` 与「.9.png 不采样」，保留本地 GIF 分支（`createAnimatedGif`，`ImageDecoder.setTargetSize` 按 `KeyboardBackground.animatedDecodeScale` 压帧 + `REPEAT_INFINITE`）与 `isLandscape`/`activateScheme(notify)`。
- **ime/bar/ui/ButtonsBarUi.kt / TabUi.kt / ime/clipboard/ClipboardTitleUi.kt / SegmentsPage.kt / SwitchOptionPage.kt** — **手改**：`theme.generalStyle` → `theme.style`，高度/字号一律走本地 `theme.style.effectiveCandidateBarHeight` / `candidateTextSize`（含用户覆盖），并保留「`TextView.textSize` 已是 sp，不要重复包 `sp()`」的注释。

### E.5 输入法界面：输入栏与候选

- **ime/bar/InputBarDelegate.kt** — **手改**：`themedHeight = theme.style.effectiveCandidateBarHeight`；剪贴板建议条先判 `it.sensitive && clipboardMaskSensitive` 打码成 `BULLET.repeat(min(42, len))`，否则本地 >42 字截断加「…」；点击取内容 = `ClipboardHelper.currentClipText() ?: ClipboardHelper.lastEntity?.text`。
- **ime/candidates/CandidateItemUi.kt** — **手改**：取 `theme.style.candidateTextSize/commentTextSize` + `theme.fonts.candidate/comment` + `dp(theme.style.effectiveCandidateViewHeight)`，保留本地「候选字号不缩放（`scaleMode = None`）、不重复包 sp」。
- **ime/candidates/compact/CompactCandidateDelegate.kt** — **手改**：保留本地展开按钮算法（`unrolledCandidateOffset(visiblePrefix, adapter.visibleCount)`、`fullyVisibleCandidatePrefix(...)`、`refreshUnrolled`），补回被上游删掉的 `_unrolledCandidateOffset` / `unrolledCandidateOffset: StateFlow<Int>` 声明；同时采纳上游 `setCanExpand(...)`、`latestBulk`（取代本地 `lastBulk`）。`bar.unrollButtonStateMachine.push` 调用删除（上游改为 `onCanExpandChanged`，`InputBarDelegate.kt:229` 已接线），`UnrollButtonStateMachine` 类保留给 `UnrolledCandidateOffsetTest`。
- **ime/candidates/unrolled/CandidatesPagingSource.kt** — **本地**：保留 `IndexedCandidate(index = librime 原始下标)` + `BlacklistStore` + `CandidateGlyphFilter` + `ProjectedCandidatePage`/`loadProjectedCandidatePage`/`rawIndexAfterProjectedCount`；`startIndex = key ?: rawIndexAfterProjectedCount(offset, ...)`（本地语义正确：首页按黑名单投影，后续键为原始下标）。
- **ime/candidates/unrolled/PagingCandidateViewAdapter.kt** — **手改**：`PagingDataAdapter<IndexedCandidate, CandidateViewHolder>` + 采纳上游 `prepare(highlightedIndex)`，同时加回本地 `var offset` 与 `refreshWith(offset, highlightedIndex)`（偏移未变时只换高亮、不 `refresh()`，避免已 seed 的首页闪白）。`bind` 用本地：`holder.ui.update(item.proto, item.index == highlightedIndex)`、`holder.idx = item.index`（分页源已滤黑名单，显示位置 ≠ librime 下标）。
- **ime/candidates/unrolled/page/BaseUnrolledCandidatePage.kt / FlexboxUnrolledCandidatePage.kt** — **手改**：保留上游 page 骨架（seed + reload 合并 + `pendingCandidates`），pager 改 `CandidatesPagingSource(rime, total = compactCandidate.latestBulk?.total ?: -1, offset = adapter.offset)`，`seedFromBulk()` 映射成 `IndexedCandidate`，`onShown` 增 `offsetJob` 收集 `unrolledCandidateOffset`（≥0 时 `recyclerView.scrollToPosition(0)` + `refreshWith(...)`；上游 `UnrolledCandidateLayout` 没有本地那版 `resetPosition()`）；Flexbox 版几何回本地：`itemHeight = dp(theme.style.effectiveCandidateBarHeight)`、无 `flexGrow`、`JustifyContent.FLEX_START`。
- **ime/candidates/unrolled/window/BaseUnrolledCandidateWindow.kt / FlexboxUnrolledCandidateWindow.kt** — **上游（删）**：`git rm`，能力已移植进上面的 `page` 版。
- **ime/core/BaseInputView.kt** — **手改**：保留本地 `BlacklistStore` + `onBlacklistUpdated` + 菜单「加入黑名单」，import 改 `ime.feedback.InputFeedbackManager`。
- **ime/core/InputView.kt** — **手改**：整体改上游 page 体系（`KeyboardPage` / `LiquidPage` / `InputHost` / `InputNavigator` / `InputPageFactory` / `InputRoute` / `TrimeInputPageFactory`），保留本地 `CursorLoupeUi` / `TrackpadUi` 绑定与字段、`fi` 背景图必须 `matchParent` 注释；删 `BaseUnrolledCandidateWindow` 引用，新增 `val apiKeyboardPage: KeyboardPage get() = keyboardPage` 取代 `apiKeyboardWindow`。
- **ime/core/TrimeInputMethodService.kt** — **手改**（10 处）：保留本地 `apiInputView`/`apiLastCommittedText`/`apiRimeReady`、`handleReturnKey` 全量判定（`returnKeyAsEnter` 直发 ENTER、`actionLabel` 优先、多行 `IME_ACTION_UNSPECIFIED` → SEND、`IME_ACTION_NONE` → 回车）、`discardComposition()`（华为文件管理会自行 finish，不能 `processKey(Escape)`）、`ImeSwitchHint.consumeSwitchedAway()`、`beginNewInputSession()`/`englishBuffer` 纠错、`ClipboardHelper.syncOnKeyboardShown()`/`onKeyboardHidden()`；与上游 `resolvePackageName`、`startInputView(info, restarting)`、session-pending 分支（`isSessionPending` + `postRimeJob`）、`editorGeneration`、`RimeDaemon.ensureRimeStarted()` 并存。

### E.6 键盘、页面与动作

- **ime/keyboard/KeyboardPage.kt**（`KeyboardWindow`→`KeyboardPage`，本地 +324/−28）— **手改**：以上游骨架为准，逐条移植本地 7 项救命逻辑：① `selectKeyboardName` 兜底返回主题里真实存在的键盘名（否则零按键、整块空白）；② `attachKeyboard(target, baseId, resetInputState)` 的 ASCII 语义——由 `ascii_mode` 驱动的切换必须 `resetInputState = false`（否则中英切换「按了没反应」），并保留 `lastAsciiMode`；③ `import_preset` 防环 `MAX_IMPORT_PRESET_DEPTH = 8`；④ 符号面板 `SYMBOLS_PAGE_ORDER` 7 组 + `swipeSymbolsPage`/`switchWithSlide` 左右拖动翻页与 `SLIDE_DURATION_MS = 180L`；⑤ 换分组回顶部（`symbolsReturnKeyboardId` + `returnFromSymbolsAfterCommit`）；⑥ 翻页动画后视图归位（否则下次挂载跑出屏幕 = 符号面板空白）；⑦ 本地 HTTP API 的 `currentKeyboardId` 只读副本。上游 `MAX_CACHED_KEYBOARDS = 3` LRU 缓存、`setLayoutRefreshSuspended`/`refreshKeyboards()`/`rebuildKeyboard(...)` 一并保留。
- **ime/keyboard/Key.kt** — **手改**：取上游构造 `(theme, keyDef)` + `KeyActionToken`/`orAbsent`/`getFirstConnectionOrNull`，移植本地 `hideSymbol`（`symbolLabel` 返回空）、`slideFixed`、`appearanceType` 开头 `if (isShift) return 0`（Shift 三态字形不配蓝底高亮）。
- **ime/keyboard/Keyboard.kt** — **手改**：键距/键盘高度走 `resolveUserOverride(AppPrefs…keyGapOverride/keyboardHeightOverride…)`（本地用户覆盖），保留本地 `pickLandscape` 横竖屏取值；采纳上游 `floating`/`floatingScalePercent` 语义（`useLandscapeLayout = !floating && context.isLandscapeMode()`、`FloatingKeyboardGeometry.floatingKeyHeight(...)`）。
- **ime/keyboard/CommonKeyboardActionListener.kt** — **手改**：保留本地「删除键上滑清空」（`CLEAR_SETTLE_MS = 80`，等 Rime 推结果再全选删除）、`handleAction(action, allowAutoPair)` 双参版本（`{xxx}` 文本序列传 `false`，否则 `{braceleft}` 被成对补全改写）、双击空格补句号、Shift 锁定钩子；适配上游 `InputRoute` / `theme.resolveAction(...)` / `keyboardPage`（`KeyboardWindow`→`KeyboardPage`、`KeyActionManager` 已删）。
- **ime/keyboard/KeyboardResolve.kt / app/src/test/java/…/KeyboardResolveTest.kt** — **本地**：上游删除但 fork 有真实依赖（`selectKeyboardName` 兜底），两文件都保留。
- **ime/feedback/InputFeedbackManager.kt** — **手改**：跟上游包迁移 `ime/keyboard/` → `ime/feedback/`，保留本地「首次启用自动激活随包钢琴音效」、历史音量 50%→20% 一次性下调（只在该值恰为 50 时改）。
- **ime/segments/SegmentsPage.kt / ime/switches/SwitchOptionPage.kt** — **上游 + 本地 1 行**：结构取上游（`buildList { if (!sensitive) add(ui.starButton) }`），高度取本地 `theme.style.effectiveCandidateBarHeight`。
- **ime/symbol/LiquidPage.kt** — **手改**：结构取上游页面体系，保留本地 `SymbolInputRunner.run(isAsciiMode=, isAsciiPunct=, setOption=, clearComposition=, simulateSymbol=)`。
- **ime/window/BoardWindowManager.kt** — **上游（删）**：`InputNavigator` 取代，本地改动已随 `InputView` / `KeyboardPage` 迁入 page 体系。
- **ime/broadcast/EnterKeyDisplayDelegate.kt** — **手改**：保留本地 `labelFrom(inputType, imeOptions, actionId, actionLabel)` 全量判定（`returnKeyAsEnter` → default；`actionId != UNSPECIFIED` 且 `actionLabel` 非空 → actionLabel；DONE/GO/NEXT/PREVIOUS/SEARCH/SEND 动作表；`preferCustom`；多行 + `NO_ENTER_ACTION` + `action != NONE` → send），套进上游 `updateLabel(...)` 签名并保留 `Timber.d` 诊断。

### E.7 入口、系统接口与设置

- **TrimeApplication.kt** — **手改**：保留本地 `ImeSwitchHint` 广播接收、`isLandscapeBySize`、`ColorManager.onSystemNightModeChange`；`ClipboardHelper`/`FavoriteHelper` 跟上游迁到 `data.clip`；类声明取上游 `class TrimeApplication : Application(), WorkConfiguration.Provider`，`ThemeManager` 与 `ime.core.ImeSwitchHint` 同时 import。
- **core/Rime.kt** — **手改**：保留本地 `publishAiPredictionToRime(key, candidates)`（`setRimeOption("ai_prediction", true)` → `setAiPrediction` → `refreshAiPrediction` → `emitResponse`，全程 `runCatching`）、`AsciiTipsGuard.shouldApply` 版 ascii tips、`commitComposition`/`processKeyInner` 定制；采纳上游 session 池（`targetSessionOf`/`activateSessionInternal`/`appOptionsOf`/`loadAppOptions`/`restoreAsciiModeInternal`/`onSessionsDropped`/`restoreRequestedSession`）与 `core.data.*` import；`startup()` 门禁改用 `UserDataManager.isStorageAvailable()`。
- **daemon/RimeDaemon.kt** — **手改**：以上游新 API（`connections`/`establish`/`ensureEstablished`/`tryStartRimeLocked`、`RimeSession`→`RimeConnection`）为骨架，保留本地 `DeferredStopPolicy` 机制（`daemon/DeferredStopPolicy.kt` + `DeferredStopPolicyTest.kt` 依赖），`sessions` 全改 `connections`；无人赋值的 `startupRetryJob`/`scheduleStartupRetry()` 删除，改为 `Timber.e("Failed to restart rime after deferred stop")`。
- **provider/RimeDataProvider.kt** — **本地**：保留 `isChildDocumentId`（按路径段判定，F07：裸 `startsWith` 会把 `files/folder-sibling/file` 误判成子文档）、`normalizeDocId`/`moveOrFail`/`resolveDocumentsRoot`/`ensureBaseDir` 的 `canonicalRootPath` 版本。
- **ui/main/settings/userdict/UserDictionaryFragment.kt** — **上游**：取 `StorageAccess.pickFile` 交互（`private val storageAccess = StorageAccess(this)`、`importFromDoc(doc, merge)`），删除本地 `restoreLauncher`/`importLauncher`/`exportLauncher`/`importFromUri`（字段初始化注册问题随 launcher 一起消失）。

### E.8 原生构建

- **app/src/main/jni/cmake/Rime.cmake** — **本地**：保留 `rime_link_plugin("librime-lua/thirdparty" "librime-lua-deps" "lua5.4/lua.h")` 自写链接逻辑（Windows 无 Developer Mode 时 `file(CREATE_LINK)` 造真符号链接会失败），本地 `librime-predict`/`librime-ai-predict` 插件列表与上游 reproducible-build target 并存。
- **app/src/main/jni/librime_jni/CMakeLists.txt** — **手改**：include 路径合并 `librime-predict/src` + `librime-ai-predict/src` + `${X11Keysym}`，并采纳上游 `file(GLOB ... CONFIGURE_DEPENDS)`、OpenCC 注释与 `target_link_libraries(... PRIVATE ...)`。
- **app/src/main/jni/librime_jni/rime_jni.cc** — **手改**：保留本地 `refreshAiPrediction()`（`session(/*requestNewSession=*/false)` + `rime::Service::instance().GetSession(id)` + `ctx->update_notifier()(ctx)`）、`rime_require_module_ai_predict()`、候选 `limit` 16 → 64；与上游 session pool（`activateSession(std::string_view app)`/`sessionCount()`/`shouldForwardNotification(...)`/`SessionHolder`）并存。
- **submodule 指针（清单外，自动合并取错侧）** — **本地**：`app/src/main/jni/{librime,librime-lua,librime-lua-deps,snappy}` 保持本地 `be751051` 的指针（librime `33e78140` = 1.17.0 等），上游 `93cd488f` 是更旧的 `1c0a468e`/`6da5d6ce`/`9e5bb71d`/`9c28114a`；本地 JNI 用到新 librime 的 session/update_notifier API，回退会编译失败。另删除 4 个上游已从 .gitmodules 移除、工作树残留的未跟踪 submodule 目录（`app/data/rime/essay`、`app/data/rime/luna-pinyin`、`app/data/rime/stroke`、`app/src/main/jni/OpenCC`，内容均在公开仓库可重新 clone；OpenCC 实际取自 `librime/deps/opencc`）。

### E.9 资源

- **app/src/main/res/values/strings.xml / values-zh-rCN / values-zh-rTW** — **本地 + 补上游新键**：品牌 `Azusa`、本地文案与 fork 专属串（`return_key_as_enter`/`blacklist_*`/`custom_phrase_*`/`keyboard_background*`/`ai_prediction_*`）全保留；补入上游 `clipboard_mask_sensitive` 与 `candidates_collapse`/`candidates_backspace`/`candidates_page_up`/`candidates_page_down`；`values` 的 `xmlns:xliff` 修成上游正确值 `urn:oasis:names:tc:xliff:document:1.2`；`exported_n_entries` 三语言统一为 `<plurals>`（代码用 `R.plurals.exported_n_entries` + `getQuantityString`），zh 文件删除重复 `<string name="exported_n_entries">`。三文件均过 `[xml]` 解析校验。

### E.10 测试

- **GeneralStyleTest.kt** — **手改**：取上游 `MaybeStringList` 断言，字体值改成本地主题实际值 `MaybeStringList.Scalar("han.ttf")` / `Scalar("latin.ttf")`（trime.yaml 第 25/29 行）。
- **ThemeDslExpanderTest.kt** — **本地**：保留 fork 同文件 fixture 方案（fork 删了 `letter`/`scj6` 键盘），解码改用 `ThemeTestSupport.decodeSource("trime", node) { null }`（上游已删 `Theme.decode`）。
- **ThemeGoldenTest.kt** — **手改**：保留本地 fork 基准（`theme.name = "Azusa"`、5 个键盘、`candidateTextSize 18f`），适配新 API（`theme.style`、`theme.presetColorSchemes`、`pinyin.asciiMode == 0`），并保留上游「每个 keyboard 至少一个键」断言。
- **ThemeScopeTest.kt** — **本地**：保留「scheme 缺的键继承主题默认配色」（`backColor 0xF7F8FA`、`textColor 0x1A1A1A`、不抛异常），适配新构造签名。

### E.11 清单外连带改动

- **data/clip/ClipboardDao.kt**：新增 `deleteUnpinnedByIds(ids)`（`ClipboardRetention` 落地上游 dao 需要）。
- **api/LocalApiServer.kt**：`apiKeyboardWindow` → `apiKeyboardPage`（4 处）。
- **app/src/test/java/com/osfans/trime/data/sync/SyncPathConsistencyTest.kt**：删除 2 个 `OrphanCleaner` 用例（对象已删），保留 normalize/碰撞映射 3 个。
- **app/src/main/assets/shared/pinyin_simp.{custom,dict,schema}.yaml**：删除 3 个悬空符号链接（上游 pinyin-simp submodule 在本仓库为空目录）。
- **构建环境（不入库）**：gradle wrapper 9.8.2、AGP 9.4.1、`compileSdk 37` 均为上游抬高；本机补装 `ndk;30.0.16248370`（`Versions.kt:7 DEFAULT_NDK`）、`platforms;android-37.0`、`build-tools;37.0.0`，**未改动任何 gradle 配置**。

### E.12 编译期连带修复（合并提交之后，首轮 `:app:compileDebugKotlin` 169 个错误 → 0）

> 这些文件本身不是冲突文件，或冲突已解但两侧 API 迁移不彻底；改动都是让代码满足合并后的 API，不改任何行为约定。

- **ime/keyboard/Keyboard.kt** — 删掉文件末尾重复的一批顶层私有 helper（`resolvePositive`/`resolveNonNegative`/`resolveOffset`/`pickLandscape`）：它们已由 `ime/keyboard/KeyboardResolve.kt:16/26/32/41/57` 提供（`internal`），重复定义报 `Conflicting overloads` / `Overload resolution ambiguity`。
- **ime/keyboard/KeyboardPage.kt** — 删除冲突残留的三行（多一个 `}`、重复的 `Timber.d("Switched to keyboard: …")`）与重复的 `/**`；该语法错误曾让文件内 15 处引用被误报 `Unresolved reference`（`refreshKeyboards`/`refreshKeyboardsForFloatingMode`/`setLayoutRefreshSuspended`/`swipeSymbolsPage`/`pressKeyByLabelForApi` 实际都在，700/712/689/610/580 行）。
- **data/theme/ThemeScope.kt** — `updateScheme` 适配 `ColorScheme = Map<String, String>` 的 typealias 形态：`activeColorScheme = scheme` → 横屏 `LandscapeOverlay.apply(...)` → `inheritUnresolved(...)`（基底改为 `theme.presetColorSchemes[DEFAULT_SCHEME] ?: values.firstOrNull()`）→ `ColorTable.resolve(...)`。fork 的「横屏覆盖 + 缺键继承主题默认配色」能力原样保留（上游原版只有 `updateScheme(scheme)` 一个参数）。
- **data/theme/ThemeLoader.kt:150** — `Yaml.parseToYamlNode(...)` → `ThemeYaml.parser.parseToYamlNode(...)`（`com.osfans.trime.util.Yaml` 已被上游删除）。
- **data/theme/BackgroundPatch.kt** — `buildPatchBody(schemes: List<ColorScheme>, …)` 改 `PresetColorSchemes`：`schemes.filterKeys { it != ownSchemeId }` + `(others.toList() + (ownSchemeId to ownColors))`（旧模型里 `ColorScheme` 有 `.id/.colors`，现在是 `Map`）。
- **ui/main/settings/BackgroundPickerFragment.kt** — 四处 `activeTheme.colorSchemes.find { it.id == SCHEME_ID }?.colors` 换成 `activeTheme.presetColorSchemes[SCHEME_ID]`；`ColorManager.setColorScheme(scheme)` → `setColorScheme(SCHEME_ID)`（上游签名收 id，内部按 prefs 解析）；`import …data.base.DataManager` → `core.data.DataManager`。
- **ui/main/settings/customphrase/CustomPhraseFragment.kt** — 短语写盘后的重载路径改上游 API：`RimeDaemon.createSession(name)` / `destroySession(name)` → `RimeDaemon.connect(name)` / `disconnect(name)`，`session.runOnReady { updateConfig() }` 保留；外部同步改成 `if (UserDataManager.useExternalSync()) UserDataManager.sync()`（`RimeDataSync` 已删），并去掉不再使用的 `util.appContext` import。
- **core/data/DataManager.kt** — 补回两个被搬走的常量 `CUSTOM_PHRASE_FILE_NAME = "custom_phrase.txt"`、`BLACKLIST_FILE_NAME = "blacklist.txt"`（原在 `data/base/DataManager.kt`，该文件已删）；`BlacklistStore.kt`/`CustomPhraseStore.kt`/`BackgroundPickerFragment.kt` 的 import 一并改指 `core.data.DataManager`。
- **ime/candidates/CandidateItemUi.kt** — `theme.generalStyle.effectiveCandidateBarHeight` → `theme.style.…`。
- **ime/core/BaseInputView.kt** — 删掉过时的 `ime.keyboard.InputFeedbackManager` import（正确包是 `ime.feedback`）。
- **ime/candidates/unrolled/CandidatesPagingSource.kt** — 补 `import com.osfans.trime.daemon.RimeConnection`（`runOnReady`/`readCandidatesAtomically` 都在上游 `daemon/RimeConnection.kt:28`、`core/RimeApi.kt:129`）。
- **ime/candidates/unrolled/page/BaseUnrolledCandidatePage.kt / FlexboxUnrolledCandidatePage.kt** — `reload()` 的即时行改为 `PagingData.from(bulk.candidates.mapIndexed { index, proto -> IndexedCandidate(index, proto) })`（分页源类型是 `IndexedCandidate`）；Flexbox 补 `import …data.theme.model.effectiveCandidateBarHeight`；`resetPosition()` → `recyclerView.scrollToPosition(0)`。
- **测试 3 个** — `PredictiveTypingTest.kt` / `ProductionKeyboardTypingTest.kt` 的 `import …data.base.DataManager` → `core.data.DataManager`；`ProductionKeyboardTypingTest.kt:145` `theme.colorSchemes.first { it.id == "default" }` → `theme.presetColorSchemes.getValue("default")`（并把 `default.colors["k"]` 改成 `default["k"]`）；`ThemeProductionLoadTest.kt:39` `theme.colorSchemes.isNotEmpty()` → `theme.presetColorSchemes.isNotEmpty()`。断言值一个没动。

## E.13 native / CMake 适配（构建可跑通，未改任何 gradle 配置）

上游把 AGP/wrapper/compileSdk 抬高（AGP 9.4.1、gradle 9.8.2、compileSdk 37、NDK 30.0.16248370、cmake 4.1.2），并重写了 `app/src/main/jni` 的依赖来源。**SDK/NDK/cmake 全部按工程声明安装，脚本侧的四处适配都是为了在「本 fork 固定 librime 33e78140」的组合下成立**：

- **app/src/main/jni/CMakeLists.txt** — ① `cmake_minimum_required` 之后加 `set(CMAKE_POLICY_VERSION_MINIMUM 3.5)`（CMake 4 移除了 <3.5 兼容，snappy 子模块 `snappy/CMakeLists.txt:29` 会直接报 `Compatibility with CMake < 3.5 has been removed`）；② spdlog 块的条件改成 `if(ENABLE_LOGGING AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/librime/deps/spdlog/CMakeLists.txt")`——上游 librime 1c0a468e 用 spdlog，本 fork 固定的 33e78140（v1.17.0）用 google-glog，没有 `deps/spdlog`；③ 补回上游删掉的 glog 块（`add_subdirectory(librime/deps/glog)` + `WITH_GFLAGS/WITH_GTEST/WITH_UNWIND OFF` + `-ffile-prefix-map`），并显式 `set(Glog_INCLUDE_PATH …/librime/deps/glog/src)`、`set(Glog_LIBRARY glog)`（`librime/cmake/FindGlog.cmake:22` 用 find_path/find_library 看不到子项目 target）。
- **app/src/main/jni/cmake/Rime.cmake:161-163** — `target_link_libraries(trime-reproducible-build)` 是关键字签名，而 `librime/src/CMakeLists.txt:168` 对同一 target 用 plain 签名，会报 `The plain signature for target_link_libraries has already been used with the target "rime-static"`；改成 `target_compile_options(<t> PRIVATE "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=.")`（该 INTERFACE 库只提供编译选项，语义等价）。marisa 与 spdlog 两处同改。
- **app/src/main/jni/cmake/OpenccWorkarounds.cmake** — 追加 `file(COPY "${CMAKE_BINARY_DIR}/librime/deps/opencc/src/opencc_config.h" DESTINATION "${CMAKE_BINARY_DIR}/include/opencc")`：`opencc/Common.hpp:33` 用引号包含 `opencc_config.h`，只会在包含者所在目录找。
- **Boost tarball 预置（环境，不入库）** — `app/src/main/jni/cmake/Boost.cmake:5-19` 的 `file(DOWNLOAD …)` 相对路径落到 `app/`，无代理时挂死；用 `curl -x 127.0.0.1:7890` 预置 102.9MB 的 `app/boost-1.92.0.tar.xz`（sha256 `9bed76128d4e46755dbe818487788c6fceb6f72b378f4daa49b7e1e600d9088d`，与 `EXPECTED_HASH` 一致），由 CMake 自行解包到 `app/src/main/jni/boost`。
- **submodule 指针（合并提交内）** — 自动合并取了上游旧指针，改回本地 `be751051` 的：`librime = 33e78140250125871856cdc5b42ddc6a5fcd3cd4`(1.17.0)、`librime-lua = 68f9c364a2d25a04c7d4794981d7c796b05ab627`、`librime-lua-deps = 9c53b362229766a97b83683b9541c46679118a90`、`snappy = 32ded457c0b1fe78ceb8397632c416568d6714a0`。理由：本地 JNI 用新 librime 的 `session(/*requestNewSession=*/false)` / `update_notifier()`，回退上游指针必然编译失败。

## E.14 测试编译/运行期修复 + fork 部署管线回填（用例 478 → 502，全绿）

首轮 `:app:testDebugUnitTest` 是 **478 tests, 15 failed**，逐组修完后 **502 tests, 0 failed, 0 skipped，BUILD SUCCESSFUL**（与基线 502 持平）。

- **daemon/DeferredStopPolicyTest.kt** — 源码文本断言随上游改名：`destroySession` → `disconnect`、`getFirstSessionOrNull` → `getFirstConnectionOrNull`、`"sessions must be rechecked"` → `"connections must be rechecked"`、`scheduleStartupRetry()` → `Timber.e("Failed to restart rime after deferred stop")`（DeferredStopPolicy 的两个函数与 `RimeDaemon.requestFinalizeLocked` 结构原样保留）。
- **core/data/DataManager.kt（功能回归，非测试问题）** — `sharedDataDir`/`userDataDir`/`prebuiltDataDir`/`stagingDir` 原来在 object 初始化阶段立即读 `TrimeApplication.getInstance()`，JVM 单测里必炸（`NoClassDefFoundError: Could not initialize class`）；改成四个 `by lazy {}`，对外 API 不变。**同时把 fork 的部署管线搬回**：`DEFAULT_CUSTOM_FILE_NAME`/`PACKAGED_MIRROR_DIRS`/`PREDICT_*`/`SCHEMA_LIST_CUSTOM_PATCH`(+LEGACY)、`ensureDefaultCustomConfigLocked()`、`mirrorPackagedDirs()`、`buildPredictDb()`，并在 `sync()` 末尾依次调用（原 `data/base/DataManager.kt` 被删后这些能力在合并树里彻底消失）；`core/data/UserDataManager.ensureDefaultCustomConfig()` 及其 `DEFAULT_CUSTOM_FILE_NAME`/`SCHEMA_LIST_CUSTOM_PATCH` 删除（两套写同一文件必须归一，且上游值是 pinyin_simp，与 fork 默认方案冲突），`core/Rime.kt:462` 改调 `DataManager.sync()`。
- **ime/keyboard/KeyCode.kt** — 补回 fork 的单测注入点 `internal var androidKeyNameToCode: (String) -> Int`（上游改成内联 `runCatching`，而 `TypingEnhancementsTest`/`ProductionKeyboardTypingTest` 的 `beforeTest` 仍在设该钩子；删钩子等于改测试）。
- **ime/broadcast/EnterKeyDisplayDelegate.kt** — ① `returnKeyAsEnter` 读 prefs 包 `runCatching{}.getOrDefault(false)`（JVM 单测未初始化 AppPrefs）；② `ACTION_LABEL_ONLY` 不再退回主题动作文案（`if (actionText != null && mode != Mode.ACTION_LABEL_ONLY) return actionText`）——该模式的语义就是「只认 App 给的 actionLabel」，否则与 PREFERRED 无差别。
- **主题测试 4 个** — `ThemeScopeTest.kt` 的期望值改成不透明 ARGB（`0xFF112233.toInt()` 等，上游 ColorTable 补 alpha）；`ThemeGoldenTest.kt:203` / `ProductionKeyboardTypingTest.kt:106,110` 的 `asciiMode shouldBe true/false` → `1`/`0`（`TextKeyboard.asciiMode` 已是 Int）；`BackgroundPatchTest.kt` 改用 `PresetColorSchemes`（`linkedMapOf("default" to linkedMapOf(…))`）并删 `data.theme.model.ColorScheme` import；`ThemeDslExpanderTest.kt` `Yaml.parseToYamlNode` → `ThemeTestSupport.yaml.parseToYamlNode`、`decodeSource("trime", node)` → `decodeSource("trime", expanded)`。
- **ThemeGoldenTest / ProductionKeyboardTypingTest 的 behaviors 模型** — 本地 `TextKey.behaviors: Map<KeyBehavior, KeyActionToken>` 已被上游扁平字段取代：`behaviors[CLICK/SWIPE_UP/SWIPE_DOWN]` → `.click`/`.swipeUp`/`.swipeDown`，`hasClickAction` → `click.orAbsent != null`（`data/theme/model/KeyActionToken.kt:30`），「dangling preset」用例改成枚举全部 13 个动作字段取 `KeyActionToken.Plain.token`。**断言值未动**。
- **ime/symbol/SymbolInputRunnerTest.kt:105** — 源码文本断言的路径 `LiquidWindow.kt` → `LiquidPage.kt`（上游 rename），`ascii_punch` 断言原样。
- **ime/keyboard/KeyActionTest.kt「Shift+Return」** — 原用主题预置键 `CommitScriptText`，该键只在 `app/src/main/assets/shared/tongwenfeng.trime.yaml:4023` 存在，fork 的 `trime.yaml` 从未定义（`git show be751051:app/src/main/assets/shared/trime.yaml` 无此键，且该文件 `git diff --stat be751051 HEAD` 为空），改成自带 `PresetKey(send = "Shift+Return")` 的 fixture；断言（`KEYCODE_ENTER`、`META_SHIFT_ON`、无 text/command）不变。
- **SyncPathConsistencyTest.kt / UnrolledCandidateOffsetTest.kt** — 各删 2 个用例：被测类 `OrphanCleaner`（同步引擎整块被上游删除）与 `UnrollButtonStateMachine`（被上游 `onCanExpandChanged` 取代）已不存在，属「测试对象消失」，其余 4 / 6 个用例原样保留。
- **补回 3 个被上游删除、但被测类仍存在的测试** — `git checkout be751051 -- util/WeakHashSetTest.kt data/theme/ColorKeyTest.kt data/theme/ThemeColorsTest.kt`（14 + 4 + 6 = 24 个用例），只把 `ThemeColorsTest` 适配到 typealias 形态（`ColorScheme("test", mapOf)` → `mapOf`、`theme.colorSchemes.first { it.id == "default" }.colors[k]` → `theme.presetColorSchemes.getValue("default")[k]`），断言值未动。这一步把用例数从 478 拉回基线 502。

### E.14.1 未恢复的用例（无法恢复，非放宽断言）

上游 `c1e62209 test: remove low-value unit tests` 与 `bbf03117 refactor(theme): type color keys…` 删掉的其它测试文件，其**被测类本身已随上游删除**，无法恢复：`data/base/AppScopedDirResolverTest.kt`（`AppScopedDirResolver` 无）、`data/sync/{AtomicLocalFileCopy,BoundedCopyPool,OrphanCleaner,SafDisplayPath,SafTreeWalker,StorageSetupChoice,SyncPathPolicy,SyncRelativePath}Test.kt`（同步引擎整块换成 `core/data/UserDataManager.kt`）、`data/theme/KeyActionManagerTest.kt`（`KeyActionManager` 无）、`provider/DocumentsBaseDirTest.kt`（`DocumentsBaseDir` 无）。相应地，上游新增的 `LiquidKeyboardTest` / `EnterKeyDisplayDelegateTest` / `EditorEnterActionTest` / `FeedbackRequestDispatcherTest` / `FeedbackResourceTest` / `InputBackStackTest` 已计入 502。

### E.14.2 最终验收

```
cd D:\ai\work\wt-merge
$env:GRADLE_USER_HOME='D:\Android\gradle-home'
$env:JAVA_HOME='C:\Program Files\Eclipse Adoptium\jdk-17.0.17.10-hotspot'
.\gradlew.bat --no-daemon :app:assembleDebug :app:testDebugUnitTest -PbuildABI=arm64-v8a
```

结果：`BUILD SUCCESSFUL`；`app/build/test-results/testDebugUnitTest/*.xml` 合计 **TOTAL=502 FAIL=0 SKIP=0**（`[xml]` 读取加 `-Raw -Encoding UTF8`）。`app/src/main/assets/shared/luna_pinyin.dict.yaml` 被 `syncRimeSharedData` 重写后已 `git checkout --` 还原，`git status` 干净、无 `MERGE_HEAD`。


---

# 2026-12-25 同步上游记录（第四次记录 / upstream/develop -> 04fe9cff）

- 合并现场：分支 `merge/upstream-20261225`（合并后 ff-only 合回 `develop`），合并基点 `93cd488f`（上次合并点，2026-12-05）。
- 合并前本地 HEAD = `571957a`（已打备份分支 `backup/develop-pre-upstream-20261225`）；上游 `upstream/develop` = `04fe9cff`（28 个新提交）。
- 合并前基线：`:app:testDebugUnitTest` = **585 tests / 0 fail / 0 skip**。
- 冲突规模：14 个文本文件冲突 + 4 个 modify/delete workflow + 1 个 `librime` 子模块指针冲突。

## F.1 无争议项

- `.github/workflows/{commit-ci,nightly-ci,pull-request-ci,release-ci}.yml` — **维持本地删除**：fork 只用自己的 `build-fork.yml`。
- `README.md` — **保留本地**盘点版（上游仅删 spdlog/fmt 两行第三方库说明，fork 的 README 描述的是本仓形态）。
- `librime` 子模块指针 — **保持本地 `33e78140`（v1.17.0）**：本地 librime 子模块工作树打有 `librime-0001-express-editor-backspace.patch`（`editor.cc`），且挂载了 `librime-ai-predict` / `librime-predict` 插件目录；上游 `04fe9cf` 的 private mode 只通过 `setRimeOption("private_mode", ...)` 设置运行时选项，不要求 librime 1.19.0 的新 JNI 方法。上游升级 1.19.0 的 native 影响面可留待后续专门评估。

## F.2 文本冲突取舍

- `util/Regex.kt` — 取上游 `regexSet.fold(this) { ... }`（与本地 `var result` 循环语义等价，上游写法更简洁）。
- `app/src/main/jni/CMakeLists.txt` — 保留本地自适应 spdlog / glog 块（按子模块 `deps/spdlog`、`deps/glog` 是否存在分支接入），兼容上游删除 spdlog 块的意图；`ENABLE_LOGGING` 名称不变。
- `CommonKeyboardActionListener.kt` — 合入上游 `onAction(action, keyboard: Keyboard?)` 的 `sourceKeyboard`（`keyboard ?: KeyboardPage.currentKeyboard`），贯通 `handleAction(..., sourceKeyboard)` 与 `handleDefaultKeyAction(action, keyboard)`；保留本地 `allowAutoPair`、成对符号快输、`KEYCODE_DEL` 注释、语音按住说话回调、`onKeyboardPaging`、双击空格补句号。
- `KeyboardView.kt` / `Keyboard.kt` — **保留本地 FrameLayout + 本地布局算法骨架**（本地 `scrollable` 面板行高不按视口压扁、`pinnedTop`/`pinnedHeight` 钉底页签、`applyScroll`/`applySlide` 手势、`symbolsPaging`、触控板键帽淡出、自适应衬底采样）。上游的 `keyContainer`（ConstraintLayout）与 `KeyboardLayout.compute` 几何结构未替换进 `KeyboardView`/`Keyboard`，但上游新增的纯函数 `KeyboardLayout.kt` 与其单测 `KeyboardLayoutTest.kt` 原样保留并通过。移植上游正交增量：`KeyboardView` 实现 `KeyViewHost`、`id = View.generateViewId()`；`Keyboard` 增加 `isShiftHooked` / `setShiftHooked` 并在 `resetShift` 复位；`allowedWidth` 改为 `internal`（供上游 `LiquidLayout` 使用）。
- `KeyView.kt` — 构造参数类型采用上游 `KeyViewHost`（上游 `LiquidLayout` 直接复用 `KeyView`）；本地独有成员（`setTrackpadMode`、`adaptiveKeyContrast`、`contrastThumbnail`、宽高采样）经 `hostKeyboardView`（`as? KeyboardView`）安全回退。按键下标统一走 `key.index`（`keyIndex`），视图 id 不再当按键下标用。合并上游 `setShiftHooked`：修饰键按下先清 hook，保留本地 Shift 三态 `cycleShiftState()`；`onSlide` 保留本地 `isSlideDelete` 分支（空格光标移动已由本地触控板手势接管）。
- `KeyboardPage.kt` — 保留本地 `if (recordAsciiMode)` 条件赋值 `lastAsciiMode`，追加 `activeKeyboard?.setShiftHooked(false)`；上游 `dispatchCapsState` / `onSelectionUpdate` 的 `isShiftHooked` 逻辑自动合入保留。
- `Rime.kt` — 采纳上游 `InputContextRequest` / `withInputSession` / `activeSession` / `applyPrivateMode`（`PRIVATE_MODE = "private_mode"`）会话模型；保留本地 `refreshCandidates`、`readCandidatesAtomically`、预测插件伪组合段保护版 `commitComposition`（套进 `withInputSession(false)`）与 `discardComposition` / `discardCompositionInner`（内部 Escape `forwardToClient=false` + 清组合段）。
- `TrimeInputMethodService.kt` — 合入 `EditorCapabilities` + `respectPrivateInput` 隐私模式、`activateSession(InputContextRequest(pkgName, privateMode))` 与 `virtualKeyCharacterMap`。虚拟键文本上屏合并本地 `AsciiKeyCommit` 与上游 `resolveVirtualKeyCommitText`：非 `TYPE_NULL` 输入框先走上游映射函数、回退本地 ASCII `commitText`；`TYPE_NULL`（终端类）两者都不上屏、保留真实按键事件。退格远程桌面兜底检测保留本地版本（复用 `metaState`）。保留本地 `discardComposition()` 先于 `activateSession` 的顺序及 `englishBuffer`/`EnglishSuggestion`/`EnglishCorrector` 重置逻辑。

## F.3 连带修复与验收

- 首轮编译 4 处合并拼接残留修复：`Rime.kt` 删 3 行重复函数头、`TrimeInputMethodService.kt` 删拼接残留的 `activateSession(pkgName)`、`CommonKeyboardActionListener` 的 `handleDefaultKeyAction` 内 `sourceKeyboard` 改回参数名 `keyboard`、`Keyboard.allowedWidth` 放开 `internal`。
- 最终验收（环境同上次：`GRADLE_USER_HOME=D:\Android\gradle-home`、`JAVA_HOME=jdk-17.0.17.10-hotspot`、`-PbuildABI=arm64-v8a`）：
  - `:app:testDebugUnitTest` — **602 tests / 0 failures / 0 errors / 0 skipped**（62 个测试类；含上游新增 `EditorCapabilitiesTest` 5 例、`VirtualKeyCommitTextTest` 8 例、`KeyboardLayoutTest` 4 例，比基线净增 17 例）。
  - `:app:assembleDebug`（含 librime C++ 原生编译与打包）— **BUILD SUCCESSFUL**。
  - 构建未留下 `assets/shared` 词库文件改写，`librime` 子模块指针未变，`git status` 干净。
