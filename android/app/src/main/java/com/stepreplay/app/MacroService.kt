package com.stepreplay.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.ActivityOptions
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Region
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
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
        /** How long a run waits for the person to pick which copy of a cloned app the task uses. */
        private const val COPY_CHOICE_MS = 60_000L
        private const val POLL_MS = 300L
        private const val SCROLL_BURST_MS = 700L
        private const val SCROLL_STEP_INTERVAL_MS = 750L
        private const val START_RECORDING_GRACE_MS = 650L
        private const val LONG_PRESS_THRESHOLD_MS = 450L
        private const val MAX_HOLD_MS = 3000L
        private const val GOOGLE_APP = "com.google.android.googlequicksearchbox"
        private const val LAYOUT_SETTLE_MS = 900L
        private const val LINK_POLL_MS = 500L
        private const val LINK_POLLS = 8
        private const val SEEK_AFTER_MS = 2000L
        private const val SEEK_SETTLE_MS = 700L
        private const val MAX_SEEKS = 30
        private const val MAX_FAST_SEEKS = 150
        private const val FAST_SEEK_SETTLE_MS = 350L
        private const val MAX_JUMP_MOVES = 400
        private const val JUMP_MOVE_MS = 150L
        private const val ENTER_CHECK_MS = 900L
        private const val MIN_PAUSE_MS = 120L
        /** The shortest pause before a step on replay at 1x, so a screen has a moment to react to the step before. */
        private const val MIN_STEP_GAP_MS = 350L
        /** How long the screen gets to settle after the steps before an insertion point, before recording starts. */
        private const val INSERT_START_DELAY_MS = 1200L
        /** Longest pause kept before the first step recorded into an existing task. */
        private const val INSERT_FIRST_GAP_MS = 1500L
        /** Long pauses are waited out in ticks this long, so the bar can count down and a speed change applies at once. */
        private const val WAIT_TICK_MS = 1000L
        /** Pauses at least this long show the time left on the bar, so a long wait doesn't look stuck. */
        private const val COUNTDOWN_FROM_MS = 3000L
        /** How often a found element is re-measured before tapping, until it stops moving (screens slide in). */
        private const val SETTLE_CHECK_MS = 120L
        private const val MAX_SETTLE_CHECKS = 12
        /** How many times an element that vanished while settling is looked up again before tapping anyway. */
        private const val MAX_REGRABS = 4
        private const val TAP_MS = 80L
        /** A tap this soon after a tap on the same thing is a repeat (a double tap, or a tap on a slow screen). */
        private const val REPEAT_TAP_MS = 1500L
        /** How long the bar and full-screen touch layer are see-through before a touch caught while recording is sent on. */
        private const val RECORD_SETTLE_MS = 150L
        /** The same wait while a task runs, when only the small bar is on screen. */
        private const val PLAY_SETTLE_MS = 60L
        /**
         * A touch caught this soon after Replay sent one, on the same spot, is that touch landing back on the touch
         * layer (it wasn't see-through yet), not a new tap.
         */
        private const val ECHO_WINDOW_MS = 500L
        private const val ECHO_SLOP_PX = 3f
        /** Each new try at sending a touch that landed back on the layer waits this much longer. */
        private const val ECHO_RESEND_MS = 250L
        private const val MAX_ECHO_RESENDS = 4
        /** Turns the layers back on if Android never reports a sent touch as done. */
        private const val GESTURE_FAILSAFE_MS = 2000L
        /** In tasks recorded before 1.13, a tap this soon after the last one, on the same spot, is a copy of it. */
        private const val ECHO_BURST_MS = 600L
        private const val ECHO_BURST_SLOP_PX = 2f
private const val TAP_REACTION_MS = 1200L
private const val TAP_REACTION_POLL_MS = 150L
/** Words phones put on the second copy of an app: "(Clone)", "Dual", "Parallel", "Twin", "Work", "(2)". */
private val COPY_NAME = Regex("(?i)\\b(clone|cloned|dual|parallel|twin|second|work)\\b|\\(2\\)|\\s2$|क्लोन")
        private val ENTER_KEY_LABELS = setOf("enter", "return", "search", "go", "done", "send", "next", "submit", "↵", "⏎")
        /** Where Chrome and Android WebViews (the Google app's results too) put the address a link points to. */
        private const val TARGET_URL_KEY = "AccessibilityNodeInfo.targetUrl"
        private const val OFFSCREEN_KEY = "AccessibilityNodeInfo.offscreen"
        private const val LINK_CHECK_MS = 1500L
        private val URL_BAR_IDS = listOf("url_bar", "location_bar_edit_text", "mozac_browser_toolbar_url_view", "url_field")
        private val HOST_PATTERN = Regex("^[\\w-]+(\\.[\\w-]+)+(:\\d+)?([/?#].*)?$")
        private const val SYSTEM_UI = "com.android.systemui"
        /** System/OEM packages that render pop-up window controls, edge panels, smart sidebars, and freeform chrome. */
        private val OEM_CHROME_PKGS = setOf(
            SYSTEM_UI,
            "com.samsung.android.app.cocktailbarservice",
            "com.samsung.android.multiwindow",
            "com.oplus.smartsidebar",
            "com.coloros.smartsidebar",
            "com.oplus.exsystemservice",
            "com.coloros.floatassistant",
            "com.oplus.floatassistant",
            "com.motorola.freeform",
            "com.motorola.sidebar",
            "com.motorola.edgeassistant",
        )
        /** Android WindowConfiguration.WINDOWING_MODE_FREEFORM, used via safe reflection when launching pop-up apps. */
        private const val WINDOWING_MODE_FREEFORM = 5
        /** Wait after a window move/resize drag so the OEM animation settles before checking bounds or running the next step. */
        private const val DRAG_SETTLE_MS = 500L
        /** Debounce for passive pop-up move/resize detection when Tap capture is turned off. */
        private const val PASSIVE_RESIZE_SETTLE_MS = 650L
        private const val MIN_WINDOW_CHANGE_DP = 16
        private const val EDGE_GRAB_DP = 44
        private const val MAX_PATH_POINTS = 16
        /** Android 13+ shows what was just copied in a small preview, cut to this many characters. */
        private const val CLIP_PREVIEW_MAX = 500
        /** How long after Clip > Paste or a menu's Paste button the box's change counts as that paste. */
        private const val PASTE_EXPECTED_MS = 2500L
        /** How long after a tap on a copy button the clipboard is read, once the app has copied. */
        private const val COPY_SETTLE_MS = 700L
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
    private var browserPkgs = emptySet<String>()
    private var captureTouches = true
    private var keyboardTop: Int? = null
    private var lastLayoutChangeAt = 0L
    private var lastActionAt = 0L
    private var warnedPassword = false
    private var warnedUnlocatable = false
    private var ignoreClicksUntil = 0L
    private var ignoreScrollUntil = 0L
    private var player: Player? = null

    /** What the clipboard holds as far as Replay can tell while recording, so pasting it is recorded as a paste. */
    private var knownClip: String? = null
    private var knownClipAt = 0L
    /** Until when the next change in a text box is a paste (Clip > Paste, or the Paste button of a long-press menu). */
    private var pasteExpectedUntil = 0L
    private var lastPreviewCheck = 0L

    /** A part of a box's text that was pasted from the clipboard, starting at [start]. */
    private class Pasted(var start: Int, val text: String)
    /** The text of a box typed into while recording, and where clipboard pastes sit in it. */
    private class BoxText(var text: String, val pastes: MutableList<Pasted> = mutableListOf())
    private val boxTexts = mutableMapOf<String, BoxText>()
    private class TextEdit(val from: Int, val removed: Int, val added: String)

    /** A touch caught while recording and sent on to the app, kept briefly in case it lands back on the touch layer. */
    private class SentTouch(
        val path: Path,
        val start: PointF,
        val durationMs: Long,
        val isTap: Boolean,
        val long: Boolean,
        val displayId: Int = Display.DEFAULT_DISPLAY,
    ) {
        var sentAt = 0L
        var resends = 0
    }
    private val sentTouches = mutableListOf<SentTouch>()

    /** Snapshot of a visible application window (main screen or pop-up), used to detect moves, resizes and focus shifts. */
    private data class WindowSnapshot(
        val id: Int,
        val pkg: String,
        val bounds: Rect,
        val isPopup: Boolean,
        val displayId: Int,
    )

    /**
     * Corrects an OEM accessibility bug (ColorOS / Realme UI Flexible Windows and some One UI / freeform builds) where
     * node.getBoundsInScreen returns virtual unscaled or window-local coordinates instead of real screen pixels.
     */
    private class WindowTransform(
        val srcLeft: Int,
        val srcTop: Int,
        val dstLeft: Int,
        val dstTop: Int,
        val scaleX: Float,
        val scaleY: Float,
        val isIdentity: Boolean,
    ) {
        fun map(rect: Rect): Rect {
            if (isIdentity || rect.isEmpty) return Rect(rect)
            return Rect(
                (dstLeft + (rect.left - srcLeft) * scaleX).toInt(),
                (dstTop + (rect.top - srcTop) * scaleY).toInt(),
                (dstLeft + (rect.right - srcLeft) * scaleX).toInt(),
                (dstTop + (rect.bottom - srcTop) * scaleY).toInt(),
            )
        }

        companion object {
            val IDENTITY = WindowTransform(0, 0, 0, 0, 1f, 1f, true)
        }
    }

    /** True when the current recording started without going Home (preserving open pop-up + main screen windows). */
    private var recordingStayOnScreen = false
    /** Packages of currently visible app windows, so switching focus between pop-up and main screen never fakes a launch. */
    private val visibleAppPkgs = mutableSetOf<String>()
    /** Last settled bounds of visible app windows while recording. */
    private val settledAppWindows = mutableMapOf<Int, WindowSnapshot>()
    /** Starting bounds of a pop-up window being moved/resized live while Tap capture is off. */
    private val passiveResizeOrigin = mutableMapOf<Int, WindowSnapshot>()
    private var pendingDragCheckUntil = 0L
    private var lastDragRecordedAt = 0L
    private val passiveResizeCommit = Runnable { commitPassiveResizes() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        bar = FloatingBar(this)
        refreshPackageSets()
        notifyListeners()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::bar.isInitialized) bar.clampToScreen()
        if (mode == Mode.RECORDING) onWindowsChanged()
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
        ignoredPkgs = keyboards.toSet() + OEM_CHROME_PKGS + packageName
        val browse = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        browserPkgs = packageManager.queryIntentActivities(browse, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
            .toSet()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** Interactive windows across all displays on Android 11+, falling back to the default display on older Android. */
    private fun allWindows(): List<AccessibilityWindowInfo> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val byDisplay = runCatching { windowsOnAllDisplays }.getOrNull()
            if (byDisplay != null && byDisplay.size() > 0) {
                val out = ArrayList<AccessibilityWindowInfo>()
                for (i in 0 until byDisplay.size()) {
                    byDisplay.valueAt(i)?.let(out::addAll)
                }
                if (out.isNotEmpty()) return out
            }
        }
        return windows
    }

    private fun windowDisplayId(window: AccessibilityWindowInfo?): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window?.displayId ?: Display.DEFAULT_DISPLAY
        else Display.DEFAULT_DISPLAY

    private fun isFullScreenRect(r: Rect, screen: Rect): Boolean =
        r.width() >= screen.width() * 0.94f && r.height() >= screen.height() * 0.80f

    /**
     * True for a floating / pop-up / freeform / split app window (Samsung Pop-up view, Realme Flexible Window,
     * Motorola Freeform), while leaving out in-app AlertDialogs drawn over a full-screen window of the same app.
     */
    private fun isPopupWindow(
        window: AccessibilityWindowInfo,
        all: List<AccessibilityWindowInfo> = allWindows(),
    ): Boolean {
        if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return false
        val pkg = window.root?.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == packageName || pkg in ignoredPkgs || pkg in launcherPkgs) return false
        val r = Rect().also(window::getBoundsInScreen)
        val screen = screenRect()
        if (r.width() < dp(60) || r.height() < dp(60)) return false
        if (isFullScreenRect(r, screen)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && window.isInPictureInPictureMode) return true
        if (window.parent != null) return false
        val hasFullScreenSamePkg = all.any { other ->
            other.id != window.id &&
                other.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                other.root?.packageName?.toString() == pkg &&
                isFullScreenRect(Rect().also(other::getBoundsInScreen), screen)
        }
        return !hasFullScreenSamePkg
    }

    /** True when another app is currently open in a floating/pop-up window on screen. */
    fun hasOpenPopupWindow(): Boolean {
        val all = allWindows()
        return all.any { isPopupWindow(it, all) }
    }

    /** Whether [macro] starts each round from the Home screen instead of keeping open windows & pop-ups in place. */
    fun willGoHomeOnStart(macro: Macro): Boolean = when (macro.startMode) {
        StartMode.HOME -> true
        StartMode.CURRENT -> false
        else -> {
            val first = macro.steps.firstOrNull { it.type != StepType.WAIT }
            when {
                first == null -> false
                first.inPopup || first.type == StepType.DRAG -> false
                first.type == StepType.LAUNCH_APP && first.fresh -> true
                first.pkg in launcherPkgs -> true
                macro.steps.none { it.inPopup || it.type == StepType.DRAG } -> true
                else -> false
            }
        }
    }

    private fun snapshotAppWindows(): List<WindowSnapshot> {
        val all = allWindows()
        return all
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { it.layer }
            .mapNotNull { w ->
                val pkg = w.root?.packageName?.toString().orEmpty()
                if (pkg.isEmpty() || pkg == packageName || pkg in ignoredPkgs || pkg in launcherPkgs) return@mapNotNull null
                val r = Rect().also(w::getBoundsInScreen)
                if (r.isEmpty) return@mapNotNull null
                WindowSnapshot(w.id, pkg, r, isPopupWindow(w, all), windowDisplayId(w))
            }
    }

    /** The topmost pop-up window containing or bordering (x, y), including its top drag handle and resize corners. */
    private fun popupWindowNear(x: Int, y: Int, marginPx: Int = dp(EDGE_GRAB_DP)): WindowSnapshot? {
        val extraTop = dp(24)
        return snapshotAppWindows()
            .filter { it.isPopup }
            .firstOrNull { snap ->
                x in (snap.bounds.left - marginPx)..(snap.bounds.right + marginPx) &&
                    y in (snap.bounds.top - marginPx - extraTop)..(snap.bounds.bottom + marginPx)
            }
    }

    private fun liveWindowFor(pkg: String, preferPopup: Boolean?): AccessibilityWindowInfo? {
        if (pkg.isEmpty()) return null
        val all = allWindows()
        val matching = all
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() == pkg }
            .sortedByDescending { it.layer }
        if (matching.isEmpty()) return null
        if (preferPopup != null) {
            matching.firstOrNull { isPopupWindow(it, all) == preferPopup }?.let { return it }
        }
        return matching.first()
    }

    private fun transformFor(window: AccessibilityWindowInfo?): WindowTransform {
        if (window == null || window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return WindowTransform.IDENTITY
        val winRect = Rect().also(window::getBoundsInScreen)
        if (winRect.isEmpty) return WindowTransform.IDENTITY
        val screen = screenRect()
        if (isFullScreenRect(winRect, screen)) return WindowTransform.IDENTITY
        val root = runCatching { window.root }.getOrNull() ?: return WindowTransform.IDENTITY
        val rootRect = Rect().also(root::getBoundsInScreen)
        if (rootRect.isEmpty || rootRect.width() <= 0 || rootRect.height() <= 0) return WindowTransform.IDENTITY
        val inside = rootRect.left >= winRect.left - 16 && rootRect.top >= winRect.top - 16 &&
            rootRect.right <= winRect.right + 16 && rootRect.bottom <= winRect.bottom + 16
        if (inside) return WindowTransform.IDENTITY
        val nearOrigin = abs(rootRect.left) <= 24 && abs(rootRect.top) <= 120
        if (nearOrigin && abs(rootRect.width() - winRect.width()) <= 24 && abs(rootRect.height() - winRect.height()) <= 100) {
            val dstTop = winRect.bottom - rootRect.height()
            return WindowTransform(rootRect.left, rootRect.top, winRect.left, dstTop, 1f, 1f, false)
        }
        val sx = winRect.width().toFloat() / rootRect.width().toFloat()
        val sy = winRect.height().toFloat() / rootRect.height().toFloat()
        if (sx in 0.15f..3.0f && sy in 0.15f..3.0f) {
            return WindowTransform(rootRect.left, rootRect.top, winRect.left, winRect.top, sx, sy, false)
        }
        return WindowTransform.IDENTITY
    }

    /** True screen-pixel bounds of [node], correcting OEM unscaled/untranslated pop-up window coordinates. */
    private fun nodeBounds(node: AccessibilityNodeInfo, transform: WindowTransform? = null): Rect {
        val raw = Rect().also(node::getBoundsInScreen)
        val tf = transform ?: transformFor(runCatching { node.window }.getOrNull())
        return tf.map(raw)
    }

    /** The bounds of [node]'s own window (so pop-up checks measure against the pop-up, not the full phone screen). */
    private fun windowAreaRect(node: AccessibilityNodeInfo): Rect {
        val win = runCatching { node.window }.getOrNull()
        val r = if (win != null) Rect().also(win::getBoundsInScreen) else Rect()
        return if (!r.isEmpty) r else screenRect()
    }

    private fun statusBarInset(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val top = runCatching {
                getSystemService(WindowManager::class.java)?.currentWindowMetrics?.windowInsets
                    ?.getInsets(WindowInsets.Type.statusBars())?.top
            }.getOrNull() ?: 0
            if (top > 0) return top
        }
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id != 0) runCatching { resources.getDimensionPixelSize(id) }.getOrDefault(dp(28)) else dp(28)
    }

    private fun scalePointToScreen(rawX: Float, rawY: Float, fromW: Int, fromH: Int): PointF {
        val screen = screenRect()
        val rescale = fromW > 0 && fromW != screen.width()
        val x = if (rescale) rawX * screen.width() / fromW.toFloat() else rawX
        val y = if (rescale && fromH > 0) rawY * screen.height() / fromH.toFloat() else rawY
        return clampToScreen(PointF(x, y), screen)
    }

    private fun scaleRectToScreen(rect: Rect, fromW: Int, fromH: Int): Rect {
        if (rect.isEmpty) return Rect()
        val screen = screenRect()
        val rescale = fromW > 0 && fromW != screen.width()
        if (!rescale) return Rect(rect)
        val sx = screen.width() / fromW.toFloat()
        val sy = if (fromH > 0) screen.height() / fromH.toFloat() else sx
        return Rect(
            (rect.left * sx).toInt(),
            (rect.top * sy).toInt(),
            (rect.right * sx).toInt(),
            (rect.bottom * sy).toInt(),
        )
    }

    private fun clampToScreen(p: PointF, screen: Rect): PointF = PointF(
        p.x.coerceIn(1f, (screen.width() - 1f).coerceAtLeast(1f)),
        p.y.coerceIn(1f, (screen.height() - 1f).coerceAtLeast(1f)),
    )

    /**
     * Maps a recorded point from [fromWin] onto the live window [toWin]. With [edgeAnchored], points near a window's
     * edges or corners (drag handles, resize corners, caption buttons) stay anchored at the same pixel offset from that
     * edge even when the pop-up has been scaled much larger or smaller.
     */
    private fun mapPointBetweenWindows(
        x: Float,
        y: Float,
        fromWin: Rect,
        toWin: Rect,
        edgeAnchored: Boolean,
    ): PointF {
        if (fromWin.isEmpty || toWin.isEmpty || fromWin == toWin) return PointF(x, y)
        val outside = x < fromWin.left || x > fromWin.right || y < fromWin.top || y > fromWin.bottom
        if (edgeAnchored || outside) {
            val margin = dp(32).toFloat()
            val outX = when {
                x <= fromWin.left + margin -> toWin.left + (x - fromWin.left)
                x >= fromWin.right - margin -> toWin.right + (x - fromWin.right)
                else -> toWin.left + toWin.width() * ((x - fromWin.left) / fromWin.width().toFloat())
            }
            val outY = when {
                y <= fromWin.top + margin -> toWin.top + (y - fromWin.top)
                y >= fromWin.bottom - margin -> toWin.bottom + (y - fromWin.bottom)
                else -> toWin.top + toWin.height() * ((y - fromWin.top) / fromWin.height().toFloat())
            }
            return PointF(outX, outY)
        }
        val relX = ((x - fromWin.left) / fromWin.width().toFloat()).coerceIn(0f, 1f)
        val relY = ((y - fromWin.top) / fromWin.height().toFloat()).coerceIn(0f, 1f)
        return PointF(toWin.left + toWin.width() * relX, toWin.top + toWin.height() * relY)
    }

    private fun mapRectBetweenWindows(rect: Rect, fromWin: Rect, toWin: Rect): Rect {
        if (rect.isEmpty || fromWin.isEmpty || toWin.isEmpty || fromWin == toWin) return Rect(rect)
        val sx = toWin.width().toFloat() / fromWin.width().toFloat()
        val sy = toWin.height().toFloat() / fromWin.height().toFloat()
        return Rect(
            (toWin.left + (rect.left - fromWin.left) * sx).toInt(),
            (toWin.top + (rect.top - fromWin.top) * sy).toInt(),
            (toWin.left + (rect.right - fromWin.left) * sx).toInt(),
            (toWin.top + (rect.bottom - fromWin.top) * sy).toInt(),
        )
    }

    /** Where [step]'s recorded bounds sit on screen right now, adjusted for any pop-up window move or scaling. */
    private fun expectedBounds(step: Step): Rect {
        if (step.bounds.isEmpty) return Rect()
        val targetPkg = step.winPkg.ifEmpty { step.pkg }
        if (!step.winBounds.isEmpty && targetPkg.isNotEmpty()) {
            val curWin = liveWindowFor(targetPkg, step.windowPreference)
            if (curWin != null) {
                val curRect = Rect().also(curWin::getBoundsInScreen)
                if (!curRect.isEmpty) return mapRectBetweenWindows(step.bounds, step.winBounds, curRect)
            }
        }
        return scaleRectToScreen(step.bounds, step.screenW, step.screenH)
    }

    private fun encodePath(points: List<PointF>): String {
        if (points.size <= 2) return ""
        val sampled = if (points.size <= MAX_PATH_POINTS) {
            points
        } else {
            val lastIdx = points.lastIndex
            (0 until MAX_PATH_POINTS).map { i ->
                points[(i * lastIdx) / (MAX_PATH_POINTS - 1)]
            }
        }
        return sampled.joinToString(";") { "${it.x.toInt()},${it.y.toInt()}" }
    }

    private fun decodePath(encoded: String): List<PointF> {
        if (encoded.isBlank()) return emptyList()
        return encoded.split(';').mapNotNull { token ->
            val parts = token.split(',')
            if (parts.size != 2) null
            else {
                val x = parts[0].toFloatOrNull()
                val y = parts[1].toFloatOrNull()
                if (x != null && y != null) PointF(x, y) else null
            }
        }
    }

    /** Launch options requesting freeform / pop-up bounds when a task opens an app directly as a pop-up window. */
    private fun popupLaunchOptions(step: Step): Bundle? {
        if (!step.inPopup) return null
        val screen = screenRect()
        val launchRect = if (!step.winBounds.isEmpty) {
            scaleRectToScreen(step.winBounds, step.screenW, step.screenH)
        } else {
            val w = (screen.width() * 0.72f).toInt()
            val h = (screen.height() * 0.56f).toInt()
            val l = (screen.width() - w) / 2
            val t = (screen.height() - h) / 3
            Rect(l, t, l + w, t + h)
        }
        return runCatching {
            val options = ActivityOptions.makeBasic()
            options.setLaunchBounds(launchRect)
            runCatching {
                ActivityOptions::class.java
                    .getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                    .invoke(options, WINDOWING_MODE_FREEFORM)
            }
            options.toBundle()
        }.getOrNull()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    // ---------------------------------------------------------------- Recording

    /** Where new steps go in an existing task: before the step at [at] (its step count to add them at the end). */
    private class Insertion(val macroId: String, val at: Int)

    /** Set while recording steps that will be added into an existing task instead of saved as a new one. */
    private var insertion: Insertion? = null

    /** Set while the steps before an insertion point play, so recording starts right where they leave the phone. */
    private var pendingInsertion: Insertion? = null

    /**
     * Records new steps into [macro] before its step at [at]. The steps before that point play first, so the phone is
     * on the same screen it would be on at that moment of the task, then recording starts from there.
     */
    fun recordInto(macro: Macro, at: Int) {
        if (mode != Mode.IDLE) return
        val point = at.coerceIn(0, macro.steps.size)
        if (point == 0) {
            startRecording(Insertion(macro.id, 0), stayOnScreen = !willGoHomeOnStart(macro))
            return
        }
        pendingInsertion = Insertion(macro.id, point)
        toast("Playing steps 1 to $point. Recording starts when they finish.")
        play(macro.copy(steps = macro.steps.take(point).toMutableList(), repeat = 1))
    }

    fun startRecording(stayOnScreen: Boolean = false) = startRecording(null, stayOnScreen = stayOnScreen)

    private fun startRecording(into: Insertion?, stayOnScreen: Boolean = false) {
        if (mode != Mode.IDLE) return
        refreshPackageSets()
        insertion = into
        recorded.clear()
        sentTouches.clear()
        val continuing = into != null && into.at > 0
        val keepScreen = continuing || stayOnScreen
        recordingStayOnScreen = stayOnScreen
        // Continuing or recording on the current screen keeps open apps and pop-ups without forcing Home.
        val openSnaps = snapshotAppWindows()
        visibleAppPkgs.clear()
        openSnaps.forEach { visibleAppPkgs += it.pkg }
        settledAppWindows.clear()
        openSnaps.forEach { settledAppWindows[it.id] = it }
        passiveResizeOrigin.clear()
        pendingDragCheckUntil = 0L
        lastDragRecordedAt = 0L
        currentPkg = if (keepScreen) foregroundPkg().orEmpty() else ""
        keyboardTop = null
        warnedPassword = false
        warnedUnlocatable = false
        // Every recording starts catching taps where the finger lands. Left off from an earlier recording, Replay only
        // gets what apps choose to report: home screen icon taps go missing, and some apps report a tap without saying
        // what was pressed, which leaves nothing to replay.
        captureTouches = true
        lastClickTime = 0L
        lastBackTime = 0L
        lastScrollEventTime = 0L
        scrollCountUpdatedAt = 0L
        lastScrollPos = -1
        lastScrollTargetKey = ""
        lastWindowChangeTime = 0L
        ignoreScrollUntil = 0L
        boxTexts.clear()
        pasteExpectedUntil = 0L
        knownClip = null
        knownClipAt = 0L
        // Replay's own screen is in front right now, the one moment Android lets it see what was copied before.
        rememberClip(readClipboard(this))
        imeVisible = isImeOpen()
        recordingStartedAt = SystemClock.uptimeMillis()
        mode = Mode.RECORDING
        if (!keepScreen) performGlobalAction(GLOBAL_ACTION_HOME)
        else if (stayOnScreen && into == null) toast("Recording on current screen (pop-ups kept)")
        lastStepTime = recordingStartedAt
        bar.show(
            getColor(R.color.record), recordingStatus(), alignEnd = false,
            actions = recordActions(), active = activeChips(),
        )
        startTouchCapture()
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
        "Tap" to { toggleTouchCapture() },
        "More" to { showMoreActions() },
        "Stop" to { stopRecording() },
    )

    private fun activeChips(): Set<String> = if (captureTouches) setOf("Tap") else emptySet()

    private fun showMoreActions() {
        bar.setActions(listOf(
            "Copy" to { startClipCapture(copy = true) },
            "Paste" to { startClipCapture(copy = false) },
            "Recents" to {
                bar.setActions(recordActions(), activeChips())
                performGlobalAction(GLOBAL_ACTION_RECENTS)
                addStep(Step(StepType.RECENTS))
            },
            "Home" to {
                bar.setActions(recordActions(), activeChips())
                performGlobalAction(GLOBAL_ACTION_HOME)
                addStep(Step(StepType.HOME))
            },
            "Done" to { bar.setActions(recordActions(), activeChips()) },
        ))
    }

    private fun startClipCapture(copy: Boolean) {
        bar.setActions(recordActions(), activeChips())
        val hint = if (copy) "Tap the text you want to copy" else "Tap the text box to paste into"
        bar.showTapCatcher(hint) { x, y ->
            handler.postDelayed({ if (copy) recordCopyAt(x, y) else recordPasteAt(x, y) }, 150)
        }
    }

    private fun recordCopyAt(x: Float, y: Float) {
        if (mode != Mode.RECORDING) return
        val node = textNodeAt(x.toInt(), y.toInt())
        val pkg = node?.packageName?.toString().orEmpty()
        val value = node?.let(::copyText).orEmpty()
        if (node == null || pkg in ignoredPkgs || value.isEmpty()) {
            toast("No text was found there. Try tapping right on the words.")
            return
        }
        setClipboard(value)
        rememberClip(value)
        val anchor = runCatching { copyAnchor(node, value) }.getOrDefault("")
        addStep(describeNode(StepType.COPY, pkg, node).copy(text = "", desc = "", input = value.take(200), context = anchor))
        toast("Copied: ${value.take(40)}")
    }

    /** The words a copy takes from an element: its own text, or its spoken label. Never a password or a hint. */
    private fun copyText(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return ""
        val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
        val own = if (showingHint) "" else node.text?.toString().orEmpty().trim()
        return own.ifEmpty { node.contentDescription?.toString().orEmpty().trim() }
    }

    /**
     * The words right under a finger at (x, y): the smallest element there showing text of its own. A page or a big
     * container never counts, since its "first text" is just whatever sits at the top of it.
     */
    private fun textNodeAt(x: Int, y: Int): AccessibilityNodeInfo? {
        val win = topWindowAt(x, y) ?: return null
        val root = win.root ?: return null
        return smallestTextNode(root, transformFor(win)) { it.contains(x, y) }
    }

    private fun smallestTextNode(
        root: AccessibilityNodeInfo,
        transform: WindowTransform = transformFor(runCatching { root.window }.getOrNull()),
        where: (Rect) -> Boolean,
    ): AccessibilityNodeInfo? {
        return collect(root) { n ->
            n.isVisibleToUser && copyText(n).isNotEmpty() && !coversHalfWindow(n, transform) &&
                nodeBounds(n, transform).let { !it.isEmpty && where(it) }
        }.minByOrNull { nodeBounds(it, transform).let { r -> r.width().toLong() * r.height() } }
    }

    /**
     * Fixed words next to the copied text (like "Your code" beside a code), looked for again when the task runs so
     * it copies the same thing, not whatever happens to be at that spot on the page this time.
     */
    private fun copyAnchor(node: AccessibilityNodeInfo, value: String): String {
        val area = windowAreaRect(node)
        val limit = area.width().toLong() * area.height() / 4
        val tf = transformFor(runCatching { node.window }.getOrNull())
        var current = node.parent
        var depth = 0
        while (current != null && depth < 6) {
            val r = nodeBounds(current, tf)
            if (r.width().toLong() * r.height() > limit) break
            collect(current, limit = 300) { it.isVisibleToUser }
                .map(::copyText)
                .firstOrNull { t -> t.length in 2..80 && !t.contains(value) && !value.contains(t) }
                ?.let { return it }
            current = current.parent
            depth++
        }
        return ""
    }

    /** True when [label] (a copy step's fixed words) sits next to [node], within the same small area. */
    private fun hasAnchorNear(node: AccessibilityNodeInfo, label: String): Boolean {
        val area = windowAreaRect(node)
        val limit = area.width().toLong() * area.height() / 4
        val tf = transformFor(runCatching { node.window }.getOrNull())
        var current = node.parent
        var depth = 0
        while (current != null && depth < 6) {
            val r = nodeBounds(current, tf)
            if (r.width().toLong() * r.height() > limit) break
            if (collect(current, limit = 300) { it.isVisibleToUser && copyText(it).equals(label, ignoreCase = true) }.isNotEmpty()) {
                return true
            }
            current = current.parent
            depth++
        }
        return false
    }

    private fun recordPasteAt(x: Float, y: Float) {
        if (mode != Mode.RECORDING) return
        val field = nodeAt(x.toInt(), y.toInt())?.let(::editableNear)
        val pkg = field?.packageName?.toString().orEmpty()
        if (field == null || pkg in ignoredPkgs) {
            toast("That is not a text box. Tap the box you want to paste into.")
            return
        }
        // The paste changes the box's text. That change is recorded as this paste (it takes over the step added here),
        // so typing more in the box afterwards keeps the pasted part as a paste.
        pasteExpectedUntil = SystemClock.uptimeMillis() + PASTE_EXPECTED_MS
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

    private fun rememberClip(text: String?) {
        if (text.isNullOrBlank()) return
        knownClip = text
        knownClipAt = SystemClock.uptimeMillis()
    }

    private val menuCopyWords by lazy {
        setOf(getString(android.R.string.copy), "copy").map { it.lowercase() }.toSet()
    }
    private val menuCutWords by lazy {
        setOf(getString(android.R.string.cut), "cut").map { it.lowercase() }.toSet()
    }
    private val pasteWords by lazy {
        setOf(getString(android.R.string.paste), getString(android.R.string.paste_as_plain_text), "paste", "paste as plain text")
            .map { it.lowercase() }.toSet()
    }

    /** "Copy", "Copy code", "Copy to clipboard", "Tap to copy": a control that puts something on the clipboard. */
    private fun isCopyLabel(label: String): Boolean {
        val word = label.trim().lowercase()
        return menuCopyWords.any { w -> word == w || word.startsWith("$w ") || word.endsWith(" $w") }
    }

    /**
     * Watches for taps that copy or paste: the Copy, Cut and Paste buttons of a long-press menu, and an app's own copy
     * buttons ("Copy code"). Knowing what was copied lets a later paste of it be recorded as a paste.
     */
    private fun noteClipboardTap(node: AccessibilityNodeInfo?) {
        if (node == null) return
        val words = (labels(node) + visibleText(node)).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        val pkg = node.packageName?.toString().orEmpty()
        when {
            words.any { it in pasteWords } -> pasteExpectedUntil = now + PASTE_EXPECTED_MS
            words.any { it in menuCutWords } -> selectedText(pkg)?.let(::rememberClip)
            words.any { it in menuCopyWords } -> selectedText(pkg)?.let(::rememberClip) ?: learnClipboardSoon(now)
            words.any(::isCopyLabel) -> learnClipboardSoon(now)
        }
    }

    /** The text selected in the app right now (what a long-press menu's Copy button copies), if Android shows it. */
    private fun selectedText(pkg: String): String? {
        if (pkg.isEmpty()) return null
        for (root in rootsFor(pkg)) {
            val selected = collect(root, limit = 1500) { n ->
                !n.isPassword && !n.text.isNullOrEmpty() && n.textSelectionStart >= 0 && n.textSelectionEnd > n.textSelectionStart
            }
            for (node in selected) {
                val text = node.text?.toString() ?: continue
                val start = node.textSelectionStart.coerceIn(0, text.length)
                val end = node.textSelectionEnd.coerceIn(start, text.length)
                text.substring(start, end).takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return null
    }

    /** Learns what a copy button just copied: from Android's "copied" preview, or by reading the clipboard. */
    private fun learnClipboardSoon(tappedAt: Long) {
        handler.postDelayed({
            if (mode != Mode.RECORDING || knownClipAt >= tappedAt) return@postDelayed
            clipboardPreview()?.let {
                rememberClip(it)
                return@postDelayed
            }
            // Taking focus would close the keyboard, so the clipboard is only read this way while it is down.
            if (keyboardShowing()) return@postDelayed
            bar.readClipboardWithFocus { text ->
                if (mode == Mode.RECORDING && knownClipAt < tappedAt) rememberClip(text)
            }
        }, COPY_SETTLE_MS)
    }

    /** The copied text in Android's "copied" preview at the bottom of the screen (Android 13 and later), if showing. */
    private fun clipboardPreview(): String? = allWindows().asSequence()
        .mapNotNull { it.root }
        .filter { it.packageName?.toString() == SYSTEM_UI }
        .flatMap { it.findAccessibilityNodeInfosByViewId("$SYSTEM_UI:id/text_preview").asSequence() }
        .firstOrNull { it.isVisibleToUser }
        ?.text?.toString()
        ?.takeIf { it.isNotBlank() && !it.equals("copied", ignoreCase = true) }

    private fun checkClipboardPreview() {
        val now = SystemClock.uptimeMillis()
        if (now - lastPreviewCheck < 300L) return
        lastPreviewCheck = now
        // The preview is cut short for long text, so a full copy already known starts with it.
        clipboardPreview()?.takeIf { knownClip?.startsWith(it) != true }?.let(::rememberClip)
    }

    fun stopRecording() {
        if (mode != Mode.RECORDING) return
        handler.removeCallbacks(passiveResizeCommit)
        passiveResizeOrigin.clear()
        // A link whose address hasn't been read yet gets one last try while the page is still on screen.
        for (i in recorded.indices) {
            val step = recorded[i]
            if (step.type != StepType.OPEN_URL || step.input.isNotEmpty()) continue
            recorded[i] = currentUrl(step.pkg)?.let { step.copy(input = it) }
                ?: step.copy(type = StepType.LAUNCH_APP, fresh = false)
        }
        mode = Mode.IDLE
        bar.hide()
        sentTouches.clear()
        while (recorded.isNotEmpty() &&
            !recorded.last().inPopup && recorded.last().type != StepType.DRAG &&
            (recorded.last().pkg in launcherPkgs || recorded.last().type == StepType.HOME)
        ) {
            recorded.removeAt(recorded.lastIndex)
        }
        notifyListeners()
        val into = insertion
        insertion = null
        if (into != null) {
            saveInsertion(into)
            return
        }
        if (recorded.isEmpty()) {
            toast("Nothing was recorded")
            openMainScreen(null)
            return
        }
        val name = "Task " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        val startMode = if (recordingStayOnScreen) StartMode.CURRENT else StartMode.AUTO
        val macro = Macro(
            id = UUID.randomUUID().toString(),
            name = name,
            steps = recorded.toMutableList(),
            recorder = Macro.RECORDER_VERSION,
            startMode = startMode,
        )
        MacroStore.upsert(this, macro)
        openMainScreen(macro.id)
    }

    /** Splices the steps just recorded into the task they were recorded for, then reopens it in the editor. */
    private fun saveInsertion(into: Insertion) {
        val stored = MacroStore.get(this, into.macroId)
        if (stored == null) {
            toast("The task was deleted while recording")
            openMainScreen(null)
            return
        }
        if (recorded.isEmpty()) {
            toast("Nothing new was recorded")
        } else {
            val task = stored.forEditing()
            // The new steps were recorded the 1.15 way (Waits inside the next pause); in the task they keep their own.
            val added = Macro.ownGaps(recorded)
            // The first new step waits only as long as it took the screen to settle, not while recording was starting.
            added[0] = added[0].copy(delayMs = added[0].delayMs.coerceAtMost(INSERT_FIRST_GAP_MS))
            val at = into.at.coerceIn(0, task.steps.size)
            task.steps.addAll(at, added)
            MacroStore.upsert(this, task)
            toast("Added ${added.size} step(s) to ${stored.name}")
        }
        startActivity(
            Intent(this, EditorActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EditorActivity.EXTRA_MACRO_ID, into.macroId),
        )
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
        // A Wait doesn't restart the clock: the next step keeps the whole time that really passed since the step
        // before, and replay counts the Wait as part of it.
        if (step.type != StepType.WAIT) lastStepTime = now
        if (step.type != StepType.SCROLL && step.type != StepType.WAIT) lastActionAt = now
        bar.setStatus(recordingStatus())
    }

    private fun replaceLast(step: Step) {
        recorded[recorded.lastIndex] = step
        val now = SystemClock.uptimeMillis()
        if (step.type != StepType.WAIT) lastStepTime = now
        if (step.type != StepType.SCROLL && step.type != StepType.WAIT) lastActionAt = now
        bar.setStatus(recordingStatus())
    }

    private fun addWait() {
        val last = recorded.lastOrNull()
        if (last?.type == StepType.WAIT) replaceLast(last.copy(delayMs = last.delayMs + 2000))
        else addStep(Step(StepType.WAIT, delayMs = 2000))
        toast("Wait added: ${(recorded.last().delayMs / 1000)}s")
    }

    private fun recordEnter() {
        val focused = rootsFor("").firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
        if (focused == null) {
            toast("Tap a text box first, then press Enter")
            return
        }
        addStep(Step(StepType.ENTER, pkg = focused.packageName?.toString().orEmpty()))
        val before = focused.text?.toString()
        val keyboardBefore = keyboardShowing()
        if (!imeEditorAction() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        // Apps that ignore the Enter command get the keyboard's Enter key tapped instead.
        handler.postDelayed({
            if (mode == Mode.RECORDING && keyboardShowing() && !submitted(focused, before, keyboardBefore)) {
                val popupsBefore = windowIds()
                keyboardEnterPoint()?.let { p ->
                    tap(p.x, p.y, long = false) {
                        handler.postDelayed({ dismissNewPopup(popupsBefore) }, ENTER_CHECK_MS)
                    }
                }
            }
        }, ENTER_CHECK_MS)
    }

    private fun toggleTouchCapture() {
        captureTouches = !captureTouches
        if (captureTouches) {
            handler.removeCallbacks(passiveResizeCommit)
            passiveResizeOrigin.clear()
            startTouchCapture()
        } else {
            bar.hideTouchCapture()
            settledAppWindows.clear()
            snapshotAppWindows().forEach { settledAppWindows[it.id] = it }
        }
        bar.setActions(recordActions(), activeChips())
        toast(
            if (captureTouches) "Every tap and pop-up drag is recorded where you touch"
            else "Tap capture is off. Live pop-up moves & resizes are still tracked automatically.",
        )
    }

    /**
     * Adds a tap the app reported by itself (tap capture is off). Some apps, cloned apps among them, report a tap
     * without saying what was pressed or where, so replay would have nothing to find. The step is still kept, so the
     * gap shows in the step list, and tap capture comes back on so the taps after it are recorded where they land.
     */
    private fun addReportedClick(step: Step) {
        addStep(step)
        if (step.canBeLocated || warnedUnlocatable) return
        warnedUnlocatable = true
        if (!captureTouches) {
            captureTouches = true
            startTouchCapture()
            bar.setActions(recordActions(), activeChips())
        }
        toast(
            "Replay could not see what you just tapped in ${appLabel(this, step.pkg)}, so Tap is back on. " +
                "Go back and do that tap again, or record the task again.",
        )
    }

    /**
     * Some controls (Google's search bar, search suggestions and results, for example) react to a finger but never
     * report a click, so Android alone can't tell Replay they were tapped. While recording, a see-through layer
     * catches each touch, records both the element under it and its exact screen coordinates, flashes a red ring,
     * then performs the same touch on the app underneath.
     */
    private fun startTouchCapture() {
        bar.showTouchCapture(::onCapturedTouch)
        onWindowsChanged()
    }

    private fun onCapturedTouch(points: List<PointF>, durationMs: Long, downAt: Long) {
        if (mode != Mode.RECORDING || points.isEmpty()) return
        val start = points.first()
        // One of Replay's own sent touches caught by its layer: the app never got it, so it is sent again instead of
        // being recorded as another tap.
        echoOf(start, downAt)?.let {
            resend(it)
            return
        }
        val hitWin = topWindowAt(start.x.toInt(), start.y.toInt())
        val displayId = windowDisplayId(hitWin)
        val slop = ViewConfiguration.get(this).scaledTouchSlop * 2f
        val isSwipe = points.any { hypot(it.x - start.x, it.y - start.y) > slop }
        // Touches on a floating keyboard (TYPE_INPUT_METHOD) are passed through without creating bogus tap/drag steps;
        // the typed characters themselves are recorded via TYPE_VIEW_TEXT_CHANGED.
        if (hitWin?.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
            if (isSwipe) {
                forwardSwipe(points, durationMs, displayId)
            } else {
                val long = durationMs >= ViewConfiguration.getLongPressTimeout()
                val hold = if (long) durationMs.coerceIn(500L, MAX_HOLD_MS) else 0L
                passOn(
                    tapPath(start.x, start.y),
                    PointF(start.x.coerceAtLeast(1f), start.y.coerceAtLeast(1f)),
                    tapDuration(long, hold),
                    isTap = true,
                    long = long,
                    displayId = displayId,
                )
            }
            return
        }
        if (isSwipe) {
            captureSwipeOrWindowDrag(points, durationMs, hitWin, displayId)
            return
        }
        recordTouchAt(start.x, start.y, durationMs, hitWin, displayId)
    }

    /**
     * Forwards a swipe/drag and inspects whether it moved, resized (scaled bigger/smaller), maximized, minimized,
     * closed, or opened a pop-up window (or opened a sidebar/edge panel). Normal list scrolls still record via
     * TYPE_VIEW_SCROLLED, while window management gestures become [StepType.DRAG] steps so replay reproduces them.
     */
    private fun captureSwipeOrWindowDrag(
        points: List<PointF>,
        durationMs: Long,
        startWin: AccessibilityWindowInfo?,
        displayId: Int,
    ) {
        val start = points.first()
        val end = points.last()
        val screen = screenRect()
        val beforeSnaps = snapshotAppWindows()
        val beforeWinIds = allWindows().map { it.id }.toSet()
        val grabbedPopup = popupWindowNear(start.x.toInt(), start.y.toInt())
        val grabbedBorder = grabbedPopup != null && isNearWindowBorderOrHeader(start.x.toInt(), start.y.toInt(), grabbedPopup.bounds)
        val edgePx = dp(24)
        val isEdgeGesture = start.x <= edgePx || start.x >= screen.width() - edgePx ||
            start.y <= dp(36) || start.y >= screen.height() - dp(36)
        val scrollBefore = lastScrollEventTime
        val stepsCountBefore = recorded.size
        val startedAt = SystemClock.uptimeMillis()
        val clampedDur = durationMs.coerceIn(120L, 5000L)
        pendingDragCheckUntil = startedAt + clampedDur + DRAG_SETTLE_MS + 600L

        forwardSwipe(points, clampedDur, displayId)

        handler.postDelayed({
            if (mode != Mode.RECORDING) return@postDelayed
            val afterSnaps = snapshotAppWindows()
            val afterWinIds = allWindows().map { it.id }.toSet()
            val didScroll = lastScrollEventTime > scrollBefore
            val changePx = dp(MIN_WINDOW_CHANGE_DP)

            // 1. Check if an existing window (prioritizing the grabbed pop-up) moved or scaled bigger/smaller.
            val beforeByPkg = beforeSnaps.associateBy { it.pkg }
            val afterByPkg = afterSnaps.associateBy { it.pkg }
            val orderedPkgs = buildList {
                grabbedPopup?.pkg?.let(::add)
                beforeSnaps.forEach { if (it.pkg !in this) add(it.pkg) }
            }
            var changedPkg: String? = null
            var beforeRect: Rect? = null
            var afterRect: Rect? = null
            for (p in orderedPkgs) {
                val b = beforeByPkg[p] ?: continue
                val a = afterByPkg[p] ?: continue
                val movedOrResized = abs(a.bounds.left - b.bounds.left) >= changePx ||
                    abs(a.bounds.top - b.bounds.top) >= changePx ||
                    abs(a.bounds.right - b.bounds.right) >= changePx ||
                    abs(a.bounds.bottom - b.bounds.bottom) >= changePx
                if (movedOrResized) {
                    changedPkg = p
                    beforeRect = b.bounds
                    afterRect = a.bounds
                    break
                }
            }

            if (changedPkg != null && beforeRect != null && afterRect != null) {
                // Resizing a pop-up often makes its list reflow and emit a fake scroll event; drop that reflow scroll.
                if (recorded.size > stepsCountBefore &&
                    recorded.last().type == StepType.SCROLL &&
                    recorded.last().pkg == changedPkg
                ) {
                    recorded.removeAt(recorded.lastIndex)
                }
                ignoreScrollUntil = SystemClock.uptimeMillis() + 900L
                val areaBefore = beforeRect.width().toLong() * beforeRect.height()
                val areaAfter = afterRect.width().toLong() * afterRect.height()
                val wDiff = abs(afterRect.width() - beforeRect.width())
                val hDiff = abs(afterRect.height() - beforeRect.height())
                val label = when {
                    isFullScreenRect(afterRect, screen) && !isFullScreenRect(beforeRect, screen) -> "Maximize pop-up"
                    !isFullScreenRect(afterRect, screen) && isFullScreenRect(beforeRect, screen) -> "Shrink to pop-up"
                    wDiff >= changePx || hDiff >= changePx ->
                        if (areaAfter > areaBefore) "Resize pop-up (bigger)" else "Resize pop-up (smaller)"
                    else -> "Move pop-up"
                }
                addDragStep(
                    pkg = changedPkg,
                    winPkg = changedPkg,
                    points = points,
                    durationMs = clampedDur.coerceAtLeast(250L),
                    winBounds = beforeRect,
                    targetWinBounds = afterRect,
                    inPopup = true,
                    desc = label,
                )
                return@postDelayed
            }

            // 2. Check if the grabbed pop-up was minimized to a bubble or closed by dragging.
            if (grabbedPopup != null && grabbedPopup.pkg !in afterByPkg) {
                val newSystemBubble = (afterWinIds - beforeWinIds).isNotEmpty()
                val label = if (newSystemBubble) "Minimize pop-up" else "Close pop-up"
                addDragStep(
                    pkg = grabbedPopup.pkg,
                    winPkg = grabbedPopup.pkg,
                    points = points,
                    durationMs = clampedDur.coerceAtLeast(250L),
                    winBounds = grabbedPopup.bounds,
                    targetWinBounds = Rect(),
                    inPopup = true,
                    desc = label,
                )
                return@postDelayed
            }

            // 3. Check if dragging opened a brand-new pop-up window (e.g. from Smart Sidebar / Edge Panel / corner gesture).
            val openedPopup = afterSnaps.firstOrNull { a ->
                a.isPopup && beforeByPkg[a.pkg]?.isPopup != true
            }
            if (openedPopup != null) {
                visibleAppPkgs += openedPopup.pkg
                currentPkg = openedPopup.pkg
                val startPkg = startWin?.root?.packageName?.toString().orEmpty()
                addDragStep(
                    pkg = startPkg.ifEmpty { openedPopup.pkg },
                    winPkg = openedPopup.pkg,
                    points = points,
                    durationMs = clampedDur.coerceAtLeast(250L),
                    winBounds = grabbedPopup?.bounds ?: Rect(),
                    targetWinBounds = openedPopup.bounds,
                    inPopup = true,
                    desc = "Open pop-up",
                )
                return@postDelayed
            }

            // 4. Non-scroll system/edge/border drag (opening Edge Panel / Smart Sidebar / Moto Sidebar / dragging a handle).
            val newWindowOpened = (afterWinIds - beforeWinIds).isNotEmpty()
            if (!didScroll && (newWindowOpened || isEdgeGesture || grabbedBorder)) {
                val startPkg = startWin?.root?.packageName?.toString().orEmpty()
                val label = when {
                    isEdgeGesture -> "Edge swipe"
                    grabbedBorder -> "Drag pop-up"
                    else -> "Drag"
                }
                addDragStep(
                    pkg = startPkg,
                    winPkg = grabbedPopup?.pkg.orEmpty(),
                    points = points,
                    durationMs = clampedDur.coerceAtLeast(220L),
                    winBounds = grabbedPopup?.bounds ?: startWin?.let { Rect().also(it::getBoundsInScreen) } ?: Rect(),
                    targetWinBounds = Rect(),
                    inPopup = grabbedPopup != null,
                    desc = label,
                )
            }
        }, clampedDur + DRAG_SETTLE_MS)
    }

    private fun isNearWindowBorderOrHeader(x: Int, y: Int, r: Rect): Boolean {
        val edge = dp(32)
        val header = dp(48)
        val nearX = x in (r.left - edge)..(r.left + edge) || x in (r.right - edge)..(r.right + edge)
        val nearY = y in (r.top - header)..(r.top + header) || y in (r.bottom - edge)..(r.bottom + edge)
        val withinExpanded = x in (r.left - edge)..(r.right + edge) && y in (r.top - header)..(r.bottom + edge)
        return withinExpanded && (nearX || nearY)
    }

    private fun addDragStep(
        pkg: String,
        winPkg: String,
        points: List<PointF>,
        durationMs: Long,
        winBounds: Rect,
        targetWinBounds: Rect,
        inPopup: Boolean,
        desc: String,
    ) {
        val start = points.first()
        val end = points.last()
        val screen = screenRect()
        lastDragRecordedAt = SystemClock.uptimeMillis()
        lastActionAt = lastDragRecordedAt
        addStep(
            Step(
                type = StepType.DRAG,
                pkg = pkg,
                winPkg = winPkg,
                desc = desc,
                bounds = Rect(start.x.toInt() - 1, start.y.toInt() - 1, start.x.toInt() + 1, start.y.toInt() + 1),
                tapX = start.x,
                tapY = start.y,
                endX = end.x,
                endY = end.y,
                screenW = screen.width(),
                screenH = screen.height(),
                holdMs = durationMs.coerceIn(220L, 4500L),
                winBounds = Rect(winBounds),
                targetWinBounds = Rect(targetWinBounds),
                inPopup = inPopup,
                pathPoints = encodePath(points),
            ),
        )
        bar.showTapIndicator(end.x, end.y, R.color.record)
        settledAppWindows.clear()
        snapshotAppWindows().forEach { settledAppWindows[it.id] = it }
    }

    private fun recordTouchAt(
        x: Float,
        y: Float,
        durationMs: Long,
        preHitWin: AccessibilityWindowInfo? = null,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ) {
        val xi = x.toInt()
        val yi = y.toInt()
        val hitWin = preHitWin ?: topWindowAt(xi, yi)
        val hitPkg = hitWin?.root?.packageName?.toString().orEmpty()
        val long = durationMs >= ViewConfiguration.getLongPressTimeout()
        val recordedHold = if (long) durationMs.coerceIn(500L, MAX_HOLD_MS) else 0L
        val stepType = if (long) StepType.LONG_CLICK else StepType.CLICK
        val screen = screenRect()
        val spot = Rect(xi - 1, yi - 1, xi + 1, yi + 1)

        val forwardTap = {
            passOn(
                tapPath(x, y), PointF(x.coerceAtLeast(1f), y.coerceAtLeast(1f)), tapDuration(long, recordedHold),
                isTap = true, long = long, displayId = displayId,
            )
        }

        // System / OEM chrome taps: handle nav bar keys cleanly, skip notification shade, and record pop-up controls
        // (handle pill, Maximize, Minimize, Close, Sidebar, Recents) anchored to their pop-up window when present.
        if (hitPkg in OEM_CHROME_PKGS) {
            val nearPopup = popupWindowNear(xi, yi)
            val node = hitWin?.let { touchedNodeIn(it, xi, yi, WindowTransform.IDENTITY) }
            // Ignore top status bar / notification shade pulls when no pop-up sits there.
            if (hitPkg == SYSTEM_UI && yi <= statusBarInset() + dp(6) && nearPopup == null) {
                forwardTap()
                return
            }
            // Convert 3-button system nav bar taps (Back / Home / Recents) into clean global actions.
            if (hitPkg == SYSTEM_UI && nearPopup == null && yi >= screen.height() - navigationInset() - dp(12)) {
                val navTag = (node?.viewIdResourceName.orEmpty() + " " + node?.contentDescription?.toString().orEmpty()).lowercase()
                val navStep = when {
                    "recent" in navTag || "overview" in navTag -> Step(StepType.RECENTS)
                    "home" in navTag -> Step(StepType.HOME)
                    "back" in navTag -> {
                        lastBackTime = SystemClock.uptimeMillis()
                        Step(StepType.BACK)
                    }
                    else -> null
                }
                if (navStep != null) {
                    lastClickTime = SystemClock.uptimeMillis()
                    addStep(navStep)
                    bar.showTapIndicator(x, y, R.color.record)
                    ignoreClicksUntil = lastClickTime + 800L
                    forwardTap()
                    return
                }
            }
            val chromeBounds = nearPopup?.bounds ?: hitWin?.let { Rect().also(it::getBoundsInScreen) } ?: Rect()
            val step = if (node != null) {
                val described = describeNode(stepType, hitPkg, node, tapX = x, tapY = y, holdMs = recordedHold)
                val base = if (described.hasIdentity) described else described.copy(bounds = spot)
                base.copy(
                    pkg = hitPkg,
                    winPkg = nearPopup?.pkg.orEmpty(),
                    winBounds = chromeBounds,
                    inPopup = nearPopup != null,
                )
            } else {
                Step(
                    type = stepType,
                    pkg = hitPkg,
                    winPkg = nearPopup?.pkg.orEmpty(),
                    bounds = spot,
                    tapX = x,
                    tapY = y,
                    screenW = screen.width(),
                    screenH = screen.height(),
                    holdMs = recordedHold,
                    winBounds = chromeBounds,
                    inPopup = nearPopup != null,
                )
            }
            lastClickTime = SystemClock.uptimeMillis()
            addStep(step)
            bar.showTapIndicator(x, y, R.color.record)
            ignoreClicksUntil = lastClickTime + recordedHold + 1000L
            forwardTap()
            return
        }

        val tf = transformFor(hitWin)
        val node = if (hitWin != null) touchedNodeIn(hitWin, xi, yi, tf) else touchedNode(xi, yi)
        // Before the touch reaches the app: a menu's Copy button clears the selection it copies.
        noteClipboardTap(node)
        val pkg = node?.packageName?.toString().orEmpty()
        val hitWinRect = hitWin?.let { Rect().also(it::getBoundsInScreen) } ?: Rect()
        val hitInPopup = hitWin != null && isPopupWindow(hitWin)
        val step = if (node != null && pkg.isNotEmpty() && pkg !in ignoredPkgs) {
            val described = describeNode(stepType, pkg, node, tapX = x, tapY = y, holdMs = recordedHold)
            // With no label or ID to look for, replay can only use the position, so keep the exact spot touched.
            val base = if (described.hasIdentity) described else described.copy(bounds = spot)
            if (base.winBounds.isEmpty && !hitWinRect.isEmpty) {
                base.copy(winBounds = hitWinRect, inPopup = hitInPopup)
            } else {
                base
            }
        } else {
            val fallbackPkg = activeWindowPkg(xi, yi)
            val fallbackWin = liveWindowFor(fallbackPkg, preferPopup = null)
            val fallbackBounds = fallbackWin?.let { Rect().also(it::getBoundsInScreen) } ?: hitWinRect
            val fallbackPopup = fallbackWin?.let { isPopupWindow(it) } ?: hitInPopup
            Step(
                type = stepType,
                pkg = fallbackPkg,
                bounds = spot,
                tapX = x,
                tapY = y,
                screenW = screen.width(),
                screenH = screen.height(),
                holdMs = recordedHold,
                winBounds = fallbackBounds,
                inPopup = fallbackPopup,
            )
        }
        // Tapping directly on an already-visible app (pop-up or main screen) switches focus to it without launching.
        if (step.pkg.isNotEmpty() && step.pkg !in ignoredPkgs && step.pkg !in launcherPkgs) {
            currentPkg = step.pkg
            visibleAppPkgs += step.pkg
        }
        lastClickTime = SystemClock.uptimeMillis()
        addStep(step)
        bar.showTapIndicator(x, y, R.color.record)
        ignoreClicksUntil = lastClickTime + recordedHold + 1000L
        forwardTap()
    }

    /** Sends a touch caught while recording on to the app, remembering it in case it lands back on the touch layer. */
    private fun passOn(
        path: Path,
        start: PointF,
        durationMs: Long,
        isTap: Boolean,
        long: Boolean = false,
        displayId: Int = Display.DEFAULT_DISPLAY,
    ) {
        val now = SystemClock.uptimeMillis()
        sentTouches.removeAll { it.sentAt > 0L && now - it.sentAt > it.durationMs + ECHO_WINDOW_MS + 1000L }
        val touch = SentTouch(path, start, durationMs, isTap, long, displayId)
        sentTouches += touch
        send(touch)
    }

    private fun send(touch: SentTouch) {
        gesture(
            GestureDescription.StrokeDescription(touch.path, 0, touch.durationMs),
            displayId = touch.displayId,
            onSend = { touch.sentAt = SystemClock.uptimeMillis() },
        ) { }
    }

    /** The sent touch that a touch starting at [start] at [downAt] is a copy of, if it is one of Replay's own. */
    private fun echoOf(start: PointF, downAt: Long): SentTouch? = sentTouches.lastOrNull {
        it.sentAt > 0L && downAt >= it.sentAt - 50L && downAt <= it.sentAt + ECHO_WINDOW_MS &&
            hypot(start.x - it.start.x, start.y - it.start.y) <= ECHO_SLOP_PX
    }

    /**
     * Sends a touch again after it landed on Replay's own layer, waiting longer each time for the layer to turn
     * see-through. If it keeps coming back, a tap is pressed with Android's accessibility click instead.
     */
    private fun resend(touch: SentTouch) {
        touch.sentAt = 0L
        if (touch.resends >= MAX_ECHO_RESENDS) {
            sentTouches.remove(touch)
            if (touch.isTap) {
                touchedNode(touch.start.x.toInt(), touch.start.y.toInt())?.let { performClickAction(it, touch.long) }
            }
            return
        }
        touch.resends++
        handler.postDelayed({ if (mode == Mode.RECORDING) send(touch) }, ECHO_RESEND_MS * touch.resends)
    }

    private fun activeWindowPkg(x: Int, y: Int): String {
        val pkg = allWindows()
            .sortedByDescending { it.layer }
            .firstOrNull { w ->
                val rootPkg = w.root?.packageName?.toString()
                w.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    windowCovers(w, x, y) && rootPkg != null && rootPkg !in ignoredPkgs
            }?.root?.packageName?.toString()
        return pkg ?: rootInActiveWindow?.packageName?.toString()?.takeIf { it !in ignoredPkgs }.orEmpty()
    }

    /** The element a touch on [node] activates: its nearest clickable parent, unless that is most of its window. */
    private fun tapTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        val area = windowAreaRect(node)
        val winArea = area.width().toLong() * area.height()
        val tf = transformFor(runCatching { node.window }.getOrNull())
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable || current.isLongClickable || current.isEditable) {
                val r = nodeBounds(current, tf)
                return if (r.width().toLong() * r.height() < winArea / 2) current else node
            }
            current = current.parent
            depth++
        }
        return node
    }

    private fun forwardSwipe(points: List<PointF>, durationMs: Long, displayId: Int = Display.DEFAULT_DISPLAY) {
        val screen = screenRect()
        val onScreen = points.map { p -> PointF(p.x.coerceIn(1f, screen.width() - 1f), p.y.coerceIn(1f, screen.height() - 1f)) }
        val path = Path()
        onScreen.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
        passOn(path, onScreen.first(), durationMs.coerceIn(100L, 5000L), isTap = false, displayId = displayId)
    }

    /**
     * Keeps the touch layer off a docked keyboard so typing goes straight to it (while leaving floating keyboards and
     * pop-up windows below/beside the keyboard touch-captured), updates visible app tracking, and detects live pop-up
     * moves or resizes when Tap capture is off.
     */
    private fun onWindowsChanged() {
        val all = allWindows()
        val screen = screenRect()
        val keyboard = all.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val kbRect = keyboard?.let { w -> Rect().also(w::getBoundsInScreen) }?.takeIf { !it.isEmpty }
        val top = kbRect?.top
        if ((top == null) != (keyboardTop == null)) lastLayoutChangeAt = SystemClock.uptimeMillis()
        val closed = keyboardTop != null && top == null
        keyboardTop = top
        imeVisible = top != null
        if (closed && mode == Mode.RECORDING) onKeyboardClosed()
        // Only trim the capture layer for a full-width bottom-docked keyboard with no pop-up window sitting below it.
        // Floating keyboards (common with pop-up windows) stay covered and have their touches forwarded directly.
        val dockedBottomKb = kbRect != null &&
            kbRect.top > screen.height() * 0.3f &&
            kbRect.width() >= screen.width() * 0.85f &&
            kbRect.bottom >= screen.height() - dp(80)
        val popupBelowKb = dockedBottomKb && kbRect != null && all.any { w ->
            isPopupWindow(w, all) && Rect().also(w::getBoundsInScreen).bottom > kbRect.top + dp(24)
        }
        bar.setCaptureBottom(if (dockedBottomKb && !popupBelowKb) top else null)

        if (mode == Mode.RECORDING) {
            val snaps = snapshotAppWindows()
            visibleAppPkgs.clear()
            snaps.forEach { visibleAppPkgs += it.pkg }
            // When Tap capture is turned off (live dragging/resizing), watch for pop-up window moves & scalings.
            val now = SystemClock.uptimeMillis()
            if (!bar.isCapturing && now > pendingDragCheckUntil && now - lastDragRecordedAt > 1200L) {
                val changePx = dp(MIN_WINDOW_CHANGE_DP)
                var anyChanged = false
                for (snap in snaps) {
                    val prev = settledAppWindows[snap.id]
                    if (prev != null && prev.pkg == snap.pkg && (prev.isPopup || snap.isPopup)) {
                        val movedOrResized = abs(snap.bounds.left - prev.bounds.left) >= changePx ||
                            abs(snap.bounds.top - prev.bounds.top) >= changePx ||
                            abs(snap.bounds.right - prev.bounds.right) >= changePx ||
                            abs(snap.bounds.bottom - prev.bounds.bottom) >= changePx
                        if (movedOrResized) {
                            passiveResizeOrigin.putIfAbsent(snap.id, prev)
                            anyChanged = true
                        }
                    }
                }
                if (anyChanged) {
                    handler.removeCallbacks(passiveResizeCommit)
                    handler.postDelayed(passiveResizeCommit, PASSIVE_RESIZE_SETTLE_MS)
                }
            } else if (now > pendingDragCheckUntil) {
                settledAppWindows.clear()
                snaps.forEach { settledAppWindows[it.id] = it }
            }
        }
    }

    /** Records synthesized move/resize steps after the user finishes live-dragging a pop-up with Tap capture off. */
    private fun commitPassiveResizes() {
        if (mode != Mode.RECORDING || passiveResizeOrigin.isEmpty()) return
        val screen = screenRect()
        val snapsById = snapshotAppWindows().associateBy { it.id }
        val changePx = dp(MIN_WINDOW_CHANGE_DP)
        val origins = passiveResizeOrigin.toMap()
        passiveResizeOrigin.clear()
        for ((id, orig) in origins) {
            val cur = snapsById[id] ?: continue
            val b = orig.bounds
            val a = cur.bounds
            val wDiff = abs(a.width() - b.width())
            val hDiff = abs(a.height() - b.height())
            val moved = abs(a.left - b.left) >= changePx || abs(a.top - b.top) >= changePx ||
                abs(a.right - b.right) >= changePx || abs(a.bottom - b.bottom) >= changePx
            if (!moved) continue
            val areaBefore = b.width().toLong() * b.height()
            val areaAfter = a.width().toLong() * a.height()
            val isResize = wDiff >= changePx || hDiff >= changePx
            val label = when {
                isFullScreenRect(a, screen) && !isFullScreenRect(b, screen) -> "Maximize pop-up"
                !isFullScreenRect(a, screen) && isFullScreenRect(b, screen) -> "Shrink to pop-up"
                isResize -> if (areaAfter > areaBefore) "Resize pop-up (bigger)" else "Resize pop-up (smaller)"
                else -> "Move pop-up"
            }
            val inset = dp(8).toFloat()
            val (startPt, endPt) = if (isResize) {
                val leftMoved = abs(a.left - b.left) > abs(a.right - b.right)
                val sx = if (leftMoved) b.left + inset else b.right - inset
                val ex = if (leftMoved) a.left + inset else a.right - inset
                val sy = b.bottom - inset
                val ey = a.bottom - inset
                PointF(sx, sy) to PointF(ex, ey)
            } else {
                PointF(b.exactCenterX(), b.top + dp(12).toFloat()) to PointF(a.exactCenterX(), a.top + dp(12).toFloat())
            }
            addDragStep(
                pkg = cur.pkg,
                winPkg = cur.pkg,
                points = listOf(startPt, endPt),
                durationMs = 450L,
                winBounds = b,
                targetWinBounds = a,
                inPopup = true,
                desc = label,
            )
        }
        settledAppWindows.clear()
        snapsById.values.forEach { settledAppWindows[it.id] = it }
    }

    /**
     * The keyboard's own Enter, Search or Go key reports nothing to Replay. When the keyboard closes right after
     * typing, with no tap or Back in between, that key is what closed it, so it becomes a "Press Enter" step.
     */
    private fun onKeyboardClosed() {
        val now = SystemClock.uptimeMillis()
        val last = recorded.lastOrNull() ?: return
        if (last.type != StepType.SET_TEXT || last.input.isEmpty()) return
        if (now - lastClickTime < 600L || now - lastBackTime < 600L) return
        val index = recorded.lastIndex
        handler.postDelayed({
            if (mode != Mode.RECORDING || recorded.lastIndex != index) return@postDelayed
            if (recorded[index].type != StepType.SET_TEXT) return@postDelayed
            val checkTime = SystemClock.uptimeMillis()
            if (checkTime - lastClickTime < 600L || checkTime - lastBackTime < 600L) return@postDelayed
            if (isImeOpen()) return@postDelayed
            addStep(Step(StepType.ENTER, pkg = last.pkg))
        }, 700)
    }

    private fun nodeAt(x: Int, y: Int): AccessibilityNodeInfo? {
        val win = topWindowAt(x, y) ?: return null
        val root = win.root ?: return null
        return smallestNodeAt(root, x, y, transformFor(win))
    }

    /**
     * The window a finger at (x, y) lands in: the topmost real window there, leaving out Replay's own overlays and
     * skipping transparent OEM border/shadow overlays that have no interactive control at (x, y).
     */
    private fun topWindowAt(x: Int, y: Int): AccessibilityWindowInfo? {
        val ordered = allWindows().sortedByDescending { it.layer }
        for (w in ordered) {
            if (w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            val root = w.root ?: continue
            val rootPkg = root.packageName?.toString() ?: continue
            if (rootPkg == packageName) continue
            if (!windowCovers(w, x, y)) continue
            if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION || w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                return w
            }
            // System/OEM overlay window (Samsung Pop-up toolbar, Realme Smart Sidebar, Moto Freeform chrome, or
            // transparent shadow frame): only claim the touch if there is actually a real control at (x, y).
            if (windowHasInteractiveAt(w, root, x, y)) return w
        }
        return null
    }

    /** True when a system/OEM overlay window has a real clickable or labelled control at (x, y) rather than an empty frame. */
    private fun windowHasInteractiveAt(
        window: AccessibilityWindowInfo,
        root: AccessibilityNodeInfo,
        x: Int,
        y: Int,
    ): Boolean {
        val winRect = Rect().also(window::getBoundsInScreen)
        val winArea = winRect.width().toLong() * winRect.height()
        val hit = touchTargetIn(root, x, y, WindowTransform.IDENTITY)
        if (hit != null) {
            val r = Rect().also(hit::getBoundsInScreen)
            if (r.width().toLong() * r.height() < winArea * 0.85 || visibleText(hit).isNotEmpty()) return true
        }
        val small = smallestNodeAt(root, x, y, WindowTransform.IDENTITY) ?: return false
        val sr = Rect().also(small::getBoundsInScreen)
        return sr.width().toLong() * sr.height() < winArea * 0.5 && (isTouchable(small) || visibleText(small).isNotEmpty())
    }

    private fun windowCovers(window: AccessibilityWindowInfo, x: Int, y: Int): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // The area that really takes touches: some keyboards report a window much taller than their keys.
            val region = Region()
            window.getRegionInScreen(region)
            if (!region.isEmpty) return region.contains(x, y)
        }
        return Rect().also(window::getBoundsInScreen).contains(x, y)
    }

    private fun isTouchable(node: AccessibilityNodeInfo) = node.isClickable || node.isLongClickable || node.isEditable

    private fun drawingOrder(node: AccessibilityNodeInfo) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) node.drawingOrder else 0

    /**
     * The control a finger at (x, y) would really press, found the way Android hands out touches: the child drawn on
     * top first, down to the deepest element that reacts to touch. A floating button or a bottom bar drawn over a list
     * wins over the list item underneath, even though the item is smaller.
     */
    private fun touchTargetIn(
        node: AccessibilityNodeInfo,
        x: Int,
        y: Int,
        transform: WindowTransform = transformFor(runCatching { node.window }.getOrNull()),
        depth: Int = 0,
    ): AccessibilityNodeInfo? {
        if (depth > 40) return null
        val children = (0 until node.childCount).mapNotNull { i ->
            val child = node.getChild(i) ?: return@mapNotNull null
            val r = nodeBounds(child, transform)
            if (child.isVisibleToUser && r.contains(x, y)) IndexedValue(i, child) else null
        }.sortedWith(
            compareByDescending<IndexedValue<AccessibilityNodeInfo>> { drawingOrder(it.value) }.thenByDescending { it.index },
        )
        for (child in children) touchTargetIn(child.value, x, y, transform, depth + 1)?.let { return it }
        return node.takeIf(::isTouchable)
    }

    /** True when [node] is [container] or sits somewhere inside it. */
    private fun isInside(node: AccessibilityNodeInfo, container: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 40) {
            if (current == container) return true
            current = current.parent
            depth++
        }
        return false
    }

    /** The element itself when it reacts to touch, otherwise the nearest one around it that does. */
    private fun touchableAround(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 40) {
            if (isTouchable(current)) return current
            current = current.parent
            depth++
        }
        return null
    }

    private fun coversHalfWindow(node: AccessibilityNodeInfo, transform: WindowTransform? = null): Boolean {
        val area = windowAreaRect(node)
        val r = nodeBounds(node, transform)
        return r.width().toLong() * r.height() >= area.width().toLong() * area.height() / 2
    }

    private fun touchedNodeIn(
        window: AccessibilityWindowInfo,
        x: Int,
        y: Int,
        transform: WindowTransform = transformFor(window),
    ): AccessibilityNodeInfo? {
        val root = window.root ?: return null
        touchTargetIn(root, x, y, transform)?.takeIf { !coversHalfWindow(it, transform) }?.let { return it }
        return smallestNodeAt(root, x, y, transform)?.let(::tapTarget)
    }

    /** What a recorded touch pressed: the real control under the finger, or the labelled element there. */
    private fun touchedNode(x: Int, y: Int): AccessibilityNodeInfo? {
        val win = topWindowAt(x, y) ?: return null
        return touchedNodeIn(win, x, y, transformFor(win))
    }

    /**
     * True when a finger at [point] would press [target] (or something inside it), not a pop-up window, toolbar,
     * bottom bar, floating button, keyboard or dialog drawn over it.
     */
    private fun pointHits(target: AccessibilityNodeInfo, point: PointF): Boolean {
        val x = point.x.toInt()
        val y = point.y.toInt()
        val targetWin = runCatching { target.window }.getOrNull()
        val targetTf = transformFor(targetWin)
        if (!nodeBounds(target, targetTf).contains(x, y)) return false
        val winRect = targetWin?.let { Rect().also(it::getBoundsInScreen) }
        if (winRect != null && !winRect.isEmpty && !winRect.contains(x, y)) return false
        val window = topWindowAt(x, y) ?: return true
        if (window.id != target.windowId) return false
        val root = window.root ?: return true
        // Nothing there reacts to touch as far as Android can tell (custom drawing): the target handles it itself.
        val pressed = touchTargetIn(root, x, y, transformFor(window)) ?: return true
        return isInside(pressed, target) || pressed == touchableAround(target)
    }

    /** The preferred spot when a finger there presses [node]; otherwise the closest spot on it that does. */
    private fun safePoint(node: AccessibilityNodeInfo, preferred: PointF): PointF? {
        if (pointHits(node, preferred)) return preferred
        val visible = nodeBounds(node)
        if (!visible.intersect(screenRect()) || !visible.intersect(windowAreaRect(node)) || visible.isEmpty) return null
        val fractions = listOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f)
        return fractions
            .flatMap { fx -> fractions.map { fy -> PointF(visible.left + visible.width() * fx, visible.top + visible.height() * fy) } }
            .sortedBy { hypot(it.x - preferred.x, it.y - preferred.y) }
            .firstOrNull { pointHits(node, it) }
    }

    /**
     * The element a recorded tap was measured against. Words are often found on the text inside the button that was
     * pressed, so look up to the control around it whose size matches the recorded one (scaled for any pop-up resize).
     */
    private fun anchorFor(node: AccessibilityNodeInfo, step: Step): AccessibilityNodeInfo {
        val b = expectedBounds(step)
        if (b.width() <= 4 || b.height() <= 4 || isTouchable(node)) return node
        val tf = transformFor(runCatching { node.window }.getOrNull())
        val sizeDiff = { n: AccessibilityNodeInfo ->
            val r = nodeBounds(n, tf)
            abs(r.width() - b.width()) + abs(r.height() - b.height())
        }
        var best = node
        var bestDiff = sizeDiff(node)
        var current = node.parent
        var depth = 0
        while (current != null && depth < 6) {
            val diff = sizeDiff(current)
            if (diff < bestDiff) {
                best = current
                bestDiff = diff
            }
            if (isTouchable(current)) break
            current = current.parent
            depth++
        }
        return best
    }

    /** For a tap recorded by position only: whatever is under that exact spot, once the recorded app is showing there. */
    private fun spotTarget(step: Step, point: PointF): AccessibilityNodeInfo? {
        val x = point.x.toInt()
        val y = point.y.toInt()
        val win = topWindowAt(x, y) ?: return null
        val root = win.root ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        if (step.pkg.isNotEmpty() && pkg != step.pkg) return null
        if (step.pkg.isEmpty() && pkg in ignoredPkgs) return null
        val tf = transformFor(win)
        return touchTargetIn(root, x, y, tf) ?: smallestNodeAt(root, x, y, tf)
    }

    private fun windowIds(): Set<Int> = allWindows().map { it.id }.toSet()

    /**
     * Closes a system popup that opened since [before] (like the "Choose input method" picker that the keyboard's
     * switch button opens), so a wrong guess at a key doesn't block every step after it. Returns true if it did.
     */
    private fun dismissNewPopup(before: Set<Int>): Boolean {
        val popup = allWindows().firstOrNull { w ->
            if (w.id in before) return@firstOrNull false
            val pkg = w.root?.packageName?.toString().orEmpty()
            w.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                w.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY || pkg == "android"
        } ?: return false
        if (popup.root?.packageName?.toString() == packageName) return false
        performGlobalAction(GLOBAL_ACTION_BACK)
        return true
    }

    /**
     * Presses the keyboard's action key (Search, Go, Send, Done or Enter) through the keyboard connection itself, so no
     * key has to be found and tapped on screen. Needs Android 13 or later.
     */
    private fun imeEditorAction(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val ime = runCatching { inputMethod }.getOrNull() ?: return false
        val connection = ime.currentInputConnection ?: return false
        val info = ime.currentInputEditorInfo
        val options = info?.imeOptions ?: 0
        val action = options and EditorInfo.IME_MASK_ACTION
        val plainEnter = info == null || (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0 ||
            action == EditorInfo.IME_ACTION_NONE
        return runCatching {
            if (plainEnter) {
                val t = SystemClock.uptimeMillis()
                connection.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
                connection.sendKeyEvent(KeyEvent(t, t + 40, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
            } else {
                connection.performEditorAction(action)
            }
            true
        }.getOrDefault(false)
    }

    /** The keyboard connection (Android 13 and later), when it is connected to a box in [node]'s app. */
    private fun keyboardConnectionFor(node: AccessibilityNodeInfo): android.accessibilityservice.InputMethod.AccessibilityInputConnection? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val ime = runCatching { inputMethod }.getOrNull() ?: return null
        val boxPkg = ime.currentInputEditorInfo?.packageName
        if (boxPkg != null && boxPkg != node.packageName?.toString()) return null
        return ime.currentInputConnection
    }

    /** Pastes the clipboard through the keyboard connection, for apps that ignore Android's paste command. */
    private fun keyboardPaste(node: AccessibilityNodeInfo): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val connection = keyboardConnectionFor(node) ?: return false
        return runCatching { connection.performContextMenuAction(android.R.id.paste); true }.getOrDefault(false)
    }

    /** Replaces a box's text through the keyboard connection, which leaves the clipboard untouched. */
    private fun keyboardReplaceText(node: AccessibilityNodeInfo, text: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val connection = keyboardConnectionFor(node) ?: return false
        val showingHint = node.isShowingHintText
        val length = if (showingHint) 0 else node.text?.length ?: 0
        return runCatching {
            connection.setSelection(0, length)
            connection.commitText(text, 1, null)
            true
        }.getOrDefault(false)
    }

    /** How tall the strip under the keyboard is with gesture navigation (it holds the hide and switch-keyboard buttons). */
    private fun navigationInset(): Int {
        val fromWindow = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                getSystemService(WindowManager::class.java)?.currentWindowMetrics?.windowInsets
                    ?.getInsets(WindowInsets.Type.navigationBars())?.bottom
            }.getOrNull() ?: 0
        } else {
            0
        }
        val id = resources.getIdentifier("navigation_bar_frame_height", "dimen", "android").takeIf { it != 0 }
            ?: resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val fromResources = if (id != 0) runCatching { resources.getDimensionPixelSize(id) }.getOrDefault(0) else 0
        return maxOf(fromWindow, fromResources)
    }

    private fun smallestNodeAt(
        root: AccessibilityNodeInfo,
        x: Int,
        y: Int,
        transform: WindowTransform = transformFor(runCatching { root.window }.getOrNull()),
    ): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        collect(root) { node ->
            val bounds = nodeBounds(node, transform)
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
            checkForeground(null)
            checkClipboardPreview()
            return
        }
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        val isClick = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_SELECTED
        // Captured touches are recorded where they land; the click the app reports for them would repeat the step.
        if (isClick && (bar.isCapturing || SystemClock.uptimeMillis() < ignoreClicksUntil)) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val now = SystemClock.uptimeMillis()
                if (now - recordingStartedAt < START_RECORDING_GRACE_MS) return
                lastWindowChangeTime = now
                lastLayoutChangeAt = now
                checkForeground(pkg)
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                noteClipboardTap(event.source)
                if (pkg !in ignoredPkgs) {
                    lastClickTime = SystemClock.uptimeMillis()
                    addReportedClick(describe(StepType.CLICK, pkg, event))
                }
            }
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> if (pkg !in ignoredPkgs) {
                lastClickTime = SystemClock.uptimeMillis()
                addReportedClick(describe(StepType.LONG_CLICK, pkg, event))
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
        allWindows().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    private fun activeAppPackage(): String {
        val topApp = allWindows()
            .sortedByDescending { it.layer }
            .firstOrNull { w ->
                w.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    w.root?.packageName?.toString()?.let { it !in ignoredPkgs } == true
            }?.root?.packageName?.toString()
        return topApp ?: rootInActiveWindow?.packageName?.toString().orEmpty()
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
        val bounds = nodeBounds(node)
        if (bounds.isEmpty) return
        lastClickTime = now
        addStep(describe(StepType.CLICK, pkg, event))
    }

    private val foregroundCheck = Runnable { if (mode == Mode.RECORDING) foregroundPkg()?.let(::onWindowChanged) }

    /**
     * Apps (the Google app above all, through its home screen feed and search widget) announce windows that never
     * come to the front. Only the app that owns the focused window counts as opened; when Android hasn't caught up
     * yet, look again a moment later.
     */
    private fun checkForeground(eventPkg: String?) {
        val front = foregroundPkg()
        if (front != null && (eventPkg == null || front == eventPkg)) {
            onWindowChanged(front)
            return
        }
        handler.removeCallbacks(foregroundCheck)
        handler.postDelayed(foregroundCheck, 350)
    }

    private fun foregroundPkg(): String? {
        val apps = allWindows().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val front = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive } ?: apps.maxByOrNull { it.layer }
        return front?.root?.packageName?.toString()?.takeIf { it.isNotEmpty() && it !in ignoredPkgs }
    }

    private fun onWindowChanged(pkg: String) {
        if (pkg in ignoredPkgs || pkg == currentPkg) return
        val all = allWindows()
        val frontWin = all
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() == pkg }
            .maxByOrNull { it.layer }
        val openedAsPopup = frontWin != null && isPopupWindow(frontWin, all)
        val frontBounds = frontWin?.let { Rect().also(it::getBoundsInScreen) } ?: Rect()
        val foreground = activeAppPackage()
        // Launchers with an embedded Google Discover / search widget emit Google window events while
        // the user is still on the home screen; ignore those until the app actually becomes foreground.
        if (!openedAsPopup && pkg !in launcherPkgs && foreground in launcherPkgs) return

        val wasAlreadyVisible = pkg in visibleAppPkgs
        val previous = currentPkg
        currentPkg = pkg
        if (pkg in launcherPkgs) return
        visibleAppPkgs += pkg

        val lastAction = recorded.lastOrNull { it.type != StepType.WAIT && it.type != StepType.SCROLL }
        // Switching focus directly between a pop-up window and the main screen (two already-open windows) is NOT
        // launching a new app — the tap/drag on that window was already recorded.
        if (lastAction != null && (lastAction.pkg == pkg || lastAction.winPkg == pkg)) return
        if (wasAlreadyVisible && previous.isNotEmpty() && previous !in launcherPkgs) return

        // If a recent drag or OEM chrome tap (e.g. Recents -> Pop-up view, or Smart Sidebar / Edge Panel) opened
        // this pop-up window, keep those real steps instead of injecting a conflicting LAUNCH_APP.
        val recentChromeOrDrag = lastAction != null &&
            (lastAction.type == StepType.DRAG || lastAction.type == StepType.RECENTS || lastAction.pkg in OEM_CHROME_PKGS)
        if (openedAsPopup && recentChromeOrDrag) return

        val fromHome = previous.isEmpty() || previous in launcherPkgs || lastAction?.pkg in launcherPkgs
        if (fromHome && !openedAsPopup) {
            val lastHomeTap = recorded.lastOrNull()?.takeIf { it.pkg in launcherPkgs }
            if (lastHomeTap != null && pkg == GOOGLE_APP && isSearchWidgetTap(lastHomeTap)) {
                // The home screen's Google search bar opens Google's search screen, not the app's main page,
                // so keep the real tap instead of turning it into "open app".
                return
            }
            // Anything else started from the home screen (an icon, a folder, the app drawer or its search) depends on
            // the home layout, so it becomes a direct "open app" step for exactly the app that came up. The icon's
            // name is kept: on phones with cloned apps it tells the original and the clone apart.
            val iconName = listOfNotNull(lastHomeTap?.text, lastHomeTap?.desc).maxByOrNull { it.length }.orEmpty()
            while (recorded.isNotEmpty() &&
                !recorded.last().inPopup && recorded.last().type != StepType.DRAG &&
                (recorded.last().pkg in launcherPkgs || recorded.last().type == StepType.HOME)
            ) {
                recorded.removeAt(recorded.lastIndex)
            }
            // Where the icon sat tells two icons with the same name apart (a cloned app often keeps the plain name).
            addStep(
                Step(
                    StepType.LAUNCH_APP, pkg = pkg, fresh = true, desc = iconName.take(200),
                    bounds = lastHomeTap?.bounds ?: Rect(),
                    tapX = lastHomeTap?.tapX ?: -1f,
                    tapY = lastHomeTap?.tapY ?: -1f,
                    screenW = lastHomeTap?.screenW ?: 0,
                    screenH = lastHomeTap?.screenH ?: 0,
                ),
            )
            return
        }
        val causedByAction = lastAction != null &&
            (lastAction.pkg.isEmpty() || lastAction.pkg == previous || lastAction.pkg in OEM_CHROME_PKGS) &&
            lastAction.type in setOf(StepType.CLICK, StepType.LONG_CLICK, StepType.BACK, StepType.SET_TEXT, StepType.ENTER, StepType.DRAG)
        if (causedByAction) return
        val screen = screenRect()
        // A link opened in an in-app browser: reopening the browser's own main screen would show something else.
        if (pkg in browserPkgs) {
            addLinkStep(pkg, inPopup = openedAsPopup, winBounds = frontBounds)
        } else {
            addStep(
                Step(
                    StepType.LAUNCH_APP,
                    pkg = pkg,
                    fresh = fromHome && !openedAsPopup,
                    screenW = screen.width(),
                    screenH = screen.height(),
                    winBounds = frontBounds,
                    inPopup = openedAsPopup,
                ),
            )
        }
    }

    /** Records "open this link", filling in the address once the browser shows it. */
    private fun addLinkStep(pkg: String, inPopup: Boolean = false, winBounds: Rect = Rect()) {
        val screen = screenRect()
        addStep(
            Step(
                StepType.OPEN_URL,
                pkg = pkg,
                fresh = false,
                screenW = screen.width(),
                screenH = screen.height(),
                winBounds = winBounds,
                inPopup = inPopup,
            ),
        )
        fillLink(recorded.lastIndex, pkg, attempt = 0)
    }

    private fun fillLink(index: Int, pkg: String, attempt: Int) {
        handler.postDelayed({
            if (mode != Mode.RECORDING || index > recorded.lastIndex) return@postDelayed
            val step = recorded[index]
            if (step.type != StepType.OPEN_URL || step.pkg != pkg || step.input.isNotEmpty()) return@postDelayed
            val url = currentUrl(pkg)
            when {
                url != null -> recorded[index] = step.copy(input = url)
                attempt < LINK_POLLS -> fillLink(index, pkg, attempt + 1)
            }
        }, LINK_POLL_MS)
    }

    /** The address shown in a browser's address bar, as a full link, or null when none is showing. */
    private fun currentUrl(pkg: String): String? {
        val roots = rootsFor(pkg)
        for (id in URL_BAR_IDS) {
            for (node in roots.flatMap { it.findAccessibilityNodeInfosByViewId("$pkg:id/$id") }) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) continue
                val raw = node.text?.toString()?.trim().orEmpty()
                if (raw.isEmpty() || raw.any(Char::isWhitespace)) continue
                if (raw.startsWith("https://") || raw.startsWith("http://")) return raw
                if (HOST_PATTERN.matches(raw)) return "https://$raw"
            }
        }
        return null
    }

    /** A tap on the Google search bar widget, as opposed to an app icon or the app drawer's own search box. */
    private fun isSearchWidgetTap(step: Step): Boolean {
        if (step.viewId.startsWith("$GOOGLE_APP:") || mentionsGoogle(step.text) || mentionsGoogle(step.desc)) return true
        // The app drawer's search box is a real text box; the Google widget only looks like one.
        val mentions = mentionsSearch(step.text) || mentionsSearch(step.desc) || mentionsSearch(step.viewId)
        return mentions && !step.className.contains("EditText")
    }

    private fun mentionsGoogle(value: String?) = value?.contains("google", ignoreCase = true) == true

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
        val win = runCatching { node?.window }.getOrNull()
        val tf = transformFor(win)
        val bounds = if (node != null) nodeBounds(node, tf) else Rect()
        val winBounds = if (win != null) Rect().also(win::getBoundsInScreen) else Rect()
        val inPopup = win != null && isPopupWindow(win)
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
        val windowPkg = runCatching { win?.root?.packageName?.toString() }.getOrNull()
        val step = Step(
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
            winBounds = winBounds,
            inPopup = inPopup,
        )
        if (node == null || (type != StepType.CLICK && type != StepType.LONG_CLICK)) return step
        // A web link is told apart by where it leads. Words on a search result (a site name like "Vercel") repeat
        // on other results, so matching by them taps the wrong site.
        val link = runCatching { linkOf(node) }.getOrDefault("")
        if (link.isNotEmpty()) return step.copy(link = link)
        val withContext = step.copy(context = runCatching { contextFor(node, step) }.getOrDefault(""))
        val created = runCatching { createdNameAround(node, withContext) }.getOrNull() ?: return withContext
        return withContext.copy(
            created = created,
            edge = runCatching { listEdge(node) }.getOrDefault(""),
        )
    }

    /** The address a web link points to, read from the tapped element, the link around it, or the one link inside it. */
    private fun linkOf(node: AccessibilityNodeInfo): String {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            targetUrl(current)?.let { return it }
            current = current.parent
            depth++
        }
        val inside = collect(node, limit = 200) { targetUrl(it) != null }.mapNotNull(::targetUrl).distinct()
        return inside.singleOrNull().orEmpty()
    }

    private fun targetUrl(node: AccessibilityNodeInfo): String? =
        runCatching { node.extras?.getCharSequence(TARGET_URL_KEY)?.toString() }.getOrNull()
            ?.let(::linkDestination)
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }

    /** Showing on screen right now, not just present further down a web page. */
    private fun onScreen(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        if (runCatching { node.extras?.getBoolean(OFFSCREEN_KEY, false) }.getOrNull() == true) return false
        val r = nodeBounds(node)
        return r.intersect(screenRect()) && r.intersect(windowAreaRect(node)) && !r.isEmpty
    }

    /**
     * The link that leads to the recorded page: the same page first, otherwise another link to the same site (search
     * results change their tracking extras between searches). Among several, the one showing on screen with the
     * recorded words, closest to the recorded spot.
     */
    private fun findLink(step: Step): AccessibilityNodeInfo? {
        val page = linkPage(step.link)
        val host = step.linkHost
        val sameSiteCounts = host.isNotEmpty() && !host.contains("google.")
        val targetBounds = expectedBounds(step)
        val scored = rootsFor(step.pkg, step.windowPreference).flatMap { root ->
            collect(root, limit = 5000) { targetUrl(it) != null }
        }.mapNotNull { node ->
            val url = targetUrl(node) ?: return@mapNotNull null
            when {
                linkPage(url) == page -> node to 0
                sameSiteCounts && linkHostOf(url) == host -> node to 1
                else -> null
            }
        }
        val best = scored.minOfOrNull { it.second } ?: return null
        return scored.filter { it.second == best }.map { it.first }.minByOrNull { node ->
            var score = distance(node, targetBounds)
            if (!onScreen(node)) score += 100_000
            if (step.text.isNotEmpty() && !textMatches(node, step.text) &&
                collect(node, limit = 100) { textMatches(it, step.text) }.isEmpty()
            ) score += 5_000
            score
        }
    }

    /**
     * When the tapped card shows a name typed earlier in this task (like a new account made with the + button), the
     * tap is meant for that new item, not an older one with the same name.
     */
    private fun createdNameAround(node: AccessibilityNodeInfo, step: Step): String? {
        // A name counts once it was saved with a button (Create, Save, OK) and its box has closed. Text typed into a
        // search box that is still showing, or sent with Enter, is a search, not something new.
        val typed = recorded.indices
            .filter { i ->
                val s = recorded[i]
                s.type == StepType.SET_TEXT && s.input.trim().length >= 2 && !s.input.contains(CLIP_MARK) &&
                    (s.pkg == step.pkg || s.pkg.isEmpty())
            }
            .filter { i ->
                val after = recorded.drop(i + 1).firstOrNull { it.type != StepType.WAIT && it.type != StepType.SET_TEXT }
                after != null && after.type == StepType.CLICK
            }
            .map { recorded[it].input.trim() }
            .distinct()
        if (typed.isEmpty()) return null
        val stillTyping = rootsFor(step.pkg).any { root ->
            collect(root, limit = 1500) { n ->
                n.isEditable && n.isVisibleToUser && typed.any { n.text?.toString()?.trim().equals(it, ignoreCase = true) }
            }.isNotEmpty()
        }
        if (stillTyping) return null
        val matches = { label: String -> typed.firstOrNull { createdLabel(label, it) } }
        listOf(step.context, step.text, step.desc).firstNotNullOfOrNull { label ->
            label.takeIf { it.isNotBlank() }?.let(matches)
        }?.let { return it }
        return labelNear(node, step) { matches(it) != null }?.let(matches)
    }

    /** "Testing 1" shows the typed "Testing 1", and also a typed "Testing" that the app numbered itself. */
    private fun createdLabel(label: String, typed: String): Boolean {
        val l = label.trim()
        if (l.equals(typed, ignoreCase = true)) return true
        if (!l.startsWith(typed, ignoreCase = true)) return false
        return l.substring(typed.length).trim().removeSurrounding("(", ")").all { it.isDigit() }
    }

    /** Whether the tapped item sat at the start or the end of its list, which is where new items appear. */
    private fun listEdge(node: AccessibilityNodeInfo): String {
        var list: AccessibilityNodeInfo? = node.parent
        var item: AccessibilityNodeInfo = node
        while (list != null && !list.isScrollable) {
            item = list
            list = list.parent
        }
        if (list == null) return ""
        val canForward = canScroll(list, forward = true)
        val canBack = canScroll(list, forward = false)
        if (!canForward && canBack) return "end"
        if (canForward && !canBack) return "start"
        val rows = list.collectionInfo?.rowCount ?: 0
        val row = generateSequence(node) { it.parent }.take(8)
            .firstNotNullOfOrNull { it.collectionItemInfo }?.rowIndex
        if (rows > 0 && row != null) {
            if (row <= 1) return "start"
            if (row >= rows - 2) return "end"
            return ""
        }
        // Everything fits on one screen: tell by where the item sits in the list.
        if (!canForward && !canBack) {
            val tf = transformFor(runCatching { list.window }.getOrNull())
            val l = nodeBounds(list, tf)
            val r = nodeBounds(item, tf)
            return if (r.centerY() > l.centerY()) "end" else "start"
        }
        return ""
    }

    private fun canScroll(list: AccessibilityNodeInfo, forward: Boolean): Boolean {
        val wanted = if (forward) {
            listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) +
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                    listOf(android.R.id.accessibilityActionScrollDown, android.R.id.accessibilityActionScrollRight) else emptyList()
        } else {
            listOf(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) +
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
                    listOf(android.R.id.accessibilityActionScrollUp, android.R.id.accessibilityActionScrollLeft) else emptyList()
        }
        return list.actionList.any { it.id in wanted }
    }

    /**
     * A label that tells this element apart from identical ones, such as the same "Start browsing" button on every
     * profile card: the first other words inside the card around it, preferring words found nowhere else on screen.
     */
    private fun contextFor(node: AccessibilityNodeInfo, step: Step): String {
        if (!step.hasIdentity) return ""
        val win = runCatching { node.window }.getOrNull()
        val root = win?.root ?: return ""
        val tf = transformFor(win)
        val own = nodeBounds(node, tf)
        val twins = lookAlikes(root, step, own, tf)
        if (twins.isEmpty()) return ""
        val card = cardAround(node, twins, tf) ?: return ""
        val ownLabels = setOf(step.text.trim().lowercase(), step.desc.trim().lowercase())
        val texts = collect(card, limit = 300) { it.isVisibleToUser && ownText(it).isNotEmpty() }
            .map(::ownText)
            .filter { it.lowercase() !in ownLabels && it.length <= 80 }
            .distinct()
            .take(6)
        if (texts.isEmpty()) return ""
        return texts.firstOrNull { t -> collect(root) { labelEquals(it, t) }.size == 1 } ?: texts.first()
    }

    private fun ownText(node: AccessibilityNodeInfo): String {
        val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
        val text = if (showingHint || node.isEditable) "" else node.text?.toString().orEmpty().trim()
        return text.ifEmpty { node.contentDescription?.toString().orEmpty().trim() }
    }

    /**
     * Centers of other elements that replay could mistake for this one: same words or same ID, somewhere else on
     * screen. The element's own parent and children overlap it, so they never count.
     */
    private fun lookAlikes(
        root: AccessibilityNodeInfo,
        step: Step,
        own: Rect,
        transform: WindowTransform = transformFor(runCatching { root.window }.getOrNull()),
    ): List<PointF> {
        return collect(root) { node ->
            val alike = sameElement(node, step) ||
                (step.viewId.isNotEmpty() && node.viewIdResourceName == step.viewId)
            alike && nodeBounds(node, transform).let { !Rect.intersects(it, own) && !it.isEmpty }
        }.map { node ->
            val r = nodeBounds(node, transform)
            PointF(r.exactCenterX(), r.exactCenterY())
        }
    }

    /** The largest container around [node] that holds none of its look-alikes: the card it belongs to. */
    private fun cardAround(
        node: AccessibilityNodeInfo,
        twins: List<PointF>,
        transform: WindowTransform = transformFor(runCatching { node.window }.getOrNull()),
    ): AccessibilityNodeInfo? {
        val area = windowAreaRect(node)
        val winArea = area.width().toLong() * area.height()
        var card: AccessibilityNodeInfo? = null
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 10) {
            val r = nodeBounds(current, transform)
            if (twins.any { r.contains(it.x.toInt(), it.y.toInt()) }) break
            if (r.width().toLong() * r.height() > winArea * 0.6) break
            card = current
            current = current.parent
            depth++
        }
        return card
    }

    /** True when [node] is, or sits in the card of, the item named like the one this task created. */
    private fun inCreated(node: AccessibilityNodeInfo, step: Step): Boolean =
        labelNear(node, step) { createdLabel(it, step.created) } != null

    /**
     * The nearest words around [node] that pass [match], looking outward one container at a time. It stops before a
     * container grows past a quarter of its window or takes in a look-alike, so a neighbouring card never counts.
     */
    private fun labelNear(node: AccessibilityNodeInfo, step: Step, match: (String) -> Boolean): String? {
        val win = runCatching { node.window }.getOrNull()
        val root = win?.root ?: return null
        val tf = transformFor(win)
        val twins = lookAlikes(root, step, nodeBounds(node, tf), tf)
        val area = windowAreaRect(node)
        val limit = area.width().toLong() * area.height() / 4
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 8) {
            val r = nodeBounds(current, tf)
            if (depth > 0 && (twins.any { r.contains(it.x.toInt(), it.y.toInt()) } || r.width().toLong() * r.height() > limit)) break
            collect(current, limit = 300) { match(ownText(it)) }.firstOrNull()?.let { return ownText(it) }
            current = current.parent
            depth++
        }
        return null
    }

    /** True when [node] sits in the card that shows the step's context label. */
    private fun inContext(node: AccessibilityNodeInfo, step: Step): Boolean {
        val win = runCatching { node.window }.getOrNull()
        val root = win?.root ?: return false
        val tf = transformFor(win)
        val own = nodeBounds(node, tf)
        val card = cardAround(node, lookAlikes(root, step, own, tf), tf) ?: return false
        return collect(card, limit = 300) { textMatches(it, step.context) }.isNotEmpty()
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
        val node = event.source
        if (node?.isPassword == true || event.isPassword) {
            if (!warnedPassword) {
                toast("Password fields are never recorded. Type them yourself after the task runs.")
                warnedPassword = true
            }
            return
        }
        // Typing happens with the keyboard up or in the focused box. Anything else is the app changing its own text,
        // like a browser's address bar showing "youtube - Google Search" after a search.
        val typing = keyboardTop != null || keyboardShowing() || node?.isFocused == true
        if (!typing) return
        val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node?.isShowingHintText == true
        val value = if (showingHint) "" else node?.text?.toString() ?: event.text.joinToString("")
        val described = describe(StepType.SET_TEXT, pkg, event)
        val step = described.copy(text = "", input = textWithPastes(described, event, value))
        val last = recorded.lastOrNull()
        val sameBox = last != null && last.type == StepType.SET_TEXT && last.pkg == step.pkg &&
            last.viewId == step.viewId && last.inPopup == step.inPopup
        if (sameBox && value.isEmpty() && last!!.input.length >= 2) {
            // The whole message vanished at once: the keyboard's Send/Enter key submitted it (chat apps). A box that
            // shrinks back to one line moves, so the position isn't compared here.
            addStep(Step(StepType.ENTER, pkg = last.pkg))
            return
        }
        if (value.isEmpty()) {
            // A box going blank is only a step when the user cleared what they typed. A box that resets itself after a
            // tap (a dialog's Create button) or reports its empty start would make replay wait for a box that's gone.
            val typedHere = recorded.any {
                it.type == StepType.SET_TEXT && it.input.isNotEmpty() && it.pkg == step.pkg && it.viewId == step.viewId
            }
            if (!typedHere || SystemClock.uptimeMillis() - lastClickTime < 1500L) return
        }
        // Clip > Paste added its step before the box changed; the change it caused takes that step over.
        val sameBoxPaste = last != null && last.type == StepType.PASTE && last.pkg == step.pkg &&
            last.viewId == step.viewId && step.input.contains(CLIP_MARK)
        if (last != null && ((last.type == StepType.SET_TEXT && last.sameTarget(step)) || sameBoxPaste)) {
            replaceLast(step.copy(delayMs = last.delayMs))
        } else {
            addStep(step)
        }
    }

    /**
     * The box's text with every part pasted from the clipboard swapped for [CLIP_MARK]. Pastes with the keyboard (its
     * clipboard strip or panel), the long-press menu or Clip > Paste are all caught, so the task pastes whatever the
     * clipboard holds when it runs (what it copied itself) instead of typing the words pasted while recording.
     */
    private fun textWithPastes(step: Step, event: AccessibilityEvent, value: String): String {
        val key = "${step.pkg}|${step.inPopup}|${step.viewId}|" + if (step.viewId.isEmpty()) step.nodePath else ""
        val box = boxTexts.getOrPut(key) { BoxText(event.beforeText?.toString().orEmpty()) }
        val before = box.text
        textEdit(before, value, event)?.let { edit ->
            val editEnd = edit.from + edit.removed
            // Typing inside a pasted part changes it into ordinary typed words.
            box.pastes.removeAll { it.start < editEnd && it.start + it.text.length > edit.from }
            box.pastes.forEach { if (it.start >= editEnd) it.start += edit.added.length - edit.removed }
            pastedPart(edit, before)?.let { (offset, text) -> box.pastes += Pasted(edit.from + offset, text) }
        }
        box.text = value
        box.pastes.removeAll { !value.regionMatches(it.start, it.text, 0, it.text.length) }
        if (box.pastes.isEmpty()) return value
        val marked = StringBuilder()
        var at = 0
        for (paste in box.pastes.sortedBy { it.start }) {
            if (paste.start < at) continue
            marked.append(value, at, paste.start).append(CLIP_MARK)
            at = paste.start + paste.text.length
        }
        return marked.append(value, at, value.length).toString()
    }

    /** What changed between two texts of a box: where, how many characters went, and what came in. */
    private fun textEdit(before: String, after: String, event: AccessibilityEvent): TextEdit? {
        if (before == after) return null
        val from = event.fromIndex
        val removed = event.removedCount
        val added = event.addedCount
        val reported = from >= 0 && removed >= 0 && added >= 0 &&
            event.beforeText?.toString() == before &&
            from + removed <= before.length && from + added <= after.length &&
            before.length - removed + added == after.length &&
            before.regionMatches(0, after, 0, from) &&
            before.regionMatches(from + removed, after, from + added, before.length - from - removed)
        if (reported) return TextEdit(from, removed, after.substring(from, from + added))
        val most = minOf(before.length, after.length)
        var start = 0
        while (start < most && before[start] == after[start]) start++
        var end = 0
        while (end < most - start && before[before.length - 1 - end] == after[after.length - 1 - end]) end++
        return TextEdit(start, before.length - start - end, after.substring(start, after.length - end))
    }

    /** Where in an edit's new characters the clipboard was pasted, and what was pasted, or null for typing. */
    private fun pastedPart(edit: TextEdit, before: String): Pair<Int, String>? {
        val chunk = edit.added
        if (chunk.isBlank()) return null
        if (SystemClock.uptimeMillis() < pasteExpectedUntil) {
            pasteExpectedUntil = 0L
            rememberClip(chunk)
            return 0 to chunk
        }
        if (chunk.trim().length < 2) return null
        // A word the keyboard finished or corrected replaces the letters typed so far: that is typing, not a paste.
        val replaced = before.substring(edit.from, edit.from + edit.removed).trim()
        if (replaced.isNotEmpty() && !replaced.contains(' ') && chunk.trim().startsWith(replaced, ignoreCase = true)) {
            return null
        }
        clipMatch(chunk, knownClip)?.let { return it }
        // Something copied without Replay noticing: Android's "copied" preview may still show it, and older Android
        // versions let Replay read the clipboard directly.
        val fresh = clipboardPreview() ?: readClipboard(this) ?: return null
        if (fresh == knownClip) return null
        rememberClip(fresh)
        return clipMatch(chunk, fresh)
    }

    private fun clipMatch(chunk: String, clip: String?): Pair<Int, String>? {
        val wanted = clip?.trim().orEmpty()
        if (wanted.length < 2) return null
        val at = chunk.indexOf(wanted)
        // Keyboards may add a space or a new line next to what they paste.
        if (at >= 0 && chunk.length - wanted.length <= 2) return at to wanted
        // Android's "copied" preview holds only the start of a long copy.
        val trimmed = chunk.trim()
        if (wanted.length >= CLIP_PREVIEW_MAX && trimmed.startsWith(wanted)) return chunk.indexOf(trimmed) to trimmed
        return null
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
        // Home screen pages and widgets depend on the launcher layout; apps are opened directly instead.
        // Checking pkg directly lets scrolls inside a pop-up window over the Home screen still be recorded.
        if (pkg in launcherPkgs) return
        if (pkg !in ignoredPkgs) {
            currentPkg = pkg
            visibleAppPkgs += pkg
        }
        val now = SystemClock.uptimeMillis()
        if (now < ignoreScrollUntil) return
        if (now - lastWindowChangeTime < 500L) return
        // Lists also move on their own when a screen opens, the keyboard appears, or a tap changes what they show.
        if (now - maxOf(lastLayoutChangeAt, lastActionAt) < LAYOUT_SETTLE_MS) return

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
        val steps = withoutEchoBursts(withoutStrayGoogle(macro.steps), macro.recorder)
        player = Player(macro.copy(steps = steps.toMutableList())).also { it.start() }
        notifyListeners()
    }

    /**
     * Tasks recorded before 1.13 can hold copies of one tap: the tap Replay sent on to the app sometimes landed back on
     * its own touch layer and was recorded again, often several times in a row. A copy sits on the very same spot a
     * split second after the tap before it, which a finger never does, so it is left out and its pause given to the
     * next step.
     */
    private fun withoutEchoBursts(steps: List<Step>, recorder: Int): List<Step> {
        if (recorder >= Macro.ECHO_FREE_RECORDER) return steps
        val kept = mutableListOf<Step>()
        var carriedDelay = 0L
        steps.forEachIndexed { i, step ->
            val prev = steps.getOrNull(i - 1)
            if (prev != null && isEchoCopy(step, prev)) {
                carriedDelay += step.delayMs
            } else {
                kept += if (carriedDelay > 0L) step.copy(delayMs = step.delayMs + carriedDelay) else step
                carriedDelay = 0L
            }
        }
        return kept
    }

    private fun isEchoCopy(step: Step, prev: Step): Boolean =
        (step.type == StepType.CLICK || step.type == StepType.LONG_CLICK) && step.type == prev.type &&
            step.hasTapPoint && prev.hasTapPoint && step.delayMs < prev.holdMs + ECHO_BURST_MS &&
            abs(step.tapX - prev.tapX) <= ECHO_BURST_SLOP_PX && abs(step.tapY - prev.tapY) <= ECHO_BURST_SLOP_PX

    /**
     * Tasks recorded before 1.5 can start with "Open Google" that came from the home screen's Google feed, not from
     * the user, followed by the real tap on an app icon. That Google step is dropped so the icon tap opens the app.
     */
    private fun withoutStrayGoogle(steps: List<Step>): List<Step> = steps.filterIndexed { i, step ->
        if (step.type != StepType.LAUNCH_APP || step.pkg != GOOGLE_APP) return@filterIndexed true
        val next = steps.drop(i + 1).firstOrNull { it.type != StepType.WAIT }
        !(next != null && next.type == StepType.CLICK && next.pkg in launcherPkgs && !isSearchWidgetTap(next))
    }

    fun stopPlayback() {
        val current = player ?: return
        pendingInsertion = null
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

    private fun rootsFor(pkg: String, preferPopup: Boolean? = null): List<AccessibilityNodeInfo> {
        val all = allWindows()
        val matchingWindows = all
            .filter { w ->
                val rootPkg = w.root?.packageName?.toString().orEmpty()
                rootPkg.isNotEmpty() && rootPkg != packageName &&
                    (if (pkg.isEmpty()) rootPkg !in ignoredPkgs else rootPkg == pkg)
            }
            .sortedWith(
                compareByDescending<AccessibilityWindowInfo> { w ->
                    if (preferPopup == null) 0 else if (isPopupWindow(w, all) == preferPopup) 1 else 0
                }.thenByDescending { it.layer },
            )
        val roots = matchingWindows.mapNotNull { it.root }
        if (pkg.isEmpty()) {
            return roots.ifEmpty {
                listOfNotNull(rootInActiveWindow?.takeIf { it.packageName?.toString() !in ignoredPkgs })
            }
        }
        return roots
    }

    /**
     * A fingerprint of what the app shows: its windows and the words, places and states of what is visible in them.
     * Replay's own bar and tap rings are left out, so only a change in the app itself alters it.
     */
    private fun screenSignature(pkg: String): Int {
        var hash = allWindows().filter { it.root?.packageName?.toString() != packageName }.map { it.id }.sorted().hashCode()
        rootsFor(pkg).forEach { root ->
            val tf = transformFor(runCatching { root.window }.getOrNull())
            collect(root, limit = 800) { n ->
                if (n.isVisibleToUser) {
                    val r = nodeBounds(n, tf)
                    hash = 31 * hash + (n.text?.toString()?.hashCode() ?: 0)
                    hash = 31 * hash + (n.contentDescription?.toString()?.hashCode() ?: 0)
                    hash = 31 * hash + r.hashCode()
                    hash = 31 * hash + (if (n.isChecked) 1 else 0) + (if (n.isSelected) 2 else 0) + (if (n.isFocused) 4 else 0)
                }
                false
            }
        }
        return hash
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
        val r = nodeBounds(node)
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
        // If this tap belonged to a pop-up or split window (or its window chrome), map it onto that window's current
        // screen position & scale so moving or resizing the pop-up bigger/smaller keeps every tap accurate.
        val targetPkg = step.winPkg.ifEmpty { step.pkg }
        if (!step.winBounds.isEmpty && targetPkg.isNotEmpty() && targetPkg !in OEM_CHROME_PKGS) {
            val curWin = liveWindowFor(targetPkg, step.windowPreference)
            val curRect = curWin?.let { Rect().also(it::getBoundsInScreen) }
            if (curRect != null && !curRect.isEmpty) {
                val isChrome = step.pkg in OEM_CHROME_PKGS
                val mapped = mapPointBetweenWindows(rawX, rawY, step.winBounds, curRect, edgeAnchored = isChrome)
                return clampToScreen(mapped, screen)
            }
        }
        return scalePointToScreen(rawX, rawY, step.screenW, step.screenH)
    }

    /**
     * Resolves where to tap inside a matched node. When exact finger coordinates were recorded inside
     * the element's bounds, preserves the same relative spot inside the element so both the same item
     * and the same place on it are tapped even if the pop-up moved or scaled bigger/smaller.
     */
    private fun resolveTapPoint(step: Step, node: AccessibilityNodeInfo): PointF? {
        val full = nodeBounds(node)
        val visible = Rect(full)
        if (!visible.intersect(screenRect()) || !visible.intersect(windowAreaRect(node)) || visible.isEmpty) return null
        val inX = { v: Float -> v.coerceIn(visible.left + 2f, (visible.right - 2f).coerceAtLeast(visible.left + 2f)) }
        val inY = { v: Float -> v.coerceIn(visible.top + 2f, (visible.bottom - 2f).coerceAtLeast(visible.top + 2f)) }
        val recorded = recordedTapPoint(step)
        if (!step.hasTapPoint || recorded == null) return PointF(visible.exactCenterX(), visible.exactCenterY())
        val b = step.bounds
        val positionOnly = b.width() <= 4 || b.height() <= 4
        // Recorded by position only, or the same element still in the same place: the exact pixel (window-mapped).
        if (positionOnly || full == b) return PointF(inX(recorded.x), inY(recorded.y))
        // The element moved or changed size (e.g. pop-up scaled big or small): the same relative spot on it.
        val relX = ((step.tapX - b.left) / b.width().toFloat()).coerceIn(0f, 1f)
        val relY = ((step.tapY - b.top) / b.height().toFloat()).coerceIn(0f, 1f)
        return PointF(inX(full.left + full.width() * relX), inY(full.top + full.height() * relY))
    }

    private fun distanceToStep(node: AccessibilityNodeInfo, step: Step): Double {
        val target = recordedTapPoint(step) ?: return distance(node, expectedBounds(step))
        val point = resolveTapPoint(step, node) ?: return distance(node, expectedBounds(step))
        return hypot((point.x - target.x).toDouble(), (point.y - target.y).toDouble())
    }

    /** Same words on screen, allowing long text (a post, a result title) to be cut short or end differently. */
    private fun textMatches(node: AccessibilityNodeInfo, value: String): Boolean {
        val want = value.trim()
        if (want.isEmpty()) return false
        if (nodeMatchesLabel(node, want)) return true
        val prefix = want.take(24)
        return want.length >= 24 && labels(node).any { it.length >= 24 && it.startsWith(prefix, ignoreCase = true) }
    }

    /**
     * True when a node is the recorded element itself: it shows the same text or description, or, for an element
     * with no words, has the same ID. A different button that merely shares an ID or contains the words is not it.
     */
    private fun sameElement(node: AccessibilityNodeInfo, step: Step): Boolean {
        if (step.text.isNotEmpty() && textMatches(node, step.text)) return true
        if (step.desc.isNotEmpty() && nodeMatchesLabel(node, step.desc)) return true
        return step.text.isEmpty() && step.desc.isEmpty() &&
            step.viewId.isNotEmpty() && node.viewIdResourceName == step.viewId
    }

    /**
     * Finds the recorded element. With [strict], only the same element counts, so replay waits for it to load instead
     * of tapping whatever is closest; without it, the nearest partial match is accepted as a last resort.
     */
    private fun findTarget(step: Step, strict: Boolean = true): AccessibilityNodeInfo? {
        val roots = rootsFor(step.pkg, step.windowPreference)
        if (roots.isEmpty()) return null
        if (!step.hasIdentity && (step.bounds.width() <= 4 || step.bounds.height() <= 4)) {
            // Recorded by position only: the exact spot is what matters, never the nearest button's center.
            return recordedTapPoint(step)?.let { spotTarget(step, it) }
        }
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        if (step.viewId.isNotEmpty()) {
            roots.forEach { candidates += it.findAccessibilityNodeInfosByViewId(step.viewId) }
        }
        if (step.text.isNotEmpty() && candidates.none { textMatches(it, step.text) }) {
            roots.forEach { candidates += it.findAccessibilityNodeInfosByText(step.text.trim().take(80)) }
        }
        if (step.text.isNotEmpty() && candidates.none { textMatches(it, step.text) }) {
            roots.forEach { root -> candidates += collect(root) { textMatches(it, step.text) } }
        }
        if (step.desc.isNotEmpty() && candidates.none { nodeMatchesLabel(it, step.desc) }) {
            roots.forEach { root -> candidates += collect(root) { nodeMatchesLabel(it, step.desc) } }
        }
        val screen = screenRect()
        val expBounds = expectedBounds(step)
        if (candidates.isEmpty() && (!strict || !step.hasIdentity) && step.nodePath.isNotEmpty()) {
            val maxShift = maxOf(screen.width(), screen.height()) * 0.25
            val recordedArea = expBounds.width().toLong() * expBounds.height()
            roots.forEach { root ->
                nodeAtPath(root, step.nodePath)?.takeIf { node ->
                    if (!node.isVisibleToUser) return@takeIf false
                    if (step.className.isNotEmpty() && node.className?.toString() != step.className) return@takeIf false
                    val nodeRect = nodeBounds(node)
                    val nodeArea = nodeRect.width().toLong() * nodeRect.height()
                    if (recordedArea > 0L && nodeArea > recordedArea * 6L) return@takeIf false
                    recordedTapPoint(step) == null || distanceToStep(node, step) <= maxShift
                }?.let(candidates::add)
            }
        }
        if (candidates.isEmpty() && !step.hasIdentity) {
            val point = recordedTapPoint(step)
            if (point != null) {
                roots.forEach { root ->
                    val tf = transformFor(runCatching { root.window }.getOrNull())
                    candidates += collect(root, limit = 1500) { node ->
                        if (!node.isVisibleToUser || !node.isClickable) return@collect false
                        val r = nodeBounds(node, tf)
                        // Only what lies under the spot: a small button merely nearby is a different control.
                        !r.isEmpty && r.contains(point.x.toInt(), point.y.toInt())
                    }
                }
            }
        }
        val matching = candidates
            .filter { node ->
                node.isVisibleToUser &&
                    nodeBounds(node).let { it.intersect(screen) && it.intersect(windowAreaRect(node)) && !it.isEmpty } &&
                    (!strict || !step.hasIdentity || sameElement(node, step))
            }
            // Identical buttons on several cards: only the one on the recorded card will do, never a look-alike.
            .filter { node ->
                when {
                    step.created.isNotEmpty() -> inCreated(node, step)
                    else -> step.context.isEmpty() || inContext(node, step)
                }
            }
        if (matching.isEmpty()) return null
        if (step.created.isNotEmpty() && step.edge.isNotEmpty()) {
            // Older items can share the new one's name; the new one is the one closest to where new items appear.
            return (if (step.edge == "end") matching.maxByOrNull { nodeBounds(it).bottom }
            else matching.minByOrNull { nodeBounds(it).top })?.let { anchorFor(it, step) }
        }
        val preferPopup = step.windowPreference
        val allWins = if (preferPopup != null) allWindows() else emptyList()
        val best = matching.minByOrNull { node ->
            var score = distanceToStep(anchorFor(node, step), step)
            if (preferPopup != null) {
                val nWin = runCatching { node.window }.getOrNull()
                if (nWin != null && isPopupWindow(nWin, allWins) != preferPopup) score += 4000.0
            }
            if (step.viewId.isNotEmpty() && node.viewIdResourceName != step.viewId) score += 1500.0
            if (step.text.isNotEmpty() && !textMatches(node, step.text)) score += 6000.0
            if (step.desc.isNotEmpty() && !nodeMatchesLabel(node, step.desc)) score += 3000.0
            if (step.className.isNotEmpty() && node.className?.toString() != step.className) score += 500.0
            if (step.nodePath.isNotEmpty() && buildNodePath(node) == step.nodePath) score -= 250.0
            score
        } ?: return null

        // Avoid tapping a completely unrelated button if the recorded label isn't on screen yet.
        val hasRecordedLabel = step.text.isNotEmpty() || step.desc.isNotEmpty()
        val labelMatched = (step.text.isNotEmpty() && textMatches(best, step.text)) ||
            (step.desc.isNotEmpty() && nodeMatchesLabel(best, step.desc))
        val anchor = anchorFor(best, step)
        if (hasRecordedLabel && !labelMatched && distanceToStep(anchor, step) > 120.0) {
            return null
        }
        return anchor
    }

    /**
     * True when the control a finger at [point] would press shows words, and none of them are the recorded label.
     * An unlabelled control (an icon) could still be the recorded element, so it doesn't count as something else.
     */
    private fun spotHoldsSomethingElse(step: Step, point: PointF): Boolean {
        val wanted = listOf(step.text, step.desc).map { it.trim() }.filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return false
        val x = point.x.toInt()
        val y = point.y.toInt()
        val win = topWindowAt(x, y) ?: return false
        val root = win.root ?: return false
        val tf = transformFor(win)
        val pressed = touchTargetIn(root, x, y, tf)?.takeIf { !coversHalfWindow(it, tf) } ?: return false
        val words = collect(pressed, limit = 200) { it.isVisibleToUser }
            .flatMap(::labels)
            .filter { it.length >= 2 }
        if (words.isEmpty()) return false
        return words.none { w ->
            wanted.any { want -> w.equals(want, ignoreCase = true) || w.contains(want, ignoreCase = true) || want.contains(w, ignoreCase = true) }
        }
    }

    private fun mentionsSearch(value: String?) = value?.contains("search", ignoreCase = true) == true

    /** A search bar near the top of its window. A "Search" tab in the bottom navigation is a normal tap. */
    private fun isSearchStep(step: Step): Boolean {
        if (step.link.isNotEmpty() || step.pkg in OEM_CHROME_PKGS) return false
        val winArea = if (!step.winBounds.isEmpty) step.winBounds else screenRect()
        val inBottomNav = !step.bounds.isEmpty && step.bounds.top > winArea.top + winArea.height() * 0.8f
        if (inBottomNav) return false
        return mentionsSearch(step.text) || mentionsSearch(step.desc) ||
            mentionsSearch(step.viewId.substringAfter(":id/")) ||
            step.className.contains("SearchView") || step.className.contains("EditText")
    }

    private fun keyboardShowing() = allWindows().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    /** True when pressing Enter did something: the box went away, was cleared or changed, or the keyboard closed. */
    private fun submitted(box: AccessibilityNodeInfo, before: String?, keyboardBefore: Boolean): Boolean {
        if (!box.refresh() || !box.isVisibleToUser) return true
        if (box.text?.toString() != before) return true
        return keyboardBefore && !keyboardShowing()
    }

    /**
     * Where the keyboard's Enter key is: the key labelled Enter, Search, Go, Done or Send; otherwise the rightmost
     * key of the bottom row, which is where every common keyboard puts it.
     */
    private fun keyboardEnterPoint(): PointF? {
        val ime = allWindows().firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return null
        val area = Rect().also(ime::getBoundsInScreen)
        if (area.isEmpty) return null
        val r = Rect()
        val center = { n: AccessibilityNodeInfo -> n.getBoundsInScreen(r); PointF(r.exactCenterX(), r.exactCenterY()) }
        val root = ime.root
        if (root != null) {
            collect(root, limit = 1500) { n ->
                n.isVisibleToUser && labels(n).any { label ->
                    val l = label.lowercase()
                    l in ENTER_KEY_LABELS || l.startsWith("enter") || l.endsWith(" enter")
                }
            }.maxByOrNull { it.getBoundsInScreen(r); r.bottom * 10_000L + r.right }?.let { return center(it) }

            val keys = collect(root, limit = 1500) { n ->
                n.childCount == 0 && n.isVisibleToUser && run {
                    n.getBoundsInScreen(r)
                    !r.isEmpty && r.width() < area.width() * 0.4f && r.height() < area.height() * 0.3f
                }
            }
            if (keys.size >= 15) {
                val bottoms = keys.map { it.getBoundsInScreen(r); r.bottom to r.height() }
                val lowest = bottoms.maxOf { it.first }
                val rowHeight = bottoms.first { it.first == lowest }.second
                keys.filter { it.getBoundsInScreen(r); r.bottom >= lowest - rowHeight / 2 }
                    .maxByOrNull { it.getBoundsInScreen(r); r.right }
                    ?.let { return center(it) }
            }
        }
        // Keyboards drawn as one picture: estimate the spot, leaving out the navigation bar under the keys.
        var bottom = area.bottom
        allWindows().filter { it.type == AccessibilityWindowInfo.TYPE_SYSTEM }.forEach { w ->
            w.getBoundsInScreen(r)
            if (r.top > area.centerY() && r.top < bottom && r.width() > area.width() / 2) bottom = r.top
        }
        // With gesture navigation the keyboard's own window also holds the strip under the keys, with the hide and
        // switch-keyboard buttons. Guessing into that strip opens the "Choose input method" picker instead of Enter.
        if (bottom >= screenRect().bottom - 2) {
            val strip = navigationInset()
            if (bottom - strip > area.top + area.height() / 2) bottom -= strip
        }
        val height = bottom - area.top
        return PointF(area.right - area.width() * 0.075f, bottom - height * 0.12f)
    }

    /** How much a node and a screen area overlap: 1 for the same spot, 0 for no overlap. */
    private fun overlap(node: AccessibilityNodeInfo, area: Rect): Float {
        if (area.isEmpty) return 0f
        val r = nodeBounds(node)
        val shared = Rect()
        if (!shared.setIntersect(r, area)) return 0f
        val sharedArea = shared.width().toFloat() * shared.height()
        val union = r.width().toFloat() * r.height() + area.width().toFloat() * area.height() - sharedArea
        return if (union <= 0f) 0f else sharedArea / union
    }

    /**
     * True once typing can start: the keyboard is up, or a text box other than the tapped bar has focus or appeared.
     * Some search bars (like the Google app's) are drawn as a text box themselves, so their mere presence doesn't
     * mean the search screen opened.
     */
    private fun textBoxReady(pkg: String, standIn: Rect): Boolean {
        if (keyboardShowing()) return true
        val roots = rootsFor("")
        val focused = roots.firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
        if (focused != null && focused.isEditable && overlap(focused, standIn) < 0.5f) return true
        val scoped = roots.filter { pkg.isEmpty() || it.packageName?.toString() == pkg }
        return scoped.any { root ->
            collect(root, limit = 1500) { it.isEditable && it.isVisibleToUser && overlap(it, standIn) < 0.5f }
                .isNotEmpty()
        }
    }

    /** The search bar on the current window, preferring the top of that window over a bottom "Search" tab. */
    private fun findSearchBar(pkg: String, preferPopup: Boolean? = null): AccessibilityNodeInfo? {
        return rootsFor(pkg, preferPopup).flatMap { root ->
            collect(root) { node ->
                node.isVisibleToUser && (labels(node).any(::mentionsSearch) ||
                    mentionsSearch(node.viewIdResourceName?.substringAfter(":id/")))
            }
        }.minByOrNull { node ->
            val area = windowAreaRect(node)
            val r = nodeBounds(node)
            if (r.top > area.top + area.height() * 0.75f) Int.MAX_VALUE else r.top - area.top
        }
    }

    /**
     * Opening Google search directly is only a stand-in for a search that really happened in Google: the Google app
     * itself, or the home screen's Google search bar. A tap meant for another app must never end up in Google.
     */
    private fun canOpenGoogleSearch(step: Step, nextPkg: String?): Boolean {
        if (packageManager.getLaunchIntentForPackage(GOOGLE_APP) == null) return false
        if (step.pkg == GOOGLE_APP) return true
        return step.pkg in launcherPkgs && (nextPkg == GOOGLE_APP || isSearchWidgetTap(step))
    }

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
        val roots = rootsFor(step.pkg, step.windowPreference)
        if (roots.isEmpty()) return null
        val editables = roots.flatMap { root -> collect(root) { it.isEditable && it.isVisibleToUser } }
        if (editables.isEmpty()) return null
        val targetBounds = expectedBounds(step)

        val focused = roots.firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
            ?.takeIf { it.isEditable && it.isVisibleToUser }

        if (step.viewId.isNotEmpty()) {
            val byId = editables.filter { it.viewIdResourceName == step.viewId }
            if (byId.isNotEmpty()) {
                if (step.desc.isNotEmpty()) {
                    byId.filter { editableMatchesDesc(it, step.desc) }
                        .minByOrNull { distance(it, targetBounds) }
                        ?.let { return it }
                }
                return byId.minByOrNull { distance(it, targetBounds) }
            }
        }

        if (step.desc.isNotEmpty()) {
            editables.filter { editableMatchesDesc(it, step.desc) }
                .minByOrNull { distance(it, targetBounds) }
                ?.let { return it }
            // Don't type into an obviously different text box (e.g. "Find a profile" instead of "Search or enter address").
            val hasUnlabeledCandidate = editables.any { editableHint(it).isEmpty() }
            if (!hasUnlabeledCandidate) return null
        }

        if (focused != null) return focused
        return editables.minByOrNull { distance(it, targetBounds) }
    }

    private fun scrollables(pkg: String, preferPopup: Boolean? = null): List<AccessibilityNodeInfo> =
        rootsFor(pkg, preferPopup).flatMap { root -> collect(root) { it.isScrollable && it.isVisibleToUser } }

    /** True for a node on a web page: Chrome and Android WebViews put the page under an "android.webkit.WebView". */
    private fun isWebContent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 60) {
            if (current.className?.toString() == "android.webkit.WebView") return true
            current = current.parent
            depth++
        }
        return false
    }

    /**
     * The list a recorded scroll moved. A list with a different ID, or one in a different part of its window,
     * belongs to another screen, and scrolling it would do the wrong thing.
     */
    private fun findScrollable(step: Step): AccessibilityNodeInfo? {
        val all = scrollables(step.pkg, step.windowPreference)
        val targetBounds = expectedBounds(step)
        if (step.viewId.isNotEmpty()) {
            all.filter { it.viewIdResourceName == step.viewId }
                .minByOrNull { distance(it, targetBounds) }
                ?.let { return it }
        }
        return all
            .filter { step.viewId.isEmpty() || it.viewIdResourceName.isNullOrEmpty() }
            .filter { targetBounds.isEmpty || overlap(it, targetBounds) >= 0.3f }
            .minByOrNull { distance(it, targetBounds) }
    }

    private fun gesture(
        stroke: GestureDescription.StrokeDescription,
        displayId: Int = Display.DEFAULT_DISPLAY,
        onSend: () -> Unit = {},
        done: (Boolean) -> Unit,
    ) {
        val builder = GestureDescription.Builder().addStroke(stroke)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && displayId != Display.DEFAULT_DISPLAY) {
            builder.setDisplayId(displayId)
        }
        val description = builder.build()
        // Injected touches hit our floating bar and touch layer like real fingers do, so they are made see-through
        // first. Android applies that a moment later, and a touch sent sooner lands back on them, so it waits until
        // they have been see-through long enough. The full-screen layer used while recording needs the longer wait.
        val hold = bar.holdPassThrough()
        val settle = if (bar.isCapturing) RECORD_SETTLE_MS else PLAY_SETTLE_MS
        var finished = false
        val finish: (Boolean) -> Unit = { ok ->
            if (!finished) {
                finished = true
                bar.releasePassThrough(hold)
                done(ok)
            }
        }
        handler.postDelayed({
            onSend()
            val accepted = dispatchGesture(description, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) = finish(true)
                override fun onCancelled(gestureDescription: GestureDescription?) = finish(false)
            }, null)
            if (accepted) handler.postDelayed({ finish(false) }, stroke.duration + GESTURE_FAILSAFE_MS) else finish(false)
        }, (settle - bar.passThroughAge).coerceAtLeast(0L))
    }

    private fun screenRect(): Rect {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) return Rect(wm.currentWindowMetrics.bounds)
        // The whole display, navigation bar included, so taps near the bottom aren't pulled up.
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        val display = wm?.defaultDisplay
        if (display != null) display.getRealMetrics(metrics) else metrics.setTo(resources.displayMetrics)
        return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

    private fun tapPoint(node: AccessibilityNodeInfo): PointF? {
        val r = nodeBounds(node)
        if (!r.intersect(screenRect()) || !r.intersect(windowAreaRect(node)) || r.isEmpty) return null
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

    private fun tapPath(x: Float, y: Float) = Path().apply { moveTo(x.coerceAtLeast(1f), y.coerceAtLeast(1f)) }

    private fun tapDuration(long: Boolean, holdMs: Long): Long = when {
        holdMs > 0L -> holdMs.coerceIn(50L, MAX_HOLD_MS)
        long -> 900L
        else -> TAP_MS
    }

    private fun tap(
        x: Float,
        y: Float,
        long: Boolean,
        holdMs: Long = 0L,
        displayId: Int = Display.DEFAULT_DISPLAY,
        done: (Boolean) -> Unit,
    ) {
        gesture(
            GestureDescription.StrokeDescription(tapPath(x, y), 0, tapDuration(long, holdMs)),
            displayId = displayId,
            done = done,
        )
    }

    private fun swipe(step: Step, done: (Boolean) -> Unit) {
        val curWin = liveWindowFor(step.winPkg.ifEmpty { step.pkg }, step.windowPreference)
        val liveRect = curWin?.let { Rect().also(it::getBoundsInScreen) }?.takeIf { !it.isEmpty }
        val exp = expectedBounds(step)
        val screen = screenRect()
        val area = when {
            !exp.isEmpty -> Rect(exp).apply {
                if (liveRect != null) intersect(liveRect)
                intersect(screen)
            }.takeIf { !it.isEmpty } ?: liveRect ?: screen
            liveRect != null -> liveRect
            else -> screen
        }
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
        gesture(GestureDescription.StrokeDescription(path, 0, 350L), displayId = windowDisplayId(curWin), done = done)
    }

    private inner class Player(private val macro: Macro) {
        var cancelled = false
        private var index = 0
        private var round = 0
        private var missed = 0
        private val total = macro.steps.size
        private val rounds = macro.repeat.coerceAtLeast(1)
        private var speed = macro.speed

        fun start() {
            bar.show(getColor(R.color.primary), status(), alignEnd = true, actions = playActions())
            beginRound()
        }

        private fun playActions(): List<Pair<String, () -> Unit>> = listOf(
            Speed.label(speed) to { changeSpeed() },
            "Stop" to { stopPlayback() },
        )

        /** Each tap on the speed button moves to the next speed, kept for the next run of this task too. */
        private fun changeSpeed() {
            speed = Speed.next(speed)
            bar.setActions(playActions())
            MacroStore.get(this@MacroService, macro.id)?.let {
                it.speed = speed
                MacroStore.upsert(this@MacroService, it)
            }
            notifyListeners()
        }

        /**
         * A pause shortened for the chosen speed. It never drops below [floor] (or the pause itself, if shorter), so a
         * screen still has a moment to react; at maximum speed that floor is all that's left.
         */
        private fun paced(ms: Long, floor: Long = MIN_PAUSE_MS): Long {
            val least = minOf(ms, floor)
            return if (speed == Speed.MAX) least else maxOf(ms / speed, least)
        }

        private fun pollMs() = paced(POLL_MS, 100L)

        private fun status(): String {
            val base = "Step ${minOf(index + 1, total)}/$total"
            return if (rounds > 1) "$base  Run ${round + 1}/$rounds" else base
        }

        private fun later(ms: Long, block: () -> Unit) {
            handler.postDelayed({ if (!cancelled) block() }, ms)
        }

        private fun now() = SystemClock.uptimeMillis()

        /** The app the task moves on to after the current step, to tell what a home screen tap was meant to open. */
        private fun nextPkg(): String? = macro.steps.drop(index + 1)
            .firstOrNull { it.type != StepType.WAIT && it.pkg.isNotEmpty() }?.pkg

        private fun beginRound() {
            index = 0
            if (willGoHomeOnStart(macro)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                later(paced(900, 400)) { next() }
            } else {
                // Keep existing pop-up and main-screen windows intact without pressing Home.
                later(paced(450, 250)) {
                    if (activeAppPackage() == packageName) {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                        later(paced(450, 250)) { next() }
                    } else {
                        next()
                    }
                }
            }
        }

        private fun next() {
            if (cancelled) return
            if (index >= total) {
                round++
                if (round < rounds) beginRound() else finish()
                return
            }
            val step = macro.steps[index]
            if (step.type == StepType.SCROLL && scrollIsOnlyToFind(step)) {
                // The swipes only brought the next item into view. Replay finds it faster on its own.
                if (skippedForward == null) skippedForward = step.forward
                index++
                next()
                return
            }
            bar.setStatus(status())
            // Waits added with the Wait button are kept as they are: they were asked for on purpose. Every other pause
            // is the time that really passed while recording, however long, shortened only by the chosen speed.
            val run = { execute(step, now() + FIND_TIMEOUT_MS) }
            if (step.type == StepType.WAIT) waitOut(step.delayMs, scaled = false, done = run)
            else waitOut((step.delayMs - waitedJustBefore()).coerceAtLeast(MIN_STEP_GAP_MS), scaled = true, done = run)
        }

        /** Wait button pauses right before the current step, which newer recordings count inside the step's own pause. */
        private fun waitedJustBefore(): Long {
            if (!macro.waitsInGap) return 0L
            var waited = 0L
            var i = index - 1
            while (i >= 0 && macro.steps[i].type == StepType.WAIT) waited += macro.steps[i--].delayMs
            return waited
        }

        /**
         * Waits out a pause of [ms], one tick at a time, so a long pause counts down on the bar and a speed change
         * applies to the rest of it at once. A [scaled] pause is recorded time, shortened for the chosen speed.
         */
        private fun waitOut(ms: Long, scaled: Boolean, counting: Boolean = false, done: () -> Unit) {
            val left = if (scaled) paced(ms) else ms
            val countdown = counting || left >= COUNTDOWN_FROM_MS
            if (countdown) bar.setStatus("${status()}  Wait ${timeLeft(left)}")
            if (left <= WAIT_TICK_MS) {
                later(left) {
                    if (countdown) bar.setStatus(status())
                    done()
                }
                return
            }
            val used = if (scaled) WAIT_TICK_MS * speed else WAIT_TICK_MS
            later(WAIT_TICK_MS) { waitOut(ms - used, scaled, countdown, done) }
        }

        private fun timeLeft(ms: Long): String {
            val seconds = (ms + 999) / 1000
            return if (seconds < 60) "${seconds}s" else "%d:%02d".format(seconds / 60, seconds % 60)
        }

        private fun advance(ok: Boolean) {
            if (cancelled) return
            if (askingCopy) {
                askingCopy = false
                bar.hideTapCatcher()
            }
            if (!ok) missed++
            index++
            next()
        }

        private fun finish() {
            player = null
            mode = Mode.IDLE
            bar.hide()
            notifyListeners()
            val into = pendingInsertion
            pendingInsertion = null
            if (into != null) {
                // Give the last screen a moment to settle so recording starts on what the task really shows.
                handler.postDelayed({ startRecording(into) }, INSERT_START_DELAY_MS)
                return
            }
            toast(if (missed == 0) "Task finished" else "Task finished. $missed step(s) could not be matched exactly.")
        }

        private fun execute(step: Step, deadline: Long) {
            stepStartedAt = now()
            seeks = 0
            seekDone = false
            jumped = false
            regrabs = 0
            pickedCopy = false
            triedHomeIcon = false
            if (step.type != StepType.WAIT) {
                seekForward = skippedForward ?: true
                seekSoon = skippedForward != null || step.created.isNotEmpty()
                skippedForward = null
            }
            when (step.type) {
                StepType.LAUNCH_APP -> launch(step, deadline)
                StepType.BACK -> { performGlobalAction(GLOBAL_ACTION_BACK); advance(true) }
                StepType.HOME -> { performGlobalAction(GLOBAL_ACTION_HOME); advance(true) }
                StepType.RECENTS -> { performGlobalAction(GLOBAL_ACTION_RECENTS); advance(true) }
                StepType.WAIT -> advance(true)
                StepType.CLICK, StepType.LONG_CLICK -> {
                    // An app's own copy button puts something new on the clipboard; pastes after it use that.
                    if (isCopyLabel(step.text) || isCopyLabel(step.desc)) lastCopied = null
                    click(step, deadline)
                }
                StepType.SET_TEXT -> type(step, deadline)
                StepType.ENTER -> enter(step, deadline)
                StepType.SCROLL -> scroll(step, deadline)
                StepType.DRAG -> drag(step, deadline)
                StepType.COPY -> copy(step, deadline)
                StepType.PASTE -> paste(step, deadline)
                StepType.OPEN_URL -> openLink(step, deadline)
            }
        }

        /**
         * Replays a pop-up window move, resize/scaling (bigger or smaller), maximize/minimize/close drag, or
         * edge/sidebar swipe. Maps the grab point onto the pop-up's current bounds so it works even if the window
         * started at a slightly different position or scale, and retries once if a window move/resize didn't budge.
         */
        private fun drag(step: Step, deadline: Long, retried: Boolean = false) {
            if (!step.hasTapPoint || !step.hasDragEnd) {
                advance(false)
                return
            }
            val targetPkg = step.winPkg.ifEmpty { step.pkg }.takeIf { it.isNotEmpty() && it !in OEM_CHROME_PKGS }
            val needsLiveWindow = !step.winBounds.isEmpty && targetPkg != null && step.inPopup
            val curWinInfo = if (targetPkg != null) liveWindowFor(targetPkg, step.windowPreference) else null
            if (needsLiveWindow && curWinInfo == null && now() < deadline - FIND_TIMEOUT_MS + 3500) {
                later(pollMs()) { drag(step, deadline, retried) }
                return
            }
            val curWin = curWinInfo?.let { Rect().also(it::getBoundsInScreen) }?.takeIf { !it.isEmpty }
            val screen = screenRect()
            val scaledTargetWin = if (!step.targetWinBounds.isEmpty) {
                scaleRectToScreen(step.targetWinBounds, step.screenW, step.screenH)
            } else {
                Rect()
            }
            // Already at the recorded pop-up size & spot (within 24dp on every side): skip redundant resize/move.
            if (!retried && curWin != null && !scaledTargetWin.isEmpty) {
                val tol = dp(24)
                val alreadyMatches = abs(curWin.left - scaledTargetWin.left) <= tol &&
                    abs(curWin.top - scaledTargetWin.top) <= tol &&
                    abs(curWin.right - scaledTargetWin.right) <= tol &&
                    abs(curWin.bottom - scaledTargetWin.bottom) <= tol
                if (alreadyMatches) {
                    advance(true)
                    return
                }
            }

            val rawStart = scalePointToScreen(step.tapX, step.tapY, step.screenW, step.screenH)
            val rawEnd = scalePointToScreen(step.endX, step.endY, step.screenW, step.screenH)
            val startPt = if (curWin != null && !step.winBounds.isEmpty) {
                mapPointBetweenWindows(step.tapX, step.tapY, step.winBounds, curWin, edgeAnchored = true)
            } else {
                rawStart
            }
            val endPt = computeDragEnd(step, curWin, scaledTargetWin, startPt, rawStart, rawEnd, screen)
            val adjustedStart = if (retried && curWin != null) {
                nudgeTowardBorder(startPt, curWin, dp(6).toFloat())
            } else {
                startPt
            }

            val clampedStart = clampToScreen(adjustedStart, screen)
            val clampedEnd = clampToScreen(endPt, screen)
            val path = buildDragPath(step, clampedStart, clampedEnd, rawStart, rawEnd, screen)
            // Keep window drags smooth even at high replay speed so OEM window managers don't treat them as flings.
            val duration = (if (retried) maxOf(step.holdMs, 550L) else step.holdMs).coerceIn(250L, 4500L)
            val displayId = windowDisplayId(curWinInfo)

            bar.showTapIndicator(clampedStart.x, clampedStart.y, R.color.primary)
            gesture(GestureDescription.StrokeDescription(path, 0, duration), displayId = displayId) { ok ->
                later(DRAG_SETTLE_MS) {
                    if (!retried && curWin != null && !scaledTargetWin.isEmpty && targetPkg != null) {
                        val afterInfo = liveWindowFor(targetPkg, preferPopup = null)
                        val afterWin = afterInfo?.let { Rect().also(it::getBoundsInScreen) }
                        val tol = dp(16)
                        val changed = afterWin == null ||
                            abs(afterWin.left - curWin.left) > tol ||
                            abs(afterWin.top - curWin.top) > tol ||
                            abs(afterWin.right - curWin.right) > tol ||
                            abs(afterWin.bottom - curWin.bottom) > tol
                        if (!changed) {
                            drag(step, deadline, retried = true)
                            return@later
                        }
                    }
                    advance(ok)
                }
            }
        }

        private fun computeDragEnd(
            step: Step,
            curWin: Rect?,
            scaledTargetWin: Rect,
            startPt: PointF,
            rawStart: PointF,
            rawEnd: PointF,
            screen: Rect,
        ): PointF {
            if (curWin != null && !step.winBounds.isEmpty && !scaledTargetWin.isEmpty && !isFullScreenRect(scaledTargetWin, screen)) {
                val sizeTol = dp(20)
                val isMoveOnly = abs(step.targetWinBounds.width() - step.winBounds.width()) < sizeTol &&
                    abs(step.targetWinBounds.height() - step.winBounds.height()) < sizeTol
                if (isMoveOnly) {
                    val dx = scaledTargetWin.exactCenterX() - curWin.exactCenterX()
                    val dy = scaledTargetWin.exactCenterY() - curWin.exactCenterY()
                    return PointF(startPt.x + dx, startPt.y + dy)
                }
                return mapPointBetweenWindows(step.tapX, step.tapY, step.winBounds, scaledTargetWin, edgeAnchored = true)
            }
            return rawEnd
        }

        private fun nudgeTowardBorder(pt: PointF, win: Rect, amount: Float): PointF {
            val dLeft = abs(pt.x - win.left)
            val dRight = abs(pt.x - win.right)
            val dTop = abs(pt.y - win.top)
            val dBottom = abs(pt.y - win.bottom)
            var nx = pt.x
            var ny = pt.y
            val threshold = dp(40).toFloat()
            if (dLeft < threshold && dLeft <= dRight) nx = if (pt.x < win.left) pt.x + amount else pt.x - amount
            else if (dRight < threshold) nx = if (pt.x > win.right) pt.x - amount else pt.x + amount
            if (dTop < threshold && dTop <= dBottom) ny = if (pt.y < win.top) pt.y + amount else pt.y - amount
            else if (dBottom < threshold) ny = if (pt.y > win.bottom) pt.y - amount else pt.y + amount
            return PointF(nx, ny)
        }

        private fun buildDragPath(
            step: Step,
            start: PointF,
            end: PointF,
            rawStart: PointF,
            rawEnd: PointF,
            screen: Rect,
        ): Path {
            val decoded = decodePath(step.pathPoints)
            val path = Path()
            if (decoded.size >= 3) {
                val rawDx = rawEnd.x - rawStart.x
                val rawDy = rawEnd.y - rawStart.y
                val newDx = end.x - start.x
                val newDy = end.y - start.y
                val scaled = decoded.map { scalePointToScreen(it.x, it.y, step.screenW, step.screenH) }
                path.moveTo(start.x, start.y)
                for (i in 1 until scaled.lastIndex) {
                    val t = i.toFloat() / scaled.lastIndex.toFloat()
                    val p = scaled[i]
                    val mappedX = if (abs(rawDx) > 20f) {
                        start.x + (p.x - rawStart.x) * (newDx / rawDx)
                    } else {
                        start.x + newDx * t + (p.x - rawStart.x)
                    }
                    val mappedY = if (abs(rawDy) > 20f) {
                        start.y + (p.y - rawStart.y) * (newDy / rawDy)
                    } else {
                        start.y + newDy * t + (p.y - rawStart.y)
                    }
                    val c = clampToScreen(PointF(mappedX, mappedY), screen)
                    path.lineTo(c.x, c.y)
                }
                path.lineTo(end.x, end.y)
            } else {
                path.moveTo(start.x, start.y)
                path.lineTo(end.x, end.y)
            }
            return path
        }

        private fun openLink(step: Step, deadline: Long) {
            if (step.input.isEmpty()) {
                launch(step.copy(fresh = false), deadline)
                return
            }
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(step.input))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val opts = popupLaunchOptions(step)
            when {
                runCatching { startActivity(Intent(view).setPackage(step.pkg), opts) }.isSuccess ->
                    waitForApp(step.pkg, deadline)
                runCatching { startActivity(view, opts) }.isSuccess -> later(1500) { advance(true) }
                else -> advance(false)
            }
        }

        private var lastCopied: String? = null
        /** True after a copy step found nothing to copy, so the paste after it doesn't paste old clipboard text. */
        private var copyFailed = false
        /** What the copy step found on the last look; it is copied only once the same words show twice in a row. */
        private var copySeen: String? = null

        /**
         * Copies what the recorded element shows now, so a changing value (like a one-time code) is current. The page
         * must hold still first: text read while it is still loading is often a different element's.
         */
        private fun copy(step: Step, deadline: Long) {
            val value = findCopySource(step)?.let(::copyText).orEmpty()
            val done = { v: String ->
                copySeen = null
                copyFailed = false
                setClipboard(v)
                lastCopied = v
                advance(true)
            }
            when {
                value.isNotEmpty() && (value == copySeen || now() >= deadline) -> done(value)
                value.isNotEmpty() -> {
                    copySeen = value
                    later(paced(400L, 200L)) { copy(step, deadline) }
                }
                now() < deadline -> {
                    copySeen = null
                    later(pollMs()) { copy(step, deadline) }
                }
                else -> {
                    copySeen = null
                    copyFailed = true
                    toast("The text to copy was not found, so nothing was copied")
                    advance(false)
                }
            }
        }

        /**
         * The element the copy step recorded, and only that one. Each way of finding it must agree with what was
         * recorded (same words, same ID, or the same spot next to the same fixed label), never just whatever text
         * now sits at that spot of the page.
         */
        private fun findCopySource(step: Step): AccessibilityNodeInfo? {
            val roots = rootsFor(step.pkg, step.windowPreference)
            if (roots.isEmpty()) return null
            val targetBounds = expectedBounds(step)
            val usable = { n: AccessibilityNodeInfo ->
                n.isVisibleToUser && copyText(n).isNotEmpty() && !coversHalfWindow(n) &&
                    !nodeBounds(n).isEmpty
            }
            val nearest = { nodes: List<AccessibilityNodeInfo> ->
                nodes.minByOrNull { if (targetBounds.isEmpty) 0.0 else distance(it, targetBounds) }
            }
            val anchored = { n: AccessibilityNodeInfo -> step.context.isEmpty() || hasAnchorNear(n, step.context) }
            val sameKind = { n: AccessibilityNodeInfo ->
                step.className.isEmpty() || n.className?.toString() == step.className
            }
            // Recorded before fixed labels were saved: the spot must still be the same element, not a neighbour.
            val sameSpot = { n: AccessibilityNodeInfo ->
                if (step.context.isNotEmpty()) sameKind(n) && hasAnchorNear(n, step.context)
                else !targetBounds.isEmpty && overlap(n, targetBounds) >= 0.5f
            }

            // 1. The same words are still there (a value that didn't change this time).
            if (step.input.isNotEmpty()) {
                val recorded = step.input
                val same = roots.flatMap { root ->
                    collect(root) { n ->
                        usable(n) && copyText(n).let { t -> t == recorded || (recorded.length >= 200 && t.startsWith(recorded)) }
                    }
                }
                nearest(same.filter(anchored).ifEmpty { same })?.let { return it }
            }
            // 2. The element's ID, next to the same fixed label when several share it.
            if (step.viewId.isNotEmpty()) {
                val byId = roots.flatMap { it.findAccessibilityNodeInfosByViewId(step.viewId) }.filter(usable)
                nearest(byId.filter(anchored))?.let { return it }
            }
            // 3. Its place in the screen's layout, still the same kind of element next to the same label.
            if (step.nodePath.isNotEmpty()) {
                roots.firstNotNullOfOrNull { root ->
                    nodeAtPath(root, step.nodePath)?.takeIf { usable(it) && sameSpot(it) }
                }?.let { return it }
            }
            // 4. The words at the recorded spot, under the same conditions.
            if (targetBounds.isEmpty) return null
            val x = targetBounds.centerX()
            val y = targetBounds.centerY()
            return roots.firstNotNullOfOrNull { root -> smallestTextNode(root) { it.contains(x, y) } }
                ?.takeIf(sameSpot)
        }

        private fun paste(step: Step, deadline: Long) {
            if (copyFailed) {
                // The clipboard still holds something from before the task; pasting it would fill the box with junk.
                toast("Nothing was pasted, because the copy before it found no text")
                advance(false)
                return
            }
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
                    if (!ok) ok = keyboardPaste(field)
                    advance(ok)
                }
                now() < deadline -> later(pollMs()) { paste(step, deadline) }
                else -> advance(false)
            }
        }

        private fun launch(step: Step, deadline: Long) {
            // If this app is already open in the expected pop-up window (or in Keep-open-windows mode), keep it in place
            // instead of tearing down the floating window with FLAG_ACTIVITY_CLEAR_TASK.
            val existing = liveWindowFor(step.pkg, step.windowPreference)
            if (existing != null && (step.inPopup || (!willGoHomeOnStart(macro) && !step.fresh))) {
                later(paced(300, 150)) { advance(true) }
                return
            }
            val intent = packageManager.getLaunchIntentForPackage(step.pkg)
            if (intent == null) {
                toast("${appLabel(this@MacroService, step.pkg)} is not installed")
                advance(false)
                return
            }
            val clearTask = step.fresh && !step.inPopup && willGoHomeOnStart(macro)
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    if (clearTask) Intent.FLAG_ACTIVITY_CLEAR_TASK else Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
            val opts = popupLaunchOptions(step)
            try {
                startActivity(intent, opts)
            } catch (e: Exception) {
                advance(false)
                return
            }
            waitForApp(step.pkg, deadline, launched = step)
        }

        private fun waitForApp(pkg: String, deadline: Long, enteredAt: Long = 0L, launched: Step? = null) {
            val inApp = rootInActiveWindow?.packageName?.toString() == pkg || rootsFor(pkg).isNotEmpty()
            var until = deadline
            if (!inApp && launched != null && !pickedCopy && pickAppCopy(launched)) {
                pickedCopy = true
                // Choosing the copy (and maybe going back to the home screen for its icon) takes a few seconds; asking
                // the person which copy to use takes as long as they need.
                until = deadline + if (askingCopy) COPY_CHOICE_MS else 5000
            }
            val firstSeen = if (inApp && enteredAt == 0L) now() else enteredAt
            val uiReady = inApp && (isAppUiReady(pkg) || now() - firstSeen >= 3500L)
            when {
                uiReady -> later(paced(400, 200)) { advance(true) }
                now() < until -> later(pollMs()) { waitForApp(pkg, until, firstSeen, launched) }
                else -> advance(inApp)
            }
        }

        private var pickedCopy = false
        private var triedHomeIcon = false
        private var askingCopy = false
        private var warnedUnrecorded = false

        /** The choices in Android's "which copy" question for [label], each with the name it shows there. */
        private fun copyOptions(step: Step, label: String): List<Pair<AccessibilityNodeInfo, String>> =
            allWindows().mapNotNull { it.root }
                .filter { root ->
                    val p = root.packageName?.toString().orEmpty()
                    p != step.pkg && p != packageName && p !in launcherPkgs
                }
                .flatMap { root ->
                    collect(root, limit = 800) { n -> n.isVisibleToUser && labels(n).any { it.contains(label, ignoreCase = true) } }
                }
                .map { n -> n to labels(n).first { it.contains(label, ignoreCase = true) } }
                .distinctBy { it.second.lowercase() }

        /**
         * Phones that run two copies of an app (App Cloner, Dual Apps, Parallel Apps) ask which one to open. A copy
         * picked on an earlier run is tapped again. Otherwise the recorded home screen icon decides: when its name
         * marks it as the copy (or names it some other way), the matching choice is tapped. Many launchers show the
         * clone under the plain app name, so a plain name says nothing: then the same icon is tapped on the home screen
         * again, which opens exactly the copy that was recorded. With no icon recorded at all, the person is asked once.
         */
        private fun pickAppCopy(step: Step): Boolean {
            val label = appLabel(this@MacroService, step.pkg).trim()
            if (label.isEmpty() || label == step.pkg) return false
            val options = copyOptions(step, label)
            if (options.size < 2) return false
            val saved = step.appCopy.trim()
            options.firstOrNull { saved.isNotEmpty() && it.second.equals(saved, ignoreCase = true) }?.let { pick ->
                clickNode(touchableAround(pick.first) ?: pick.first, long = false) {}
                return true
            }
            val icon = step.desc.trim()
            val extra = icon.replace(label, "", ignoreCase = true).trim(' ', '(', ')', '-', ':', ',')
            val markedCopy = { name: String -> isCopyName(name.replace(label, " ", ignoreCase = true)) }
            val named = when {
                markedCopy(icon) -> options.firstOrNull { markedCopy(it.second) }
                extra.isNotEmpty() && !icon.equals(label, ignoreCase = true) ->
                    options.firstOrNull { it.second.contains(extra, ignoreCase = true) }
                else -> null
            }
            if (named != null) {
                clickNode(touchableAround(named.first) ?: named.first, long = false) {}
                return true
            }
            if (icon.isNotEmpty() && !triedHomeIcon) {
                triedHomeIcon = true
                openFromHomeIcon(step)
                return true
            }
            // Nothing recorded says which copy: picking one would be a guess (often the wrong one), so ask.
            if (icon.isEmpty()) {
                askForCopy(step, label)
                return true
            }
            val pick = options.firstOrNull { it.second.equals(icon, ignoreCase = true) }
                ?: options.minByOrNull { it.second.length }
                ?: return false
            clickNode(touchableAround(pick.first) ?: pick.first, long = false) {}
            return true
        }

        /** Covers the screen until the person taps the copy of the app this task should open. */
        private fun askForCopy(step: Step, label: String) {
            askingCopy = true
            bar.showTapCatcher("Tap the $label this task uses. Replay will remember it.") { x, y ->
                onCopyTapped(step, label, x, y)
            }
        }

        private fun onCopyTapped(step: Step, label: String, x: Float, y: Float) {
            if (cancelled || !askingCopy) return
            val r = Rect()
            val chosen = copyOptions(step, label).firstOrNull { (node, _) ->
                (touchableAround(node) ?: node).getBoundsInScreen(r)
                r.contains(x.toInt(), y.toInt())
            }
            if (chosen == null) {
                // Not one of the copies (a checkbox like "Always", or a tap beside the question): pass it on, then ask
                // again while the question is still showing.
                tap(x, y, long = false) {
                    later(500) {
                        if (askingCopy && copyOptions(step, label).size >= 2) askForCopy(step, label)
                    }
                }
                return
            }
            askingCopy = false
            rememberCopy(step, chosen.second)
            clickNode(touchableAround(chosen.first) ?: chosen.first, long = false) {}
        }

        /** Saves the picked copy on every "open" step of that app that didn't record one, in this run and the task. */
        private fun rememberCopy(step: Step, name: String) {
            val undecided = { s: Step ->
                s.type == StepType.LAUNCH_APP && s.pkg == step.pkg && s.desc.isBlank() && s.appCopy.isEmpty()
            }
            val fill = { steps: MutableList<Step> ->
                for (i in steps.indices) if (undecided(steps[i])) steps[i] = steps[i].copy(appCopy = name)
            }
            fill(macro.steps)
            MacroStore.get(this@MacroService, macro.id)?.let { stored ->
                fill(stored.steps)
                MacroStore.upsert(this@MacroService, stored)
            }
            notifyListeners()
            toast("Saved: this task opens $name")
        }

        /**
         * Closes the "which copy" question, goes to the home screen and taps the icon tapped while recording. If the
         * icon isn't on the home screen, the app is asked for again and the copy is picked by name instead.
         */
        private fun openFromHomeIcon(step: Step) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            later(900) {
                val icon = homeIcon(step)
                if (icon != null) {
                    clickNode(touchableAround(icon) ?: icon, long = false) {}
                    return@later
                }
                val intent = packageManager.getLaunchIntentForPackage(step.pkg)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                if (intent != null && runCatching { startActivity(intent) }.isSuccess) pickedCopy = false
            }
        }

        /** The home screen icon named like the recorded one; of several, the one nearest the recorded spot. */
        private fun homeIcon(step: Step): AccessibilityNodeInfo? {
            val name = step.desc.trim()
            if (name.isEmpty()) return null
            val shortened = Regex("(…|\\.\\.\\.)$")
            val matches = launcherPkgs.flatMap { rootsFor(it) }.flatMap { root ->
                collect(root, limit = 2000) { n ->
                    n.isVisibleToUser && labels(n).any { l ->
                        l.equals(name, ignoreCase = true) ||
                            (shortened.containsMatchIn(l) && l.length > 4 &&
                                name.startsWith(l.replace(shortened, ""), ignoreCase = true))
                    }
                }
            }.filter { onScreen(it) }
            if (matches.size <= 1) return matches.firstOrNull()
            val spot = recordedTapPoint(step) ?: return matches.first()
            val r = Rect()
            return matches.minByOrNull { n ->
                n.getBoundsInScreen(r)
                hypot((r.exactCenterX() - spot.x).toDouble(), (r.exactCenterY() - spot.y).toDouble())
            }
        }

        private fun isCopyName(name: String): Boolean = COPY_NAME.containsMatchIn(name)

        /** Said once per run: a tap saved with nothing to find it by can only be fixed by recording it again. */
        private fun warnUnrecorded() {
            if (warnedUnrecorded) return
            warnedUnrecorded = true
            toast("Step ${index + 1} was skipped: Replay never recorded where that tap was. Record this task again with Tap on (blue).")
        }

        private fun click(
            step: Step,
            deadline: Long,
            wentHome: Boolean = false,
            triedAutoEnter: Boolean = false,
            autoScrolls: Int = 0,
        ) {
            val isChrome = step.pkg in OEM_CHROME_PKGS
            // Home screen taps (widgets like the Google search bar) need the home screen to be showing.
            if (step.pkg in launcherPkgs && !step.inPopup && !wentHome && rootsFor(step.pkg).isEmpty()) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                later(900) { click(step, deadline + 900, wentHome = true) }
                return
            }
            val appExpected = step.pkg.isNotEmpty() && step.pkg !in launcherPkgs && !isChrome
            if (appExpected && rootsFor(step.pkg).isEmpty() && now() < deadline) {
                later(pollMs()) { click(step, deadline, wentHome = true, triedAutoEnter = triedAutoEnter, autoScrolls = autoScrolls) }
                return
            }
            if (step.created.isNotEmpty() && step.edge.isNotEmpty() && !jumped) {
                val appShowing = rootsFor(step.pkg).isNotEmpty()
                val list = if (appShowing && now() - stepStartedAt > 500) seekList(step) else null
                when {
                    list != null -> {
                        jumped = true
                        val forward = step.edge == "end"
                        // If the new item isn't at that end after all, look through the rest of the list from there.
                        seekForward = !forward
                        jumpToEdge(list, forward, 0) {
                            later(400) { click(step, now() + FIND_TIMEOUT_MS, wentHome = true) }
                        }
                        return
                    }
                    appShowing && now() - stepStartedAt > 2500 -> jumped = true
                    now() < deadline -> {
                        later(pollMs()) { click(step, deadline, wentHome, triedAutoEnter, autoScrolls) }
                        return
                    }
                }
            }
            val long = step.type == StepType.LONG_CLICK
            val search = !long && isSearchStep(step)
            // Search bars and OEM pop-up chrome controls often have no stable accessibility node, so don't wait the full timeout.
            val giveUpAt = when {
                isChrome && !step.hasIdentity -> now()
                isChrome -> minOf(deadline, deadline - FIND_TIMEOUT_MS + 3000)
                search -> minOf(deadline, deadline - FIND_TIMEOUT_MS + 3000)
                else -> deadline
            }
            val waiting = now() < giveUpAt
            // Wait for the exact element while time remains; only then settle for the closest partial match.
            val node = when {
                step.link.isNotEmpty() -> findLink(step)
                step.hasIdentity -> findTarget(step, strict = waiting)
                isChrome -> null
                step.nodePath.isNotEmpty() || !step.bounds.isEmpty -> findTarget(step, strict = false)
                else -> null
            }
            val fallbackPoint = recordedTapPoint(step)
            val fallbackDisplayId = windowDisplayId(
                liveWindowFor(step.winPkg.ifEmpty { step.pkg }, step.windowPreference),
            )
            val prevStep = macro.steps.getOrNull(index - 1)
            when {
                node != null && step.link.isNotEmpty() -> openResult(step, node, long)
                node != null && search -> openSearch(step, node)
                node != null -> {
                    // The element left while waiting for it to stop moving: the screen changed, so look again.
                    val lookAgain = if (regrabs < MAX_REGRABS) {
                        {
                            regrabs++
                            click(step, deadline, wentHome = true, triedAutoEnter = triedAutoEnter, autoScrolls = autoScrolls)
                        }
                    } else {
                        null
                    }
                    clickNode(node, long, step, onGone = lookAgain) {
                        confirmTap(step, node, long, now() + TAP_REACTION_MS, retried = false)
                    }
                }
                // A repeat of the tap just made (a double tap, or a tap while the screen was slow): its target has
                // usually moved on with the first tap, so don't spend the whole timeout searching for it.
                isRepeatTap(step, prevStep) && now() - stepStartedAt > REPEAT_TAP_MS -> advance(true)
                appExpected && !isAppUiReady(step.pkg) && now() < deadline ->
                    later(pollMs()) { click(step, deadline, wentHome = true, triedAutoEnter = triedAutoEnter, autoScrolls = autoScrolls) }
                // If the previous step typed text and the box is still focused, submit it via keyboard Enter.
                !triedAutoEnter && prevStep?.type == StepType.SET_TEXT &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    now() > deadline - FIND_TIMEOUT_MS + 2200 -> {
                    val focused = rootsFor(prevStep.pkg, prevStep.windowPreference)
                        .firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
                    if (focused != null && focused.isEditable) {
                        focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        later(1200) { click(step, deadline + 3000, wentHome = true, triedAutoEnter = true, autoScrolls = autoScrolls) }
                    } else {
                        later(pollMs()) { click(step, deadline, wentHome = true, triedAutoEnter = true, autoScrolls = autoScrolls) }
                    }
                }
                step.hasIdentity && waiting && !search && !isChrome && shouldSeek(step) -> seek(step, deadline)
                // If the previous step scrolled a list and the labeled item is still off-screen, scroll a bit further.
                prevStep?.type == StepType.SCROLL && !isChrome && (step.text.isNotEmpty() || step.desc.isNotEmpty()) &&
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
                (step.hasIdentity || step.nodePath.isNotEmpty()) && waiting ->
                    later(pollMs()) { click(step, deadline, wentHome = true, triedAutoEnter = triedAutoEnter, autoScrolls = autoScrolls) }
                // Tapping another result would open the wrong site, so go to the recorded address itself.
                step.link.isNotEmpty() -> openLinkDirectly(step)
                // Tapping the same-looking button on another card would open the wrong thing.
                step.context.isNotEmpty() -> advance(false)
                search -> openSearch(step, null)
                fallbackPoint == null -> {
                    if (!step.canBeLocated) warnUnrecorded()
                    advance(false)
                }
                // The labelled element never showed up and its old spot now holds something else (another list item,
                // another button): tapping there would open the wrong thing, so the step is skipped instead.
                !isChrome && spotHoldsSomethingElse(step, fallbackPoint) -> advance(false)
                else -> {
                    bar.showTapIndicator(fallbackPoint.x, fallbackPoint.y, R.color.primary)
                    tap(fallbackPoint.x, fallbackPoint.y, long, step.holdMs, displayId = fallbackDisplayId) { ok ->
                        advance(ok && (!step.hasIdentity || step.hasTapPoint || isChrome))
                    }
                }
            }
        }

        /**
         * Opens the matching search result. A result further down the page is brought into view first. Web pages
         * follow a link on the accessibility click, which also can't land on a toolbar drawn over the page; a real
         * tap follows only if the page stayed put.
         */
        private fun openResult(step: Step, node: AccessibilityNodeInfo, long: Boolean, shown: Boolean = false) {
            if (!shown && !onScreen(node) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                later(600) { openResult(step, findLink(step) ?: node, long, shown = true) }
                return
            }
            val windowBefore = rootInActiveWindow?.windowId
            if (!performClickAction(node, long)) {
                clickNode(node, long) { advance(true) }
                return
            }
            later(LINK_CHECK_MS) {
                val stayed = node.refresh() && onScreen(node) && rootInActiveWindow?.windowId == windowBefore
                if (stayed) clickNode(node, long) { advance(true) } else advance(true)
            }
        }

        private fun openLinkDirectly(step: Step) {
            toast("The result for ${step.linkHost} wasn't on the page, so Replay opened it directly")
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(step.link))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // The app the result was tapped in keeps the next steps working, when it can open links itself.
            val opened = runCatching { startActivity(Intent(view).setPackage(step.pkg)) }.isSuccess ||
                runCatching { startActivity(view) }.isSuccess
            if (opened) later(LINK_CHECK_MS) { advance(true) } else advance(false)
        }

        private var stepStartedAt = 0L
        private var seekForward = true
        private var seeks = 0
        private var seekDone = false
        /** Set when the recorded swipes before this tap were skipped, so the item is searched for right away. */
        private var seekSoon = false
        private var skippedForward: Boolean? = null
        private var jumped = false

        /** True when a recorded scroll only led to the next tap's item, which replay can find by itself. */
        private fun scrollIsOnlyToFind(scroll: Step): Boolean {
            val target = macro.steps.drop(index + 1)
                .firstOrNull { it.type != StepType.SCROLL && it.type != StepType.WAIT } ?: return false
            return (target.type == StepType.CLICK || target.type == StepType.LONG_CLICK) &&
                target.hasIdentity && target.pkg == scroll.pkg && !isSearchStep(target)
        }

        /**
         * After a short wait for the screen to load, an element that still isn't showing is looked for by scrolling
         * the app's list: down to the end first, then back up to the top.
         */
        private fun shouldSeek(step: Step): Boolean =
            !seekDone && seeks < (if (seekSoon) MAX_FAST_SEEKS else MAX_SEEKS) && step.pkg !in launcherPkgs &&
                now() - stepStartedAt > (if (seekSoon) 600L else paced(SEEK_AFTER_MS, 600L)) && rootsFor(step.pkg).isNotEmpty()

        /**
         * Scrolls [list] straight to its start or end, without stopping to look on the way. New items appear there,
         * and older ones with the same name sit further along.
         */
        private fun jumpToEdge(list: AccessibilityNodeInfo, forward: Boolean, moves: Int, done: () -> Unit) {
            if (moves == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val rows = list.collectionInfo?.rowCount ?: 0
                val toPosition = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.id
                if (rows > 0 && list.actionList.any { it.id == toPosition }) {
                    list.performAction(toPosition, Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, if (forward) rows - 1 else 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, 0)
                    })
                    later(300) { jumpToEdge(list, forward, 1, done) }
                    return
                }
            }
            if (moves >= MAX_JUMP_MOVES || !list.refresh() || !canScroll(list, forward)) {
                done()
                return
            }
            val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (!list.performAction(action)) {
                done()
                return
            }
            later(JUMP_MOVE_MS) { jumpToEdge(list, forward, moves + 1, done) }
        }

        private fun seek(step: Step, deadline: Long) {
            val list = seekList(step)
            // Scrolling a whole web page for a button that isn't there (often a repeated tap on a button the first tap
            // already replaced) only sends the page flying up and down. On a web page Replay scrolls to look for an
            // element only when the recording scrolled to reach it.
            if (list == null || (isWebContent(list) && !seekSoon && !scrolledToReach())) {
                seekDone = true
                later(pollMs()) { click(step, deadline, wentHome = true) }
                return
            }
            val action = if (seekForward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            when {
                list.performAction(action) -> {
                    seeks++
                    val settle = paced(if (seekSoon) FAST_SEEK_SETTLE_MS else SEEK_SETTLE_MS, 250L)
                    later(settle) { click(step, deadline + settle, wentHome = true) }
                }
                seekForward -> {
                    seekForward = false
                    later(pollMs()) { click(step, deadline, wentHome = true) }
                }
                else -> {
                    seekDone = true
                    later(pollMs()) { click(step, deadline, wentHome = true) }
                }
            }
        }

        /** True when the recording scrolled right before the current step, apart from pauses. */
        private fun scrolledToReach(): Boolean =
            macro.steps.take(index).lastOrNull { it.type != StepType.WAIT }?.type == StepType.SCROLL

        /** The list the element was in: the one around its recorded spot, otherwise the largest one in its window. */
        private fun seekList(step: Step): AccessibilityNodeInfo? {
            val lists = scrollables(step.pkg, step.windowPreference)
            val exp = expectedBounds(step)
            val area = { n: AccessibilityNodeInfo -> nodeBounds(n).let { it.width().toLong() * it.height() } }
            if (!exp.isEmpty) {
                lists.filter { n -> nodeBounds(n).contains(exp.centerX(), exp.centerY()) }
                    .minByOrNull(area)
                    ?.let { return it }
            }
            return lists.maxByOrNull(area)
        }

        /**
         * Search bars like the one in the Google app are stand-ins: touching them opens the real search screen.
         * Some ignore injected touches or the accessibility click, so try each way in turn until a text box is
         * ready for typing or the screen has moved on.
         */
        private fun openSearch(step: Step, node: AccessibilityNodeInfo?) {
            val area = node?.let(::nodeBounds) ?: expectedBounds(step)
            val point = node?.let { n -> resolveTapPoint(step, n)?.let { safePoint(n, it) ?: it } } ?: recordedTapPoint(step)
            val displayId = windowDisplayId(
                runCatching { node?.window }.getOrNull()
                    ?: liveWindowFor(step.winPkg.ifEmpty { step.pkg }, step.windowPreference),
            )
            val attempts = mutableListOf<(() -> Unit) -> Unit>()
            if (point != null) {
                attempts += { done ->
                    bar.showTapIndicator(point.x, point.y, R.color.primary)
                    tap(point.x, point.y, long = false, displayId = displayId) { done() }
                }
            }
            // Opening Google's search screen directly is the most dependable fallback, so it goes right after the tap.
            if (canOpenGoogleSearch(step, nextPkg())) attempts += { done -> openGoogleSearch(); done() }
            if (node != null) attempts += { done -> performClickAction(node, long = false); done() }
            if (point != null) {
                // A slightly longer press, a bit left of center, avoids the mic and camera icons on the bar.
                val x = if (area.isEmpty) point.x else area.left + area.width() * 0.3f
                attempts += { done ->
                    bar.showTapIndicator(x, point.y, R.color.primary)
                    val path = Path().apply { moveTo(x, point.y) }
                    gesture(GestureDescription.StrokeDescription(path, 0, 180L), displayId = displayId) { done() }
                }
            }
            tryAttempts(step, node, area, attempts, 0)
        }

        private fun tryAttempts(
            step: Step,
            standIn: AccessibilityNodeInfo?,
            area: Rect,
            attempts: List<(() -> Unit) -> Unit>,
            i: Int,
        ) {
            if (cancelled) return
            if (i >= attempts.size) {
                advance(false)
                return
            }
            attempts[i] {
                waitForSearchOpen(step, standIn, area, now() + 1500) { ready ->
                    if (ready) advance(true) else tryAttempts(step, standIn, area, attempts, i + 1)
                }
            }
        }

        private fun waitForSearchOpen(
            step: Step,
            standIn: AccessibilityNodeInfo?,
            area: Rect,
            until: Long,
            done: (Boolean) -> Unit,
        ) {
            later(pollMs()) {
                when {
                    textBoxReady(step.pkg, area) || standInGone(step, standIn, area) -> done(true)
                    now() < until -> waitForSearchOpen(step, standIn, area, until, done)
                    else -> done(false)
                }
            }
        }

        /**
         * True when the tapped element left the screen, meaning the tap did something (a search suggestion that
         * opened its results, for example). An element redrawn in the same spot doesn't count.
         */
        private fun standInGone(step: Step, standIn: AccessibilityNodeInfo?, area: Rect): Boolean {
            if (standIn == null) return false
            if (standIn.refresh() && standIn.isVisibleToUser) return false
            val again = findTarget(step) ?: return true
            return overlap(again, area) < 0.5f
        }

        /**
         * Taps like a real finger first at the exact recorded spot on the element. Some controls
         * (Google's search bar, for one) accept the accessibility "click" command and then do nothing,
         * but always respond to a real touch.
         */
        private fun clickNode(
            node: AccessibilityNodeInfo,
            long: Boolean,
            step: Step? = null,
            onGone: (() -> Unit)? = null,
            revealed: Boolean = false,
            done: () -> Unit,
        ) {
            whenSettled(node, nodeBounds(node), 0) { present ->
                if (!present && onGone != null) {
                    onGone()
                    return@whenSettled
                }
                val preferred = if (step != null) resolveTapPoint(step, node) else tapPoint(node)
                val point = preferred?.let { safePoint(node, it) }
                val holdMs = step?.holdMs ?: 0L
                val displayId = windowDisplayId(runCatching { node.window }.getOrNull())
                tapSignature = screenSignature(step?.pkg ?: node.packageName?.toString().orEmpty())
                lastTapGesture = point != null
                when {
                    point != null -> {
                        bar.showTapIndicator(point.x, point.y, R.color.primary)
                        tap(point.x, point.y, long, holdMs, displayId = displayId) { ok ->
                            if (!ok) {
                                lastTapGesture = false
                                performClickAction(node, long)
                            }
                            done()
                        }
                    }
                    // Covered by a pop-up window, a bar, the keyboard or a dialog: bring it into the open, then measure again.
                    !revealed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id) ->
                        later(400) { clickNode(node, long, step, onGone, revealed = true, done = done) }
                    // Still covered: the accessibility click reaches exactly this element without touching what's on top.
                    performClickAction(node, long) -> done()
                    preferred != null -> {
                        lastTapGesture = true
                        bar.showTapIndicator(preferred.x, preferred.y, R.color.primary)
                        tap(preferred.x, preferred.y, long, holdMs, displayId = displayId) { done() }
                    }
                    else -> done()
                }
            }
        }

        private var tapSignature = 0
        private var lastTapGesture = true

        /**
         * A tap the app swallowed (sent while the screen was still busy, or a control that ignores one kind of tap)
         * leaves the screen exactly as it was. When that happens and what the next step needs still isn't there, the
         * element is pressed once more the other way: the accessibility click after a finger tap, or a finger tap
         * after the accessibility click.
         *
         * A changed screen proves a finger tap worked. After only the accessibility click it may just be a list still
         * loading (apps often ignore that click), so then what the next step needs has to show up as well.
         */
        private fun confirmTap(step: Step, node: AccessibilityNodeInfo, long: Boolean, until: Long, retried: Boolean) {
            if (cancelled) return
            val changed = screenSignature(step.pkg) != tapSignature
            if (long || !nextStepMissing() || (changed && (lastTapGesture || retried))) {
                advance(true)
                return
            }
            if (now() < until) {
                later(TAP_REACTION_POLL_MS) { confirmTap(step, node, long, until, retried) }
                return
            }
            if (retried || !node.refresh() || !node.isVisibleToUser) {
                advance(true)
                return
            }
            val point = tapPoint(node)?.let { safePoint(node, it) }
            val displayId = windowDisplayId(runCatching { node.window }.getOrNull())
            val viaAction = lastTapGesture && performClickAction(node, long = false)
            if (!viaAction && point != null) {
                lastTapGesture = true
                bar.showTapIndicator(point.x, point.y, R.color.primary)
                tap(point.x, point.y, long = false, displayId = displayId) { }
            } else if (!viaAction) {
                advance(true)
                return
            }
            later(TAP_REACTION_POLL_MS) { confirmTap(step, node, long, now() + TAP_REACTION_MS, retried = true) }
        }

        /** True when what the next step works on (a text box to type in, a labelled element to tap) isn't on screen. */
        private fun nextStepMissing(): Boolean {
            val next = macro.steps.drop(index + 1).firstOrNull { it.type != StepType.WAIT } ?: return false
            return when (next.type) {
                StepType.SET_TEXT -> next.input.isNotEmpty() && findEditable(next) == null
                StepType.CLICK, StepType.LONG_CLICK ->
                    next.hasIdentity && next.link.isEmpty() && !isSearchStep(next) && next.pkg !in OEM_CHROME_PKGS &&
                        findTarget(next, strict = true) == null
                else -> false
            }
        }

        /**
         * Waits until [node] stops moving (a screen sliding in, a pop-up animating, a list still loading) so the tap
         * lands where the element really is, not where it was a moment ago. Reports false if it disappeared meanwhile.
         */
        private fun whenSettled(node: AccessibilityNodeInfo, last: Rect, checks: Int, done: (Boolean) -> Unit) {
            later(SETTLE_CHECK_MS) {
                if (!node.refresh() || !node.isVisibleToUser) {
                    done(false)
                    return@later
                }
                val current = nodeBounds(node)
                if (current == last || checks >= MAX_SETTLE_CHECKS) done(true) else whenSettled(node, current, checks + 1, done)
            }
        }

        private var regrabs = 0

        private fun isRepeatTap(step: Step, prev: Step?): Boolean =
            prev != null && step.hasIdentity && step.delayMs < REPEAT_TAP_MS &&
                (prev.type == StepType.CLICK || prev.type == StepType.LONG_CLICK) &&
                prev.pkg == step.pkg && prev.inPopup == step.inPopup && prev.viewId == step.viewId &&
                prev.text == step.text && prev.desc == step.desc

        private fun type(step: Step, deadline: Long, triedOpening: Boolean = false) {
            if (copyFailed && step.input.contains(CLIP_MARK)) {
                toast("Nothing was pasted, because the copy before it found no text")
                advance(false)
                return
            }
            val node = findEditable(step)
            when {
                node != null && step.input.contains(CLIP_MARK) -> typeWithClipboard(node, step.input.split(CLIP_MARK))
                node != null -> {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.input)
                    }
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    lastTyped = node
                    val accepted = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    later(300) { confirmTyped(node, step.input, accepted) }
                }
                // Clearing a box that isn't on screen any more: there is nothing left to clear.
                step.input.isEmpty() && now() > deadline - FIND_TIMEOUT_MS + 1500 -> advance(true)
                // No text box yet, usually because the tap on a search bar was never recorded. Open it ourselves.
                !triedOpening && (step.desc.isEmpty() || mentionsSearch(step.desc)) &&
                    now() > deadline - FIND_TIMEOUT_MS + 2500 -> {
                    // Typing belongs to the app it was recorded in; a home screen search bar would lead elsewhere.
                    val bar = if (step.pkg in launcherPkgs) null else findSearchBar(step.pkg, step.windowPreference)
                    when {
                        bar != null -> clickNode(bar, long = false) { later(1200) { type(step, deadline + 3000, true) } }
                        step.pkg == GOOGLE_APP && canOpenGoogleSearch(step, GOOGLE_APP) -> {
                            openGoogleSearch()
                            later(1500) { type(step, deadline + 3000, true) }
                        }
                        else -> later(pollMs()) { type(step, deadline, true) }
                    }
                }
                now() < deadline -> later(pollMs()) { type(step, deadline, triedOpening) }
                else -> advance(false)
            }
        }

        /**
         * Types a box's text where parts were pasted while recording: the typed words go in as recorded, and the
         * clipboard is pasted into each pasted spot, so the box gets what this run copied, not what was pasted back then.
         */
        private fun typeWithClipboard(node: AccessibilityNodeInfo, parts: List<String>) {
            val typed = parts.joinToString("")
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            lastTyped = node
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, typed)
            })
            // From the last spot to the first, so a paste doesn't move the spots still to come.
            for (i in parts.size - 2 downTo 0) {
                val at = parts.subList(0, i + 1).sumOf { it.length }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, at)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, at)
                })
                if (!node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) keyboardPaste(node)
            }
            later(300) { confirmPasted(node, parts) }
        }

        private fun confirmPasted(node: AccessibilityNodeInfo, parts: List<String>) {
            // The box went away once filled (a code box that sends itself): the paste did its job.
            if (!node.refresh()) {
                advance(true)
                return
            }
            val typed = parts.joinToString("")
            val shown = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
            if (shown.length > typed.length && showsInOrder(shown, parts)) {
                advance(true)
                return
            }
            // The app took no paste (or the clipboard was empty): put in what this run copied itself, if anything.
            val copied = lastCopied
            if (copied == null) {
                advance(false)
                return
            }
            val full = parts.joinToString(copied)
            val accepted = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, full)
            })
            later(300) { confirmTyped(node, full, accepted) }
        }

        private fun showsInOrder(shown: String, parts: List<String>): Boolean {
            var from = 0
            for (part in parts) {
                if (part.isEmpty()) continue
                val at = shown.indexOf(part, from)
                if (at < 0) return false
                from = at + part.length
            }
            return true
        }

        /**
         * Some boxes (in apps drawn with their own toolkit) say they took the text but stay empty. Those get the text
         * through the keyboard connection, or else pasted in, replacing whatever the box held.
         */
        private fun confirmTyped(node: AccessibilityNodeInfo, input: String, accepted: Boolean, triedKeyboard: Boolean = false) {
            if (input.isEmpty() || !node.refresh() || shows(node, input)) {
                advance(accepted || input.isEmpty())
                return
            }
            // The keyboard connection leaves the clipboard alone, so a paste later in the task still gets what it copied.
            if (!triedKeyboard && keyboardReplaceText(node, input)) {
                later(300) { confirmTyped(node, input, accepted, triedKeyboard = true) }
                return
            }
            setClipboard(input)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val length = node.text?.length ?: 0
            if (length > 0) {
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, length)
                })
            }
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            // Put back what the task copied, so a later paste gets that and not these typed words.
            lastCopied?.let(::setClipboard)
            later(300) { advance(node.refresh() && shows(node, input)) }
        }

        private var lastTyped: AccessibilityNodeInfo? = null

        /** The box this task typed into last, when it is still on screen (setting text doesn't always focus it). */
        private fun lastTypedBox(pkg: String): AccessibilityNodeInfo? = lastTyped?.takeIf { box ->
            box.refresh() && box.isVisibleToUser && (pkg.isEmpty() || box.packageName?.toString() == pkg)
        }

        private fun shows(node: AccessibilityNodeInfo, input: String): Boolean {
            val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
            val shown = if (showingHint) "" else node.text?.toString().orEmpty()
            return shown.trim() == input.trim() || (input.isNotBlank() && shown.contains(input.trim()))
        }

        /**
         * Presses Enter in the text box. Many apps ignore Android's Enter command, so when nothing happens the
         * keyboard's own Enter key is tapped, just like a finger would.
         */
        private fun enter(step: Step, deadline: Long, raisedKeyboard: Boolean = false) {
            val prevTyped = macro.steps.getOrNull(index - 1)?.takeIf { it.type == StepType.SET_TEXT }
            val node = rootsFor(step.pkg, step.windowPreference)
                .firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
                ?.takeIf { it.isEditable }
                ?: lastTypedBox(step.pkg)?.also { it.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
                ?: prevTyped?.let(::findEditable)?.also { it.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
            if (node == null) {
                when {
                    keyboardShowing() && now() > deadline - FIND_TIMEOUT_MS + 1500 ->
                        if (imeEditorAction()) later(ENTER_CHECK_MS) { advance(true) } else tapEnterKey()
                    now() < deadline -> later(pollMs()) { enter(step, deadline, raisedKeyboard) }
                    else -> advance(false)
                }
                return
            }
            // The keyboard needs to be up to take the key; tapping the box brings it back.
            if (!keyboardShowing() && !raisedKeyboard) {
                clickNode(node, long = false) { later(700) { enter(step, deadline, raisedKeyboard = true) } }
                return
            }
            pressEnter(node, node.text?.toString(), keyboardShowing(), attempt = 0)
        }

        /**
         * Tries each way of pressing Enter in turn, stopping as soon as one works: the keyboard's own action key through
         * its connection (exact, Android 13+), then Android's Enter command, and only then a tap on the key's position.
         */
        private fun pressEnter(box: AccessibilityNodeInfo, before: String?, keyboardBefore: Boolean, attempt: Int) {
            val sent = when (attempt) {
                0 -> imeEditorAction()
                1 -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    box.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                else -> {
                    if (keyboardShowing()) tapEnterKey() else advance(false)
                    return
                }
            }
            if (!sent) {
                pressEnter(box, before, keyboardBefore, attempt + 1)
                return
            }
            later(ENTER_CHECK_MS) {
                if (submitted(box, before, keyboardBefore)) advance(true)
                else pressEnter(box, before, keyboardBefore, attempt + 1)
            }
        }

        private fun tapEnterKey() {
            val point = keyboardEnterPoint()
            if (point == null) {
                advance(false)
                return
            }
            val popupsBefore = windowIds()
            bar.showTapIndicator(point.x, point.y, R.color.primary)
            tap(point.x, point.y, long = false) { ok ->
                later(ENTER_CHECK_MS) {
                    // A wrong guess can open a system menu (the keyboard picker); close it so later steps still run.
                    advance(ok && !dismissNewPopup(popupsBefore))
                }
            }
        }

        private fun scroll(step: Step, deadline: Long) {
            val node = findScrollable(step)
            // Give the list a moment to appear, but not the full timeout: a list that never shows up usually means
            // a different screen is open.
            val giveUpAt = deadline - FIND_TIMEOUT_MS + 3000
            when {
                node != null -> scrollNode(node, step, step.count)
                now() < giveUpAt -> later(pollMs()) { scroll(step, deadline) }
                // Swiping a different list would only move the wrong thing, so skip the step instead.
                rootsFor(step.pkg, step.windowPreference).isEmpty() || scrollables(step.pkg, step.windowPreference).isNotEmpty() -> advance(false)
                // Screens with nothing Android can scroll (games, custom drawing) only respond to a real swipe.
                else -> swipeTimes(step, step.count)
            }
        }

        private fun scrollNode(node: AccessibilityNodeInfo, step: Step, remaining: Int) {
            if (remaining <= 0) {
                advance(true)
                return
            }
            val action = if (step.forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (node.performAction(action)) later(paced(500, 250)) { scrollNode(node, step, remaining - 1) }
            else swipeTimes(step, remaining)
        }

        private fun swipeTimes(step: Step, remaining: Int) {
            if (remaining <= 0) {
                advance(true)
                return
            }
            swipe(step) { later(paced(450, 250)) { swipeTimes(step, remaining - 1) } }
        }
    }
}
