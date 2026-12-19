# 串流 / 远程桌面下的输入适配

对象是 UU 远程这类「转发型」输入框。它们的共同特征：**InputConnection 的按键类接口
不可信**——`sendKeyEvent` 与 `performEditorAction` 会把调用收下并返回 `true`，实际什么
都不执行；而 `commitText` / `deleteSurroundingText` 这类文本接口是正常工作的。

这个「文本能用、按键不能」的差别是下面所有取舍的依据。

---

## 怎么判断一个 App 是这类输入框

不要看返回值，也不要看包名。唯一可靠的信号是**能不能读回状态**：

```kotlin
currentInputConnection?.getTextBeforeCursor(1, 0) == null
```

读不回来（返回 `null`）说明这个 InputConnection 没有给出校验手段，按上面的规律，
它同时也大概率不执行按键事件。代码里所有相关分支都用这一个判据。

⚠️ 注意空输入框返回的是 `""` 而不是 `null`，所以判据要用 `== null`，不要用
`isNullOrEmpty()`。

---

## 踩过的三个坑

### 1. 字母和数字上不了屏

**现象**：串流里中文能上屏，数字和英文打不进去。

**原因**：Rime 没处理的按键会走到 `handleRimeMessage` 的 `KeyMessage` 分支，那里原本
把 `KEYCODE_x` 用 `sendDownUpKeyEvent` 转发给目标 App——正好是这类 App 不执行的通道。
而中文候选走 `commitText`，所以中文没事。

**改法**：可打印 ASCII（`0x20..0x7E`）且无 Ctrl/Alt/Meta 时改走 `commitText`，
其余（方向键、Tab、回车、组合键）保持转发。判据抽在 `AsciiKeyCommit`。

**关键点**：`isVirtual` 有两条分支——`true` 是软键盘，`false` 是
`forwardKeyEvent` 进来的真实按键（物理键盘、串流注入）。**两条都要改**，
只改一条会出现「点键盘可以、串流里不行」。

### 2. 退格没反应 / 一次删两个

**没反应的原因**：`sendDownUpKeyEvent` 返回的 `delivered` 在这类 App 上恒为 `true`，
所以「投递失败就回退到文本接口」的判据永远不成立，退格静默失效。

**一次删两个的原因**：改成「先 `deleteSurroundingText` 再校验、没删掉就补发按键」之后，
一次退格删掉两个字符。`deleteSurroundingText` 跨进程是**异步**的，紧接着读光标或文本
拿到的还是旧状态，于是被误判成「没删掉」，又补发了一次按键。

**改法**：只做一件事，绝不叠加。

```kotlin
if (能读回状态) sendDownUpKeyEvent(...)        // 常规 App 走按键
else ic?.deleteSurroundingText(1, 0)           // 串流转发框走文本
```

另外，带修饰键的退格（Ctrl/Alt/Shift 组合）保持原样转发，不要套用这套取舍。

### 3. 回车发不出去

**原因**：`performEditorAction` 同样返回 `true` 却不执行，代码据此认为「App 接住了
动作」而不回退真实 Enter。

**注意**：UU 远程的转发输入框是**能读回文本**的（真机 `dumpsys input_method`：
`inputType=0x80001`＝TEXT|NO_SUGGESTIONS，`imeOptions=0x4000004`＝IME_ACTION_SEND|
IME_FLAG_NAVIGATE_PREVIOUS，`actionId=0 actionLabel=null`，一个 1×1 的隐藏 EditText）。
所以「读不回状态」那条判据抓不到它——关掉开关后串流照样发不出去。

**改法（2026-12-19）**：对 `IME_ACTION_SEND` 做**效果校验**（`dispatchSendAction`）：
动作前后各读一次 `getTextBeforeCursor(1, 0)`，文本一字未变就说明动作被吞，改发真实
Enter。常规聊天 App 发送后会清空输入框，文本变了就不会回退。

**兜底开关**：设置里的「回车键直接发真实 Enter」（`returnKeyAsEnter`）会跳过全部
判断直接发 raw ENTER，**它是全局的**：开着会让正常聊天 App 也收到真实 Enter，
于是发送退化成换行。平时应关着，只在上述自动判据都失效时临时打开。

---

## 一个同源的坑：成对符号补全

`commitPairedText` 原来提交完括号对之后，用 `sendKeyEvent(KEYCODE_DPAD_LEFT)` 把光标
左移一格。按键被吞掉，结果**括号补上了、光标却停在右括号之后**，接着打字就跑出括号外。

**改法**：两次 `commitText`，靠 `newCursorPosition` 定位，不碰按键。

```kotlin
ic.commitText(open, 1)    // 光标停在其后
ic.commitText(close, 0)   // ncp <= 0 时相对文本起点定位 → 光标停在闭符号之前
```

凡是「用按键事件来移动光标 / 删除 / 提交」的地方，在串流里都会失效。
新写这类逻辑时优先考虑文本接口。

---

## 排查手法

- 别靠返回值判断成败，看**效果**（读回状态对比）。
- 给目标 App 造一个可控的复现环境很有用：一个 `EditText` 覆盖
  `onCreateInputConnection`，用 `InputConnectionWrapper` 把 `sendKeyEvent` /
  `performEditorAction` 改成「返回 true 但不执行」，再把 `commitText` 等调用打到
  logcat，就能直接看出 App 侧到底收到了什么。本机工具在
  `D:\ai\work\streamfake-test`。
- MuMu 每启动一个 App 会新建虚拟屏（displayId 递增），这类屏上
  `screencap -d` 会失败（Status -2）、`input` 注入也可能不生效；
  真机排查比模拟器可靠。
