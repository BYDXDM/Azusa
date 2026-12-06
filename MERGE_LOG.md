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
