package com.stepreplay.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.abs
import kotlin.math.hypot

class MacroService : AccessibilityService() {

    enum class Mode { IDLE, RECORDING, PLAYING }

    companion object {
        var instance: MacroService? = null
            private set

        private val listeners = CopyOnWriteArraySet<() -> Unit>()
        fun addListener(listener: () -> Unit) { listeners.add(listener) }
        fun removeListener(listener: () -> Unit) { listeners.remove(listener) }
        private fun notifyListeners() = listeners.forEach { it() }

        private const val FIND_TIMEOUT_MS = 8000L
        private const val POLL_MS = 300L
        private const val SCROLL_BURST_MS = 700L
        private const val SCROLL_STEP_INTERVAL_MS = 750L
        private const val START_RECORDING_GRACE_MS = 650L
        private const val LONG_PRESS_THRESHOLD_MS = 450L
        private const val MAX_HOLD_MS = 3000L
        private const val GOOGLE_APP = "com.google.android.googlequicksearchbox"
    }

    var mode = Mode.IDLE
        private set

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var bar: FloatingBar

    private val recorded = mutableListOf<Step>()
    private var recordingStartedAt = 0L
    private var lastStepTime = 0L
    private var lastScrollEventTime = 0L
    private var scrollCountUpdatedAt = 0L
    private var lastScrollPos = -1
    private var lastScrollTargetKey = ""
    private var lastClickTime = 0L
    private var lastBackTime = 0L
    private var lastWindowChangeTime = 0L
    private var imeVisible = false
    private var currentPkg = ""
    private var launcherPkgs = emptySet<String>()
    private var ignoredPkgs = emptySet<String>()
    private var warnedPassword = false
    private var exactTapMode = false
    private var ignoreClicksUntil = 0L
    private var ignoreTextUntil = 0L
    private var ignoreScrollUntil = 0L
    private var player: Player? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        bar = FloatingBar(this)
        refreshPackageSets()
        notifyListeners()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cancelEverything()
        instance = null
        notifyListeners()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cancelEverything()
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    private fun refreshPackageSets() {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        launcherPkgs = packageManager.queryIntentActivities(homeIntent, 0)
            .filter { it.priority >= 0 }
            .map { it.activityInfo.packageName }
            .toSet()
        val keyboards = getSystemService(InputMethodManager::class.java)
            ?.inputMethodList?.map { it.packageName }.orEmpty()
        ignoredPkgs = keyboards.toSet() + "com.android.systemui" + packageName
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    // ---------------------------------------------------------------- Recording

    fun startRecording() {
        if (mode != Mode.IDLE) return
        refreshPackageSets()
        recorded.clear()
        currentPkg = ""
        warnedPassword = false
        exactTapMode = false
        lastClickTime = 0L
        lastBackTime = 0L
        lastScrollEventTime = 0L
        scrollCountUpdatedAt = 0L
        lastScrollPos = -1
        lastScrollTargetKey = ""
        lastWindowChangeTime = 0L
        ignoreScrollUntil = 0L
        imeVisible = isImeOpen()
        recordingStartedAt = SystemClock.uptimeMillis()
        mode = Mode.RECORDING
        performGlobalAction(GLOBAL_ACTION_HOME)
        lastStepTime = recordingStartedAt
        bar.show(getColor(R.color.record), recordingStatus(), alignEnd = false, actions = recordActions())
        notifyListeners()
    }

    private fun recordActions(): List<Pair<String, () -> Unit>> = listOf(
        "Back" to {
            lastBackTime = SystemClock.uptimeMillis()
            performGlobalAction(GLOBAL_ACTION_BACK)
            addStep(Step(StepType.BACK))
        },
        "Enter" to { recordEnter() },
        "Wait" to { addWait() },
        (if (exactTapMode) "Tap ON" else "Tap") to { toggleExactTapMode() },
        "Clip" to { showClipActions() },
        "Stop" to { stopRecording() },
    )

    private fun showClipActions() {
        if (exactTapMode) setExactTapMode(false)
        bar.setActions(listOf(
            "Copy" to { startClipCapture(copy = true) },
            "Paste" to { startClipCapture(copy = false) },
            "Cancel" to { bar.setActions(recordActions()) },
        ))
    }

    private fun startClipCapture(copy: Boolean) {
        bar.setActions(recordActions())
        val hint = if (copy) "Tap the text you want to copy" else "Tap the text box to paste into"
        bar.showTapCatcher(hint) { x, y ->
            handler.postDelayed({ if (copy) recordCopyAt(x, y) else recordPasteAt(x, y) }, 150)
        }
    }

    private fun recordCopyAt(x: Float, y: Float) {
        if (mode != Mode.RECORDING) return
        val node = nodeAt(x.toInt(), y.toInt())
        val pkg = node?.packageName?.toString().orEmpty()
        val value = node?.let(::visibleText).orEmpty()
        if (node == null || pkg in ignoredPkgs || value.isEmpty()) {
            toast("No text was found there. Try tapping right on the words.")
            return
        }
        setClipboard(value)
        addStep(describeNode(StepType.COPY, pkg, node).copy(text = "", desc = "", input = value.take(200)))
        toast("Copied: ${value.take(40)}")
    }

    private fun recordPasteAt(x: Float, y: Float) {
        if (mode != Mode.RECORDING) return
        val field = nodeAt(x.toInt(), y.toInt())?.let(::editableNear)
        val pkg = field?.packageName?.toString().orEmpty()
        if (field == null || pkg in ignoredPkgs) {
            toast("That is not a text box. Tap the box you want to paste into.")
            return
        }
        // The paste changes the box's text; that change must not also be recorded as typing.
        ignoreTextUntil = SystemClock.uptimeMillis() + 1500
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!field.performAction(AccessibilityNodeInfo.ACTION_PASTE)) toast("This app did not accept the paste")
        addStep(describeNode(StepType.PASTE, pkg, field).copy(text = ""))
    }

    /** The words shown by a node, looking into its children when it has none of its own. */
    private fun visibleText(node: AccessibilityNodeInfo): String {
        val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
        val own = if (showingHint) "" else node.text?.toString().orEmpty().trim()
        if (own.isNotEmpty()) return own
        if (!node.isEditable) {
            val child = firstChildText(node, 0)
            if (child.isNotEmpty()) return child
        }
        return node.contentDescription?.toString().orEmpty().trim()
    }

    /** The text box at or around a node: itself, one inside it, or the box that contains it. */
    private fun editableNear(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        collect(node, limit = 200) { it.isEditable }.firstOrNull()?.let { return it }
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 4) {
            if (parent.isEditable) return parent
            parent = parent.parent
            depth++
        }
        return null
    }

    private fun setClipboard(value: String) {
        getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Replay", value))
    }

    fun stopRecording() {
        if (mode != Mode.RECORDING) return
        exactTapMode = false
        mode = Mode.IDLE
        bar.hide()
        while (recorded.isNotEmpty() &&
            (recorded.last().pkg in launcherPkgs || recorded.last().type == StepType.HOME)
        ) {
            recorded.removeAt(recorded.lastIndex)
        }
        notifyListeners()
        if (recorded.isEmpty()) {
            toast("Nothing was recorded")
            openMainScreen(null)
            return
        }
        val name = "Task " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        val macro = Macro(UUID.randomUUID().toString(), name, recorded.toMutableList())
        MacroStore.upsert(this, macro)
        openMainScreen(macro.id)
    }

    private fun openMainScreen(renameId: String?) {
        val intent = Intent(this, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        renameId?.let { intent.putExtra(MainActivity.EXTRA_RENAME_ID, it) }
        startActivity(intent)
    }

    private fun recordingStatus() = "REC ${recorded.size}"

    private fun addStep(step: Step) {
        val now = SystemClock.uptimeMillis()
        val delay = if (step.type == StepType.WAIT) step.delayMs else now - lastStepTime
        recorded.add(step.copy(delayMs = delay))
        lastStepTime = now
        bar.setStatus(recordingStatus())
    }

    private fun replaceLast(step: Step) {
        recorded[recorded.lastIndex] = step
        lastStepTime = SystemClock.uptimeMillis()
        bar.setStatus(recordingStatus())
    }

    private fun addWait() {
        val last = recorded.lastOrNull()
        if (last?.type == StepType.WAIT) replaceLast(last.copy(delayMs = last.delayMs + 2000))
        else addStep(Step(StepType.WAIT, delayMs = 2000))
        toast("Wait added: ${(recorded.last().delayMs / 1000)}s")
    }

    private fun recordEnter() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            toast("The Enter button needs Android 11 or newer")
            return
        }
        val focused = rootsFor("").firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
        if (focused == null) {
            toast("Tap a text box first, then press Enter")
            return
        }
        focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        addStep(Step(StepType.ENTER, pkg = focused.packageName?.toString().orEmpty()))
    }

    /**
     * Exact Tap Mode catches every finger tap or long-press on screen, records both the UI element
     * underneath and the exact screen coordinates, then performs the real touch through to the app.
     */
    private fun toggleExactTapMode() {
        val next = !exactTapMode
        setExactTapMode(next)
        toast(if (next) "Exact Tap ON: every tap records the item and exact spot" else "Exact Tap OFF")
    }

    private fun setExactTapMode(enabled: Boolean) {
        exactTapMode = enabled
        if (enabled) {
            bar.showContinuousTapCatcher(
                onTap = { x, y, holdMs -> onExactTapCaught(x, y, holdMs) },
                onSwipe = { x1, y1, x2, y2, durationMs -> onExactSwipeCaught(x1, y1, x2, y2, durationMs) },
            )
        } else {
            bar.hideTapCatcher()
        }
        bar.setActions(recordActions())
    }

    private fun onExactTapCaught(x: Float, y: Float, holdMs: Long) {
        if (mode != Mode.RECORDING) return
        bar.setCatcherPassThrough(true)
        handler.postDelayed({
            if (mode != Mode.RECORDING) {
                bar.setCatcherPassThrough(false)
                return@postDelayed
            }
            recordTapAt(x, y, holdMs) {
                if (exactTapMode && mode == Mode.RECORDING) bar.setCatcherPassThrough(false)
            }
        }, 60)
    }

    private fun onExactSwipeCaught(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        if (mode != Mode.RECORDING) return
        bar.setCatcherPassThrough(true)
        handler.postDelayed({
            if (mode != Mode.RECORDING) {
                bar.setCatcherPassThrough(false)
                return@postDelayed
            }
            val dx = x2 - x1
            val dy = y2 - y1
            val horizontal = abs(dx) > abs(dy)
            val forward = if (horizontal) dx < 0f else dy < 0f
            val pkg = activeWindowPkg(x1.toInt(), y1.toInt())
            val scrollable = nodeAt(x1.toInt(), y1.toInt())?.let(::findScrollableAncestor)
            if (pkg.isNotEmpty() && pkg !in ignoredPkgs) {
                val base = if (scrollable != null) {
                    describeNode(StepType.SCROLL, pkg, scrollable).copy(text = "", desc = "", forward = forward)
                } else {
                    Step(
                        type = StepType.SCROLL,
                        pkg = pkg,
                        className = if (horizontal) "HorizontalScrollView" else "",
                        bounds = screenRect(),
                        forward = forward,
                    )
                }
                val last = recorded.lastOrNull()
                if (last != null && last.type == StepType.SCROLL && last.sameTarget(base) && last.forward == forward) {
                    replaceLast(last.copy(count = last.count + 1))
                } else {
                    addStep(base)
                }
                ignoreScrollUntil = SystemClock.uptimeMillis() + durationMs.coerceIn(120L, 800L) + 600L
            }
            val path = Path().apply {
                moveTo(x1.coerceAtLeast(1f), y1.coerceAtLeast(1f))
                lineTo(x2.coerceAtLeast(1f), y2.coerceAtLeast(1f))
            }
            val duration = durationMs.coerceIn(120L, 800L)
            gesture(GestureDescription.StrokeDescription(path, 0, duration)) {
                if (exactTapMode && mode == Mode.RECORDING) bar.setCatcherPassThrough(false)
            }
        }, 60)
    }

    private fun recordTapAt(x: Float, y: Float, holdMs: Long = 0L, done: () -> Unit = {}) {
        if (mode != Mode.RECORDING) {
            done()
            return
        }
        val rawNode = nodeAt(x.toInt(), y.toInt())
        val node = bestTapNode(rawNode)
        val pkg = node?.packageName?.toString().orEmpty()
        val isLong = holdMs >= LONG_PRESS_THRESHOLD_MS
        val recordedHold = if (isLong) holdMs.coerceIn(500L, MAX_HOLD_MS) else 0L
        val stepType = if (isLong) StepType.LONG_CLICK else StepType.CLICK

        val step = if (node != null && pkg.isNotEmpty() && pkg !in ignoredPkgs) {
            describeNode(stepType, pkg, node, tapX = x, tapY = y, holdMs = recordedHold)
        } else {
            val screen = screenRect()
            val fallbackPkg = activeWindowPkg(x.toInt(), y.toInt())
            Step(
                type = stepType,
                pkg = fallbackPkg,
                bounds = Rect(x.toInt() - 1, y.toInt() - 1, x.toInt() + 1, y.toInt() + 1),
                tapX = x,
                tapY = y,
                screenW = screen.width(),
                screenH = screen.height(),
                holdMs = recordedHold,
            )
        }
        addStep(step)
        bar.showTapIndicator(x, y, R.color.record)
        ignoreClicksUntil = SystemClock.uptimeMillis() + recordedHold + 900L
        tap(x, y, long = isLong, holdMs = recordedHold) { done() }
    }

    /**
     * Keeps the tapped leaf node when it already has an identifier or label; otherwise checks up to
     * two tight ancestors so icon-only buttons inherit their clickable container's ID or description.
     */
    private fun bestTapNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (hasNodeIdentity(node)) return node
        val screen = screenRect()
        val maxArea = (screen.width().toLong() * screen.height()) / 4L
        var parent = node.parent
        var depth = 0
        val bounds = Rect()
        while (parent != null && depth < 2) {
            parent.getBoundsInScreen(bounds)
            val area = bounds.width().toLong() * bounds.height()
            if (parent.isVisibleToUser && area in 1..maxArea && (hasNodeIdentity(parent) || parent.isClickable)) {
                return parent
            }
            parent = parent.parent
            depth++
        }
        return node
    }

    private fun hasNodeIdentity(node: AccessibilityNodeInfo): Boolean =
        !node.viewIdResourceName.isNullOrEmpty() ||
            !node.text.isNullOrBlank() ||
            !node.contentDescription.isNullOrBlank()

    private fun activeWindowPkg(x: Int, y: Int): String {
        val bounds = Rect()
        val pkg = windows
            .sortedByDescending { it.layer }
            .firstOrNull { w ->
                w.getBoundsInScreen(bounds)
                val rootPkg = w.root?.packageName?.toString()
                w.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                    bounds.contains(x, y) && rootPkg != null && rootPkg !in ignoredPkgs
            }?.root?.packageName?.toString()
        return pkg ?: rootInActiveWindow?.packageName?.toString()?.takeIf { it !in ignoredPkgs }.orEmpty()
    }

    private fun nodeAt(x: Int, y: Int): AccessibilityNodeInfo? {
        val bounds = Rect()
        val window = windows
            .sortedByDescending { it.layer }
            .firstOrNull { w ->
                w.getBoundsInScreen(bounds)
                val rootPkg = w.root?.packageName?.toString()
                w.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                    bounds.contains(x, y) && rootPkg != null && rootPkg != packageName
            } ?: return null
        val root = window.root ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        collect(root) { node ->
            node.getBoundsInScreen(bounds)
            if (node.isVisibleToUser && bounds.contains(x, y)) {
                val area = bounds.width().toLong() * bounds.height()
                if (area <= bestArea) {
                    best = node
                    bestArea = area
                }
            }
            false
        }
        return best
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (mode != Mode.RECORDING) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            onWindowsChanged()
            return
        }
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        val isClick = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_SELECTED
        // Exact Tap Mode already recorded this touch; skip the synthetic event its replayed tap produces.
        if (isClick && SystemClock.uptimeMillis() < ignoreClicksUntil) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (SystemClock.uptimeMillis() - recordingStartedAt < START_RECORDING_GRACE_MS) return
                lastWindowChangeTime = SystemClock.uptimeMillis()
                onWindowChanged(pkg)
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> if (pkg !in ignoredPkgs) {
                lastClickTime = SystemClock.uptimeMillis()
                addStep(describe(StepType.CLICK, pkg, event))
            }
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> if (pkg !in ignoredPkgs) {
                lastClickTime = SystemClock.uptimeMillis()
                addStep(describe(StepType.LONG_CLICK, pkg, event))
            }
            AccessibilityEvent.TYPE_VIEW_SELECTED -> if (pkg !in ignoredPkgs) {
                recordSelectionTap(pkg, event)
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ->
                if (pkg !in ignoredPkgs) recordText(pkg, event)
            AccessibilityEvent.TYPE_VIEW_SCROLLED ->
                if (pkg !in ignoredPkgs) recordScroll(pkg, event)
        }
    }

    private fun isImeOpen(): Boolean =
        windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    private fun activeAppPackage(): String {
        val topApp = windows
            .sortedByDescending { it.layer }
            .firstOrNull { w ->
                w.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    w.root?.packageName?.toString()?.let { it !in ignoredPkgs } == true
            }?.root?.packageName?.toString()
        return topApp ?: rootInActiveWindow?.packageName?.toString().orEmpty()
    }

    /**
     * When the keyboard closes right after typing and the input box disappears without any click or
     * Back press, the user submitted with the keyboard's Go / Search / Enter key.
     */
    private fun onWindowsChanged() {
        val nowIme = isImeOpen()
        val closed = imeVisible && !nowIme
        imeVisible = nowIme
        if (!closed) return
        val now = SystemClock.uptimeMillis()
        val last = recorded.lastOrNull() ?: return
        if (last.type != StepType.SET_TEXT || last.input.isEmpty()) return
        if (now - lastClickTime < 600L || now - lastBackTime < 600L) return
        val expectedCount = recorded.size
        handler.postDelayed({
            if (mode != Mode.RECORDING) return@postDelayed
            if (recorded.size != expectedCount || recorded.lastOrNull() != last) return@postDelayed
            val checkTime = SystemClock.uptimeMillis()
            if (checkTime - lastClickTime < 600L || checkTime - lastBackTime < 600L) return@postDelayed
            if (isImeOpen()) return@postDelayed
            // Only infer Enter when the typed text box actually closed/submitted (e.g., search/URL bar).
            if (findEditable(last) == null) {
                addStep(Step(StepType.ENTER, pkg = last.pkg))
            }
        }, 300L)
    }

    /** Records taps on tabs, chips, or radio items that only emit TYPE_VIEW_SELECTED instead of a click. */
    private fun recordSelectionTap(pkg: String, event: AccessibilityEvent) {
        val now = SystemClock.uptimeMillis()
        if (now - lastClickTime < 600L || now - lastWindowChangeTime < 800L) return
        val node = event.source ?: return
        val cls = node.className?.toString().orEmpty()
        if (cls.contains("RecyclerView") || cls.contains("ListView") || cls.contains("AdapterView")) return
        if (!node.isVisibleToUser || !node.isSelected) return
        if (!node.isClickable && node.parent?.isClickable != true) return
        if (visibleText(node).isEmpty()) return
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        if (bounds.isEmpty) return
        lastClickTime = now
        addStep(describe(StepType.CLICK, pkg, event))
    }

    private fun onWindowChanged(pkg: String) {
        if (pkg in ignoredPkgs || pkg == currentPkg) return
        val foreground = activeAppPackage()
        // Launchers with an embedded Google Discover / search widget emit Google window events while
        // the user is still on the home screen; ignore those until the app actually becomes foreground.
        if (pkg !in launcherPkgs && foreground in launcherPkgs) return
        val previous = currentPkg
        currentPkg = pkg
        if (pkg in launcherPkgs) return

        val lastHomeTap = recorded.lastOrNull()?.takeIf { it.pkg in launcherPkgs }
        if (previous.isEmpty() || previous in launcherPkgs || lastHomeTap != null) {
            if (lastHomeTap != null && !looksLikeAppIcon(lastHomeTap, pkg)) {
                // A home screen widget (like the Google search bar) opens a specific screen, not the app's main
                // page, so keep the real tap instead of turning it into "open app".
                return
            }
            // Launcher taps (icons, folders, app drawer) depend on the home layout, so replace them
            // with a direct "open app" step that works regardless of where the icon is.
            while (recorded.isNotEmpty() && recorded.last().pkg in launcherPkgs) {
                recorded.removeAt(recorded.lastIndex)
            }
            addStep(Step(StepType.LAUNCH_APP, pkg = pkg, fresh = true))
            return
        }
        val causedByAction = recorded.lastOrNull()?.type in setOf(
            StepType.CLICK, StepType.LONG_CLICK, StepType.BACK, StepType.SET_TEXT, StepType.ENTER,
        )
        if (!causedByAction) addStep(Step(StepType.LAUNCH_APP, pkg = pkg, fresh = false))
    }

    private fun looksLikeAppIcon(step: Step, openedPkg: String): Boolean {
        val idOwner = step.viewId.substringBefore(":id/", "")
        if (idOwner.isNotEmpty() && idOwner !in launcherPkgs) return false
        val names = listOf(step.text, step.desc).map { it.trim() }.filter { it.isNotEmpty() }
        if (names.isEmpty()) return true
        if (names.any { it.contains("search", ignoreCase = true) }) return false
        val appName = appLabel(this, openedPkg).trim()
        return names.any {
            it.equals(appName, ignoreCase = true) ||
                it.contains(appName, ignoreCase = true) ||
                appName.contains(it, ignoreCase = true)
        }
    }

    private fun describe(type: StepType, pkg: String, event: AccessibilityEvent): Step = describeNode(
        type,
        pkg,
        event.source,
        fallbackText = event.text.joinToString(" ").trim(),
        fallbackDesc = event.contentDescription?.toString().orEmpty(),
    )

    private fun describeNode(
        type: StepType,
        pkg: String,
        node: AccessibilityNodeInfo?,
        fallbackText: String = "",
        fallbackDesc: String = "",
        tapX: Float = -1f,
        tapY: Float = -1f,
        holdMs: Long = 0L,
    ): Step {
        val bounds = Rect().also { node?.getBoundsInScreen(it) }
        val screen = screenRect()
        val editable = node?.isEditable == true
        var text = if (editable) "" else node?.text?.toString().orEmpty()
        if (text.isEmpty() && !editable) text = fallbackText
        if (text.isEmpty() && node != null && !editable) text = firstChildText(node, 0)
        var desc = node?.contentDescription?.toString() ?: fallbackDesc
        if (desc.isEmpty() && node != null && !editable) desc = firstChildDesc(node, 0)
        if (desc.isEmpty() && editable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            desc = node?.hintText?.toString().orEmpty()
        }
        // Widgets report their own package even though they sit inside the launcher's window, so store the
        // window's package: that is where replay has to look for the element.
        val windowPkg = runCatching { node?.window?.root?.packageName?.toString() }.getOrNull()
        return Step(
            type = type,
            pkg = windowPkg?.takeIf { it.isNotEmpty() } ?: pkg,
            viewId = node?.viewIdResourceName.orEmpty(),
            text = text.take(200),
            desc = desc.take(200),
            className = node?.className?.toString().orEmpty(),
            bounds = bounds,
            tapX = tapX,
            tapY = tapY,
            screenW = screen.width(),
            screenH = screen.height(),
            holdMs = holdMs,
            nodePath = buildNodePath(node),
        )
    }

    private fun firstChildText(node: AccessibilityNodeInfo, depth: Int): String {
        if (depth > 3) return ""
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val t = child.text?.toString().orEmpty().trim()
            if (t.isNotEmpty()) return t
            val nested = firstChildText(child, depth + 1)
            if (nested.isNotEmpty()) return nested
        }
        return ""
    }

    private fun firstChildDesc(node: AccessibilityNodeInfo, depth: Int): String {
        if (depth > 3) return ""
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val d = child.contentDescription?.toString().orEmpty().trim()
            if (d.isNotEmpty()) return d
            val nested = firstChildDesc(child, depth + 1)
            if (nested.isNotEmpty()) return nested
        }
        return ""
    }

    private fun buildNodePath(node: AccessibilityNodeInfo?): String {
        if (node == null) return ""
        val indices = ArrayDeque<Int>()
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 14) {
            val parent = current.parent ?: break
            var idx = -1
            for (i in 0 until parent.childCount) {
                if (parent.getChild(i) == current) {
                    idx = i
                    break
                }
            }
            if (idx < 0) break
            indices.addFirst(idx)
            current = parent
            depth++
        }
        return indices.joinToString("/")
    }

    private fun nodeAtPath(root: AccessibilityNodeInfo, path: String): AccessibilityNodeInfo? {
        if (path.isEmpty()) return null
        var current: AccessibilityNodeInfo? = root
        for (part in path.split('/')) {
            val idx = part.toIntOrNull() ?: return null
            val node = current ?: return null
            if (idx < 0 || idx >= node.childCount) return null
            current = node.getChild(idx)
        }
        return current
    }

    private fun recordText(pkg: String, event: AccessibilityEvent) {
        if (SystemClock.uptimeMillis() < ignoreTextUntil) return
        val node = event.source
        if (node?.isPassword == true || event.isPassword) {
            if (!warnedPassword) {
                toast("Password fields are never recorded. Type them yourself after the task runs.")
                warnedPassword = true
            }
            return
        }
        val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node?.isShowingHintText == true
        val value = if (showingHint) "" else node?.text?.toString() ?: event.text.joinToString("")
        val step = describe(StepType.SET_TEXT, pkg, event).copy(text = "", input = value)
        val last = recorded.lastOrNull()
        if (last != null && last.type == StepType.SET_TEXT && last.sameTarget(step)) {
            replaceLast(step.copy(delayMs = last.delayMs))
        } else {
            addStep(step)
        }
    }

    private fun findScrollableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isScrollable) return cur
            cur = cur.parent
            depth++
        }
        return null
    }

    private fun recordScroll(pkg: String, event: AccessibilityEvent) {
        val now = SystemClock.uptimeMillis()
        if (now < ignoreScrollUntil) return
        if (now - lastWindowChangeTime < 500L) return

        val rawNode = event.source
        val scrollableNode = findScrollableAncestor(rawNode)
        val deltaY = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) event.scrollDeltaY else 0
        val deltaX = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) event.scrollDeltaX else 0
        val pos = when {
            event.scrollY > 0 -> event.scrollY
            event.scrollX > 0 -> event.scrollX
            event.fromIndex >= 0 -> event.fromIndex
            else -> -1
        }
        if (scrollableNode == null && deltaY == 0 && deltaX == 0 && pos < 0) return

        val targetNode = scrollableNode ?: rawNode
        val targetKey = "$pkg:${targetNode?.viewIdResourceName.orEmpty()}:${targetNode?.className?.toString().orEmpty()}"
        val inBurst = now - lastScrollEventTime < SCROLL_BURST_MS
        lastScrollEventTime = now

        var forward = true
        val delta = if (deltaY != 0) deltaY else deltaX
        when {
            delta < -1 -> forward = false
            delta > 1 -> forward = true
            pos >= 0 && lastScrollTargetKey == targetKey && lastScrollPos >= 0 -> {
                if (pos < lastScrollPos) forward = false
                else if (pos == lastScrollPos && inBurst) return
            }
        }
        lastScrollTargetKey = targetKey
        if (pos >= 0) lastScrollPos = pos

        val step = describeNode(StepType.SCROLL, pkg, targetNode).copy(text = "", desc = "", forward = forward)
        val last = recorded.lastOrNull()
        if (last != null && last.type == StepType.SCROLL && last.sameTarget(step) && last.forward == forward) {
            if (!inBurst || now - scrollCountUpdatedAt >= SCROLL_STEP_INTERVAL_MS) {
                replaceLast(last.copy(count = last.count + 1))
                scrollCountUpdatedAt = now
            }
            return
        }
        if (inBurst && last?.type == StepType.SCROLL && last.pkg == pkg) return
        scrollCountUpdatedAt = now
        addStep(step)
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (mode == Mode.PLAYING && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == KeyEvent.ACTION_UP) stopPlayback()
            return true
        }
        if (mode == Mode.RECORDING && event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            lastBackTime = SystemClock.uptimeMillis()
            addStep(Step(StepType.BACK))
        }
        return false
    }

    // ---------------------------------------------------------------- Playback

    fun play(macro: Macro) {
        if (mode != Mode.IDLE || macro.steps.isEmpty()) return
        refreshPackageSets()
        mode = Mode.PLAYING
        player = Player(macro).also { it.start() }
        notifyListeners()
    }

    fun stopPlayback() {
        val current = player ?: return
        current.cancelled = true
        player = null
        handler.removeCallbacksAndMessages(null)
        bar.hide()
        mode = Mode.IDLE
        notifyListeners()
        toast("Task stopped")
    }

    private fun cancelEverything() {
        player?.cancelled = true
        player = null
        exactTapMode = false
        handler.removeCallbacksAndMessages(null)
        if (::bar.isInitialized) bar.hide()
        mode = Mode.IDLE
    }

    private fun rootsFor(pkg: String): List<AccessibilityNodeInfo> {
        val roots = windows.mapNotNull { it.root }.filter { root ->
            val rootPkg = root.packageName?.toString().orEmpty()
            rootPkg != packageName && (pkg == rootPkg || rootPkg !in ignoredPkgs)
        }
        if (pkg.isEmpty()) return roots.ifEmpty {
            listOfNotNull(rootInActiveWindow?.takeIf { it.packageName?.toString() !in ignoredPkgs })
        }
        return roots.filter { it.packageName?.toString() == pkg }
    }

    /** True once an app has finished showing a blank/logo splash screen and rendered real controls. */
    private fun isAppUiReady(pkg: String): Boolean {
        val roots = rootsFor(pkg)
        if (roots.isEmpty()) return false
        var interactiveOrText = 0
        for (root in roots) {
            collect(root, limit = 600) { node ->
                if (node.isVisibleToUser && (node.isClickable || node.isEditable || !node.text.isNullOrBlank())) {
                    interactiveOrText++
                }
                false
            }
            if (interactiveOrText >= 3) return true
        }
        return false
    }

    private fun collect(
        root: AccessibilityNodeInfo,
        limit: Int = 3000,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        while (queue.isNotEmpty() && visited < limit) {
            val node = queue.removeFirst()
            visited++
            if (predicate(node)) found.add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return found
    }

    private fun labels(node: AccessibilityNodeInfo): List<String> = listOfNotNull(
        node.text?.toString(),
        node.contentDescription?.toString(),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString() else null,
    ).map { it.trim() }

    private fun labelEquals(node: AccessibilityNodeInfo, value: String) =
        labels(node).any { it.equals(value.trim(), ignoreCase = true) }

    private fun nodeMatchesLabel(node: AccessibilityNodeInfo, value: String): Boolean {
        val target = value.trim()
        if (target.isEmpty()) return false
        if (labelEquals(node, target)) return true
        val visible = visibleText(node)
        if (visible.equals(target, ignoreCase = true)) return true
        val childDesc = firstChildDesc(node, 0)
        return childDesc.equals(target, ignoreCase = true)
    }

    private fun distance(node: AccessibilityNodeInfo, target: Rect): Double {
        if (target.isEmpty) return 0.0
        val r = Rect().also { node.getBoundsInScreen(it) }
        return hypot((r.exactCenterX() - target.exactCenterX()).toDouble(), (r.exactCenterY() - target.exactCenterY()).toDouble())
    }

    private fun recordedTapPoint(step: Step): PointF? {
        val rawX: Float
        val rawY: Float
        when {
            step.hasTapPoint -> {
                rawX = step.tapX
                rawY = step.tapY
            }
            !step.bounds.isEmpty -> {
                rawX = step.bounds.exactCenterX()
                rawY = step.bounds.exactCenterY()
            }
            else -> return null
        }
        val screen = screenRect()
        val scaledX = if (step.screenW > 0 && step.screenW != screen.width()) {
            rawX * screen.width() / step.screenW.toFloat()
        } else {
            rawX
        }
        val scaledY = if (step.screenH > 0 && step.screenH != screen.height()) {
            rawY * screen.height() / step.screenH.toFloat()
        } else {
            rawY
        }
        return PointF(
            scaledX.coerceIn(1f, (screen.width() - 1f).coerceAtLeast(1f)),
            scaledY.coerceIn(1f, (screen.height() - 1f).coerceAtLeast(1f)),
        )
    }

    /**
     * Resolves where to tap inside a matched node. When exact finger coordinates were recorded inside
     * the element's bounds, preserves the same relative spot inside the element so both the same item
     * and the same place on it are tapped even if the layout shifted slightly.
     */
    private fun resolveTapPoint(step: Step, node: AccessibilityNodeInfo): PointF? {
        val nodeRect = Rect().also { node.getBoundsInScreen(it) }
        if (!nodeRect.intersect(screenRect()) || nodeRect.isEmpty) return null
        if (step.hasTapPoint && !step.bounds.isEmpty && step.bounds.width() > 0 && step.bounds.height() > 0) {
            val relX = ((step.tapX - step.bounds.left) / step.bounds.width().toFloat()).coerceIn(0.05f, 0.95f)
            val relY = ((step.tapY - step.bounds.top) / step.bounds.height().toFloat()).coerceIn(0.05f, 0.95f)
            val x = (nodeRect.left + nodeRect.width() * relX)
                .coerceIn(nodeRect.left + 1f, (nodeRect.right - 1f).coerceAtLeast(nodeRect.left + 1f))
            val y = (nodeRect.top + nodeRect.height() * relY)
                .coerceIn(nodeRect.top + 1f, (nodeRect.bottom - 1f).coerceAtLeast(nodeRect.top + 1f))
            return PointF(x, y)
        }
        return PointF(nodeRect.exactCenterX(), nodeRect.exactCenterY())
    }

    private fun distanceToStep(node: AccessibilityNodeInfo, step: Step): Double {
        val target = recordedTapPoint(step) ?: return distance(node, step.bounds)
        val point = resolveTapPoint(step, node) ?: return distance(node, step.bounds)
        return hypot((point.x - target.x).toDouble(), (point.y - target.y).toDouble())
    }

    private fun findTarget(step: Step): AccessibilityNodeInfo? {
        val roots = rootsFor(step.pkg)
        if (roots.isEmpty()) return null
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        if (step.viewId.isNotEmpty()) {
            roots.forEach { candidates += it.findAccessibilityNodeInfosByViewId(step.viewId) }
        }
        if (step.text.isNotEmpty() && candidates.none { nodeMatchesLabel(it, step.text) }) {
            roots.forEach { candidates += it.findAccessibilityNodeInfosByText(step.text) }
        }
        if (step.text.isNotEmpty() && candidates.none { nodeMatchesLabel(it, step.text) }) {
            roots.forEach { root -> candidates += collect(root) { nodeMatchesLabel(it, step.text) } }
        }
        if (step.desc.isNotEmpty() && candidates.none { nodeMatchesLabel(it, step.desc) }) {
            roots.forEach { root -> candidates += collect(root) { nodeMatchesLabel(it, step.desc) } }
        }
        if (candidates.isEmpty() && step.nodePath.isNotEmpty()) {
            val screen = screenRect()
            val maxShift = maxOf(screen.width(), screen.height()) * 0.25
            val recordedArea = step.bounds.width().toLong() * step.bounds.height()
            roots.forEach { root ->
                nodeAtPath(root, step.nodePath)?.takeIf { node ->
                    if (!node.isVisibleToUser) return@takeIf false
                    if (step.className.isNotEmpty() && node.className?.toString() != step.className) return@takeIf false
                    val nodeRect = Rect().also(node::getBoundsInScreen)
                    val nodeArea = nodeRect.width().toLong() * nodeRect.height()
                    if (recordedArea > 0L && nodeArea > recordedArea * 6L) return@takeIf false
                    recordedTapPoint(step) == null || distanceToStep(node, step) <= maxShift
                }?.let(candidates::add)
            }
        }
        if (candidates.isEmpty() && !step.hasIdentity) {
            val point = recordedTapPoint(step)
            if (point != null) {
                val r = Rect()
                roots.forEach { root ->
                    candidates += collect(root, limit = 1500) { node ->
                        if (!node.isVisibleToUser || !node.isClickable) return@collect false
                        node.getBoundsInScreen(r)
                        if (r.isEmpty) return@collect false
                        val contains = r.contains(point.x.toInt(), point.y.toInt())
                        val near = hypot((r.exactCenterX() - point.x).toDouble(), (r.exactCenterY() - point.y).toDouble()) <= 90.0
                        contains || near
                    }
                }
            }
        }
        val visible = candidates.filter { it.isVisibleToUser }
        if (visible.isEmpty()) return null

        val best = visible.minByOrNull { node ->
            var score = distanceToStep(node, step)
            if (step.viewId.isNotEmpty() && node.viewIdResourceName != step.viewId) score += 1500.0
            if (step.text.isNotEmpty() && !nodeMatchesLabel(node, step.text)) score += 6000.0
            if (step.desc.isNotEmpty() && !nodeMatchesLabel(node, step.desc)) score += 3000.0
            if (step.className.isNotEmpty() && node.className?.toString() != step.className) score += 500.0
            if (step.nodePath.isNotEmpty() && buildNodePath(node) == step.nodePath) score -= 250.0
            score
        } ?: return null

        // Avoid tapping a completely unrelated button if the recorded label isn't on screen yet.
        val hasRecordedLabel = step.text.isNotEmpty() || step.desc.isNotEmpty()
        val labelMatched = (step.text.isNotEmpty() && nodeMatchesLabel(best, step.text)) ||
            (step.desc.isNotEmpty() && nodeMatchesLabel(best, step.desc))
        if (hasRecordedLabel && !labelMatched && distanceToStep(best, step) > 120.0) {
            return null
        }
        return best
    }

    private fun mentionsSearch(value: String?) = value?.contains("search", ignoreCase = true) == true

    /** A search bar near the top of the screen. A "Search" tab in the bottom navigation is a normal tap. */
    private fun isSearchStep(step: Step): Boolean {
        val inBottomNav = !step.bounds.isEmpty && step.bounds.top > screenRect().height() * 0.8f
        if (inBottomNav) return false
        return mentionsSearch(step.text) || mentionsSearch(step.desc) ||
            mentionsSearch(step.viewId.substringAfter(":id/")) ||
            step.className.contains("SearchView") || step.className.contains("EditText")
    }

    /** True once a text box is focused or showing, meaning a search screen has opened and typing can start. */
    private fun textBoxReady(pkg: String): Boolean {
        val roots = rootsFor("")
        if (roots.any { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isEditable == true }) return true
        val scoped = roots.filter { pkg.isEmpty() || it.packageName?.toString() == pkg }
        return scoped.any { root -> collect(root, limit = 1500) { it.isEditable && it.isVisibleToUser }.isNotEmpty() }
    }

    /** The search bar on the current screen, preferring the top of the screen over a bottom "Search" tab. */
    private fun findSearchBar(pkg: String): AccessibilityNodeInfo? {
        val screenHeight = screenRect().height()
        return rootsFor(pkg).flatMap { root ->
            collect(root) { node ->
                node.isVisibleToUser && (labels(node).any(::mentionsSearch) ||
                    mentionsSearch(node.viewIdResourceName?.substringAfter(":id/")))
            }
        }.minByOrNull { node ->
            val r = Rect().also(node::getBoundsInScreen)
            if (r.top > screenHeight * 0.75f) Int.MAX_VALUE else r.top
        }
    }

    private fun canOpenGoogleSearch(pkg: String) =
        (pkg == GOOGLE_APP || pkg in launcherPkgs) && packageManager.getLaunchIntentForPackage(GOOGLE_APP) != null

    /** Opens the Google app's search screen with the keyboard up, the same screen its search bar leads to. */
    private fun openGoogleSearch() {
        val intent = Intent("android.search.action.GLOBAL_SEARCH")
            .setPackage(GOOGLE_APP)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
    }

    private fun editableHint(node: AccessibilityNodeInfo): String {
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString().orEmpty().trim() else ""
        if (hint.isNotEmpty()) return hint
        return node.contentDescription?.toString().orEmpty().trim()
    }

    private fun editableMatchesDesc(node: AccessibilityNodeInfo, targetDesc: String): Boolean {
        val target = targetDesc.trim()
        if (target.isEmpty()) return false
        val hint = editableHint(node)
        if (hint.isEmpty()) return false
        return hint.equals(target, ignoreCase = true) ||
            hint.contains(target, ignoreCase = true) ||
            target.contains(hint, ignoreCase = true)
    }

    private fun findEditable(step: Step): AccessibilityNodeInfo? {
        val roots = rootsFor(step.pkg)
        if (roots.isEmpty()) return null
        val editables = roots.flatMap { root -> collect(root) { it.isEditable && it.isVisibleToUser } }
        if (editables.isEmpty()) return null

        val focused = roots.firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
            ?.takeIf { it.isEditable && it.isVisibleToUser }

        if (step.viewId.isNotEmpty()) {
            val byId = editables.filter { it.viewIdResourceName == step.viewId }
            if (byId.isNotEmpty()) {
                if (step.desc.isNotEmpty()) {
                    byId.filter { editableMatchesDesc(it, step.desc) }
                        .minByOrNull { distance(it, step.bounds) }
                        ?.let { return it }
                }
                return byId.minByOrNull { distance(it, step.bounds) }
            }
        }

        if (step.desc.isNotEmpty()) {
            editables.filter { editableMatchesDesc(it, step.desc) }
                .minByOrNull { distance(it, step.bounds) }
                ?.let { return it }
            // Don't type into an obviously different text box (e.g. "Find a profile" instead of "Search or enter address").
            val hasUnlabeledCandidate = editables.any { editableHint(it).isEmpty() }
            if (!hasUnlabeledCandidate) return null
        }

        if (focused != null) return focused
        return editables.minByOrNull { distance(it, step.bounds) }
    }

    private fun findScrollable(step: Step): AccessibilityNodeInfo? {
        val roots = rootsFor(step.pkg)
        if (step.viewId.isNotEmpty()) {
            roots.flatMap { it.findAccessibilityNodeInfosByViewId(step.viewId) }
                .firstOrNull { it.isScrollable && it.isVisibleToUser }
                ?.let { return it }
        }
        return roots.flatMap { root -> collect(root) { it.isScrollable && it.isVisibleToUser } }
            .minByOrNull { distance(it, step.bounds) }
    }

    private fun gesture(stroke: GestureDescription.StrokeDescription, done: (Boolean) -> Unit) {
        val description = GestureDescription.Builder().addStroke(stroke).build()
        // Injected touches hit our floating bar like real fingers do, so let them pass through it.
        bar.setPassThrough(true)
        handler.postDelayed({
            val finish = { ok: Boolean ->
                bar.setPassThrough(false)
                done(ok)
            }
            val accepted = dispatchGesture(description, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) = finish(true)
                override fun onCancelled(gestureDescription: GestureDescription?) = finish(false)
            }, null)
            if (!accepted) finish(false)
        }, 60)
    }

    private fun screenRect(): Rect {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) return Rect(wm.currentWindowMetrics.bounds)
        val metrics = resources.displayMetrics
        return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

    private fun tapPoint(node: AccessibilityNodeInfo): PointF? {
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (!r.intersect(screenRect()) || r.isEmpty) return null
        return PointF(r.exactCenterX(), r.exactCenterY())
    }

    private fun performClickAction(node: AccessibilityNodeInfo, long: Boolean): Boolean {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !(if (long) target.isLongClickable else target.isClickable)) {
            target = target.parent
        }
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        return target?.performAction(action) == true
    }

    private fun tap(x: Float, y: Float, long: Boolean, holdMs: Long = 0L, done: (Boolean) -> Unit) {
        val path = Path().apply { moveTo(x.coerceAtLeast(1f), y.coerceAtLeast(1f)) }
        val duration = when {
            holdMs > 0L -> holdMs.coerceIn(50L, MAX_HOLD_MS)
            long -> 900L
            else -> 60L
        }
        gesture(GestureDescription.StrokeDescription(path, 0, duration), done)
    }

    private fun swipe(step: Step, done: (Boolean) -> Unit) {
        val metrics = resources.displayMetrics
        val area = if (step.bounds.isEmpty) Rect(0, 0, metrics.widthPixels, metrics.heightPixels) else step.bounds
        val horizontal = step.className.contains("Horizontal") || step.className.contains("Pager")
        val path = Path()
        if (horizontal) {
            val y = area.exactCenterY()
            val from = area.left + area.width() * if (step.forward) 0.8f else 0.2f
            val to = area.left + area.width() * if (step.forward) 0.2f else 0.8f
            path.moveTo(from, y); path.lineTo(to, y)
        } else {
            val x = area.exactCenterX()
            val from = area.top + area.height() * if (step.forward) 0.75f else 0.25f
            val to = area.top + area.height() * if (step.forward) 0.25f else 0.75f
            path.moveTo(x, from); path.lineTo(x, to)
        }
        gesture(GestureDescription.StrokeDescription(path, 0, 350L), done)
    }

    private inner class Player(private val macro: Macro) {
        var cancelled = false
        private var index = 0
        private var round = 0
        private var missed = 0
        private val total = macro.steps.size
        private val rounds = macro.repeat.coerceAtLeast(1)

        fun start() {
            bar.show(getColor(R.color.primary), status(), alignEnd = true, actions = listOf(
                "Stop" to { stopPlayback() },
            ))
            beginRound()
        }

        private fun status(): String {
            val base = "Step ${minOf(index + 1, total)}/$total"
            return if (rounds > 1) "$base  Run ${round + 1}/$rounds" else base
        }

        private fun later(ms: Long, block: () -> Unit) {
            handler.postDelayed({ if (!cancelled) block() }, ms)
        }

        private fun now() = SystemClock.uptimeMillis()

        private fun beginRound() {
            index = 0
            performGlobalAction(GLOBAL_ACTION_HOME)
            later(900) { next() }
        }

        private fun next() {
            if (cancelled) return
            if (index >= total) {
                round++
                if (round < rounds) beginRound() else finish()
                return
            }
            bar.setStatus(status())
            val step = macro.steps[index]
            val wait = if (step.type == StepType.WAIT) step.delayMs else step.delayMs.coerceIn(350L, 2500L)
            later(wait) { execute(step, now() + FIND_TIMEOUT_MS) }
        }

        private fun advance(ok: Boolean) {
            if (cancelled) return
            if (!ok) missed++
            index++
            next()
        }

        private fun finish() {
            player = null
            mode = Mode.IDLE
            bar.hide()
            notifyListeners()
            toast(if (missed == 0) "Task finished" else "Task finished. $missed step(s) could not be matched exactly.")
        }

        private fun execute(step: Step, deadline: Long) {
            when (step.type) {
                StepType.LAUNCH_APP -> launch(step, deadline)
                StepType.BACK -> { performGlobalAction(GLOBAL_ACTION_BACK); advance(true) }
                StepType.HOME -> { performGlobalAction(GLOBAL_ACTION_HOME); advance(true) }
                StepType.RECENTS -> { performGlobalAction(GLOBAL_ACTION_RECENTS); advance(true) }
                StepType.WAIT -> advance(true)
                StepType.CLICK, StepType.LONG_CLICK -> click(step, deadline)
                StepType.SET_TEXT -> type(step, deadline)
                StepType.ENTER -> enter(step, deadline)
                StepType.SCROLL -> scroll(step, deadline)
                StepType.COPY -> copy(step, deadline)
                StepType.PASTE -> paste(step, deadline)
            }
        }

        private var lastCopied: String? = null

        /** Copies whatever the element shows now, so a changing value (like a one-time code) is current. */
        private fun copy(step: Step, deadline: Long) {
            val node = findCopySource(step)
            val value = node?.let(::visibleText).orEmpty()
            when {
                value.isNotEmpty() -> {
                    setClipboard(value)
                    lastCopied = value
                    advance(true)
                }
                now() < deadline -> later(POLL_MS) { copy(step, deadline) }
                else -> advance(false)
            }
        }

        private fun findCopySource(step: Step): AccessibilityNodeInfo? {
            if (step.viewId.isNotEmpty()) {
                rootsFor(step.pkg).flatMap { it.findAccessibilityNodeInfosByViewId(step.viewId) }
                    .filter { it.isVisibleToUser }
                    .minByOrNull { distance(it, step.bounds) }
                    ?.let { return it }
            }
            if (step.bounds.isEmpty) return null
            return nodeAt(step.bounds.centerX(), step.bounds.centerY())
                ?.takeIf { step.pkg.isEmpty() || it.window?.root?.packageName?.toString() == step.pkg }
        }

        private fun paste(step: Step, deadline: Long) {
            val field = findEditable(step)
            when {
                field != null -> {
                    field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    var ok = field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    val fallback = lastCopied
                    if (!ok && fallback != null) {
                        // Some apps refuse the paste command; type what this task copied instead.
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, fallback)
                        }
                        ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    }
                    advance(ok)
                }
                now() < deadline -> later(POLL_MS) { paste(step, deadline) }
                else -> advance(false)
            }
        }

        private fun launch(step: Step, deadline: Long) {
            val intent = packageManager.getLaunchIntentForPackage(step.pkg)
            if (intent == null) {
                toast("${appLabel(this@MacroService, step.pkg)} is not installed")
                advance(false)
                return
            }
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    if (step.fresh) Intent.FLAG_ACTIVITY_CLEAR_TASK else Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
            try {
                startActivity(intent)
            } catch (e: Exception) {
                advance(false)
                return
            }
            waitForApp(step.pkg, deadline)
        }

        private fun waitForApp(pkg: String, deadline: Long, enteredAt: Long = 0L) {
            val inApp = rootInActiveWindow?.packageName?.toString() == pkg || rootsFor(pkg).isNotEmpty()
            val firstSeen = if (inApp && enteredAt == 0L) now() else enteredAt
            val uiReady = inApp && (isAppUiReady(pkg) || now() - firstSeen >= 3500L)
            when {
                uiReady -> later(400) { advance(true) }
                now() < deadline -> later(POLL_MS) { waitForApp(pkg, deadline, firstSeen) }
                else -> advance(inApp)
            }
        }

        private fun click(
            step: Step,
            deadline: Long,
            wentHome: Boolean = false,
            triedAutoEnter: Boolean = false,
            autoScrolls: Int = 0,
        ) {
            // Home screen taps (widgets like the Google search bar) need the home screen to be showing.
            if (step.pkg in launcherPkgs && !wentHome && rootsFor(step.pkg).isEmpty()) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                later(900) { click(step, deadline + 900, wentHome = true) }
                return
            }
            val appExpected = step.pkg.isNotEmpty() && step.pkg !in launcherPkgs
            if (appExpected && rootsFor(step.pkg).isEmpty() && now() < deadline) {
                later(POLL_MS) { click(step, deadline, wentHome = true, triedAutoEnter = triedAutoEnter, autoScrolls = autoScrolls) }
                return
            }
            val long = step.type == StepType.LONG_CLICK
            val search = !long && isSearchStep(step)
            // Search bars often have no stable label, so don't spend the full timeout looking before tapping.
            val giveUpAt = if (search) minOf(deadline, deadline - FIND_TIMEOUT_MS + 3000) else deadline
            val node = if (step.hasIdentity || step.nodePath.isNotEmpty() || !step.bounds.isEmpty) findTarget(step) else null
            val fallbackPoint = recordedTapPoint(step)
            val prevStep = macro.steps.getOrNull(index - 1)
            when {
                node != null && search -> openSearch(step, node)
                node != null -> clickNode(step, node, long) { advance(true) }
                appExpected && !isAppUiReady(step.pkg) && now() < deadline ->
                    later(POLL_MS) { click(step, deadline, wentHome = true, triedAutoEnter = triedAutoEnter, autoScrolls = autoScrolls) }
                // If the previous step typed text and the box is still focused, submit it via keyboard Enter.
                !triedAutoEnter && prevStep?.type == StepType.SET_TEXT &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    now() > deadline - FIND_TIMEOUT_MS + 2200 -> {
                    val focused = rootsFor(prevStep.pkg).firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
                    if (focused != null && focused.isEditable) {
                        focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        later(1200) { click(step, deadline + 3000, wentHome = true, triedAutoEnter = true, autoScrolls = autoScrolls) }
                    } else {
                        later(POLL_MS) { click(step, deadline, wentHome = true, triedAutoEnter = true, autoScrolls = autoScrolls) }
                    }
                }
                // If the previous step scrolled a list and the labeled item is still off-screen, scroll a bit further.
                prevStep?.type == StepType.SCROLL && (step.text.isNotEmpty() || step.desc.isNotEmpty()) &&
                    autoScrolls < 3 && now() > deadline - FIND_TIMEOUT_MS + 1800 -> {
                    val scrollable = findScrollable(prevStep)
                    val scrolled = scrollable?.performAction(
                        if (prevStep.forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
                    ) == true
                    if (scrolled) {
                        later(700) { click(step, deadline + 1500, wentHome = true, triedAutoEnter = triedAutoEnter, autoScrolls = autoScrolls + 1) }
                    } else {
                        swipe(prevStep) {
                            later(700) { click(step, deadline + 1500, wentHome = true, triedAutoEnter = triedAutoEnter, autoScrolls = autoScrolls + 1) }
                        }
                    }
                }
                (step.hasIdentity || step.nodePath.isNotEmpty()) && now() < giveUpAt ->
                    later(POLL_MS) { click(step, deadline, wentHome = true, triedAutoEnter = triedAutoEnter, autoScrolls = autoScrolls) }
                search -> openSearch(step, null)
                fallbackPoint == null -> advance(false)
                else -> {
                    bar.showTapIndicator(fallbackPoint.x, fallbackPoint.y, R.color.primary)
                    tap(fallbackPoint.x, fallbackPoint.y, long, step.holdMs) { ok ->
                        advance(ok && (!step.hasIdentity || step.hasTapPoint))
                    }
                }
            }
        }

        /**
         * Search bars like the one in the Google app are stand-ins: touching them opens the real search screen.
         * Some ignore injected touches or the accessibility click, so try each way in turn until a text box is
         * ready for typing.
         */
        private fun openSearch(step: Step, node: AccessibilityNodeInfo?) {
            val point = node?.let { resolveTapPoint(step, it) } ?: recordedTapPoint(step)
            val attempts = mutableListOf<(() -> Unit) -> Unit>()
            if (point != null) {
                attempts += { done ->
                    bar.showTapIndicator(point.x, point.y, R.color.primary)
                    tap(point.x, point.y, long = false) { done() }
                }
            }
            if (node != null) attempts += { done -> performClickAction(node, long = false); done() }
            if (point != null) {
                // A slightly longer press, a bit left of center, avoids the mic and camera icons on the bar.
                val area = node?.let { n -> Rect().also { n.getBoundsInScreen(it) } } ?: step.bounds
                val x = if (area.isEmpty) point.x else area.left + area.width() * 0.3f
                attempts += { done ->
                    bar.showTapIndicator(x, point.y, R.color.primary)
                    val path = Path().apply { moveTo(x, point.y) }
                    gesture(GestureDescription.StrokeDescription(path, 0, 180L)) { done() }
                }
            }
            if (canOpenGoogleSearch(step.pkg)) attempts += { done -> openGoogleSearch(); done() }
            tryAttempts(step.pkg, attempts, 0)
        }

        private fun tryAttempts(pkg: String, attempts: List<(() -> Unit) -> Unit>, i: Int) {
            if (cancelled) return
            if (i >= attempts.size) {
                advance(false)
                return
            }
            attempts[i] {
                waitForTextBox(pkg, now() + 1500) { ready ->
                    if (ready) advance(true) else tryAttempts(pkg, attempts, i + 1)
                }
            }
        }

        private fun waitForTextBox(pkg: String, until: Long, done: (Boolean) -> Unit) {
            later(POLL_MS) {
                when {
                    textBoxReady(pkg) -> done(true)
                    now() < until -> waitForTextBox(pkg, until, done)
                    else -> done(false)
                }
            }
        }

        /**
         * Taps like a real finger first at the exact recorded spot on the element. Some controls
         * (Google's search bar, for one) accept the accessibility "click" command and then do nothing,
         * but always respond to a real touch.
         */
        private fun clickNode(step: Step?, node: AccessibilityNodeInfo, long: Boolean, done: () -> Unit) {
            val point = if (step != null) resolveTapPoint(step, node) else tapPoint(node)
            if (point == null) {
                performClickAction(node, long)
                done()
                return
            }
            bar.showTapIndicator(point.x, point.y, R.color.primary)
            tap(point.x, point.y, long, step?.holdMs ?: 0L) { ok ->
                if (!ok) performClickAction(node, long)
                done()
            }
        }

        private fun type(step: Step, deadline: Long, triedOpening: Boolean = false) {
            val node = findEditable(step)
            when {
                node != null -> {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.input)
                    }
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    advance(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
                }
                // No text box yet, usually because the tap on a search bar was never recorded. Open it ourselves.
                !triedOpening && (step.desc.isEmpty() || mentionsSearch(step.desc)) &&
                    now() > deadline - FIND_TIMEOUT_MS + 2500 -> {
                    val bar = findSearchBar(step.pkg)
                    when {
                        bar != null -> clickNode(null, bar, long = false) { later(1200) { type(step, deadline + 3000, true) } }
                        canOpenGoogleSearch(step.pkg) -> {
                            openGoogleSearch()
                            later(1500) { type(step, deadline + 3000, true) }
                        }
                        else -> later(POLL_MS) { type(step, deadline, true) }
                    }
                }
                now() < deadline -> later(POLL_MS) { type(step, deadline, triedOpening) }
                else -> advance(false)
            }
        }

        private fun enter(step: Step, deadline: Long) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                advance(false)
                return
            }
            val prevTyped = macro.steps.getOrNull(index - 1)?.takeIf { it.type == StepType.SET_TEXT }
            val node = rootsFor(step.pkg).firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
                ?: prevTyped?.let(::findEditable)
            when {
                node != null -> {
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    advance(node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id))
                }
                now() < deadline -> later(POLL_MS) { enter(step, deadline) }
                else -> advance(false)
            }
        }

        private fun scroll(step: Step, deadline: Long) {
            val node = findScrollable(step)
            when {
                node != null -> scrollNode(node, step, step.count)
                now() < deadline && rootsFor(step.pkg).isEmpty() ->
                    later(POLL_MS) { scroll(step, deadline) }
                else -> swipeTimes(step, step.count)
            }
        }

        private fun scrollNode(node: AccessibilityNodeInfo, step: Step, remaining: Int) {
            if (remaining <= 0) {
                advance(true)
                return
            }
            val action = if (step.forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (node.performAction(action)) later(500) { scrollNode(node, step, remaining - 1) }
            else swipeTimes(step, remaining)
        }

        private fun swipeTimes(step: Step, remaining: Int) {
            if (remaining <= 0) {
                advance(true)
                return
            }
            swipe(step) { later(450) { swipeTimes(step, remaining - 1) } }
        }
    }
}
