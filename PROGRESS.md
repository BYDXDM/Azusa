# PROGRESS — Trime 安装后无法输入中文 修复记录

## 目标 / 步骤 / 最大风险（≤10 行）
- 目标：修好已安装 APK 无法输入中文的问题；启用输入法后在普通文本框键入拼音能看到真实 Rime 中文候选并提交，且保留中英切换与现有键盘功能。
- 步骤：①基线核对 ②模拟器复现断点（证据链：资源打包→同步→部署→选中方案→键入→候选）③先写复现断点的自动化测试 ④最小修复 ⑤按 CI 顺序全量验证 ⑥模拟器干净安装验收（nihao→中文→提交，中英切换）。
- 初步代码证据（待运行时确认）：主题 trime.yaml 的 my_pinyin/my_english 把字母键 `label`（主显示文本）写成角标数字/符号，字母全部被顶掉，键盘看起来是数字符号盘；行 3 还多出一个重复的 `l` 键，与主题头部注释“Z 行 7 键”矛盾。
- 最大风险：若运行时证明部署层另有断点（方案未部署/未选中），需在白名单内追加修复；主题字段改动只允许恢复“字母为主、角标在上”的原设计，不得动外观风格。

## 任务 0 基线核对（2026-10-01）
- `git status --short` → 空（干净）；`git rev-parse --short HEAD` → `f49c008c`（与任务书一致）。
- `./gradlew.bat spotlessCheck :app:testDebugUnitTest --console=plain` → **BUILD SUCCESSFUL in 12m 26s**；测试报告统计 `app/build/test-results/testDebugUnitTest/`：**tests=314，failures=0，skipped=0**（≥基线 290，0 失败 0 跳过）。
- `Get-Command adb` 等价检查：adb 不在 PATH；`D:\Android\Sdk\platform-tools\adb.exe` 存在，`adb devices -l` 初始无设备（后续启动专用 smoke 模拟器：Android 15 / API 35）。
- 代码链路已逐层核对：DataManager.sync()（资产 checksum 增量复制 + 首次写用户 default.custom.yaml，schema_list=luna_pinyin/luna_pinyin_simp）→ Rime.startup→startupRime(fullCheck) → 键盘 Eisu_toggle→KEYCODE_EISU→switchKeyboard、Mode_switch→SWITCH_CHARSET→ascii_mode、字母 click→processKey 进 Rime；初始键盘 smartMatchKeyboard/pickFallbackKeyboard 兜底选 my_pinyin。
- 环境备注（不改仓库）：①wrapper 下载 gradle-9.7.1 直连超时，改用 curl 直下放入 `~/.gradle/wrapper/dists`；②项目路径含中文，AGP 拒绝构建 → 在**用户级** `~/.gradle/gradle.properties` 加 `android.overridePathCheck=true`（仓库文件零改动）；③应用户要求 C 盘瘦身的 `.gradle`(6.8G) 与 AVD(4.4G) 已迁至 `D:\Android\gradle-home`、`D:\Android\avd`，并 setx `GRADLE_USER_HOME`/`ANDROID_AVD_HOME`（C 盘余量 22G→55G）；④本机无 `make`，CI 的 `make patch-apply` 以等效原句 `git apply --directory=app/src/main/jni/librime-lua-deps patches/lua.patch` 执行（已应用成功）；⑤OpenCC 插件硬编码 `python3`，本机仅有 WindowsApps 占位 stub → 用 `C:\Python314\python.exe` 复制为 `D:\Android\shims\python3.exe` 并前置 PATH（仓库零改动）。

## 验证日志
- [待补] 修复前模拟器复现、干净安装验收（JVM 单测加载不了 librime，这两项只能真机做）。

### 2026-10-04 补充

- **自动化测试 / 全量验证：已完成。**
  `./gradlew.bat spotlessCheck :app:testDebugUnitTest --console=plain` → `BUILD SUCCESSFUL`
  （34 个测试类、**348 用例、0 失败 0 跳过**）。
- 新增守卫（`ProductionKeyboardTypingTest`）：preset 悬空检查、`schema_list` 部署基座检查。
  反向验证过非空转：去掉 `mydomain.schema.yaml` 的顶层 `translator:` 后判定为 BROKEN。
- 另修：中英切换的键盘联动（`KeyboardWindow.onRimeOptionUpdated` 原先只认 `_keyboard_*` /
  `_key_*`，`ascii_mode` 变化时键盘不换）；`default.custom.yaml` 里删掉无效的
  `"punctuator/half_shape": false` 与静默无效的 `translator/*` 三条。
  详见 `ISSUE-ANALYSIS.md` §7。
- **待做**：真机复现/验收；以及提交前必须排除 `shared/*.yaml` 的硬链接 typechange
  （见 `ISSUE-ANALYSIS.md` §7.5）。

### 2026-10-05 补充：干净安装验收已完成（模拟器）

在 AVD `smoke`（Android 15 / API 35 / x86_64）上用 **release 包**做 `pm uninstall` → `install`
的全新安装验收：

- **抓到并修掉真正的阻断点**：`data/sync/RimeStartupGate.kt` 的
  `if (!storageChoiceDone) return true` 在默认配置下必然成立（默认
  `dataStorageMode=EXTERNAL_SYNC` + 空 tree URI），于是**全新安装时 Rime 根本不启动**
  → `ThemeScope is not ready yet; deferring input view creation` → 键盘整块空白。
  已恢复 fork 原本的语义（「从未做过存储选择」按应用内存储直接启动）并补测试。
- 修复后：Rime 正常部署（`mydomain.prism.bin` / `.table.bin` / `.reverse.bin` 齐全），
  键盘渲染正常，**点 `nihao` 出候选 `你好 你 里`**，中英切换双向、Shift 出大写、联想候选均正常。
- 全量单测 353 用例 / 0 失败。详见 `ISSUE-ANALYSIS.md` §9。


---

# PROGRESS — perf/clean（分支 feat/perf-clean，基线 develop @ ab82f787）

## 任务与地界
- 目标：ColorUtils 正则常量化、CursorLoupeUi 去掉 O(n²) 重算、删三查皆空的死代码。
- 只改：ColorUtils.kt、CursorLoupeUi.kt、复核确认无人引用的文件；未动 KeyView/KeyboardView/ColorManager/GeneralStyle/assets/shared/TrimeInputMethodService/ai。
- 开工前 `git status` 干净；`git rev-parse --short HEAD` = ab82f787。

## 基线（改前）
- `./gradlew.bat :app:testDebugUnitTest` → BUILD SUCCESSFUL in 2m 41s。
- 测试报告：51 个 suite / **502 用例 / skipped 0 / failures 0 / errors 0**。

## 改动 1：ColorUtils.kt（正则只编一次）
- 改前 `ColorUtils.kt:18`：`colorString.replace("^#|^0x".toRegex(), "")` —— 每次调用都重新编译正则，而 `parseColor` 在主题取色/加载路径上被反复调用（调用点：ColorManager.kt:195,197,226、ColorTable.kt:117、ThemeDiagnostics.kt:414、ThemeScope.kt:28）。
- 改后：对象内 `private val colorPrefix = Regex("^#|^0x")`，第 18 行 `colorString.replace(colorPrefix, "")`。
- 行为不变：同一 pattern、同大小写敏感、同样只替换开头一处。

## 改动 2：CursorLoupeUi.kt（O(n²) → O(log n) + 缓存）
- 改前（`CursorLoupeUi.onDraw`，基线 205-209 行）：`while (beforeShown.isNotEmpty() && textPaint.measureText(beforeShown) > half - pad * 2) { beforeShown = beforeShown.substring(1) }` —— 每砍 1 个字就重量一次剩下的整段宽度，最坏 O(n) 次 measureText，字符串拼接 O(n²)；拖动光标时 onDraw 每帧都重跑。
- 改后：`val beforeShown = beforeFitter.get(beforeText, half - pad * 2)`；`fitSuffix()` 对「后缀起点下标」二分（最坏 O(log n) 次 measureText），`FittedTextCache` 以 (text, limit) 为键缓存，命中时 measureText 次数 = 0。
- 视觉不变：后缀裁剪结果与旧实现逐字一致（单测用 8 组文本 × 8 个 limit 与旧 naive 实现全等断言）。
- 量宽次数（单测实测，`app/src/test/java/com/osfans/trime/ime/keyboard/CursorLoupeFitSuffixTest.kt`）：

  | 文本长度 n | 旧实现 naive | 新实现 fitSuffix |
  |---|---|---|
  | 8 | 6 | 4 |
  | 16 | 14 | 5 |
  | 32 | 30 | 6 |
  | 64 | 62 | 7 |

- 拖动场景：60 帧静止重画只量宽 5 次（第一帧 5 次，之后命中缓存 0 次）；正文换一格才重新裁剪。
- 微基准（JVM，200000 次调用）：naive 80 ms → fitSuffix 43 ms。
- 测试：新增 5 个用例，`--tests com.osfans.trime.ime.keyboard.CursorLoupeFitSuffixTest` → BUILD SUCCESSFUL，XML tests=5 skipped=0 failures=0（日志 D:\ai\work\ime-goals\perf-clean-tmp\loupe-test.log）。

## 改动 3：死代码删除（DELETED.md 有逐条三查输出）
删了 5 组、净删 184 行（含连带无人用的成员/import）：
1. Keyboard.kt：`getNearestKeys` + 只被它调用的 `computeNearestNeighbors`/`gridNeighbors`/`proximityThreshold`/`mCellWidth`/`mCellHeight`/`keyWidth` + companion 的 `GRID_*`/`SEARCH_DISTANCE` + `kotlin.math.pow`。
2. RimeDaemon.kt：`restartRime` + `restartId`。
3. InputView.kt：`showCursorLoupe`/`hideCursorLoupe`/`refreshCursorLoupe` 三个包装（KeyView 走的是 `keyboardView.loupe` 直接调用）。
4. Drawable.kt：`borderlessRippleDrawable`/`pressHighlightDrawable`/`circlePressHighlightDrawable`/`borderDrawable`（两个重载）+ 5 个 import。
5. Exception.kt：`errorArg`/`errorRuntime`。
复核命令与命中数见 DELETED.md；三查（全仓符号 / 字符串·反射·xml 注册名 / res+Manifest+jni+assets+tools）全空才删。

### 删除时踩到的一处「测试即引用」（已回退，重要）
- 第一次连 `RimeDaemon.sendNotification` 一起删了（它确实只被 `restartRime` 调用），结果全套 507 用例里唯一失败的就是它：
  `DeferredStopPolicyTest > RimeDaemon 在启动完成时复核挂起的停止请求 FAILED → java.lang.StringIndexOutOfBoundsException at DeferredStopPolicyTest.kt:112`。
- 原因：`DeferredStopPolicyTest.kt:108-115` 是扫源码文本的结构测试，它从 `init {` 切到 `private inline fun sendNotification` 再断言片段里有 `stateFlow.collect` / `DeferredStopPolicy.shouldStopOnReady`；函数一删，`indexOf` 返回 -1，`substring` 直接抛。
- 处置：回退 `sendNotification`（连同 `NotificationCompat`/`notificationManager` 两个 import），只留 `restartRime`/`restartId` 的删除；DELETED.md 记「测试锚点引用 → 存疑保留」。不改那个测试：它不在任务书地界里。

## 收尾验证（都在 feat/perf-clean 工作树上实跑）
- `:app:assembleDebug :app:testDebugUnitTest -PbuildABI=arm64-v8a` → **BUILD SUCCESSFUL**，APK `app/build/outputs/apk/debug/trime-arm64-v8a-debug.apk` 24.3 MB（日志 D:\ai\work\ime-goals\perf-clean-tmp\final-green.log）。
- 测试报告 HTML：**507 tests / 0 failures / 0 skipped**（基线 502 → +5 全是新增的 loupe 单测；没删任何测试用例，skipped 仍为 0）。
- `spotlessCheck --rerun-tasks` → BUILD SUCCESSFUL（6 tasks executed，日志 D:\ai\work\ime-goals\perf-clean-tmp\spotless-rerun.log）。
- 坑 1：`assembleDebug` 与 `spotlessCheck` 放同一次调用会撞仓库自带的 Gradle 校验错误（`:spotlessKotlin` 用了 `:app:installOpenCCData` 的输出却没声明依赖；根 build.gradle.kts:18 的 target 是 `**/*.kt`，把 app/build 下的生成文件也扫进来了）。分开跑即可，与本次改动无关。
- 坑 2：`BUILD_ABI` 必须给 `arm64-v8a`。不打这个参数时 `:app:buildCMakeDebug[armeabi-v7a]` 会挂：`liolib.c:706:8: error: call to undeclared function 'fseeko'`。这是仓库自带已知问题（.github/workflows/build-fork.yml:47 固定 `BUILD_ABI: arm64-v8a`，:62 注释写明 NDK r27+ 下 liolib.c 的 fseeko/ftello 报错），与本次改动无关：submodule 无 drift，diff 里没有任何 C/C++/CMake 文件。

## 反向验证（证明三查真的会报错）
- 挑「存疑保留」的 `app/src/main/java/com/osfans/trime/util/NaiveDustman.kt`（被 `SchemaListFragment.kt:15,27` 直接 new），临时删掉后 `:app:compileDebugKotlin` → **BUILD FAILED**：
  ```
  e: file:///D:/ai/work/wt-clean/app/src/main/java/com/osfans/trime/ui/main/settings/schema/SchemaListFragment.kt:15:30 Unresolved reference 'NaiveDustman'.
  e: file:///D:/ai/work/wt-clean/app/src/main/java/com/osfans/trime/ui/main/settings/schema/SchemaListFragment.kt:27:27 Unresolved reference 'NaiveDustman'.
  ```
  （日志 D:\ai\work\ime-goals\perf-clean-tmp\reverse-verify.log）
- 贴完立刻 `git checkout -- app/src/main/java/com/osfans/trime/util/NaiveDustman.kt` 还原，`git status --short` 对该文件为空。

## 环境副作用（不是本次改动，收尾已还原）
- 每次构建 `syncRimeSharedData` 都会把 `app/data/rime/*` 镜像进 `app/src/main/assets/shared/`，把 `app/src/main/assets/shared/luna_pinyin.dict.yaml` 从 669063 行改写成 70842 行。任务书禁止动 assets/shared/，收尾 `git checkout --` 还原，不提交。
