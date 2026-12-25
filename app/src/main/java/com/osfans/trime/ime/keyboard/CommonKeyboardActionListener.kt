/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import android.app.Dialog
import android.content.Intent
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.R
import com.osfans.trime.core.KeyModifiers
import com.osfans.trime.core.RimeApi
import com.osfans.trime.core.RimeKeyEvent
import com.osfans.trime.daemon.RimeConnection
import com.osfans.trime.daemon.launchOnReady
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.theme.ColorManager
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeManager
import com.osfans.trime.data.theme.model.LiquidKeyboard
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.dialog.EnabledSchemaPickerDialog
import com.osfans.trime.ime.feedback.InputFeedbackManager
import com.osfans.trime.ime.keyboard.KeyboardPage
import com.osfans.trime.ime.page.InputNavigator
import com.osfans.trime.ime.page.InputRoute
import com.osfans.trime.ime.symbol.LiquidPage
import com.osfans.trime.ui.main.settings.ColorPickerDialog
import com.osfans.trime.ui.main.settings.SoundEffectPickerDialog
import com.osfans.trime.ui.main.settings.ThemePickerDialog
import com.osfans.trime.util.AppUtils
import com.osfans.trime.util.InputMethodUtils
import com.osfans.trime.util.buildIntentFromAction
import com.osfans.trime.util.buildIntentFromArgument
import com.osfans.trime.util.customFormatDateTime
import com.osfans.trime.util.isAsciiPrintable
import com.osfans.trime.util.toast
import com.osfans.trime.util.virtualKeyCharacterMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import splitties.systemservices.clipboardManager
import splitties.systemservices.inputMethodManager
import timber.log.Timber

/** 删除键上滑「清空」：清完预编辑串后，等 Rime 把结果推给输入框再全选删除（毫秒）。 */
private const val CLEAR_SETTLE_MS = 80L

/**
 * 删除键上滑「清空」时，单次向 `deleteSurroundingText` 请求删除的字符数。
 *
 * 多数 InputConnection 实现（TextView、WebView 内核、微信等）对单次删除有内部上限，
 * 一次传 10000 只会删掉一小段，长文本就表现为「上滑清空只删了一点点」。
 * 因此改成按块循环，直到 getExtractedText 报告光标前已经没有内容。
 */
private const val CLEAR_CHUNK = 2_000

/** 分块删除的最大轮数，防止输入框不响应 getExtractedText 时死循环（2000 × 40 = 8 万字）。 */
private const val CLEAR_MAX_ROUNDS = 40

/** 语音键在主题里的 FUNCTION 命令名，对应 trime.yaml 的 Voice 预设。 */
private const val VOICE_COMMAND = "voice"

/** 中英+语音合并键的 FUNCTION 命令名（点按切 ascii_mode，长按收音由手势回调处理）。 */
internal const val MODE_VOICE_COMMAND = "mode_voice"

class CommonKeyboardActionListener(override val di: DI) : DIAware {

    private val context: ContextThemeWrapper by instance()
    private val service: TrimeInputMethodService by instance()
    private val theme: Theme by instance()
    private val rime: RimeConnection by instance()
    private val navigator: InputNavigator by instance()
    private val keyboardPage: KeyboardPage by instance()
    private val liquidPage: LiquidPage by instance()

    private val prefs = AppPrefs.defaultInstance()

    private fun showDialog(dialog: suspend (RimeApi) -> Dialog) {
        rime.launchOnReady { api ->
            service.lifecycleScope.launch {
                service.showDialog(dialog(api))
            }
        }
    }

    private fun showThemePicker() {
        showDialog { api ->
            ThemePickerDialog.build(service.lifecycleScope, context) {
                api.commitComposition()
            }
        }
    }

    private fun showColorPicker() {
        showDialog { api ->
            ColorPickerDialog.build(service.lifecycleScope, context) {
                api.commitComposition()
            }
        }
    }

    private fun showSoundEffectPicker() {
        showDialog {
            SoundEffectPickerDialog.build(service.lifecycleScope, context)
        }
    }

    private fun showEnabledSchemaPicker() {
        showDialog { api ->
            EnabledSchemaPickerDialog.build(api, service.lifecycleScope, context) {
                setNegativeButton(R.string.enable_schemata) { _, _ ->
                    AppUtils.launchMainToSchemaList(context)
                }
            }
        }
    }

    private fun expandActiveText(input: String): String = if (input.matches(PLACEHOLDER_PATTERN)) {
        input.format(
            service.getActiveText(1),
            service.getActiveText(2),
            service.getActiveText(3),
            service.getActiveText(4),
        )
    } else {
        input
    }

    val listener by lazy {
        object : KeyboardActionListener {
            override fun onPress(keyEventCode: Int) {
                InputFeedbackManager.run {
                    keyPressSound(keyEventCode)
                    keyPressSpeak(keyEventCode)
                }
            }

            override fun onAction(action: KeyAction, keyboard: Keyboard?) = handleAction(action, allowAutoPair = true, sourceKeyboard = keyboard ?: KeyboardPage.currentKeyboard)

            override fun onKeyboardPaging(direction: Int): Boolean = keyboardPage.swipeSymbolsPage(direction)

            /**
             * 语音键按下即开始收音（按住说话）。返回 true 让松手只走 [onActionRelease]，
             * 不会再把 click 动作派发一遍。
             */
            override fun onActionPressStart(action: KeyAction): Boolean = when (action.command) {
                VOICE_COMMAND -> {
                    service.startVoiceInput()
                    true
                }

                else -> false
            }

            override fun onActionRelease(action: KeyAction) {
                if (action.command == VOICE_COMMAND) service.stopVoiceInput()
            }

            override fun onVoiceHoldStart() {
                service.startVoiceInput()
            }

            override fun onVoiceHoldEnd() {
                service.stopVoiceInput(allowHandsFree = false)
            }

            override fun onTrackpadGestureStarted() {
                lastSpaceTapAt = 0L
            }

            /**
             * @param allowAutoPair `{xxx}` 文本序列展开出来的按键要传 false：那是主题里
             *   写死的「模拟这个键」（如 `{braceleft}`），不能被成对补全改写成别的字符序列。
             */
            private fun handleAction(
                action: KeyAction,
                allowAutoPair: Boolean,
                sourceKeyboard: Keyboard = KeyboardPage.currentKeyboard,
            ) {
                val text = action.getText(sourceKeyboard)
                val shouldHandle = when {
                    action.commit.isNotEmpty() -> {
                        // 走 commitQuickSymbol 而不是 commitText：后者不结清 Rime 组词，
                        // 组词态下直接插入文本会把预编辑区留在原地、拼音丢失。
                        service.commitQuickSymbol(action.commit)
                        keyboardPage.returnFromSymbolsAfterCommit(action.commit)
                        false
                    }

                    text.isNotEmpty() -> {
                        // 成对符号：光标后无内容时自动补右半（“ → “”，（ → （）），
                        // 其余情况按普通文本上屏
                        if (!commitAutoPair(text)) onText(text)
                        false
                    }

                    else -> true
                }

                if (shouldHandle) {
                    // `[` `{` 在 KeyAction 初始化时就被解析成了 keycode（KEYCODE_LEFT_BRACKET /
                    // 符号码 10011），text 为空，走不到上面 text.isNotEmpty() 那条成对分支；
                    // 这里按码还原字符再判一次。不是成对左半、或光标后已有内容时直接落下去，
                    // 照常走下面的按键分发。
                    if (allowAutoPair) {
                        val open = autoPairTextForCode(action.code)
                        if (open != null && commitAutoPair(open)) return
                    }

                    // 符号面板里能打出字符的按键（`,` `.` `;` `-` 等）会被解析成标准
                    // Android 键码、`text` 留空，既不走上面的 `commit` 分支也不走 `onText`。
                    // 这类键交给 Rime 时，ascii_mode 下 Rime 只回 kNoop、由 Trime 把原始按键
                    // 转发给目标应用，目标应用不一定接收（MuMu 桌面搜索框就整个吞掉），
                    // 表现为点了半角符号既不上屏也不返回。符号面板本来就是照字面打字符，
                    // 这里直接上屏并返回，与全角符号的 onText 路径一致。
                    val printable = printableCharOf(action)
                    if (printable != null && keyboardPage.isOnSymbolsPage) {
                        service.commitQuickSymbol(printable)
                        return
                    }

                    when (action.code) {
                        KeyEvent.KEYCODE_SWITCH_CHARSET -> handleSwitchCharset(action)

                        KeyEvent.KEYCODE_EISU -> keyboardPage.switchKeyboard(action.select)

                        KeyEvent.KEYCODE_LANGUAGE_SWITCH -> handleLanguageSwitch(action)

                        KeyEvent.KEYCODE_FUNCTION -> handleFunctionCommand(action)

                        KeyEvent.KEYCODE_SETTINGS -> handleSettings(action)

                        KeyEvent.KEYCODE_PROG_RED -> showColorPicker()

                        KeyEvent.KEYCODE_MENU -> showEnabledSchemaPicker()

                        KeyEvent.KEYCODE_VOICE_ASSIST -> switchToVoiceInputMethod()

                        // 退格（单击）：逐字删除。
                        // ⚠ 这里**故意**不做「有预编辑就整体清空」：
                        //   service.hasComposition() 读的是 composingText，而它的赋值有两条路 ——
                        //   ① 嵌入式预编辑模式（inline_preedit_mode 非 DISABLE）会持续写它；
                        //   ② 分词窗口 SegmentsWindow 不看清开关直接写它、且 detach 时不复位。
                        //   于是那个判定在默认配置下恒假（退化成逐字删），一旦用户开了嵌入式预编辑
                        //   或开过分词窗口就恒真（单击变成整体清空）—— 同一手势两种语义。
                        //   按用户确认：单击恒为逐字删；整体清空由删除键**上滑**
                        //   （trime.yaml 里删除键 swipe_up: ClearAll → command clear_all）承担，
                        //   见下面的 clearInputAndComposition()。
                        KeyEvent.KEYCODE_DEL -> handleDefaultKeyAction(action, sourceKeyboard)

                        else -> handleDefaultKeyAction(action, sourceKeyboard)
                    }
                }
            }

            /**
             * 删除键上滑「清空」：清掉待选拼音 + 清空输入框正文。
             *
             * 两步都不能省（真机实测）：
             * - 只发 `{Control+a}{BackSpace}`（旧的 Clear 预设）**清不掉预编辑串** ——
             *   上滑后拼音仍挂在输入栏上，只是正文被删了。
             * - 只 clearComposition() 又清不掉已上屏的正文。
             *
             * ⚠ 两个踩过的坑：
             * 1. 一开始把 `onText("{Control+a}{BackSpace}")` 放在 `handleFunctionCommand`
             *    里调用 —— **完全不生效**（正文一个字都没删）。同样的字符串走主题的
             *    `text:` 分支是好的，说明问题出在调用点，不在字符串本身。
             *    结论：别在这条路径上依赖组合键回放。
             * 2. 所以改成直接操作 `InputConnection`：光标移到末尾 + 删掉光标前的全部内容。
             *    这个语义不依赖输入框对 Ctrl+A 的支持，各输入框行为一致。
             */
            private fun clearInputAndComposition() {
                // 绑定发起时的输入目标。launchOnReady 排队 + 下面的 delay 期间，
                // 焦点可能已经换到另一个编辑框；那时再读 currentInputConnection
                // 拿到的是**新编辑框**，照删就会把别人的内容删掉。
                val requestedSession = service.inputSessionId
                val requestedConnection = service.currentInputConnection
                rime.launchOnReady { api ->
                    service.lifecycleScope.launch {
                        // 排队期间目标就变了 → 连预编辑串都不要动
                        if (!isSameInputTarget(
                                requestedSession,
                                service.inputSessionId,
                                requestedConnection,
                                service.currentInputConnection,
                            )
                        ) {
                            Timber.d("clear_all: 输入目标已切换，放弃清空")
                            return@launch
                        }
                        // 1) 清 Rime 的预编辑串
                        api.clearComposition()
                        // 2) 等清空结果落到输入框，再清正文 —— 否则拼音会混在待删内容里
                        delay(CLEAR_SETTLE_MS)
                        clearInputBox(requestedSession, requestedConnection)
                    }
                }
            }

            /** 把输入框里的内容整体删掉（光标移到末尾 → 删除光标前全部）。 */
            private fun clearInputBox(
                requestedSession: Long,
                requestedConnection: InputConnection?,
            ) {
                val ic = service.currentInputConnection
                // 挂起返回后再复核一次：delay 窗口内切走编辑框同样要放弃
                if (!isSameInputTarget(
                        requestedSession,
                        service.inputSessionId,
                        requestedConnection,
                        ic,
                    )
                ) {
                    Timber.d("clear_all: 输入目标已切换，放弃删除正文")
                    return
                }
                if (ic == null) return
                ic.beginBatchEdit()
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MOVE_END))
                // 分块循环删：单次 deleteSurroundingText 在大文本上会被 InputConnection
                // 截断，一次传大数只删掉一小段（长文本表现为「清不干净」）。
                var round = 0
                while (round++ < CLEAR_MAX_ROUNDS) {
                    val beforeCursor =
                        runCatching {
                            ic.getExtractedText(ExtractedTextRequest(), 0)
                                ?.let { (it.selectionStart - it.startOffset).coerceAtLeast(0) }
                        }.getOrNull() ?: CLEAR_CHUNK // 不实现 getExtractedText 的输入框按满块继续删
                    if (beforeCursor == 0) break
                    ic.deleteSurroundingText(minOf(beforeCursor, CLEAR_CHUNK), 0)
                }
                ic.endBatchEdit()
            }

            private fun handleSwitchCharset(action: KeyAction) {
                val option = action.toggle.ifEmpty { return }
                switchToggleOption(option)
            }

            private fun switchToggleOption(option: String) {
                rime.launchOnReady { api ->
                    service.lifecycleScope.launch {
                        val isEnabled = api.getRuntimeOption(option)
                        val isComposing = api.statusCached.isComposing
                        api.setRuntimeOption(option, !isEnabled)
                        if (option == "ascii_mode" && isComposing) {
                            api.getRawInput().takeIf { it.isNotEmpty() }?.let {
                                service.commitText(it)
                                api.clearComposition()
                            }
                        }
                    }
                }
            }

            private fun handleLanguageSwitch(action: KeyAction) {
                when {
                    action.select == ".next" -> service.switchToNextIme()
                    action.select.isNotEmpty() -> service.switchToPrevIme()
                    else -> inputMethodManager.showInputMethodPicker()
                }
            }

            private fun handleFunctionCommand(action: KeyAction) {
                val arg = expandActiveText(action.option)

                when (action.command) {
                    "liquid_keyboard" -> handleLiquidKeyboard(arg)

                    "menu_keyboard" -> navigator.open(InputRoute.Switches)

                    "clipboard_window" -> handleClipboardWindow(arg)

                    "set_color_scheme" -> handleColorScheme(arg)

                    "set_theme" -> handleTheme(arg)

                    "broadcast" -> service.sendBroadcast(Intent(arg))

                    "clipboard" -> handleClipboard()

                    "commit" -> service.commitText(arg)

                    "date" -> service.commitText(customFormatDateTime(arg))

                    "run" -> handleRunCommand(arg)

                    "apply" -> handleApplyCommand(arg)

                    "share_text" -> service.shareText()

                    "select_candidate" -> handleSelectCandidate(arg)

                    "switch_hide_key_symbol" -> switchHideKeySymbol()

                    "switch_hide_key_hint" -> switchHideKeyHint()

                    // 符号面板右列的上/下箭头：整键盘翻页，跨分组循环。
                    // option 是方向，-1 = 上一页，1 = 下一页。
                    "symbols_page" -> keyboardPage.swipeSymbolsPage(arg.toIntOrNull() ?: 1)

                    // 删除键**上滑**：清空（先清待选拼音，再删输入框正文）。
                    // 与单击区分：单击走 KEYCODE_DEL 分支逐字删。
                    "clear_all" -> clearInputAndComposition()

                    // 语音键正常路径由 KeyView 的按下/松手钩子处理（按住说话）；
                    // 这里兜住没有按压事件的转发路径（浮动窗口、符号面板等），
                    // 当成按下与松开的切换。也避免落到下面的 Intent 兜底（"voice" 不是合法 action）。
                    VOICE_COMMAND -> service.toggleVoiceInput()

                    // 中英+语音合并键点按：与 SWITCH_CHARSET 同一份 ascii_mode 切换逻辑。
                    MODE_VOICE_COMMAND -> switchToggleOption("ascii_mode")

                    else -> handleIntentAction(action.command, arg)
                }
            }

            private fun handleLiquidKeyboard(arg: String) {
                // for compatibility
                if (arg == "剪贴" || arg == "clipboard") {
                    navigator.open(InputRoute.Clipboard())
                    return
                }
                val liquidTagList = theme.liquidKeyboard.getTagList()
                val index = liquidTagList.indexOfFirst { tag ->
                    tag.label == arg || runCatching {
                        LiquidKeyboard.DataType.valueOf(arg.uppercase())
                    }.getOrNull() == tag.type
                }

                if (index >= 0) {
                    navigator.open(InputRoute.Liquid)
                    liquidPage.setDataByIndex(index)
                } else {
                    navigator.resetTo(InputRoute.Keyboard)
                }
            }

            private fun handleClipboardWindow(arg: String) {
                val tabIndex = arg.toIntOrNull()?.coerceIn(0, 1) ?: 0
                val route = InputRoute.Clipboard(tabIndex)
                // Asking for another tab of the page already on screen should
                // switch the tab, not stack a second clipboard page.
                if (navigator.currentRoute is InputRoute.Clipboard) {
                    navigator.replace(route)
                } else {
                    navigator.open(route)
                }
            }

            private fun handleColorScheme(arg: String) {
                if (arg in ThemeManager.activeTheme.presetColorSchemes) {
                    ColorManager.setColorScheme(arg)
                }
            }

            private fun handleTheme(arg: String) {
                if (arg.isEmpty()) {
                    // 参数为空时，刷新当前主题
                    val themeId = ThemeManager.prefs.selectedTheme.getValue()
                    service.lifecycleScope.launch { ThemeManager.selectTheme(themeId) }
                } else {
                    // 通过主题名称查找对应的配置ID并切换主题
                    ThemeManager.getAllThemes()
                        .find { it.name.equals(arg, ignoreCase = true) }?.let { item ->
                            service.lifecycleScope.launch { ThemeManager.selectTheme(item.configId) }
                        }
                }
            }

            private fun handleClipboard() {
                clipboardManager.primaryClip
                    ?.getItemAt(0)
                    ?.coerceToText(service)
                    ?.let { service.commitText(it.toString()) }
            }

            private fun handleRunCommand(arg: String) {
                buildIntentFromArgument(arg)?.let { intent ->
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY
                    service.startActivity(intent)
                }
            }

            private fun handleApplyCommand(arg: String) {
                when (arg) {
                    "DEPLOY" -> {
                        Timber.i("try to start maintenance via command ...")
                        rime.launchOnReady { api -> api.deploy() }
                    }

                    "SYNC_USER_DATA" -> {
                        Timber.i("try to sync rime user data via command ...")
                        rime.launchOnReady { api -> api.syncUserData() }
                    }

                    "UPDATE_CONFIG" -> {
                        Timber.i("try to update rime config via command ...")
                        rime.launchOnReady { api ->
                            api.updateConfig()
                            service.lifecycleScope.launch {
                                Toast.makeText(service, R.string.done, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    else -> Timber.w("Unknown apply method: $arg")
                }
            }

            private fun handleIntentAction(command: String, arg: String) {
                buildIntentFromAction(command, arg)?.let { intent ->
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY
                    service.startActivity(intent)
                }
            }

            private fun handleSelectCandidate(arg: String) {
                val index = arg.toIntOrNull() ?: return
                // 英文联想候选：把补全的后缀上屏，不走 librime 选词。
                if (service.completeEnglishSuggestion(index)) return
                rime.launchOnReady { api ->
                    service.lifecycleScope.launch {
                        api.selectCandidate(index, false)
                    }
                }
            }

            private fun switchHideKeySymbol() {
                val preference = prefs.keyboard.hideKeySymbol
                preference.setValue(!preference.getValue())
            }

            private fun switchHideKeyHint() {
                val preference = prefs.keyboard.hideKeyHint
                preference.setValue(!preference.getValue())
            }

            private fun handleSettings(action: KeyAction) {
                when (action.option) {
                    "theme" -> showThemePicker()
                    "color" -> showColorPicker()
                    "schema" -> AppUtils.launchMainToSchemaList(context)
                    "sound" -> showSoundEffectPicker()
                    else -> AppUtils.launchMainActivity(service)
                }
            }

            private fun switchToVoiceInputMethod() {
                val pkgName = prefs.general.preferredVoiceInput.getValue()
                val voiceInputSubType = if (pkgName.isNotEmpty()) {
                    InputMethodUtils.voiceInputMethods().find {
                        it.first.packageName == pkgName
                    }?.let {
                        it.first.id to it.second
                    } ?: InputMethodUtils.firstVoiceInput()
                } else {
                    InputMethodUtils.firstVoiceInput()
                }
                if (voiceInputSubType != null) {
                    val (id, subType) = voiceInputSubType
                    InputMethodUtils.switchInputMethod(service, id, subType)
                } else {
                    service.toast(R.string.no_voice_input_installed)
                }
            }

            private fun handleDefaultKeyAction(
                action: KeyAction,
                keyboard: Keyboard,
            ) {
                val shouldHookShiftKey = when {
                    prefs.keyboard.hookShiftSpace.getValue() && action.code == KeyEvent.KEYCODE_SPACE -> true
                    prefs.keyboard.hookShiftNum.getValue() && action.code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> true
                    prefs.keyboard.hookShiftSymbol.getValue() && action.code in KeyEvent.KEYCODE_GRAVE..KeyEvent.KEYCODE_SLASH -> true
                    prefs.keyboard.hookShiftSymbol.getValue() && action.code in setOf(KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD) -> true
                    else -> false
                }

                // 双击空格补句号：非组词态下连按两次空格，第二次直接上屏“。”
                // （组词态的空格是选候选，同样会计时，方便上屏后紧接着出句号）
                if (action.code == KeyEvent.KEYCODE_SPACE && action.modifier == 0) {
                    val now = SystemClock.uptimeMillis()
                    val composing = rime.run { statusCached }.isComposing
                    if (!composing && isDoubleSpaceTap(now, lastSpaceTapAt)) {
                        lastSpaceTapAt = 0L
                        service.commitText("。")
                        return
                    }
                    lastSpaceTapAt = now
                }

                if (action.modifier == 0 && keyboard.isOnlyShiftOn && shouldHookShiftKey) {
                    onKey(action.code, 0)
                    return
                }

                val modifier = when {
                    action.modifier == 0 -> keyboard.modifier

                    (action.modifier and KeyEvent.META_CTRL_ON) != 0 && isNavigationKey(action.code) ->
                        action.modifier or keyboard.modifier

                    else -> action.modifier
                }

                onKey(action.code, modifier)
            }

            private fun isNavigationKey(keyCode: Int): Boolean = keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT ||
                keyCode == KeyEvent.KEYCODE_MOVE_HOME ||
                keyCode == KeyEvent.KEYCODE_MOVE_END

            override fun onKey(
                keyEventCode: Int,
                metaState: Int,
            ) {
                // An uppercase letter key (e.g. from `{x: A}`) is passed to
                // rime as the uppercase keysym with Shift, matching what a
                // physical keyboard reports via the unicode char, so that
                // rime commits the uppercase letter in ascii mode as well.
                // The generated reverse mapping would otherwise resolve e.g.
                // KEYCODE_A to the lowercase name "a" (XK_a).
                val value =
                    if (metaState and KeyEvent.META_SHIFT_ON != 0 &&
                        keyEventCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z
                    ) {
                        'A'.code + (keyEventCode - KeyEvent.KEYCODE_A) // XK_A..XK_Z
                    } else {
                        val name = KeyCode.codeToKeyName(keyEventCode) ?: "VoidSymbol"
                        RimeKeyEvent.getKeycodeByName(name)
                    }
                val m = if (keyEventCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_EQUALS) {
                    metaState or KeyEvent.META_NUM_LOCK_ON
                } else {
                    metaState
                }
                val modifiers = KeyModifiers.fromMetaState(m).modifiers
                service.postRimeJob {
                    if (service.hookKeyboard(keyEventCode, m)) {
                        Timber.d("handleKey: hook")
                        return@postRimeJob
                    }
                    if (processKey(value, modifiers)) {
                        Timber.d("handleKey: processKey")
                        return@postRimeJob
                    }
                    if (AppUtils.launchKeyCategory(service, keyEventCode)) {
                        Timber.d("handleKey: openCategory")
                        return@postRimeJob
                    }
                    // other special cases
                    if (keyEventCode == KeyEvent.KEYCODE_BACK) {
                        service.requestHideSelf(0)
                    }
                }
            }

            override fun onText(input: String) {
                if (input.isEmpty()) return
                Timber.d("onText: $input")
                val status = rime.run { statusCached }
                if (!input[0].isAsciiPrintable() && status.isComposing) {
                    service.postRimeJob { commitComposition() }
                }

                val escaped = input.replace("{}", "{braceleft}{braceright}")
                var i = 0
                while (i < escaped.length) {
                    val value = when (val match = TEXT_INPUT_PATTERN.matchEntire(escaped.substring(i))) {
                        match if (match != null) -> match.groupValues[1]
                        else -> escaped[i].toString()
                    }

                    service.postRimeJob {
                        if (value.run { startsWith('{') && endsWith('}') }) {
                            val token = value.removeSurrounding("{", "}")
                            // 文本序列里的 `{xxx}` 是「模拟这个键」，不是用户真的按了那个键：
                            // 不做成对补全，否则 `{braceleft}` 会被改写成 `{}` 或 `{`。
                            handleAction(theme.resolveAction(token), allowAutoPair = false)
                        } else if (!value[0].isAsciiPrintable()) {
                            service.commitText(value)
                            keyboardPage.returnFromSymbolsAfterCommit(value)
                        } else {
                            // simulateKeySequence 在 Rime 没有对应键映射时会走 CommitProto 兜底直接上屏
                            // 并返回 false（Rime.kt:222-237），上屏仍然发生了，所以返回符号页不能挂在返回值上。
                            simulateKeySequence(value)
                            keyboardPage.returnFromSymbolsAfterCommit(value)
                        }
                    }

                    i += value.length
                }
            }
        }
    }

    private var lastSpaceTapAt = 0L

    /**
     * 输入 [text] 若是成对符号的左半且光标后没有内容，则自动补上右半并把
     * 光标留在中间；组词态不处理（交给 onText 的先上屏再输入逻辑）。
     * @return true 表示已按成对处理，调用方不必再普通上屏。
     */
    private fun commitAutoPair(text: String): Boolean {
        val status = rime.run { statusCached }
        val close =
            resolveAutoPair(
                text = text,
                isComposing = status.isComposing,
                hasLocalComposition = service.hasComposition(),
            ) ?: return false
        val committed = service.commitPairedText(text, close)
        if (committed) keyboardPage.returnFromSymbolsAfterCommit(text + close)
        return committed
    }

    companion object {
        /** 双击空格判定窗口：两次按下间隔小于该值视为双击。 */
        private const val SPACE_DOUBLE_TAP_WINDOW_MS = 350L

        /** 左半符号 → 右半符号。快捷符号与符号面板里出现的成对符号都在列（含 ASCII）。 */
        private val AUTO_PAIR_CLOSERS: Map<String, String> =
            mapOf(
                "（" to "）",
                "“" to "”",
                "‘" to "’",
                "《" to "》",
                "【" to "】",
                "「" to "」",
                "『" to "』",
                "(" to ")",
                "[" to "]",
                "{" to "}",
            )

        /**
         * 查不到键码的字符（如 `(`）才会被 [KeyAction] 填进 text，走上面的字符表就够了；
         * 而 `[` `{` 会被 [KeyCode] 解析成键码（KEYCODE_LEFT_BRACKET / 符号码 10011），
         * text 为空，根本走不到那张表。这里按「字符 → 它会被解析成的键码」再补一张。
         */
        private val AUTO_PAIR_BY_KEYCODE: Map<Int, String> =
            mapOf(
                KeyCode.nameToKeyCode("[") to "[",
                KeyCode.nameToKeyCode("{") to "{",
            )

        internal fun autoPairCloserFor(text: String): String? = AUTO_PAIR_CLOSERS[text]

        /** @return [code] 对应的成对左半符号；该键码不是左半符号时为 null。 */
        internal fun autoPairTextForCode(code: Int): String? = AUTO_PAIR_BY_KEYCODE[code]

        /**
         * @return [action] 按下去会产生的单个 ASCII 可打印字符；不是这种情况时返回 null。
         *
         * 符号面板里的 `@` `#` `,` `[` 这类按键会被 [KeyCode.parse] 解析成标准
         * Android 键码，`text` 留空、只剩 `code`，于是绕过了 `commit` / `onText`
         * 两条会返回键盘的分支（见 [KeyboardPage.returnFromSymbolsAfterCommit]）。
         * 判定沿用 [KeyCode.getDisplayLabel] 取字符的那套映射（标准键码 + 虚拟键盘
         * 字符表），只是不打印它每次调用都会打的调试日志。
         *
         * 排除：带修饰键的按键；非标准键码（`!` `~` 等走 text 路径）；非打印键
         * —— 退格、回车、123、返回、分组页签、∧/∨ 翻组都落在这一类。
         */
        private fun printableCharOf(action: KeyAction): String? {
            if (action.modifier != 0 ||
                action.command.isNotEmpty() ||
                action.select.isNotEmpty() ||
                action.toggle.isNotEmpty()
            ) {
                return null
            }
            val code = action.code
            if (!KeyCode.isStandardKey(code) || !virtualKeyCharacterMap.isPrintingKey(code)) {
                return null
            }
            val charCode = virtualKeyCharacterMap.get(code, 0)
            if (charCode <= 0) return null
            val ch = charCode.toChar()
            if (!ch.isAsciiPrintable() || ch.isLetterOrDigit()) return null
            return ch.toString()
        }

        /**
         * 判定 [text] 要不要自动补全，返回该补的右半符号；不该补时返回 null。
         *
         * 两道守卫，顺序即优先级：
         * 1. 组词中不补。rime 的 statusCached 由 emitResponse 在**最后一步**刷新，
         *    比按键晚一拍；连打时组词刚建立它还是 isComposing = false，光看它会在
         *    拼音打一半时误补括号。本地 composingText 一并看（分词窗口会写它）。
         *    这条是「打字打到一半冒出括号」那个 bug 的根治点，不能删。
         * 2. 非左半符号不补。
         *
         * 中英文**都补**（用户 2026-10-18 拍板「中文也要」）：按字符查表天然分流 ——
         * 中文键盘上 `(` 经 rime 标点表出来是 `（`，查到 `）`；英文模式下是 `(`，
         * 查到 `)`。所以这里不需要再看 isAsciiMode。
         */
        internal fun resolveAutoPair(
            text: String,
            isComposing: Boolean,
            hasLocalComposition: Boolean,
        ): String? {
            if (isComposing || hasLocalComposition) return null
            return autoPairCloserFor(text)
        }

        internal fun isDoubleSpaceTap(
            now: Long,
            lastAt: Long,
        ): Boolean = lastAt > 0 && now - lastAt < SPACE_DOUBLE_TAP_WINDOW_MS

        /**
         * Regex for combined key events.
         * group(1) captures either:
         *   - a plain prefix (optionally preceded by {Escape}) from the left branch,
         *   - or a standalone {xxx} block from the right branch.
         * The trailing .* consumes the rest of the input without affecting group(1).
         */
        private val TEXT_INPUT_PATTERN = """^((?:\{Escape\})?[^{}]+|\{[^{}]+\}).*$""".toRegex()

        private val PLACEHOLDER_PATTERN = Regex(".*(%([1-4]\\$)?s).*")
    }
}
