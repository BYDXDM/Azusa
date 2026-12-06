# PROGRESS · 语音输入（feat/voice）

任务书：D:\ai\work\ime-goals\D-语音输入.md
基线提交：ab82f787（develop），worktree D:\ai\work\wt-voice

## 1. 基线（已完成）
- `gradlew.bat :app:testDebugUnitTest` on clean ab82f787：BUILD SUCCESSFUL in 4m 2s
- 汇总 app/build/test-results/testDebugUnitTest/*.xml：files=51 tests=460 failures=0 errors=0 skipped=0
- 结论：单测必须 ≥ 460 且 skipped = 0

## 2. 设计决定与理由
1) **底栏怎么腾出 10 权重**：新增「语音」键 10，把「中英」15→10、「换行」15→10，空格保持 30。
   理由：中英与换行是纯功能键、标签只有一个字符，10 权重已与普通字母键等宽；空格是主输入键，动它手感变化最大。
   整行：符(10) 123(10) ，(10) 空格(30) 。(10) 语音(10) 中英(10) 换行(10) = 100。
2) **按下/松手语义**：KeyView 新增 `onActionPressStart`/`onActionRelease` 钩子。按下即开始收音，松手即停（按住说话）。
3) **点按也要能用**：按下到松手短于 400ms 视为「点一下」，此时不停止而是进入免提模式保持收音，再点一下结束。
   理由：任务书要求「点按与长按都能触发」；若点按立刻 stop，会表现为「按了没反应」。
4) **权限**：输入法服务不能自己拉起运行时权限对话框（必须由 Activity 发起）。首次按语音键：Toast + 跳到本应用设置页；
   之后只留 Toast，不再反复跳转（满足「拒绝后不再反复弹」）。
5) **结果上屏**：走 `commitText`，不新起 Activity、不抢焦点、不写预编辑区（只在上屏时出现）。
6) **麦克风释放**（任务书点名最容易漏）：`onEndOfSpeech` → `stopListening`；结果/错误/超时 → `cancel()` + `destroy()` 并打日志
   `destroy: SpeechRecognizer 已释放，麦克风归还系统`；键盘收起 `onFinishInputView` → `cancel()`；服务销毁 `onDestroy` → `release()`。

## 3. 校验脚本（已完成）
- `python tools\check_key_refs.py app\src\main\assets\shared\trime.yaml` → 退出码 0，preset_keys 46 个，全部键名引用可解析
- `python tools\check_layout.py app\src\main\assets\shared\trime.yaml --verbose` → 退出码 0，10 个键盘每行 100.00
  - 踩坑：第一次把空格 30→20 且中英/换行 15→10，整行只有 90 → 脚本立刻报 BAD。已按上面的方案改回。

## 4. 构建与单测（已完成）
- 验收口径：`.gradlew.bat :app:assembleDebug -PbuildABI=arm64-v8a`（与 CI 一致，见 .github/workflows/build-fork.yml:47）。
  仓库根直接跑 `:app:assembleDebug` 会失败于 `:app:buildCMakeDebug[armeabi-v7a]`：
  `librime-lua/thirdparty/lua5.4/liolib.c:706:8: error: call to undeclared function 'fseeko'`（:710 ftello）
  —— NDK 28.0.13004108 + minSdk 21 的 32 位 bionic 没有 fseeko/ftello，**属既有环境问题**，与本次改动无关。
- `.gradlew.bat --offline assembleDebug testDebugUnitTest -PbuildABI=arm64-v8a` → BUILD SUCCESSFUL in 14s（10:34），
  产物 `app/build/outputs/apk/debug/trime-arm64-v8a-debug.apk`（25,538,123 B）。
- 单测汇总（app/build/test-results/testDebugUnitTest/*.xml）：files=52 tests=510 failures=0 errors=0 skipped=0
  基线：files=51 tests=460 failures=0 errors=0 skipped=0 → 用例数比基线多 50，skipped 仍为 0。
- 黄金测试同步（app/src/test/.../ThemeGoldenTest.kt 属单测地界）：fork 基准 45→46（preset_keys 新增 Voice）、
  37→38（my_pinyin 新增语音键），并补了变更注释。
- ⚠ `syncRimeSharedData` 每次构建都会用子模块 `app/data/rime/luna-pinyin/luna_pinyin.dict.yaml`（70838 行）
  覆盖 `app/src/main/assets/shared/luna_pinyin.dict.yaml`（提交版本 669072 行；主仓库里该子模块是本地改动 ` M luna_pinyin.dict.yaml`）。
  构建后必须 `git checkout -- app/src/main/assets/shared/luna_pinyin.dict.yaml` 还原，**不提交**。

## 5. 待做
- [ ] 真机：正常上屏 / 中途松手停 / 拒绝权限后键盘可用
- [ ] logcat 释放证据（onEndOfSpeech 之后无残留录音会话）
- [ ] commit 到 feat/voice
