# 输入法四项体验修复 Implementation Plan

**Goal:** 在 `develop @ 7d8d9de`（与真机 12-20 包一致）修复括号光标落点、普通 App 回车发送/换行与串流兼容、中英+语音合并键、纯 iPhone 空格触控板。

**Architecture:** 把跨进程 InputConnection 的纯判定抽成无 Android 依赖的内部对象（`PairedTextCommit`、`EditorEnterAction`、`HoldVoiceGesture`、`TrackpadStepper`），用 Kotest StringSpec 做红→绿单测；Android 层（Service / View / GestureFrame）只负责调用与生命周期收尾。执行方式：本会话 Lead-Core 直接执行（同组文件高耦合），最终做 fresh review + 真机验收。

**Spec:** `docs/superpowers/specs/2026-12-24-input-four-fixes-design.md`（用户已逐项拍板）

## Global Constraints

- 真机目标 `EAT0220316001355`（华为 ANA-TN00，arm64-v8a，1080×2340 @480）；MuMu 非验收不开，开了验完立刻关机。
- 地平线 5 与用户其它进程一律不动；禁止 push 远端（除非用户明确要求）。
- 单测用 Kotest `StringSpec`；测试文件须在 `app/src/test` 且被 `testDebugUnitTest` 收集。
- 底栏行宽权重精确等于 100；`tools/check_layout.py` 与 `tools/check_key_refs.py` 通过。
- 不破坏用户组词态、中文括号补全、滑动删除光标（`isSlideDelete`）等非本次目标行为。

## Review Focus

1. 串流 App 按下发送但 `performEditorAction` 返回 true 不执行：延迟校验须能回退真实 Enter，且空草稿不误补 Enter。
2. 正常 App 异步发送（60–100ms 后清空文本）：250ms 延迟校验不得误判补发 Enter；期间用户继续打字或焦点切换必须取消待回退任务。
3. 长按语音松手/cancel/键盘收起必须停止收音释放麦克风，绝不能因为按住时长 <400ms 误入免提；短按只切中英不开麦。
4. 空格长按进入触控板后未移动就松手不得上屏空格；触控板中不得触发滑动预览/翻页/双空格句号；恢复键帽 alpha 在 cancel/切键盘/ detach 后都必须为 1。
5. 旧手机 `return_key_as_enter=true` 持久化偏好升级后须一次性清为 false，此后若用户再手动开启才生效且键面同步显示换行。

---

### Task 1: 括号一次提交 + 显式 setSelection

**Files:**
- Create: `app/src/main/java/com/osfans/trime/ime/core/PairedTextCommit.kt`
- Modify: `TrimeInputMethodService.kt`（`commitPairedText`）
- Test: `PairedTextCommitTest.kt`

**Interfaces:**
- `PairedTextCommit.commit(open, close, beginBatch, endBatch, commitText, setSelection, currentAbsCursor): Boolean`
- `currentAbsCursor` 返回 `ExtractedText.startOffset + selectionStart`（官方真实绝对坐标）。

- [x] Step 1: 写失败测试并跑出 RED（提交顺序 begin→commit(open+close,1)→end→select(base+openLen)，无中间两次 commit）
- [x] Step 2: 实现 `PairedTextCommit` 并接入 `commitPairedText`，跑出 GREEN

### Task 2: 统一回车策略 + 延迟发送校验 + 长按换行 + 旧偏好迁移

**Files:**
- Modify: `EditorEnterAction.kt`、`EnterKeyDisplayDelegate.kt`、`TrimeInputMethodService.kt`、`trime.yaml`
- Test: `EditorEnterActionTest.kt`、`EnterKeyDisplayDelegateTest.kt`（保持现有断言兼容）、`BottomRowMergeTest.kt`

**Interfaces:**
- `EditorEnterAction.Spec(editorAction: Int?, isSendAttempt: Boolean, label: Label, appLabel: String?)`
- `EditorEnterAction.resolve(inputType, imeOptions, actionId, actionLabel, returnAsEnter = false): Spec`
- `EditorEnterAction.shouldFallbackToEnter(handled, before, after): Boolean`
- `EditorEnterAction.shouldClearLegacyReturnAsEnter(alreadyMigrated, stored): Boolean`
- 预设 `ReturnNewline: { label: '↵', commit: "\n" }`，主键盘 Return `long_click: ReturnNewline`。

- [x] Step 1–2: 测试 RED → 实现 `EditorEnterAction`、显示/行为共用、250ms 延迟校验（`returnActionSeq` 防重，`commitText`/焦点变化取消）、一次性清旧偏好 → GREEN

### Task 3: 中英 + 语音合并键（点按切中英、长按说话松手即停）

**Files:**
- Create: `HoldVoiceGesture.kt`
- Modify: `GestureFrame.kt`、`KeyView.kt`、`KeyboardActionListener.kt`、`CommonKeyboardActionListener.kt`、`VoiceInputRules.kt`、`VoiceInputController.kt`、`TrimeInputMethodService.kt`、`trime.yaml`
- Test: `HoldVoiceGestureTest.kt`、`VoiceInputRulesTest.kt`、`BottomRowMergeTest.kt`

**Interfaces:**
- `HoldVoiceGesture.onDown()/onLongPressTimeout()/onSwipe()/onUp()/onCancel(): HoldVoiceAction`（`NONE/CLICK/START_VOICE/STOP_VOICE`）
- `VoiceInputRules.keepListeningOnRelease(pressedMs, allowHandsFree = true)`
- 预设 `ModeVoice: { toggle: ascii_mode, states: [中, EN], send: FUNCTION, command: mode_voice }`，行内 `{ click: ModeVoice, label_symbol: '麦', width: 10 }`，Return 宽 20。

- [x] Step 1–2: 测试 RED → 实现状态机与长按链路（`stopVoiceInput(allowHandsFree=false)`）→ GREEN

### Task 4: 纯 iPhone 空格触控板

**Files:**
- Create: `TrackpadStepper.kt`
- Modify: `GestureFrame.kt`、`KeyView.kt`、`KeyboardView.kt`、`KeyboardPage.kt`、`InputView.kt`、`trime.yaml`
- Delete（三查登记 `DELETED.md`）: `TrackpadUi.kt`、`CursorLoupeUi.kt`、`CursorLoupeFitSuffixTest.kt`
- Test: `TrackpadStepperTest.kt`、`ThemeGoldenTest.kt`

**Interfaces:**
- `TrackpadStepper(stepPx, maxStepsPerEvent)`：`reset(x,y)`、`move(x,y): TrackpadSteps(dx,dy)`，步长 10dp。
- `KeyboardView.setTrackpadMode(active: Boolean)`：所有子键 alpha 动画 1↔0（140ms 淡入触控板，100ms 恢复）；`onDetach` 强制恢复 alpha=1。
- 触控板方向移动直接 `currentInputConnection.sendDownUpKeyEvents(KEYCODE_DPAD_*)`，左右 + 上下，每事件一次轻震动（尊重 `vibrateOnKeyPress`）。

- [x] Step 1–2: 测试 RED → 实现并清理 loupe/trackpad 覆盖层 → GREEN → 全量单测、spotless、真机验收


### Task 5（追加）: 超长文本剪贴板快捷复制

- [x] 真机 RED 复现：键盘隐藏复制被重复监听器扣光 2/2 额度 → 超时后重开键盘 limit reached 且 OCR 无建议条。
- [x] TDD 重写 ClipboardSuggestionLimiter 会话测试（先 RED 后 GREEN），改会话计次、隐藏只入库不扣额度、去重监听、onStartInput 清旧态。
- [x] 全量单测 576 / 0 失败 / 0 跳过、spotlessCheck 通过；真机 debug 与签名 release 均实测弹条 + 4200~50000 字完整粘贴。
