package com.stepreplay.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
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
    }

    var mode = Mode.IDLE
        private set

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var bar: FloatingBar

    private val recorded = mutableListOf<Step>()
    private var lastStepTime = 0L
    private var lastScrollEventTime = 0L
    private var currentPkg = ""
    private var launcherPkgs = emptySet<String>()
    private var ignoredPkgs = emptySet<String>()
    private var warnedPassword = false
    private var ignoreClicksUntil = 0L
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
        mode = Mode.RECORDING
        performGlobalAction(GLOBAL_ACTION_HOME)
        lastStepTime = SystemClock.uptimeMillis()
        bar.show(getColor(R.color.record), recordingStatus(), alignEnd = false, actions = listOf(
            "Back" to { performGlobalAction(GLOBAL_ACTION_BACK); addStep(Step(StepType.BACK)) },
            "Enter" to { recordEnter() },
            "Wait" to { addWait() },
            "Tap" to { startTapCapture() },
            "Stop" to { stopRecording() },
        ))
        notifyListeners()
    }

    fun stopRecording() {
        if (mode != Mode.RECORDING) return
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

    private fun recordingStatus() = "REC  ${recorded.size}"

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
     * Some controls (like Google's search bar) react to a finger touch but never report a click, so nothing
     * gets recorded. "Tap" catches the next touch, records the element under it, then performs the real tap.
     */
    private fun startTapCapture() {
        bar.showTapCatcher("Tap the spot you want to record") { x, y ->
            // Give the catcher overlay time to disappear so the lookup and the tap reach the app underneath.
            handler.postDelayed({ recordTapAt(x, y) }, 150)
        }
    }

    private fun recordTapAt(x: Float, y: Float) {
        if (mode != Mode.RECORDING) return
        val node = nodeAt(x.toInt(), y.toInt())
        val pkg = node?.packageName?.toString().orEmpty()
        if (node != null && pkg.isNotEmpty() && pkg !in ignoredPkgs) {
            addStep(describeNode(StepType.CLICK, pkg, node))
        } else {
            toast("Nothing tappable was found there")
        }
        ignoreClicksUntil = SystemClock.uptimeMillis() + 1000
        tap(x, y, long = false) { }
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
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        val isClick = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
        // The "Tap" button already recorded this touch; skip the click event its replayed tap produces.
        if (isClick && SystemClock.uptimeMillis() < ignoreClicksUntil) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> onWindowChanged(pkg)
            AccessibilityEvent.TYPE_VIEW_CLICKED ->
                if (pkg !in ignoredPkgs) addStep(describe(StepType.CLICK, pkg, event))
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED ->
                if (pkg !in ignoredPkgs) addStep(describe(StepType.LONG_CLICK, pkg, event))
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ->
                if (pkg !in ignoredPkgs) recordText(pkg, event)
            AccessibilityEvent.TYPE_VIEW_SCROLLED ->
                if (pkg !in ignoredPkgs) recordScroll(pkg, event)
        }
    }

    private fun onWindowChanged(pkg: String) {
        if (pkg in ignoredPkgs || pkg == currentPkg) return
        val previous = currentPkg
        currentPkg = pkg
        if (pkg in launcherPkgs) return

        if (previous.isEmpty() || previous in launcherPkgs) {
            val lastHomeTap = recorded.lastOrNull()?.takeIf { it.pkg in launcherPkgs }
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
    ): Step {
        val bounds = Rect().also { node?.getBoundsInScreen(it) }
        val editable = node?.isEditable == true
        var text = if (editable) "" else node?.text?.toString().orEmpty()
        if (text.isEmpty() && !editable) text = fallbackText
        if (text.isEmpty() && node != null && !editable) text = firstChildText(node, 0)
        var desc = node?.contentDescription?.toString() ?: fallbackDesc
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

    private fun recordText(pkg: String, event: AccessibilityEvent) {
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

    private fun recordScroll(pkg: String, event: AccessibilityEvent) {
        val node = event.source
        if (node != null && !node.isScrollable) return
        val now = SystemClock.uptimeMillis()
        val inBurst = now - lastScrollEventTime < SCROLL_BURST_MS
        lastScrollEventTime = now

        var forward = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val delta = if (event.scrollDeltaY != 0) event.scrollDeltaY else event.scrollDeltaX
            if (delta < -1) forward = false
        }
        val step = describe(StepType.SCROLL, pkg, event).copy(text = "", desc = "", forward = forward)
        val last = recorded.lastOrNull()
        if (last != null && last.type == StepType.SCROLL && last.sameTarget(step) && last.forward == forward) {
            replaceLast(if (inBurst) last else last.copy(count = last.count + 1))
            return
        }
        if (inBurst && last?.type == StepType.SCROLL) return
        addStep(step)
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (mode == Mode.PLAYING && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == KeyEvent.ACTION_UP) stopPlayback()
            return true
        }
        if (mode == Mode.RECORDING && event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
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
        handler.removeCallbacksAndMessages(null)
        if (::bar.isInitialized) bar.hide()
        mode = Mode.IDLE
    }

    private fun rootsFor(pkg: String): List<AccessibilityNodeInfo> {
        val roots = windows.mapNotNull { it.root }.filter { it.packageName?.toString() != packageName }
        if (pkg.isEmpty()) return roots.ifEmpty { listOfNotNull(rootInActiveWindow) }
        return roots.filter { it.packageName?.toString() == pkg }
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

    private fun distance(node: AccessibilityNodeInfo, target: Rect): Double {
        if (target.isEmpty) return 0.0
        val r = Rect().also { node.getBoundsInScreen(it) }
        return hypot((r.exactCenterX() - target.exactCenterX()).toDouble(), (r.exactCenterY() - target.exactCenterY()).toDouble())
    }

    private fun findTarget(step: Step): AccessibilityNodeInfo? {
        val roots = rootsFor(step.pkg)
        if (roots.isEmpty()) return null
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        if (step.viewId.isNotEmpty()) {
            roots.forEach { candidates += it.findAccessibilityNodeInfosByViewId(step.viewId) }
        }
        val needsTextSearch = step.text.isNotEmpty() && candidates.none { labelEquals(it, step.text) }
        if (needsTextSearch) roots.forEach { candidates += it.findAccessibilityNodeInfosByText(step.text) }
        if (candidates.isEmpty() && step.desc.isNotEmpty()) {
            roots.forEach { root -> candidates += collect(root) { labelEquals(it, step.desc) } }
        }
        return candidates
            .filter { it.isVisibleToUser }
            .minByOrNull { node ->
                var score = distance(node, step.bounds)
                if (step.text.isNotEmpty() && !labelEquals(node, step.text)) score += 5000
                if (step.desc.isNotEmpty() && !labelEquals(node, step.desc)) score += 2000
                score
            }
    }

    private fun findEditable(step: Step): AccessibilityNodeInfo? {
        val roots = rootsFor(step.pkg)
        if (step.viewId.isNotEmpty()) {
            roots.flatMap { it.findAccessibilityNodeInfosByViewId(step.viewId) }
                .filter { it.isEditable && it.isVisibleToUser }
                .minByOrNull { distance(it, step.bounds) }
                ?.let { return it }
        }
        roots.firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
            ?.takeIf { it.isEditable }
            ?.let { return it }
        return roots.flatMap { root -> collect(root) { it.isEditable && it.isVisibleToUser } }
            .minByOrNull { distance(it, step.bounds) }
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

    private fun tap(x: Float, y: Float, long: Boolean, done: (Boolean) -> Unit) {
        val path = Path().apply { moveTo(x.coerceAtLeast(1f), y.coerceAtLeast(1f)) }
        gesture(GestureDescription.StrokeDescription(path, 0, if (long) 900L else 60L), done)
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

        private fun waitForApp(pkg: String, deadline: Long) {
            when {
                rootInActiveWindow?.packageName?.toString() == pkg -> later(800) { advance(true) }
                now() < deadline -> later(POLL_MS) { waitForApp(pkg, deadline) }
                else -> advance(false)
            }
        }

        private fun click(step: Step, deadline: Long, wentHome: Boolean = false) {
            // Home screen taps (widgets like the Google search bar) need the home screen to be showing.
            if (step.pkg in launcherPkgs && !wentHome && rootsFor(step.pkg).isEmpty()) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                later(900) { click(step, deadline + 900, wentHome = true) }
                return
            }
            val long = step.type == StepType.LONG_CLICK
            val node = if (step.hasIdentity) findTarget(step) else null
            when {
                node != null -> clickNode(node, long) { advance(true) }
                step.hasIdentity && now() < deadline -> later(POLL_MS) { click(step, deadline, wentHome = true) }
                step.bounds.isEmpty -> advance(false)
                else -> tap(step.bounds.exactCenterX(), step.bounds.exactCenterY(), long) { ok ->
                    advance(ok && !step.hasIdentity)
                }
            }
        }

        /**
         * Taps like a real finger first. Some controls (Google's search bar, for one) accept the accessibility
         * "click" command and then do nothing, but always respond to a real touch.
         */
        private fun clickNode(node: AccessibilityNodeInfo, long: Boolean, done: () -> Unit) {
            val point = tapPoint(node)
            if (point == null) {
                performClickAction(node, long)
                done()
                return
            }
            tap(point.x, point.y, long) { ok ->
                if (!ok) performClickAction(node, long)
                done()
            }
        }

        private fun type(step: Step, deadline: Long) {
            val node = findEditable(step)
            when {
                node != null -> {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.input)
                    }
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    advance(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
                }
                now() < deadline -> later(POLL_MS) { type(step, deadline) }
                else -> advance(false)
            }
        }

        private fun enter(step: Step, deadline: Long) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                advance(false)
                return
            }
            val node = rootsFor(step.pkg).firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
            when {
                node != null -> advance(node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id))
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
