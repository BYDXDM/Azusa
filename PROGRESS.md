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

## 2026-12-06 键面自适应衬底（feat/adaptive-contrast）

目标：键面全透明的主题里字母直接浮在背景插画上，暗处看不清 → 在键面**底下**垫一层按当地背景亮度算出来的半透明黑/白，只垫不改色。

改动：
- `data/theme/AdaptiveContrast.kt`（新）：纯算术（衬底 ARGB、缩略图 3x3 采样、inSampleSize），不引用 Android 类以便 JVM 单测。
- `data/theme/ColorManager.kt`：解码背景缩略图，按主题开关算每个键的衬底。
- `ime/keyboard/KeyView.kt`：在键面背景与文字之间画衬底（键底色/按下态/颜色缓存都没动）。
- `ime/keyboard/KeyboardView.kt`：把键盘尺寸交给 KeyView 做坐标换算。
- `data/theme/model/GeneralStyle.kt`：新增 `adaptive_key_contrast`，字段 / decode / KNOWN_KEYS 三处同步。
- `assets/shared/trime.yaml`：style 下新增 `adaptive_key_contrast: 1.0`。
- `test/.../AdaptiveContrastTest.kt`（新）。

构建口径：`.\.\gradlew.bat :app:assembleDebug -PbuildABI=arm64-v8a` 通过即算过。不带该参数时本机必失败于
`app/src/main/jni/librime/plugins/librime-lua/thirdparty/lua5.4/liolib.c:706:8: error: call to undeclared function 'fseeko'`
（NDK r27+ 不再给 32 位 ABI 提供 fseeko；默认 ABI 集合见 `build-logic/convention/src/main/kotlin/Versions.kt:9` 的四个 ABI，
CI 用 `BUILD_ABI: arm64-v8a` 只出真机 ABI，见 `.github/workflows/build-fork.yml:47`）。属既有环境问题，本次不改构建配置。

测试：`:app:testDebugUnitTest` 52 个 XML / 514 用例 / 0 skipped（与基线一致）。

试错记录（同一处连试 3 次不成就换做法）：
- `adb exec-out screencap -p > x.png` 在 PowerShell 下写出 UTF-16，PNG 直接损坏 → 改用 `screencap -p /sdcard/x.png` + `adb pull`。
- 短信 app 的会话输入框点不中（uiautomator 报 `bounds=[0,0][0,0]`，未布局），换 3 个坐标都弹不出键盘 → 改用系统设置的搜索框（`android:id/search_bar` bounds=`[36,477][1044,645]`）。
- 装包更新后输入法服务不再自 bind（`mBoundToMethod=false`，`ime set` 也无效）→ 先 `am start` 一次应用主界面把进程拉起来，绑定即恢复。
- 设备端 `shared/` 会被 `DataManager.sync()` 按 assets 校验和覆盖，改设备上的 trime.yaml 无效 → 1.0 / 0.0 只能靠两个 APK 切换。

## 2026-12-06 11:45 收尾：真机取证改用内置「测试输入」面板

- 设备测试统一用内置「测试输入」面板（MainActivity 工具栏第三个图标 → TestInputPanel），不打开外部 app。
- 交付截图（同一台 EAT0220316001355，1080x2340，同一屏同一背景）：
  - `shots/panel-1.0.png` = APK `D:\ai\work\ime-goals\out\trime-contrast-1.0.apk`
  - `shots/panel-0.0.png` = APK `D:\ai\work\ime-goals\out\trime-contrast-0.0.apk`
  - 对照图 `shots/cmp-panel.png`（左 1.0 / 右 0.0，y1580 起裁切）、放大图 `shots/zoom-panel.png`（x520-1000,y1600-2000 2x，上 1.0 / 下 0.0）。
- 键盘区（y>=1580）平均绝对差 16.19；按 0.0 侧亮度分箱（1.0 - 0.0）：112-127 +55.1、128-143 +32.0、144-159 +23.4、160-175 +15.2、176-191 +5.0、192-207 +1.8、240-255 -11.1（极亮段与负值受动图帧差影响，preview.gif 是动图）。
- 视觉结论：1.0 键面被均匀垫白，睫毛/瞳孔/羽毛等深色细节被压下去，字母干净；0.0 的深色睫毛与瞳孔直接穿过 J/H 一带的字形，可读性明显下降。
- 已修（2026-12-06 12:1x）：自定义背景（`<主题>.custom.yaml` 的 style patch）下 1.0 与 0.0 键面像素完全相同，说明衬底采样到的图与实际画出来的图不是同一张。根因：`ColorManager.keyboardBackgroundThumbnail()` 只从 `colorTable` 取 `KEYBOARD_BACKGROUND`，而实际绘制走 `InputView.kt:182 scope.drawable("keyboard_background")`，后者在色表条目为 `None`/缺失时会回退到 colors 链（`ColorTable.resolveRaw`）。修法：新增 `keyboardBackgroundImageValue()`，按 `resolveDrawable` 的同一顺序解析——先 `ColorTable.Value.Image`，否则走 colors 链，只有确实是图片值才解码。改后 `:app:assembleDebug` 与 52 个 XML / 514 用例全绿；自定义背景的真机对照未重跑，属待补验证项。
- 风格检查：`.\.\gradlew.bat spotlessApply` 已跑（新增文件补 SPDX 头），`spotlessCheck` 通过；`spotlessCheck` 只注册在根工程，`:app:spotlessCheck` 不存在。
- 设备清理：push 的 `split.png` / `darkdemo.png` / `trime.custom.yaml` 已删，默认输入法还原为 `com.osfans.trime`。
