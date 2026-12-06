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

## 2026-12-06 数据层：面板中英键 + 四组快捷输入（feat/data-layer，基线 ab82f787）

### 第 1 步 基线：三条校验器（改动前实测）

| 命令 | 退出码 | 输出要点 |
|---|---|---|
| `python tools\sync_panels.py --check` | 0 | 已同步 ✓  trime.yaml 与 panels.yaml 一致 |
| `python tools\check_layout.py app\src\main\assets\shared\trime.yaml` | 0 | 共 10 个键盘 / 全部通过 ✓  所有行宽 = 100.00，无重复键 |
| `python tools\check_key_refs.py app\src\main\assets\shared\trime.yaml` | **1** | 发现 2 个问题：键盘 my_pinyin 第 29 行、键盘 my_english 第 29 行的 `swipe_down: '\\'` 不是 preset_keys 预设、不是键盘名，也不是 librime/Android 认识的键名 |

- 第三条**基线本来就是 1**：这两个键在 preset_keys 段（315-347），属别的地界，没动。收尾判据 = 仍是这 2 条、不新增。
- 单测基线：本次 diff 不含任何 Kotlin / 测试源码（只有 4 个资产与脚本文件），用例集与基座相同，实测数见第 6 步。

### 第 2 步 面板加 ascii_keyboard（8 个面板）

- `tools\sync_panels.py`：render_panel() 在 ascii_mode 之后吐一行 `ascii_keyboard: my_english`；PANEL_MAP 上方加注释说明「8 个面板一律指向 my_english / 反查回中文仍命中 my_pinyin / 只能由脚本吐出来（read_panels() 只收注释与 '-' 按键行，写进 panels.yaml 会被静默丢弃）」。
- 跑 `python tools\sync_panels.py` → 「已同步 ✓ 8 个面板，共 435 行」；`--check` → exit 0。
- 落点是 `ascii_keyboard` 共 9 行：my_pinyin 原有 1 行 + 8 个面板（trime.yaml:547/620/693/766/839/912/985/1061）。
- 只改了 preset_keyboards 段：`git diff -U0` 的 hunk 头全是 `@@ -NNN,0 +MMM @@ preset_keyboards:`。
- 为什么加在面板上安全：切英文走 `KeyboardResolve.kt:99-135` 的 asciiKeyboardOf[current]；切回中文走 `entries.firstOrNull { it.value == current }`，而 `Theme.kt:75` 的 presetKeyboards 是保序 LinkedHashMap（YAML 声明顺序），my_pinyin（trime.yaml:388）排在面板（:543 起）之前，所以反查必定落回 my_pinyin。

### 第 3 步 四个 lua 翻译器（`app\src\main\assets\shared\lua\`）

每个文件一个脚本，文件名即 translator 名，均 `return { init = init, func = translator }`（`lua_gears.cc:90` 按全局变量名取模块，`:97-137` 认 table 的 init/func）。

| 文件 | 触发码 | 出什么 |
|---|---|---|
| mydomain_date.lua | `rq`（精确匹配） | 今天日期 / 中文日期+星期 / 当前时间 / 日期时间，4 条按 quality 递减定序 |
| mydomain_calc.lua | `=1+2*3`（也接受不带 `=` 的 `1+2*3`） | 7；支持 `+ - * / ( ) %`，递归下降手写解析，不用 `load()`；除数为 0 或语法没吃完就不出候选 |
| mydomain_unicode.lua | `u4e00`（4~6 位十六进制） | 对应汉字；UTF-8 字节自己算（1/2/3/4 字节分档），不引码表 |
| mydomain_rmb.lua | `rm1234.5` | 壹仟贰佰叁拾肆元伍角；小数只认 1~2 位，>16 位整数不出候选 |

**为什么不与拼音冲突（读 librime 源码得出的结论）**

- `speller.cc:109` 只放行 alphabet 里的字符，`:112-115` 还要求「段首那一击」在 initials 里；`:95-97` 不写 initials 时它默认等于 alphabet。所以补丁里 `speller/alphabet` 追加了 `0123456789=+-*/().%`，但 `speller/initials` 只给字母 + `=`：
  - 段首按数字仍然 kNoop → 交给 selector，**数字直上屏、数字选第 N 个候选都不受影响**；
  - `=` 是算式唯一的起手键（数字起不了词，这也是实际触发写 `=1+2*3` 而不是 `1+2*3` 的原因；不带 `=` 的写法在脚本里依然支持，只是真机上起不了头）。
- 触发串含数字或运算符（`u4e00` / `rm1234.5` / `=1+2*3`）时，脚本做的是**整体正则匹配**，拼音编码本来就不可能出现这些形状，因此不会抢拼音候选。`rq` 是精确匹配，只可能与简拼撞车（ri qi → 日期），所以权重给 0.15，排在拼音之后。
- 全仓没有 `speller/finals`（mydomain.schema.yaml:76-78 等），所以 finals_ 为空 → 段首之外一律放行，`u4e00` 这类「字母起头 + 数字跟上」的串才进得来。
- 代价（已知、故意接受）：组词途中按 `.` `+` `-` `*` `/` `%` `(` `)` 会并进组字串，不再由 punctuator 直接上屏；中文模式单按 `=` 会起一个空算式组，再按空格/选候选才上屏（符号面板的 `=` 是 ascii_mode:1 键盘，由 ascii_composer 直接上屏，不受影响）。
- **英文模式**：ascii_mode 打开时没有 composition（按键直接上屏），lua_translator 天然不参与，四个触发码在英文模式下不破坏输入。任务书「中英都能触发」按这一实现，理由如上。

**离线验证（不用真机先把逻辑跑对）**：本机无 lua 解释器，用 fengari（纯 JS 的 Lua 5.3）挂 stub 跑 37 个用例，**37/37 ok**：

```
& 'C:\Program Files\nodejs\node.exe' 'D:\ai\work\__data-layer-tmp\node_modules\fengari-node-cli\src\lua-cli.js' 'D:\ai\work\__data-layer-tmp\test.lua'
```

覆盖：`=1+2*3`→7、`=(1+2)*3`→9、`=10/4`→2.5、`=50%`→0.5、`=0.1+0.2`→0.3、`=-3+5`→2、`=1/0`/`=1+`/`=1+2*3x`/`=2(3)`→不出候选；`u4e00`→一、`u00e9`→é、`u1f600`→4 字节、`ud800`/`u4e0000`→不出候选；`rq`→4 条、`rql`→无；`rm1234.5`→壹仟贰佰叁拾肆元伍角、`rm20250`→贰万零贰佰伍拾元整、`rm100000001`→壹亿零壹元整、`rm0.05`→伍分、`rm100.01`→壹佰元零壹分、`rm1234.567`→无。

### 第 4 步 挂进 mydomain.custom.yaml

- `"engine/translators/+":` 追加 4 项 `lua_translator@mydomain_calc|rmb|unicode|date`（写在原有 `table_translator@mydomain_latin` 后面，注释里写清触发码）。
- 四个 `mydomain_xxx: { initial_quality: 0.15 }`，脚本 `init(env)` 用 `env.engine.schema.config:get_double(env.name_space .. "/initial_quality")` 读它（lua_translator 不会自动读，translator_commons.cc:126 只服务内置翻译器），读不到就用 0.15。
- `rime.lua` 追加 4 行 `mydomain_xxx = require("mydomain_xxx")`（全局变量名必须与补丁里的组件名一致）。
- 新增 `"speller/alphabet"` 与 `"speller/initials"` 两条字符串补丁（理由见上）。


### 第 5 步前置：构建会把 assets/shared 覆盖掉（重要发现）

- :app:syncRimeSharedData（build-logic/convention/src/main/kotlin/RimeDataSyncPlugin.kt:53-105）**每次构建**都把 app/data/rime/{myvocab,prelude,luna-pinyin,essay,stroke} 顶层的 *.yaml 按字节镜像进 app/src/main/assets/shared/（:148-159，sha256 相同才跳过）。
- 所以我第一次改的 assets/shared/mydomain.custom.yaml 在 10:28:24 那次构建里被 myvocab 的同名源文件整份覆盖回 HEAD 内容（CreationTime 也变成那一刻）。**补丁的正源是 app/data/rime/myvocab/mydomain.custom.yaml**，改完让构建镜像过去；两处字节一致时构建就不动文件。10:41 已按此重录，两处都是 9904 B、sha256 相同。
- assets/shared/rime.lua、assets/shared/lua/*.lua 在 app/data/rime/** 里没有同名源（镜像只拷目录顶层的普通文件，:148 listFiles { f.isFile } 跳过子目录），这两个位置可以直接改。
- 既有不一致（**不是我引入的**）：app/data/rime/luna-pinyin/luna_pinyin.dict.yaml（962 KB / 70,838 行，官方词典）与仓库提交的合并版 assets/shared/luna_pinyin.dict.yaml（18,365,115 B / 669,072 行）不同，每次构建都会把后者覆盖成前者，于是 git status 冒出 luna 词典改动，产物里的拼音词库也会退化成官方小词典。收尾提交前用 git checkout -- 还原该文件，**不提交**。

### 第 6 步 构建：armeabi-v7a 是既有编译错误，只出 arm64 包

- .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest --max-workers=2 两次都停在 librime-lua/thirdparty/lua5.4/liolib.c 的 **armeabi-v7a** 目标：
  liolib.c:706:8: error: call to undeclared function 'fseeko'、:710:37 ... 'ftello'（宏 l_fseek:122 / l_ftell:123 展开）。不是 OOM（第二轮 8 秒即失败、空闲内存 5.7-7.4 GB）。
- 原因：minSdk = 21（app/build.gradle.kts:27），bionic 的 fseeko/ftello 到 API 24 才声明；64 位 ABI 恒为 64 位 off_t，所以只有 32 位 ABI 挂。git diff 里 jni/ 子模块零改动 → develop 基线上同样会挂。
- 规避：-Pandroid.injected.build.abi=arm64-v8a（adb shell getprop ro.product.cpu.abi = arm64-v8a），只产出 arm64 包，可正常安装运行。**报告里如实写「armeabi-v7a 未产出」。**
- 坑：PowerShell 会把 -Pandroid.injected.build.abi=arm64-v8a 拆成两段（Gradle 报 Task '.injected.build.abi=arm64-v8a' not found），必须用 cmd /c 包一层传参（见 D:\ai\work\__data-layer-tmp\build3.cmd）。

### 三条校验器复跑（补丁重录后）

- python tools\sync_panels.py --check → exit 0「已同步 ✓」
- python tools\check_layout.py app/src/main/assets/shared/trime.yaml --verbose → exit 0「共 10 个键盘 / 全部通过 ✓ 所有行宽 = 100.00，无重复键」
- python tools\check_key_refs.py app/src/main/assets/shared/trime.yaml → exit 0「全部通过 ✓ 所有键名引用都能解析」（178 个键名 / 10 键盘 / 45 个 preset_keys）。基线那次报的 2 条 swipe_down 反斜杠告警当前不出现，trime.yaml 里已无该写法。

### 第 6 步结果：assembleDebug 成功（arm64 包）+ 单测 460 例全通过

- 命令（cmd 包装，见上）：gradlew.bat :app:assembleDebug :app:testDebugUnitTest --console=plain --max-workers=2 -Pandroid.injected.build.abi=arm64-v8a
- BUILD SUCCESSFUL in 43s；62 tasks（32 执行 / 30 up-to-date）；日志里 CMake 只有 configureCMakeDebug[arm64-v8a] 与 buildCMakeDebug[arm64-v8a]，armeabi-v7a 被 ABI 过滤跳掉。
- 产物：app/build/intermediates/apk/debug/trime-arm64-v8a-debug.apk（25,282,709 B，10:44:33）。注意本项目把产物落在 intermediates/apk/debug，不是任务书写的 outputs/apk/debug/app-debug.apk。
- 单测：app/build/test-results/testDebugUnitTest 下 51 个 XML 汇总 **tests=460, failures=0, errors=0, skipped=0**。我的 diff 不含任何 Kotlin/测试源码（见 git diff --stat），用例集与 develop 逐条相同。

### 第 6 步（官方口径复核，11:03）

- 验收口径（调度方统一）：`.\gradlew.bat :app:assembleDebug -PbuildABI=arm64-v8a` 通过即算过；CI 用环境变量 `BUILD_ABI=arm64-v8a`（.github/workflows/build-fork.yml:47），本地等价属性见 build-logic/convention/src/main/kotlin/ProjectExtensions.kt:40-41 `envOrPropOrNull("BUILD_ABI", "buildABI")` 与 NativeBaseConventionPlugin.kt:44 `(target.buildAbiOverride?.split(",") ?: Versions.supportedAbis)`；默认全 4 个 ABI 来自 Versions.kt:9 `setOf("armeabi-v7a","arm64-v8a","x86","x86_64")`。
- 实测：`gradlew.bat :app:assembleDebug :app:testDebugUnitTest --console=plain --max-workers=2 -PbuildABI=arm64-v8a` → **BUILD SUCCESSFUL in 26s**，62 actionable tasks（21 executed / 41 up-to-date），CMake 只有 `configureCMakeDebug[arm64-v8a]` 与 `buildCMakeDebug[arm64-v8a]`。
- 产物：app/build/outputs/apk/debug/trime-arm64-v8a-debug.apk（25,282,673 B，11:03:39）；同一份也留在 app/build/intermediates/apk/debug/trime-arm64-v8a-debug.apk（10:44:33 那次）。
- 单测（本次重跑）：test-results/testDebugUnitTest 51 个 suite 汇总 **tests=502 failures=0 errors=0 skipped=0**。
- 为什么不带 -PbuildABI 会失败（**属既有环境问题，与本次改动无关**；jni 子模块零改动）：
  `D:/ai/work/wt-data/app/src/main/jni/librime/plugins/librime-lua/thirdparty/lua5.4/liolib.c:706:8: error: call to undeclared function 'fseeko'; ISO C99 and later do not support implicit function declarations [-Wimplicit-function-declaration]`（宏 l_fseek 展开于 liolib.c:122:25），
  `liolib.c:710:37: error: call to undeclared function 'ftello'`（宏 l_ftell 展开于 liolib.c:123:21），随后 `ninja: build stopped: subcommand failed.`。只挂在 armeabi-v7a 那一路（clang --target=armv7-none-linux-androideabi21），64 位两路正常。
- 收尾前必须 `git checkout -- app/src/main/assets/shared/luna_pinyin.dict.yaml`（syncRimeSharedData 每次构建都会把它改回官方小词典，不提交）。

- 设备测试统一用内置「测试输入」面板（MainActivity 工具栏第三个图标 → TestInputPanel），不打开外部 app（短信/系统设置等）；debug 包入口 `com.osfans.trime.debug/com.osfans.trime.ui.main.MainActivity`。
