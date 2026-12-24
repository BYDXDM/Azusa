# 输入法四项体验修复设计（2026-12-24，已获用户确认）

基线：`D:\ai\work\Azusa`，`develop @ 7d8d9de`（与 `origin/develop` 一致）。

## 1. 成对括号光标留在中间

现状根因：`commitPairedText` 在 `beginBatchEdit()` 内连续 `commitText(open, 1)` + `commitText(close, 0)`。`newCursorPosition=0` 在部分编辑器中不是「插到 close 之前」，批量编辑也会把光标合到整段末尾。

方案：一次 `commitText(open + close, newCursorPosition)` 传入相对起点/末尾的正确偏移，并显式 `setSelection` 兜底为插入点绝对位置（插入前用 `getExtractedText` 或光标前文本长度算出基准位置，提交后用 `selectionStart` 校验/设置到 `end - close.length`），不依赖 `sendKeyEvent(DPAD_LEFT)`。提交后用单测（Fake InputConnection）与 MuMu EditText 实测「再输入字符落在括号内」。

## 2. 右下角回车：点按发送、长按换行、串流自动回退

现状根因：
- `returnKeyAsEnter` 是全局开关，开启后键面恒为「换行」、`handleReturnKey` 恒发 raw ENTER → 普通聊天 App 只能换行，串流能发。用户手机可能残留此偏好为 true。
- `dispatchSendAction` 在 `performEditorAction` 后立刻同步读 `getTextBeforeCursor` 判「没变化=被吞」，跨进程 UI 更新是异步的，正常 App 易误判再补 raw ENTER。
- `IME_ACTION_UNSPECIFIED` 的非多行文本框直接 raw ENTER；长按回车绑定的是 `CommitComment`（编码）而非换行。

方案（用户已选「点按发送、长按换行」）：
- 废弃 `returnKeyAsEnter` 对全局键面与按键行为的强制劫持（一次性迁移清掉旧的 `return_key_as_enter=true`，显示侧与行为侧都不再因它强制换行）。
- 点按规则集中到一个纯逻辑判定器（消除 `EnterKeyDisplayDelegate` / `handleReturnKey` / `EditorEnterAction` 三处漂移）：
  - 有 `actionLabel` 且 `actionId != UNSPECIFIED` → 执行 `actionId`，键面显示 `actionLabel`。
  - `SEND` → 执行 `performEditorAction(SEND)`，键面「发送」；仅当明确投递失败（返回 false，或可确认的非流式场景下延迟 200ms 后文本仍未变化且期间无新输入）才回退真实 Enter（用序号防重，绝不紧接着同步补刀）。
  - `DONE/GO/SEARCH/NEXT/PREVIOUS` → `performEditorAction(action)`，对应主题文案。
  - `IME_ACTION_NONE` → raw ENTER（换行），键面「换行」。
  - `UNSPECIFIED` 且 `TYPE_CLASS_TEXT`（含多行无动作）→ 尝试 `SEND`（键面「发送」），失败回退换行；`TYPE_NULL` 或非文本 → raw ENTER（换行）。
- 长按回车 = 插入换行（`commitText("\n")` 或换行专用路径，不再绑 `CommitComment`）。

## 3. 中英切换 + 语音合并为一个键

用户已选：`中`/`EN` 主标签 + 右上角小「麦」角标；点按切中英，长按语音、松手结束；回车宽度 10→20，合并键宽 10，底栏其余键位不动。
- 布局：`my_pinyin` 与 `my_english` 第 4 行统一为 `符10 12310 ，10 空格30 。/.10 [中英语音]10 回车20`（合计 100）。移除拼音键盘单独的 `Voice` 键。符号面板底栏不动。
- 手势状态机：按下不立即开麦；到达 `longPressTimeout` 仍未抬手/未滑走才启动语音（震动反馈），期间抑制 click/swipe；松手或 cancel 若已启动语音则**强制停止收音（不进入免提模式）**，未启动则走正常点按 `Mode_switch`。
- 复用 `onActionPressStart`/`onActionRelease` 配对通道，新增长按触发与结束回调，`VoiceInputController.stop` 增加禁止免提的参数；服务销毁/键盘收起仍走 `cancel`/`release` 兜底释放麦克风。

## 4. 空格长按 = 纯 iPhone 触控板

用户已选：去掉放大镜气泡；键帽平滑淡出露出干净键盘底面；手指 1:1 细腻滑移，支持左右和上下；轻震动反馈；松手干净退出且不落空格。

现状根因：
- `TrackpadUi` 用 `backColor` 画死一块纯色矩形盖住整个键盘（连 GIF 背景也盖掉），`CursorLoupeUi` 又弹一个粗蓝框 26sp 大气泡。
- 滑动仍受 `swipeTravel`（20dp）与 `slideStepSize`（24dp）双重阈值约束，起步要拖 20dp、之后每 24dp 才跳一格；且每次通过 Rime `onAction(Left/Right)` 绕一圈才移光标，延迟大；`slideArmed` 后 `detectSwipe` 仍在跑；长按没拖动就松手会走 `CLICK` 多打一个空格。

方案：
- 视觉：不再 `loupe.show()`；`TrackpadUi` 改为透明/极轻触摸板提示（或不加矩形遮盖，只给键帽 alpha 1→0 的 140ms 淡出来露出键盘原有背景），中央给一个极淡的光标/触控板小提示（或不加文字保持 iOS 干净面）；松手 100ms 恢复所有键帽 alpha=1。取消长按进触控板时的按键弹窗预览与按下残留高亮。
- 手感：进入触控板立即置 `trackpadActive`（独立于 `swipeTriggered`），ACTION_MOVE 在 `trackpadActive` 时只做光标滑移，不再跑 `detectSwipe`。用独立的连续位移累加器（步长 ~10dp，支持 X/Y 两轴，限制单次最大步数，反向移动立即响应无回差），直接通过 `InputConnection` 发方向键（左/右/上/下）移动光标，不绕 Rime。每次有效移动给一次轻震动（受震动偏好控制）。`ACTION_UP`/`ACTION_CANCEL` 只要进过触控板就只收尾，绝不派发 click/space。

## 5. 追加第 5 项（用户 2026-12-24 插话）：长文本快捷复制（剪贴板建议条）缺失

用户原话：「对于过长的文本快捷复制那里没有，修」。真机 debug 对照实测（OCR + 进程内 `--pid` Timber 日志 + SQLite 落盘核对）：
- 纯字符串长度本身不阻塞建议条：30 万字纯文本在键盘已弹出时仍能弹建议条并入库。用户说「过长文本没有」的核心场景是**先复制长文本、隔一段时间再切到目标位置打开键盘粘贴**。
- 根因链（真机复现铁证：超时后重开键盘 `limit reached` 且 OCR 读不到建议条）：
  1. `ClipboardHelper.init` 第 126 行无条件 `addPrimaryClipChangedListener(this)`，紧接着第 127 行 `enabledListener.onChange` 在开关为开时又注册一次 → **同一监听器注册两遍**，一次复制触发两次 `ingest`/`updateLastEntity`（日志实测几毫秒内连打 `1/2`、`2/2`）。
  2. 这两次回调把 `ClipboardSuggestionLimiter` 的「最多 2 次」额度在**键盘还没弹出、用户根本看不到建议条时**就扣光，同时从复制时刻启动默认 20s 显示超时。
  3. 用户花超过 20s 切换到目标输入框再弹键盘 → `isClipboardFresh` 已超时清零，`syncOnKeyboardShown` 补读又被 `limit reached` 拦截 → 建议条永不出现。长文本场景用户找粘贴点耗时更长，因此感知最明显。

修复：
- 去掉 `init` 里的重复注册，监听器只由 `enabledListener` 按开关统一注册/反注册。
- `ClipboardSuggestionLimiter` 改**会话计数**：`beginSession()` 每次弹键盘（`syncOnKeyboardShown`）递增会话号；同一会话重复 `allow` 幂等不重复加 `shownCount`，跨会话才计数，换内容重置。
- `ClipboardHelper` 增加 `keyboardVisible`（`syncOnKeyboardShown` 置 true、`onKeyboardHidden` 在 `onFinishInputView` 置 false）：键盘隐藏期间只入库并更新 `lastEntity`，不消耗额度、不触发建议条 UI 与超时。
- `InputBarDelegate.onStartInput` 先清 `isClipboardFresh`，防止新会话因限次未回调而残留上一次未过期建议；若本次放行会由随后的 `syncOnKeyboardShown` 重新置 true。

注：另测得单行 `EditText` 默认受 AOSP `TextView.MAX_LENGTH_FOR_SINGLE_LINE_EDIT_TEXT = 5000` 限制（单次 `commitText` 也截到 5000），这是系统对单行输入框的固有规则；多行输入框实测 5 万字经建议条可完整粘贴。

## 验收

- 新增 JVM 单测（Kotest StringSpec）：成对提交定位、回车动作/标签一致性、长按语音状态机（短按只切中英、长按松手即停不进入免提）、触控板位移换算与松手不补空格。
- 全量 `testDebugUnitTest` 绿、`spotlessCheck` 不新增违规（本分支基线 spotlessCheck 已过）。
- MuMu `x86_64` debug 实测：括号内打字落在中间；普通测试框/串流 `StreamFake` 回车行为与键面一致；合并键点按切换 `中/EN`、长按触发语音权限/状态；空格长按后截图验证键帽淡出与干净触控板面、拖动后光标位置准确、松手无多余空格。
