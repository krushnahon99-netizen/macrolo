package com.stepreplay.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Region
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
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

/**
 * A site opened from a page of search results while a task replays. Some sites reload themselves and throw the task
 * back to those results; remembering the page lets Replay notice that and open the site again.
 */
private class SiteVisit(
    /** The step that tapped the search result. */
    val step: Step,
    /** Where that step sits in the task. */
    val at: Int,
    /**
     * The pages of other sites the results page links to, which tell that page apart from the site itself. Whole
     * pages, not just sites: a site's own menus and footer often link to the same sites its search results show
     * (its X, GitHub or App Store page), but rarely to the same pages.
     */
    val resultPages: Set<String>,
) {
    val host = step.linkHost
    /** Set once the site took over from the results page, so a site still loading isn't taken for being sent back. */
    var left = false
    var reopens = 0
}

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
        /** How long a list goes on scrolling by itself after the finger lifts from a swipe (a fling). */
        private const val SWIPE_FLING_MS = 2500L
        /** The longest scroll events arriving close together after a swipe still count as that swipe's fling. */
        private const val SWIPE_FLING_CAP_MS = 6000L
        /** With Tap off, how long a web page counts as still moving by itself after a tap (pages load slowly). */
        private const val WEB_SETTLE_MS = 2500L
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
        /** How long a scroll to the end of a list waits for the list to be able to move that way (it may be loading). */
        private const val END_SCROLL_WAIT_MS = 1500L
        /** Moves past twice the recorded screens a scroll to the end may take, for a list that grew since recording. */
        private const val END_EXTRA_MOVES = 10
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
        /** A page linking to at least this many other sites is a list of search results. */
        private const val RESULTS_MIN_SITES = 3
        /** How many times one site that threw the task back to its search results is opened again. */
        private const val MAX_SITE_REOPENS = 2
        /** How often a run looks whether the site opened from search results has shown yet. */
        private const val SITE_WATCH_MS = 1000L
        /** Shorter typed words could be a page's title by chance. */
        private const val TITLE_MIN_CHARS = 8
        /** Buttons that leave a web page on purpose: going back, or closing an app's built-in browser. */
        private val LEAVE_LABELS = setOf("back", "go back", "navigate up", "close", "close tab", "exit")
        private val LEAVE_IDS = setOf("back_button", "close_button", "custom_tabs_close_button", "up")
        private val URL_BAR_IDS = listOf("url_bar", "location_bar_edit_text", "mozac_browser_toolbar_url_view", "url_field")
        private val HOST_PATTERN = Regex("^[\\w-]+(\\.[\\w-]+)+(:\\d+)?([/?#].*)?$")
        private const val SYSTEM_UI = "com.android.systemui"
        /** Android 13+ shows what was just copied in a small preview, cut to this many characters. */
        private const val CLIP_PREVIEW_MAX = 500
        /** How long after Clip > Paste or a menu's Paste button the box's change counts as that paste. */
        private const val PASTE_EXPECTED_MS = 2500L
        /**
         * How long a task waits for the Paste button of a long-press menu before pressing the box again, and after
         * that before pasting into the box itself.
         */
        private const val PASTE_MENU_WAIT_MS = 2000L
        /** A one-time code row has one small box per character: 4 to 8 of them side by side. */
        private const val CODE_BOXES_MIN = 4
        private const val CODE_BOXES_MAX = 8
        /** How long an app gets to put in a paste from a long-press menu or the keyboard before a code row is finished. */
        private const val PASTE_SETTLE_MS = 600L
        /** The pause between keys when a code is typed into its row one box at a time. */
        private const val KEY_GAP_MS = 150L
        /** How long after a tap on a copy button the clipboard is read, once the app has copied. */
        private const val COPY_SETTLE_MS = 700L
        /** The longest label a copy button has ("Copy", "Copy code", "Tap to copy"); a message starting with "Copy" is longer. */
        private const val COPY_LABEL_MAX_CHARS = 30
        private const val COPY_LABEL_MAX_WORDS = 4
        /** How much longer a text box gets to show what was typed (web pages are slow) before the clipboard is borrowed. */
        private const val TYPED_RECHECK_MS = 700L
        /**
         * How long a scroll that only leads to a copy waits for the text to show up before scrolling: a web page often
         * is still loading the email when the scroll's turn comes.
         */
        private const val COPY_READY_WEB_MS = 4000L
        private const val COPY_READY_MS = 1000L
        /** How long a tap set to pick a random item waits for other items like it to show (a list still loading). */
        private const val RANDOM_LOOK_MS = 3000L
        /** How many of one step's latest random picks the next runs avoid, so repeated runs spread over the list. */
        private const val RANDOM_RECENT_PICKS = 5
        /** Items of one kind in a list are about as wide as each other; heights vary more (titles wrap to more lines). */
        private const val SAME_KIND_WIDTH_MIN = 0.75f
        private const val SAME_KIND_WIDTH_MAX = 1.33f
        private const val SAME_KIND_HEIGHT_MIN = 0.5f
        private const val SAME_KIND_HEIGHT_MAX = 2.0f
        /** An item is picked only when at least this much of its height is on screen, so the tap surely lands on it. */
        private const val ITEM_SHOWING_MIN = 0.5f
        /** Elements sharing more than this much of the smaller one's area are one item (a card and the frame inside). */
        private const val SAME_ITEM_OVERLAP = 0.3f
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
    /** The first item showing in the last list scrolled, for lists that report items instead of pixels. */
    private var lastScrollIndex = -1
    /**
     * The scroll step being recorded (its place in [recorded]): the swipes counted for it, and how many screens the
     * list really moved. A fling covers many screens in one swipe, so the step's count goes by whichever is more.
     */
    private var scrollStepAt = -1
    private var scrollStepSwipes = 0
    private var scrollStepScreens = 0f
    /** Until when scroll events come from the person's last swipe, its fling included. Only used while Tap is on. */
    private var swipeScrollUntil = 0L
    private var swipeScrollCap = 0L
    /** Which way the last swipe moved the content: true for further down or along (finger moving up or left). */
    private var swipeForward = true
    private var lastClickTime = 0L
    private var lastBackTime = 0L
    private var lastWindowChangeTime = 0L
    private var imeVisible = false
    private var currentPkg = ""
    private var launcherPkgs = emptySet<String>()
    private var ignoredPkgs = emptySet<String>()
    private var keyboardPkgs = emptySet<String>()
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
    /** Until when changes in a row of code boxes still belong to a paste: the app fills the boxes one after another. */
    private var codePasteUntil = 0L
    private var lastPreviewCheck = 0L

    /** A part of a box's text that was pasted from the clipboard, starting at [start]. */
    private class Pasted(var start: Int, val text: String)
    /** The text of a box typed into while recording, and where clipboard pastes sit in it. */
    private class BoxText(var text: String, val pastes: MutableList<Pasted> = mutableListOf())
    private val boxTexts = mutableMapOf<String, BoxText>()
    private class TextEdit(val from: Int, val removed: Int, val added: String)

    /** What the items of one list have in common: their class, ID, about the same size, and reacting to touch. */
    private class ItemKind(val className: String, val viewId: String, val width: Int, val height: Int, val touchable: Boolean)

    /** An item picked at random, where to tap it (as fractions of its width and height), and its name. */
    private class RandomPick(val node: AccessibilityNodeInfo, val relX: Float, val relY: Float, val name: String)

    /** The latest random picks of each task step ("task id#step index"), so the next runs pick other items. */
    private val recentPicks = mutableMapOf<String, ArrayDeque<String>>()

    /** A touch caught while recording and sent on to the app, kept briefly in case it lands back on the touch layer. */
    private class SentTouch(val path: Path, val start: PointF, val durationMs: Long, val isTap: Boolean, val long: Boolean) {
        var sentAt = 0L
        var resends = 0
    }
    private val sentTouches = mutableListOf<SentTouch>()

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
        keyboardPkgs = keyboards.toSet()
        ignoredPkgs = keyboardPkgs + "com.android.systemui" + packageName
        val browse = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        browserPkgs = packageManager.queryIntentActivities(browse, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
            .toSet()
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
            startRecording(Insertion(macro.id, 0))
            return
        }
        pendingInsertion = Insertion(macro.id, point)
        toast("Playing steps 1 to $point. Recording starts when they finish.")
        play(macro.copy(steps = macro.steps.take(point).toMutableList(), repeat = 1))
    }

    fun startRecording() = startRecording(null)

    private fun startRecording(into: Insertion?) {
        if (mode != Mode.IDLE) return
        refreshPackageSets()
        insertion = into
        recorded.clear()
        sentTouches.clear()
        val continuing = into != null && into.at > 0
        // Continuing a task starts in the app it left open; knowing that keeps it from being recorded as "Open app".
        currentPkg = if (continuing) foregroundPkg().orEmpty() else ""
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
        lastScrollIndex = -1
        scrollStepAt = -1
        scrollStepSwipes = 0
        scrollStepScreens = 0f
        swipeScrollUntil = 0L
        swipeScrollCap = 0L
        lastWindowChangeTime = 0L
        ignoreScrollUntil = 0L
        boxTexts.clear()
        pasteExpectedUntil = 0L
        codePasteUntil = 0L
        knownClip = null
        knownClipAt = 0L
        // Replay's own screen is in front right now, the one moment Android lets it see what was copied before.
        rememberClip(readClipboard(this))
        imeVisible = isImeOpen()
        recordingStartedAt = SystemClock.uptimeMillis()
        mode = Mode.RECORDING
        if (!continuing) performGlobalAction(GLOBAL_ACTION_HOME)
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
        "Clip" to { showClipActions() },
        "Stop" to { stopRecording() },
    )

    private fun activeChips(): Set<String> = if (captureTouches) setOf("Tap") else emptySet()

    private fun showClipActions() {
        bar.setActions(listOf(
            "Copy" to { startClipCapture(copy = true) },
            "Paste" to { startClipCapture(copy = false) },
            "Cancel" to { bar.setActions(recordActions(), activeChips()) },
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
        val root = topWindowAt(x, y)?.root ?: return null
        return smallestTextNode(root) { it.contains(x, y) }
    }

    private fun smallestTextNode(root: AccessibilityNodeInfo, where: (Rect) -> Boolean): AccessibilityNodeInfo? {
        val r = Rect()
        return collect(root) { n ->
            n.isVisibleToUser && copyText(n).isNotEmpty() && !coversHalfScreen(n) &&
                run { n.getBoundsInScreen(r); !r.isEmpty && where(r) }
        }.minByOrNull { it.getBoundsInScreen(r); r.width().toLong() * r.height() }
    }

    /**
     * Fixed words next to the copied text (like "Your code" beside a code), looked for again when the task runs so
     * it copies the same thing, not whatever happens to be at that spot on the page this time.
     */
    private fun copyAnchor(node: AccessibilityNodeInfo, value: String): String {
        val r = Rect()
        val screen = screenRect()
        val limit = screen.width().toLong() * screen.height() / 4
        var current = node.parent
        var depth = 0
        while (current != null && depth < 6) {
            current.getBoundsInScreen(r)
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
        val r = Rect()
        val screen = screenRect()
        val limit = screen.width().toLong() * screen.height() / 4
        var current = node.parent
        var depth = 0
        while (current != null && depth < 6) {
            current.getBoundsInScreen(r)
            if (r.width().toLong() * r.height() > limit) break
            if (collect(current, limit = 300) { it.isVisibleToUser && copyText(it).equals(label, ignoreCase = true) }.isNotEmpty()) {
                return true
            }
            current = current.parent
            depth++
        }
        return false
    }

    /**
     * Text elements next to an element labelled [label] (a copy step's fixed words), wherever on the page it is now.
     * A page that moved or loaded a little differently still gives the value beside that label, not what took its spot.
     */
    private fun textsNearLabel(roots: List<AccessibilityNodeInfo>, label: String): List<AccessibilityNodeInfo> {
        val r = Rect()
        val screen = screenRect()
        val limit = screen.width().toLong() * screen.height() / 4
        val labelNodes = roots.flatMap { root ->
            collect(root) { it.isVisibleToUser && copyText(it).equals(label, ignoreCase = true) }
        }
        val found = LinkedHashSet<AccessibilityNodeInfo>()
        for (labelNode in labelNodes.take(5)) {
            var current = labelNode.parent
            var depth = 0
            while (current != null && depth < 6) {
                current.getBoundsInScreen(r)
                if (r.width().toLong() * r.height() > limit) break
                found += collect(current, limit = 300) { it != labelNode && it.isVisibleToUser && copyText(it).isNotEmpty() }
                current = current.parent
                depth++
            }
        }
        return found.filter { hasAnchorNear(it, label) }
    }

    /**
     * True when [found] could be a new value of what a copy step recorded ([was]): a code for a code, a price for a
     * price. Text that merely sits where the value used to be, like a page footer, doesn't pass.
     */
    private fun looksLikeCopied(found: String, was: String): Boolean {
        val old = was.trim()
        val new = found.trim()
        if (old.isEmpty()) return true
        if (new.isEmpty()) return false
        // Only the first 200 characters of long text were kept.
        if (old.length >= 200) return new.length >= 100
        if (old.any(Char::isDigit) && new.none(Char::isDigit)) return false
        val oldPlain = old.filterNot { it.isWhitespace() || it == '-' }
        val newPlain = new.filterNot { it.isWhitespace() || it == '-' }
        if (oldPlain.isNotEmpty() && oldPlain.all(Char::isDigit)) {
            return newPlain.isNotEmpty() && newPlain.all(Char::isDigit) && abs(newPlain.length - oldPlain.length) <= 2
        }
        if (old.none(Char::isWhitespace)) {
            return new.none(Char::isWhitespace) && new.length in (old.length / 2).coerceAtLeast(1)..(old.length * 2 + 2)
        }
        return new.length in (old.length / 3).coerceAtLeast(1)..(old.length * 3 + 10)
    }

    private fun recordPasteAt(x: Float, y: Float) {
        if (mode != Mode.RECORDING) return
        val field = pasteTargetAt(x.toInt(), y.toInt())
        val pkg = field?.packageName?.toString().orEmpty()
        if (field == null || pkg in ignoredPkgs) {
            toast("That is not a text box. Tap the box you want to paste into.")
            return
        }
        // The paste changes the box's text. That change is recorded as this paste (it takes over the step added here),
        // so typing more in the box afterwards keeps the pasted part as a paste.
        addStep(describeNode(StepType.PASTE, pkg, field).copy(text = ""))
        pasteExpectedUntil = SystemClock.uptimeMillis() + PASTE_EXPECTED_MS
        val row = codeBoxRow(field)
        val size = if (row == null) codeBoxSize(field) else null
        if (row == null && size == null) {
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (!field.performAction(AccessibilityNodeInfo.ACTION_PASTE)) toast("This app did not accept the paste")
            return
        }
        // Each box of a code row takes one character, and a box made for a code keeps only so many characters (or
        // digits only), so a pasted code would be cut to its first digit, and "Your code is 482913" refused.
        withRecordedCode(row?.size ?: size ?: 0) { code ->
            if (mode != Mode.RECORDING) return@withRecordedCode
            pasteExpectedUntil = SystemClock.uptimeMillis() + PASTE_EXPECTED_MS
            when {
                code == null -> {
                    val target = row?.first() ?: field
                    target.refresh()
                    target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    if (!target.performAction(AccessibilityNodeInfo.ACTION_PASTE)) toast("This app did not accept the paste")
                }
                row != null -> putInRow(row, code)
                else -> setBoxText(field, code)
            }
        }
    }

    /**
     * The text box a tap at (x, y) pastes into: the box tapped, or one inside or around it. Many code rows only draw
     * their boxes, over one text box that really holds the code (or beside a hidden one); tapping a drawn box gives that
     * text box.
     */
    private fun pasteTargetAt(x: Int, y: Int): AccessibilityNodeInfo? {
        val node = nodeAt(x, y) ?: return null
        editableNear(node)?.let { return it }
        val root = topWindowAt(x, y)?.root ?: return null
        val r = Rect()
        collect(root) { n -> n.isEditable && n.isVisibleToUser && run { n.getBoundsInScreen(r); r.contains(x, y) } }
            .minByOrNull { it.getBoundsInScreen(r); r.width().toLong() * r.height() }
            ?.let { return it }
        var current = node.parent
        var depth = 0
        while (current != null && depth < 4) {
            if (coversHalfScreen(current)) break
            collect(current, limit = 300) { it.isEditable && !it.isPassword }
                .singleOrNull()
                ?.takeIf { codeBoxSize(it) != null }
                ?.let { return it }
            current = current.parent
            depth++
        }
        return null
    }

    /**
     * The one-time code for a paste into a code row or code box of [size] characters (0 when unknown) while recording:
     * from [hint], the clipboard, or what Replay knows was copied. Android 10 and later hide the clipboard from Replay,
     * so when none of them holds a code a see-through window takes focus for a moment to read it (that can close the
     * keyboard). Null when there is no code to find.
     */
    private fun withRecordedCode(size: Int, hint: String? = null, done: (String?) -> Unit) {
        val codeOf = { text: String? -> text?.let { codeForBox(it, size) } }
        val known = codeOf(hint) ?: codeOf(readClipboard(this)) ?: codeOf(knownClip)
        if (known != null) {
            done(known)
            return
        }
        bar.readClipboardWithFocus { text ->
            text?.let(::rememberClip)
            done(codeOf(text))
        }
    }

    private fun setBoxText(box: AccessibilityNodeInfo, text: String): Boolean {
        box.refresh()
        box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        })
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

    /**
     * The row of one-character boxes that a one-time code goes into (one box per digit), sorted left to right, when
     * [node] is one of them. Such a box keeps only one character, so a whole code pasted or typed into it is cut to its
     * first digit or refused. Wider boxes, like the four groups of a card number, don't count.
     */
    private fun codeBoxRow(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo>? {
        if (!node.isEditable || node.maxTextLength > 1 || codeBoxText(node).length > 1) return null
        val r = Rect()
        node.getBoundsInScreen(r)
        val maxWidth = screenRect().width() / 4
        if (r.isEmpty || r.width() > maxWidth || r.width() > r.height() * 3 / 2) return null
        val o = Rect()
        val sameRow = { n: AccessibilityNodeInfo ->
            n.isEditable && n.isVisibleToUser && n.maxTextLength <= 1 && codeBoxText(n).length <= 1 &&
                run {
                    n.getBoundsInScreen(o)
                    !o.isEmpty && o.width() <= maxWidth &&
                        abs(o.centerY() - r.centerY()) <= r.height() / 2 &&
                        abs(o.height() - r.height()) <= r.height() / 3 &&
                        abs(o.width() - r.width()) <= r.width() / 3
                }
        }
        var current = node.parent
        var depth = 0
        while (current != null && depth < 4) {
            val boxes = collect(current, limit = 300, predicate = sameRow)
            if (boxes.size > CODE_BOXES_MAX) return null
            if (boxes.size >= CODE_BOXES_MIN) return boxes.sortedBy { it.getBoundsInScreen(o); o.left }
            current = current.parent
            depth++
        }
        return null
    }

    private fun codeBoxText(node: AccessibilityNodeInfo): String {
        val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
        return if (showingHint) "" else node.text?.toString().orEmpty().trim()
    }

    /**
     * How many characters [node] holds when it is one text box made for a whole one-time code: a box with the code's
     * boxes drawn over or beside it (how most web pages and many apps build a code row), or a box limited to 4 to 8
     * characters. Null for any other box. Check [codeBoxRow] first: a row of separate boxes is one of those instead.
     */
    private fun codeBoxSize(node: AccessibilityNodeInfo): Int? {
        if (!node.isEditable || node.isPassword || node.maxTextLength in 1 until CODE_BOXES_MIN) return null
        drawnCodeBoxes(node)?.let { return it.size }
        return node.maxTextLength.takeIf { it in CODE_BOXES_MIN..CODE_BOXES_MAX }
    }

    /**
     * The boxes drawn for a one-time code around the single text box that really holds it: 4 to 8 shapes of the same
     * size side by side, none of them a text box, lying over [input] (or near it, when it is hidden). Left to right.
     */
    private fun drawnCodeBoxes(input: AccessibilityNodeInfo): List<AccessibilityNodeInfo>? {
        val r = Rect()
        input.getBoundsInScreen(r)
        val minSide = (resources.displayMetrics.density * 12).toInt()
        val hidden = r.width() < minSide || r.height() < minSide
        val maxWidth = screenRect().width() / 4
        val o = Rect()
        var current = input.parent
        var depth = 0
        while (current != null && depth < 3) {
            if (coversHalfScreen(current)) return null
            val shapes = collect(current, limit = 300) { n ->
                n != input && !n.isEditable && n.isVisibleToUser && run {
                    n.getBoundsInScreen(o)
                    o.width() in minSide..maxWidth && o.height() >= minSide &&
                        o.width() <= o.height() * 3 / 2 && o.height() <= o.width() * 2
                }
            }.map { it to Rect().also(it::getBoundsInScreen) }
            val row = boxLineIn(shapes)
            if (row != null) {
                val span = Rect(row.first().second).apply { row.forEach { union(it.second) } }
                if (hidden || Rect.intersects(r, span)) return row.map { it.first }
            }
            current = current.parent
            depth++
        }
        return null
    }

    /** The longest line of 4 to 8 same-size shapes side by side, one per column, left to right. */
    private fun boxLineIn(shapes: List<Pair<AccessibilityNodeInfo, Rect>>): List<Pair<AccessibilityNodeInfo, Rect>>? {
        val byLeft = shapes.sortedBy { it.second.left }
        var best: List<Pair<AccessibilityNodeInfo, Rect>>? = null
        for ((_, ref) in byLeft) {
            val line = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
            for (shape in byLeft) {
                val b = shape.second
                val alike = abs(b.centerY() - ref.centerY()) <= ref.height() / 2 &&
                    abs(b.width() - ref.width()) <= ref.width() / 3 &&
                    abs(b.height() - ref.height()) <= ref.height() / 3
                // A shape inside another of the same size (a box and its border) stands in the same column.
                if (alike && (line.isEmpty() || b.left - line.last().second.left >= ref.width() * 2 / 3)) line += shape
            }
            if (line.size in CODE_BOXES_MIN..CODE_BOXES_MAX && line.size > (best?.size ?: 0)) best = line
        }
        return best
    }

    /** Fills a row of code boxes one character per box, the way typing the code digit by digit would. */
    private fun putInRow(row: List<AccessibilityNodeInfo>, code: String) {
        for ((i, box) in row.withIndex()) {
            if (i >= code.length) break
            box.refresh()
            box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code[i].toString())
            })
        }
    }

    /** The code of exactly [size] characters in [text]: all of it, or a number in it ("Your code is 482 913"). */
    private fun codeIn(text: String, size: Int): String? {
        val plain = text.filter(Char::isLetterOrDigit)
        if (plain.length == size) return plain
        return Regex("\\d[\\d \\-]*\\d").findAll(text).map { it.value.filter(Char::isDigit) }.firstOrNull { it.length == size }
    }

    /** What a row of [size] code boxes gets from [text]: the code in it, or else its first characters. */
    private fun codeFor(text: String, size: Int): String = codeIn(text, size) ?: text.filter(Char::isLetterOrDigit).take(size)

    /** A one-time code of 4 to 8 digits in [text]: all of it, or a number in it ("Your code is 482 913"). */
    private fun anyCodeIn(text: String): String? {
        val plain = text.filter(Char::isLetterOrDigit)
        if (plain.length in CODE_BOXES_MIN..CODE_BOXES_MAX && plain.all(Char::isDigit)) return plain
        return Regex("\\d[\\d \\-]*\\d").findAll(text).map { it.value.filter(Char::isDigit) }
            .firstOrNull { it.length in CODE_BOXES_MIN..CODE_BOXES_MAX }
    }

    /** The code in [text] for a box or row taking [size] characters (any 4 to 8 digit code when 0), or null. */
    private fun codeForBox(text: String, size: Int): String? = if (size > 0) codeIn(text, size) else anyCodeIn(text)

    /** Puts [value] on the clipboard. A [hidden] one shows as dots in Android's "copied" preview, not as the words. */
    private fun setClipboard(value: String, hidden: Boolean = false) {
        val clip = ClipData.newPlainText("Replay", value)
        if (hidden && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.setExtras(PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) })
        }
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    }

    private fun clearClipboard() {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) clipboard.clearPrimaryClip()
            else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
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
        // A button says it in a few words; an email or message that merely starts with "Copy" copies nothing.
        if (word.length > COPY_LABEL_MAX_CHARS || word.split(Regex("\\s+")).size > COPY_LABEL_MAX_WORDS) return false
        return menuCopyWords.any { w -> word == w || word.startsWith("$w ") || word.endsWith(" $w") }
    }

    /** A tap on the Paste button of a long-press menu ("Paste", "Paste as plain text"). */
    private fun isPasteTap(step: Step): Boolean =
        step.type == StepType.CLICK && listOf(step.text, step.desc).any { it.trim().lowercase() in pasteWords }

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
            words.any { it in pasteWords } || isClipboardChip(pkg, words) -> {
                pasteExpectedUntil = now + PASTE_EXPECTED_MS
                finishCodePasteSoon(knownClip)
            }
            words.any { it in menuCutWords } -> selectedText(pkg)?.let(::rememberClip)
            words.any { it in menuCopyWords } -> selectedText(pkg)?.let(::rememberClip) ?: learnClipboardSoon(now)
            words.any(::isCopyLabel) -> learnClipboardSoon(now)
        }
    }

    /**
     * A tap on the keyboard's clipboard chip (or an item of its clipboard panel): it shows what was copied, and tapping
     * it pastes that.
     */
    private fun isClipboardChip(pkg: String, words: List<String>): Boolean {
        if (pkg !in keyboardPkgs) return false
        val clip = knownClip?.trim()?.lowercase()?.takeIf { it.length >= 2 } ?: return false
        val code = anyCodeIn(clip)
        return words.any { word ->
            val shown = word.removeSuffix("…").removeSuffix("...").trim()
            shown.length >= 2 && (shown == clip || shown == code ||
                (shown.length >= 4 && clip.startsWith(shown)) || (clip.length >= 4 && shown.contains(clip)))
        }
    }

    /**
     * After a paste with a long-press menu's Paste or the keyboard's clipboard: a row of code boxes the app didn't
     * spread the code over (only the first box got a digit), or a box made for a code that got the paste cut short or
     * not at all, gets the code the way Clip > Paste puts it in. That change is recorded as this paste, so each run puts
     * in the code it copied, not this one. [clipBefore] is what was copied, known before the paste changed anything.
     */
    private fun finishCodePasteSoon(clipBefore: String?) {
        handler.postDelayed({
            if (mode != Mode.RECORDING) return@postDelayed
            val box = focusedBox() ?: return@postDelayed
            val row = codeBoxRow(box)
            if (row != null && row.all { it.refresh(); codeBoxText(it).isNotEmpty() }) return@postDelayed
            val size = row?.size ?: codeBoxSize(box) ?: return@postDelayed
            withRecordedCode(size, clipBefore) { code ->
                if (mode != Mode.RECORDING || code == null) return@withRecordedCode
                if (row == null && box.refresh() && codeBoxText(box).filter(Char::isLetterOrDigit).equals(code, ignoreCase = true)) {
                    return@withRecordedCode
                }
                pasteExpectedUntil = SystemClock.uptimeMillis() + PASTE_EXPECTED_MS
                if (row != null) putInRow(row, code) else setBoxText(box, code)
            }
        }, PASTE_SETTLE_MS)
    }

    /** The text box an app has given the keyboard to, leaving out the keyboard, system bars and Replay itself. */
    private fun focusedBox(): AccessibilityNodeInfo? = windows.asSequence()
        .mapNotNull { it.root }
        .filter { it.packageName?.toString() !in ignoredPkgs }
        .mapNotNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
        .firstOrNull { it.isEditable }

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
    private fun clipboardPreview(): String? = windows.asSequence()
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
        val macro = Macro(UUID.randomUUID().toString(), name, recorded.toMutableList(), recorder = Macro.RECORDER_VERSION)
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
        if (captureTouches) startTouchCapture() else bar.hideTouchCapture()
        bar.setActions(recordActions(), activeChips())
        toast(
            if (captureTouches) "Every tap is recorded where you touch"
            else "Tap capture is off. Some taps, like Google search results, may not be recorded.",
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
        val slop = ViewConfiguration.get(this).scaledTouchSlop * 2f
        if (points.any { hypot(it.x - start.x, it.y - start.y) > slop }) {
            // Scrolls record themselves from the list that moved, so a swipe only needs to reach the app.
            forwardSwipe(points, durationMs)
            return
        }
        recordTouchAt(start.x, start.y, durationMs)
    }

    private fun recordTouchAt(x: Float, y: Float, durationMs: Long) {
        val node = touchedNode(x.toInt(), y.toInt())
        // Before the touch reaches the app: a menu's Copy button clears the selection it copies.
        noteClipboardTap(node)
        val pkg = node?.packageName?.toString().orEmpty()
        val long = durationMs >= ViewConfiguration.getLongPressTimeout()
        val recordedHold = if (long) durationMs.coerceIn(500L, MAX_HOLD_MS) else 0L
        val stepType = if (long) StepType.LONG_CLICK else StepType.CLICK
        val spot = Rect(x.toInt() - 1, y.toInt() - 1, x.toInt() + 1, y.toInt() + 1)
        val step = if (node != null && pkg.isNotEmpty() && pkg !in ignoredPkgs) {
            val described = describeNode(stepType, pkg, node, tapX = x, tapY = y, holdMs = recordedHold)
            // With no label or ID to look for, replay can only use the position, so keep the exact spot touched.
            if (described.hasIdentity) described else described.copy(bounds = spot)
        } else {
            val screen = screenRect()
            val fallbackPkg = activeWindowPkg(x.toInt(), y.toInt())
            Step(
                type = stepType,
                pkg = fallbackPkg,
                bounds = spot,
                tapX = x,
                tapY = y,
                screenW = screen.width(),
                screenH = screen.height(),
                holdMs = recordedHold,
            )
        }
        lastClickTime = SystemClock.uptimeMillis()
        addStep(step)
        bar.showTapIndicator(x, y, R.color.record)
        ignoreClicksUntil = lastClickTime + recordedHold + 1000L
        passOn(
            tapPath(x, y), PointF(x.coerceAtLeast(1f), y.coerceAtLeast(1f)), tapDuration(long, recordedHold),
            isTap = true, long = long,
        )
    }

    /** Sends a touch caught while recording on to the app, remembering it in case it lands back on the touch layer. */
    private fun passOn(path: Path, start: PointF, durationMs: Long, isTap: Boolean, long: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        sentTouches.removeAll { it.sentAt > 0L && now - it.sentAt > it.durationMs + ECHO_WINDOW_MS + 1000L }
        val touch = SentTouch(path, start, durationMs, isTap, long)
        sentTouches += touch
        send(touch)
    }

    private fun send(touch: SentTouch) {
        gesture(
            GestureDescription.StrokeDescription(touch.path, 0, touch.durationMs),
            onSend = {
                touch.sentAt = SystemClock.uptimeMillis()
                if (!touch.isTap) {
                    // Scrolls from now until the fling ends are the person's own; see recordScroll.
                    swipeScrollUntil = touch.sentAt + touch.durationMs + SWIPE_FLING_MS
                    swipeScrollCap = touch.sentAt + touch.durationMs + SWIPE_FLING_CAP_MS
                }
            },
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

    /** The element a touch on [node] activates: its nearest clickable parent, unless that is most of the screen. */
    private fun tapTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        val screen = screenRect()
        val screenArea = screen.width().toLong() * screen.height()
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 6) {
            if (current.isClickable || current.isLongClickable || current.isEditable) {
                val r = Rect().also(current::getBoundsInScreen)
                return if (r.width().toLong() * r.height() < screenArea / 2) current else node
            }
            current = current.parent
            depth++
        }
        return node
    }

    private fun forwardSwipe(points: List<PointF>, durationMs: Long) {
        val screen = screenRect()
        val onScreen = points.map { p -> PointF(p.x.coerceIn(1f, screen.width() - 1f), p.y.coerceIn(1f, screen.height() - 1f)) }
        val dx = onScreen.last().x - onScreen.first().x
        val dy = onScreen.last().y - onScreen.first().y
        swipeForward = if (abs(dy) >= abs(dx)) dy < 0 else dx < 0
        val path = Path()
        onScreen.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
        passOn(path, onScreen.first(), durationMs.coerceIn(100L, 5000L), isTap = false)
    }

    /** Keeps the touch layer off the keyboard so typing goes straight to it, and notes when the keyboard opens or closes. */
    private fun onWindowsChanged() {
        val keyboard = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val top = keyboard?.let { w -> Rect().also { w.getBoundsInScreen(it) }.top }
        if ((top == null) != (keyboardTop == null)) lastLayoutChangeAt = SystemClock.uptimeMillis()
        val closed = keyboardTop != null && top == null
        keyboardTop = top
        imeVisible = top != null
        if (closed && mode == Mode.RECORDING) onKeyboardClosed()
        // Some keyboards report a window covering most of the screen; keep catching touches there and pass key
        // presses on like any other tap instead of leaving the screen uncaught.
        bar.setCaptureBottom(top?.takeIf { it > screenRect().height() * 0.3f })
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
        val root = topWindowAt(x, y)?.root ?: return null
        return smallestNodeAt(root, x, y)
    }

    /** The window a finger at (x, y) lands in: the topmost one there, leaving out Replay's own overlays. */
    private fun topWindowAt(x: Int, y: Int): AccessibilityWindowInfo? = windows
        .sortedByDescending { it.layer }
        .firstOrNull { w ->
            val rootPkg = w.root?.packageName?.toString()
            w.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                rootPkg != null && rootPkg != packageName && windowCovers(w, x, y)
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
    private fun touchTargetIn(node: AccessibilityNodeInfo, x: Int, y: Int, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 40) return null
        val r = Rect()
        val children = (0 until node.childCount).mapNotNull { i ->
            val child = node.getChild(i) ?: return@mapNotNull null
            child.getBoundsInScreen(r)
            if (child.isVisibleToUser && r.contains(x, y)) IndexedValue(i, child) else null
        }.sortedWith(
            compareByDescending<IndexedValue<AccessibilityNodeInfo>> { drawingOrder(it.value) }.thenByDescending { it.index },
        )
        for (child in children) touchTargetIn(child.value, x, y, depth + 1)?.let { return it }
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

    private fun coversHalfScreen(node: AccessibilityNodeInfo): Boolean {
        val screen = screenRect()
        val r = Rect().also(node::getBoundsInScreen)
        return r.width().toLong() * r.height() >= screen.width().toLong() * screen.height() / 2
    }

    /** What a recorded touch pressed: the real control under the finger, or the labelled element there. */
    private fun touchedNode(x: Int, y: Int): AccessibilityNodeInfo? {
        val root = topWindowAt(x, y)?.root ?: return null
        touchTargetIn(root, x, y)?.takeIf { !coversHalfScreen(it) }?.let { return it }
        return smallestNodeAt(root, x, y)?.let(::tapTarget)
    }

    /**
     * True when a finger at [point] would press [target] (or something inside it), not a toolbar, bottom bar, floating
     * button, keyboard or dialog drawn over it.
     */
    private fun pointHits(target: AccessibilityNodeInfo, point: PointF): Boolean {
        val x = point.x.toInt()
        val y = point.y.toInt()
        if (!Rect().also(target::getBoundsInScreen).contains(x, y)) return false
        val window = topWindowAt(x, y) ?: return true
        if (window.id != target.windowId) return false
        val root = window.root ?: return true
        // Nothing there reacts to touch as far as Android can tell (custom drawing): the target handles it itself.
        val pressed = touchTargetIn(root, x, y) ?: return true
        return isInside(pressed, target) || pressed == touchableAround(target)
    }

    /** The preferred spot when a finger there presses [node]; otherwise the closest spot on it that does. */
    private fun safePoint(node: AccessibilityNodeInfo, preferred: PointF): PointF? {
        if (pointHits(node, preferred)) return preferred
        val visible = Rect().also(node::getBoundsInScreen)
        if (!visible.intersect(screenRect()) || visible.isEmpty) return null
        val fractions = listOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f)
        return fractions
            .flatMap { fx -> fractions.map { fy -> PointF(visible.left + visible.width() * fx, visible.top + visible.height() * fy) } }
            .sortedBy { hypot(it.x - preferred.x, it.y - preferred.y) }
            .firstOrNull { pointHits(node, it) }
    }

    /**
     * The element a recorded tap was measured against. Words are often found on the text inside the button that was
     * pressed, so look up to the control around it whose size matches the recorded one.
     */
    private fun anchorFor(node: AccessibilityNodeInfo, step: Step): AccessibilityNodeInfo {
        val b = step.bounds
        if (b.width() <= 4 || b.height() <= 4 || isTouchable(node)) return node
        val r = Rect()
        val sizeDiff = { n: AccessibilityNodeInfo ->
            n.getBoundsInScreen(r)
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
        val root = topWindowAt(x, y)?.root ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        if (step.pkg.isNotEmpty() && pkg != step.pkg) return null
        if (step.pkg.isEmpty() && pkg in ignoredPkgs) return null
        return touchTargetIn(root, x, y) ?: smallestNodeAt(root, x, y)
    }

    private fun windowIds(): Set<Int> = windows.map { it.id }.toSet()

    /**
     * Closes a system popup that opened since [before] (like the "Choose input method" picker that the keyboard's
     * switch button opens), so a wrong guess at a key doesn't block every step after it. Returns true if it did.
     */
    private fun dismissNewPopup(before: Set<Int>): Boolean {
        val popup = windows.firstOrNull { w ->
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

    private fun smallestNodeAt(root: AccessibilityNodeInfo, x: Int, y: Int): AccessibilityNodeInfo? {
        val bounds = Rect()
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

    private val foregroundCheck = Runnable { if (mode == Mode.RECORDING) foregroundPkg()?.let(::onWindowChanged) }

    /**
     * Apps (the Google app above all, through its home screen feed and search widget) announce windows that never
     * come to the front. Only the app that owns the focused full-screen window counts as opened; when Android hasn't
     * caught up yet, look again a moment later.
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
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val front = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive } ?: apps.maxByOrNull { it.layer }
        return front?.root?.packageName?.toString()?.takeIf { it.isNotEmpty() && it !in ignoredPkgs }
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

        val lastAction = recorded.lastOrNull { it.type != StepType.WAIT && it.type != StepType.SCROLL }
        val fromHome = previous.isEmpty() || previous in launcherPkgs || lastAction?.pkg in launcherPkgs
        if (fromHome) {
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
            (lastAction.pkg.isEmpty() || lastAction.pkg == previous) &&
            lastAction.type in setOf(StepType.CLICK, StepType.LONG_CLICK, StepType.BACK, StepType.SET_TEXT, StepType.ENTER)
        if (causedByAction) return
        // A link opened in an in-app browser: reopening the browser's own main screen would show something else.
        if (pkg in browserPkgs) addLinkStep(pkg) else addStep(Step(StepType.LAUNCH_APP, pkg = pkg, fresh = false))
    }

    /** Records "open this link", filling in the address once the browser shows it. */
    private fun addLinkStep(pkg: String) {
        addStep(Step(StepType.OPEN_URL, pkg = pkg, fresh = false))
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
        val r = Rect().also(node::getBoundsInScreen)
        return r.intersect(screenRect()) && !r.isEmpty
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
        val scored = rootsFor(step.pkg).flatMap { root ->
            collect(root, limit = 5000) { targetUrl(it) != null }
        }.mapNotNull { node ->
            val url = targetUrl(node) ?: return@mapNotNull null
            when {
                linkPage(url) == page -> node to 0
                // On a site's own pages (a webmail inbox) every menu and footer link shares its address. One further
                // down the page is worth scrolling to only when it shows the recorded words.
                sameSiteCounts && linkHostOf(url) == host && (onScreen(node) || showsRecordedText(node, step)) -> node to 1
                else -> null
            }
        }
        val best = scored.minOfOrNull { it.second } ?: return null
        return scored.filter { it.second == best }.map { it.first }.minByOrNull { node ->
            var score = distance(node, step.bounds)
            if (!onScreen(node)) score += 100_000
            if (step.text.isNotEmpty() && !showsRecordedText(node, step)) score += 5_000
            score
        }
    }

    /** The pages the links in [pkg]'s windows open ("site.com/path"), apart from those on [except] and Google's own. */
    private fun linkedPages(pkg: String, except: String): Set<String> =
        rootsFor(pkg).flatMap { root -> collect(root, limit = 5000) { targetUrl(it) != null } }
            .mapNotNull { node -> targetUrl(node) }
            .filter { url -> linkHostOf(url).let { it.isNotEmpty() && it != except && !it.contains("google.") } }
            .map(::linkPage)
            .toSet()

    private fun sitesOf(pages: Set<String>): Set<String> = pages.map { it.substringBefore('/') }.toSet()

    /** True when [node], or something inside it, shows the words recorded for [step]. */
    private fun showsRecordedText(node: AccessibilityNodeInfo, step: Step): Boolean =
        step.text.isNotEmpty() &&
            (textMatches(node, step.text) || collect(node, limit = 100) { textMatches(it, step.text) }.isNotEmpty())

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
            val l = Rect().also(list::getBoundsInScreen)
            val r = Rect().also(item::getBoundsInScreen)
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
        val root = node.window?.root ?: return ""
        val own = Rect().also(node::getBoundsInScreen)
        val twins = lookAlikes(root, step, own)
        if (twins.isEmpty()) return ""
        val card = cardAround(node, twins) ?: return ""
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
    private fun lookAlikes(root: AccessibilityNodeInfo, step: Step, own: Rect): List<PointF> {
        val r = Rect()
        return collect(root) { node ->
            val alike = sameElement(node, step) ||
                (step.viewId.isNotEmpty() && node.viewIdResourceName == step.viewId)
            alike && Rect().also(node::getBoundsInScreen).let { !Rect.intersects(it, own) && !it.isEmpty }
        }.map { node ->
            node.getBoundsInScreen(r)
            PointF(r.exactCenterX(), r.exactCenterY())
        }
    }

    /** The largest container around [node] that holds none of its look-alikes: the card it belongs to. */
    private fun cardAround(node: AccessibilityNodeInfo, twins: List<PointF>): AccessibilityNodeInfo? {
        val screen = screenRect()
        val screenArea = screen.width().toLong() * screen.height()
        var card: AccessibilityNodeInfo? = null
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        val r = Rect()
        while (current != null && depth < 10) {
            current.getBoundsInScreen(r)
            if (twins.any { r.contains(it.x.toInt(), it.y.toInt()) }) break
            if (r.width().toLong() * r.height() > screenArea * 0.6) break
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
     * container grows past a quarter of the screen or takes in a look-alike, so a neighbouring card never counts.
     */
    private fun labelNear(node: AccessibilityNodeInfo, step: Step, match: (String) -> Boolean): String? {
        val root = node.window?.root ?: return null
        val twins = lookAlikes(root, step, Rect().also(node::getBoundsInScreen))
        val screen = screenRect()
        val limit = screen.width().toLong() * screen.height() / 4
        val r = Rect()
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 8) {
            current.getBoundsInScreen(r)
            if (depth > 0 && (twins.any { r.contains(it.x.toInt(), it.y.toInt()) } || r.width().toLong() * r.height() > limit)) break
            collect(current, limit = 300) { match(ownText(it)) }.firstOrNull()?.let { return ownText(it) }
            current = current.parent
            depth++
        }
        return null
    }

    /** True when [node] sits in the card that shows the step's context label. */
    private fun inContext(node: AccessibilityNodeInfo, step: Step): Boolean {
        val root = node.window?.root ?: return false
        val own = Rect().also(node::getBoundsInScreen)
        val card = cardAround(node, lookAlikes(root, step, own)) ?: return false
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
        // Text that isn't in a box at all (a web page naming itself) changes by itself.
        if (node != null && !node.isEditable) return
        // Typing happens with the keyboard up or in the focused box. Anything else is the app changing its own text,
        // like a browser's address bar showing "youtube - Google Search" after a search. A focused box that's hidden
        // (a browser's tucked-away address box getting the title of the page that just opened) isn't typed in either.
        val keyboardUp = keyboardTop != null || keyboardShowing()
        val typing = keyboardUp || (node != null && node.isFocused && node.isVisibleToUser)
        if (!typing) return
        node?.let(::codeBoxRow)?.let { row ->
            recordCodeRow(pkg, row)
            return
        }
        val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node?.isShowingHintText == true
        val value = if (showingHint) "" else node?.text?.toString() ?: event.text.joinToString("")
        val described = describe(StepType.SET_TEXT, pkg, event)
        val step = described.copy(text = "", input = textWithPastes(described, event, value))
        val last = recorded.lastOrNull()
        val sameBox = last != null && last.type == StepType.SET_TEXT && last.pkg == step.pkg && last.viewId == step.viewId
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
     * Records a row of code boxes as one box holding the whole code, so the task fills the row instead of typing one
     * remembered digit into each box. A code that was pasted, or that matches what was copied, is saved as a paste:
     * the task puts in the code it copied this time, not the old one.
     */
    private fun recordCodeRow(pkg: String, row: List<AccessibilityNodeInfo>) {
        val value = row.joinToString("") { codeBoxText(it) }
        if (value.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        if (now < pasteExpectedUntil) {
            pasteExpectedUntil = 0L
            codePasteUntil = now + PASTE_EXPECTED_MS
        }
        val pasted = now < codePasteUntil || isClipboardCode(value, row.size)
        val step = describeNode(StepType.SET_TEXT, pkg, row.first()).copy(text = "", input = if (pasted) CLIP_MARK else value)
        val last = recorded.lastOrNull()
        val r = Rect()
        val inRow = last != null && last.pkg == step.pkg &&
            (last.type == StepType.SET_TEXT || last.type == StepType.PASTE) &&
            row.any { it.getBoundsInScreen(r); r == last.bounds }
        if (inRow) replaceLast(step.copy(delayMs = last!!.delayMs)) else addStep(step)
    }

    /** True when a filled row of code boxes holds the code that is on the clipboard. */
    private fun isClipboardCode(value: String, size: Int): Boolean {
        if (value.length < size) return false
        val matches = { clip: String? -> clip != null && codeIn(clip, size).equals(value, ignoreCase = true) }
        if (matches(knownClip)) return true
        val fresh = clipboardPreview() ?: readClipboard(this) ?: return false
        if (!matches(fresh)) return false
        rememberClip(fresh)
        return true
    }

    /**
     * The box's text with every part pasted from the clipboard swapped for [CLIP_MARK]. Pastes with the keyboard (its
     * clipboard strip or panel), the long-press menu or Clip > Paste are all caught, so the task pastes whatever the
     * clipboard holds when it runs (what it copied itself) instead of typing the words pasted while recording.
     */
    private fun textWithPastes(step: Step, event: AccessibilityEvent, value: String): String {
        val key = "${step.pkg}|${step.viewId}|" + if (step.viewId.isEmpty()) step.nodePath else ""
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
        if (currentPkg.isEmpty() || currentPkg in launcherPkgs) return
        val now = SystemClock.uptimeMillis()
        if (now < ignoreScrollUntil) return
        if (now - lastWindowChangeTime < 500L) return
        // With Tap on, every swipe passes through Replay's touch layer, so a list that moves without one moved by
        // itself: a web page still loading the email that was tapped, a page jumping to what it opened, a banner
        // turning. Replaying that as a scroll carries the page away from what the next step needs, like a code to copy.
        val fromSwipe = now <= swipeScrollUntil
        if (bar.isCapturing && !fromSwipe) return
        // Lists also move on their own when a screen opens, the keyboard appears, or a tap changes what they show.
        if (now - maxOf(lastLayoutChangeAt, lastActionAt) < LAYOUT_SETTLE_MS) return
        // A fling keeps a list moving while its events keep coming.
        if (fromSwipe) swipeScrollUntil = minOf(swipeScrollCap, maxOf(swipeScrollUntil, now + SCROLL_BURST_MS))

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
        // Tap off: there is no swipe to go by, and a web page goes on moving well after a tap while it loads.
        if (!bar.isCapturing && targetNode != null && isWebContent(targetNode) &&
            now - maxOf(lastLayoutChangeAt, lastActionAt) < WEB_SETTLE_MS
        ) return
        val targetKey = "$pkg:${targetNode?.viewIdResourceName.orEmpty()}:${targetNode?.className?.toString().orEmpty()}"
        val inBurst = now - lastScrollEventTime < SCROLL_BURST_MS
        lastScrollEventTime = now

        var forward = true
        val delta = if (deltaY != 0) deltaY else deltaX
        val knownPos = pos >= 0 && lastScrollTargetKey == targetKey && lastScrollPos >= 0
        when {
            delta < -1 -> forward = false
            delta > 1 -> forward = true
            knownPos && pos == lastScrollPos && inBurst -> return
            // Web pages often don't say which way they moved; the swipe that moved them does.
            fromSwipe -> forward = swipeForward
            knownPos -> forward = pos >= lastScrollPos
        }
        val moved = screensMoved(event, targetNode, deltaX, deltaY, if (lastScrollTargetKey == targetKey) lastScrollIndex else -1)
        lastScrollTargetKey = targetKey
        if (pos >= 0) lastScrollPos = pos
        lastScrollIndex = if (event.fromIndex >= 0 && event.toIndex >= event.fromIndex) event.fromIndex else -1

        val step = describeNode(StepType.SCROLL, pkg, targetNode).copy(text = "", desc = "", forward = forward)
        val reachedEnd = atScrollEnd(targetNode, event, forward)
        val last = recorded.lastOrNull()
        if (last != null && last.type == StepType.SCROLL && last.sameTarget(step) && last.forward == forward) {
            if (scrollStepAt != recorded.lastIndex) {
                scrollStepAt = recorded.lastIndex
                scrollStepSwipes = last.count
                scrollStepScreens = 0f
            }
            val ticked = !inBurst || now - scrollCountUpdatedAt >= SCROLL_STEP_INTERVAL_MS
            if (ticked) {
                scrollStepSwipes++
                scrollCountUpdatedAt = now
            }
            scrollStepScreens += moved
            val count = scrollStepCount()
            if (ticked || count != last.count || reachedEnd != last.toEnd) {
                replaceLast(last.copy(count = count, toEnd = reachedEnd))
            }
            return
        }
        if (inBurst && last?.type == StepType.SCROLL && last.pkg == pkg) return
        scrollCountUpdatedAt = now
        scrollStepSwipes = 1
        scrollStepScreens = moved
        addStep(step.copy(count = scrollStepCount(), toEnd = reachedEnd))
        scrollStepAt = recorded.lastIndex
    }

    /** One count replays one screen's worth of scrolling, so a long fling counts as every screen it covered. */
    private fun scrollStepCount(): Int = maxOf(scrollStepSwipes, (scrollStepScreens + 0.5f).toInt(), 1)

    /**
     * How many screens of the list one scroll event moved it. Android 9+ reports the pixels moved; lists that only
     * report which items show are measured in items instead. Returns 0 when the event doesn't say.
     */
    private fun screensMoved(
        event: AccessibilityEvent,
        list: AccessibilityNodeInfo?,
        deltaX: Int,
        deltaY: Int,
        lastIndex: Int,
    ): Float {
        val area = Rect().also { list?.getBoundsInScreen(it) }
        // A delta of -1 means "not reported".
        return when {
            abs(deltaY) > 1 && area.height() > 0 -> abs(deltaY).toFloat() / area.height()
            abs(deltaX) > 1 && area.width() > 0 -> abs(deltaX).toFloat() / area.width()
            lastIndex >= 0 && event.fromIndex >= 0 && event.toIndex >= event.fromIndex ->
                abs(event.fromIndex - lastIndex).toFloat() / (event.toIndex - event.fromIndex + 1)
            else -> 0f
        }
    }

    /**
     * True when a scroll left the list at its very end (or its start, scrolling back). The list can be longer when
     * the task runs, so replay then goes all the way instead of the recorded number of screens. The list's own
     * scroll actions tell most reliably; a list offering none is judged by the position the scroll reported.
     */
    private fun atScrollEnd(list: AccessibilityNodeInfo?, event: AccessibilityEvent, forward: Boolean): Boolean {
        if (list != null && list.refresh() && (canScroll(list, forward = true) || canScroll(list, forward = false))) {
            return !canScroll(list, forward)
        }
        val vertical = event.maxScrollY > 0
        val max = if (vertical) event.maxScrollY else event.maxScrollX
        val at = if (vertical) event.scrollY else event.scrollX
        if (max > 0) return if (forward) at >= max else at <= 0
        if (event.itemCount > 0 && event.fromIndex >= 0 && event.toIndex >= event.fromIndex) {
            return if (forward) event.toIndex >= event.itemCount - 1 else event.fromIndex == 0
        }
        return false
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
        current.returnClipboard()
        current.cancelled = true
        player = null
        handler.removeCallbacksAndMessages(null)
        bar.hide()
        mode = Mode.IDLE
        notifyListeners()
        toast("Task stopped")
    }

    private fun cancelEverything() {
        player?.returnClipboard()
        player?.cancelled = true
        player = null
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

    /**
     * A fingerprint of what the app shows: its windows and the words, places and states of what is visible in them.
     * Replay's own bar and tap rings are left out, so only a change in the app itself alters it.
     */
    private fun screenSignature(pkg: String): Int {
        var hash = windows.filter { it.root?.packageName?.toString() != packageName }.map { it.id }.sorted().hashCode()
        val r = Rect()
        rootsFor(pkg).forEach { root ->
            collect(root, limit = 800) { n ->
                if (n.isVisibleToUser) {
                    n.getBoundsInScreen(r)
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
        // Only a different screen width means a different resolution. A height that differs on its own comes from how
        // the navigation bar was counted, and stretching every tap by it would move them all.
        val rescale = step.screenW > 0 && step.screenW != screen.width()
        val scaledX = if (rescale) rawX * screen.width() / step.screenW.toFloat() else rawX
        val scaledY = if (rescale && step.screenH > 0) rawY * screen.height() / step.screenH.toFloat() else rawY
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
        val full = Rect().also { node.getBoundsInScreen(it) }
        val visible = Rect(full)
        if (!visible.intersect(screenRect()) || visible.isEmpty) return null
        val inX = { v: Float -> v.coerceIn(visible.left + 2f, (visible.right - 2f).coerceAtLeast(visible.left + 2f)) }
        val inY = { v: Float -> v.coerceIn(visible.top + 2f, (visible.bottom - 2f).coerceAtLeast(visible.top + 2f)) }
        val recorded = recordedTapPoint(step)
        if (!step.hasTapPoint || recorded == null) return PointF(visible.exactCenterX(), visible.exactCenterY())
        val b = step.bounds
        val positionOnly = b.width() <= 4 || b.height() <= 4
        // Recorded by position only, or the same element still in the same place: the exact pixel that was touched.
        if (positionOnly || full == b) return PointF(inX(recorded.x), inY(recorded.y))
        // The element moved or changed size: the same relative spot on it.
        val relX = ((step.tapX - b.left) / b.width().toFloat()).coerceIn(0f, 1f)
        val relY = ((step.tapY - b.top) / b.height().toFloat()).coerceIn(0f, 1f)
        return PointF(inX(full.left + full.width() * relX), inY(full.top + full.height() * relY))
    }

    private fun distanceToStep(node: AccessibilityNodeInfo, step: Step): Double {
        val target = recordedTapPoint(step) ?: return distance(node, step.bounds)
        val point = resolveTapPoint(step, node) ?: return distance(node, step.bounds)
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
        val roots = rootsFor(step.pkg)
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
        if (candidates.isEmpty() && (!strict || !step.hasIdentity) && step.nodePath.isNotEmpty()) {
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
                        // Only what lies under the spot: a small button merely nearby is a different control.
                        !r.isEmpty && r.contains(point.x.toInt(), point.y.toInt())
                    }
                }
            }
        }
        val matching = candidates
            .filter { node ->
                node.isVisibleToUser && Rect().also(node::getBoundsInScreen).intersect(screen) &&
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
            val r = Rect()
            return (if (step.edge == "end") matching.maxByOrNull { it.getBoundsInScreen(r); r.bottom }
            else matching.minByOrNull { it.getBoundsInScreen(r); r.top })?.let { anchorFor(it, step) }
        }
        val best = matching.minByOrNull { node ->
            var score = distanceToStep(anchorFor(node, step), step)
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
        val root = topWindowAt(x, y)?.root ?: return false
        val pressed = touchTargetIn(root, x, y)?.takeIf { !coversHalfScreen(it) } ?: return false
        val words = collect(pressed, limit = 200) { it.isVisibleToUser }
            .flatMap(::labels)
            .filter { it.length >= 2 }
        if (words.isEmpty()) return false
        return words.none { w ->
            wanted.any { want -> w.equals(want, ignoreCase = true) || w.contains(want, ignoreCase = true) || want.contains(w, ignoreCase = true) }
        }
    }

    private fun boundsOf(node: AccessibilityNodeInfo): Rect = Rect().also(node::getBoundsInScreen)

    /** How much of the smaller of two areas they share, from 0 (apart) to 1 (one inside the other). */
    private fun sharedPart(a: Rect, b: Rect): Float {
        val shared = Rect()
        if (!shared.setIntersect(a, b)) return 0f
        val smaller = minOf(a.width().toLong() * a.height(), b.width().toLong() * b.height())
        return if (smaller <= 0L) 0f else shared.width().toLong() * shared.height() / smaller.toFloat()
    }

    /** How many levels below [container] the [node] sits, or -1 when it isn't inside it. */
    private fun depthIn(node: AccessibilityNodeInfo, container: AccessibilityNodeInfo): Int {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 40) {
            if (current == container) return depth
            current = current.parent
            depth++
        }
        return -1
    }

    private fun itemKind(node: AccessibilityNodeInfo): ItemKind {
        val r = boundsOf(node)
        return ItemKind(node.className?.toString().orEmpty(), node.viewIdResourceName.orEmpty(), r.width(), r.height(), isTouchable(node))
    }

    /** The kind of item a recorded tap was on, from what was saved with it, its size scaled to this screen. */
    private fun recordedKind(step: Step): ItemKind? {
        val b = step.bounds
        if (b.width() <= 4 || b.height() <= 4) return null
        val screen = screenRect()
        val scale = if (step.screenW > 0 && step.screenW != screen.width()) screen.width() / step.screenW.toFloat() else 1f
        // A recorded element isn't always the control itself (a label inside it), so reacting to touch isn't required.
        return ItemKind(step.className, step.viewId, (b.width() * scale).toInt(), (b.height() * scale).toInt(), touchable = false)
    }

    /** True when [node] is an item of [kind]. The cheap checks come first: this runs over every element on screen. */
    private fun fitsKind(node: AccessibilityNodeInfo, kind: ItemKind): Boolean {
        if (kind.className.isNotEmpty() && node.className?.toString() != kind.className) return false
        if (kind.viewId.isNotEmpty() && node.viewIdResourceName != kind.viewId) return false
        if (kind.touchable && !isTouchable(node)) return false
        if (!node.isVisibleToUser) return false
        val r = boundsOf(node)
        if (kind.width > 4) {
            val w = r.width() / kind.width.toFloat()
            if (w < SAME_KIND_WIDTH_MIN || w > SAME_KIND_WIDTH_MAX) return false
        }
        if (kind.height > 4) {
            val h = r.height() / kind.height.toFloat()
            if (h < SAME_KIND_HEIGHT_MIN || h > SAME_KIND_HEIGHT_MAX) return false
        }
        return true
    }

    /** True when enough of [node] is on screen to tap it surely, measured against how tall items of its kind are. */
    private fun showsEnough(node: AccessibilityNodeInfo, kind: ItemKind): Boolean {
        if (!onScreen(node)) return false
        val visible = boundsOf(node)
        if (!visible.intersect(screenRect())) return false
        return kind.height <= 4 || visible.height() >= kind.height * ITEM_SHOWING_MIN
    }

    /**
     * The item the recorded tap stands for right now, to compare the others with: the recorded element itself when
     * it's showing, otherwise what sits under the recorded spot in the same list, if it looks like what was tapped.
     */
    private fun randomTemplate(step: Step, list: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (step.hasIdentity) findTarget(step, strict = true)?.let { return it }
        val point = recordedTapPoint(step) ?: return null
        val under = spotTarget(step, point) ?: return null
        if (coversHalfScreen(under) || (list != null && !isInside(under, list))) return null
        val recorded = recordedKind(step) ?: return under
        return under.takeIf { fitsKind(it, recorded) }
    }

    /**
     * True when [node] is the item tapped while recording. A card told apart by another label on it is found by that
     * label; a search result by the site it leads to; anything else by its words.
     */
    private fun isRecordedItem(node: AccessibilityNodeInfo, step: Step): Boolean = when {
        step.context.isNotEmpty() -> inContext(node, step) || collect(node, limit = 300) { textMatches(it, step.context) }.isNotEmpty()
        step.link.isNotEmpty() -> linkHostOf(runCatching { linkOf(node) }.getOrDefault("")) == step.linkHost
        step.text.isNotEmpty() || step.desc.isNotEmpty() ->
            sameElement(node, step) || showsRecordedText(node, step) ||
                (step.desc.isNotEmpty() && collect(node, limit = 100) { nodeMatchesLabel(it, step.desc) }.isNotEmpty())
        else -> false
    }

    /** Words that name an item (like a video's title), to remember which items were picked lately. */
    private fun itemName(node: AccessibilityNodeInfo): String =
        ownText(node).ifEmpty {
            collect(node, limit = 100) { it.isVisibleToUser && ownText(it).isNotEmpty() }.firstOrNull()?.let(::ownText).orEmpty()
        }.take(120)

    /** Where on its item the recorded tap landed, as fractions of the item's width and height (its middle if unknown). */
    private fun tapFractions(step: Step, template: Rect?): Pair<Float, Float> {
        val b = step.bounds
        if (step.hasTapPoint && b.width() > 4 && b.height() > 4) {
            return ((step.tapX - b.left) / b.width()).coerceIn(0f, 1f) to ((step.tapY - b.top) / b.height()).coerceIn(0f, 1f)
        }
        val point = recordedTapPoint(step)
        if (template != null && point != null && !template.isEmpty && template.contains(point.x.toInt(), point.y.toInt())) {
            return ((point.x - template.left) / template.width()).coerceIn(0f, 1f) to
                ((point.y - template.top) / template.height()).coerceIn(0f, 1f)
        }
        return 0.5f to 0.5f
    }

    /** The spot at fractions [relX], [relY] of [node]'s size, kept within the part of it that is on screen. */
    private fun pointOn(node: AccessibilityNodeInfo, relX: Float, relY: Float): PointF? {
        val full = boundsOf(node)
        val visible = Rect(full)
        if (!visible.intersect(screenRect()) || visible.isEmpty) return null
        val x = (full.left + full.width() * relX).coerceIn(visible.left + 2f, (visible.right - 2f).coerceAtLeast(visible.left + 2f))
        val y = (full.top + full.height() * relY).coerceIn(visible.top + 2f, (visible.bottom - 2f).coerceAtLeast(visible.top + 2f))
        return PointF(x, y)
    }

    /**
     * Picks a random item of the same kind as the recorded one from the list it was in: another video in a feed,
     * another product in a grid, another search result. The recorded item itself is left out, and so are the items
     * picked in the [recent] runs while others remain. Null when no other item like it is showing.
     */
    private fun pickRandomItem(step: Step, list: AccessibilityNodeInfo?, recent: Collection<String>): RandomPick? {
        val template = randomTemplate(step, list)
        val kind = template?.let(::itemKind) ?: recordedKind(step) ?: return null
        val own = template?.let(::boundsOf)
        val scopes = if (list != null) listOf(list) else rootsFor(step.pkg)
        val found = scopes.flatMap { scope ->
            collect(scope) { n ->
                fitsKind(n, kind) && showsEnough(n, kind) && (own == null || sharedPart(boundsOf(n), own) < SAME_ITEM_OVERLAP)
            }
        }
        // A card and the frame of about the same size inside it are one item: the one closest in size to the kind stays.
        val sizeGap = { n: AccessibilityNodeInfo -> boundsOf(n).let { abs(it.width() - kind.width) + abs(it.height() - kind.height) } }
        var items = mutableListOf<AccessibilityNodeInfo>()
        for (n in found.sortedBy(sizeGap)) {
            val b = boundsOf(n)
            if (items.none { sharedPart(boundsOf(it), b) >= SAME_ITEM_OVERLAP }) items.add(n)
        }
        // Items of a list sit at the same depth in it; an element of the same size deeper inside an item is something else.
        if (template != null && list != null) {
            val depth = depthIn(template, list)
            items.filter { depthIn(it, list) == depth }.takeIf { it.isNotEmpty() }?.let { items = it.toMutableList() }
        }
        // Another search result is another site, so only links to other sites are picked when any show.
        if (step.link.isNotEmpty()) {
            items.filter { n ->
                linkHostOf(runCatching { linkOf(n) }.getOrDefault("")).let { it.isNotEmpty() && it != step.linkHost }
            }.takeIf { it.isNotEmpty() }?.let { items = it.toMutableList() }
        }
        val others = items.filterNot { isRecordedItem(it, step) }
        val pool = when {
            others.isNotEmpty() -> others
            // Every item shows the recorded words: they belong to a button each item has ("Add to cart"), not to the
            // item that was tapped, so they can't tell it apart.
            items.size >= 2 -> items
            else -> return null
        }
        val named = pool.map { it to itemName(it) }
        val fresh = named.filter { it.second.isEmpty() || it.second !in recent }
        val (node, name) = fresh.ifEmpty { named }.random()
        val (relX, relY) = tapFractions(step, own)
        return RandomPick(node, relX, relY, name)
    }

    private fun mentionsSearch(value: String?) = value?.contains("search", ignoreCase = true) == true

    /** A search bar near the top of the screen. A "Search" tab in the bottom navigation is a normal tap. */
    private fun isSearchStep(step: Step): Boolean {
        if (step.link.isNotEmpty()) return false
        val inBottomNav = !step.bounds.isEmpty && step.bounds.top > screenRect().height() * 0.8f
        if (inBottomNav) return false
        return mentionsSearch(step.text) || mentionsSearch(step.desc) ||
            mentionsSearch(step.viewId.substringAfter(":id/")) ||
            step.className.contains("SearchView") || step.className.contains("EditText")
    }

    private fun keyboardShowing() = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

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
        val ime = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return null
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
        windows.filter { it.type == AccessibilityWindowInfo.TYPE_SYSTEM }.forEach { w ->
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
        val r = Rect().also { node.getBoundsInScreen(it) }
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

    /**
     * The text box under a recorded touch, looked for in the app's own windows. Some keyboards report a window much
     * taller than their keys, which would otherwise seem to cover a box sitting above them.
     */
    private fun boxAt(step: Step): AccessibilityNodeInfo? {
        val point = recordedTapPoint(step) ?: return null
        val x = point.x.toInt()
        val y = point.y.toInt()
        val r = Rect()
        return rootsFor(step.pkg)
            .flatMap { root ->
                collect(root) { n -> n.isEditable && n.isVisibleToUser && run { n.getBoundsInScreen(r); r.contains(x, y) } }
            }
            .minByOrNull { it.getBoundsInScreen(r); r.width().toLong() * r.height() }
    }

    /** True when a typed [step]'s words are the title of a web page showing in its app (pages name themselves). */
    private fun isPageTitle(step: Step): Boolean {
        val words = step.input.trim()
        if (words.length < TITLE_MIN_CHARS || words.contains(CLIP_MARK)) return false
        return rootsFor(step.pkg).any { root ->
            collect(root, limit = 400) { n ->
                n.className?.toString() == "android.webkit.WebView" &&
                    (n.text?.toString()?.trim() == words || n.contentDescription?.toString()?.trim() == words)
            }.isNotEmpty()
        }
    }

    private fun scrollables(pkg: String): List<AccessibilityNodeInfo> =
        rootsFor(pkg).flatMap { root -> collect(root) { it.isScrollable && it.isVisibleToUser } }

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
     * The list a recorded scroll moved. A list with a different ID, or one in a different part of the screen,
     * belongs to another screen, and scrolling it would do the wrong thing.
     */
    private fun findScrollable(step: Step): AccessibilityNodeInfo? {
        val all = scrollables(step.pkg)
        if (step.viewId.isNotEmpty()) {
            all.filter { it.viewIdResourceName == step.viewId }
                .minByOrNull { distance(it, step.bounds) }
                ?.let { return it }
        }
        return all
            .filter { step.viewId.isEmpty() || it.viewIdResourceName.isNullOrEmpty() }
            .filter { step.bounds.isEmpty || overlap(it, step.bounds) >= 0.3f }
            .minByOrNull { distance(it, step.bounds) }
    }

    private fun gesture(
        stroke: GestureDescription.StrokeDescription,
        onSend: () -> Unit = {},
        done: (Boolean) -> Unit,
    ) {
        val description = GestureDescription.Builder().addStroke(stroke).build()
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

    private fun tapPath(x: Float, y: Float) = Path().apply { moveTo(x.coerceAtLeast(1f), y.coerceAtLeast(1f)) }

    private fun tapDuration(long: Boolean, holdMs: Long): Long = when {
        holdMs > 0L -> holdMs.coerceIn(50L, MAX_HOLD_MS)
        long -> 900L
        else -> TAP_MS
    }

    private fun tap(x: Float, y: Float, long: Boolean, holdMs: Long = 0L, done: (Boolean) -> Unit) {
        gesture(GestureDescription.StrokeDescription(tapPath(x, y), 0, tapDuration(long, holdMs)), done = done)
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
        gesture(GestureDescription.StrokeDescription(path, 0, 350L), done = done)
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
            visit = null
            performGlobalAction(GLOBAL_ACTION_HOME)
            later(paced(900, 400)) { next() }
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
            later(WAIT_TICK_MS) {
                // A site that throws the task back during a long pause is opened again at once, not after the pause.
                val upcoming = macro.steps.getOrNull(index)
                if (upcoming != null && sentBack(upcoming)) {
                    if (countdown) bar.setStatus(status())
                    reopenSite()
                } else {
                    waitOut(ms - used, scaled, countdown, done)
                }
            }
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
            visit = null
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
                scrollSkipped = skippedForward != null
                skippedForward = null
            }
            if (appCopied) learnAppCopy()
            noteLeavingSite(step)
            when (step.type) {
                StepType.LAUNCH_APP -> launch(step, deadline)
                StepType.BACK -> { performGlobalAction(GLOBAL_ACTION_BACK); advance(true) }
                StepType.HOME -> { performGlobalAction(GLOBAL_ACTION_HOME); advance(true) }
                StepType.RECENTS -> { performGlobalAction(GLOBAL_ACTION_RECENTS); advance(true) }
                StepType.WAIT -> advance(true)
                StepType.CLICK, StepType.LONG_CLICK -> {
                    // An app's own copy button puts something new on the clipboard; pastes after it use that.
                    if (isCopyLabel(step.text) || isCopyLabel(step.desc)) {
                        lastCopied = null
                        appCopied = true
                    }
                    if (isPasteTap(step) && stepBefore()?.type == StepType.LONG_CLICK) tapPasteMenu(step, deadline)
                    else click(step, deadline)
                }
                StepType.SET_TEXT -> type(step, deadline)
                StepType.ENTER -> enter(step, deadline)
                StepType.SCROLL -> scroll(step, deadline)
                StepType.COPY -> copy(step, deadline)
                StepType.PASTE -> paste(step, deadline)
                StepType.OPEN_URL -> openLink(step, deadline)
            }
        }

        private fun openLink(step: Step, deadline: Long) {
            if (step.input.isEmpty()) {
                launch(step.copy(fresh = false), deadline)
                return
            }
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(step.input))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            when {
                runCatching { startActivity(Intent(view).setPackage(step.pkg)) }.isSuccess ->
                    waitForApp(step.pkg, deadline)
                runCatching { startActivity(view) }.isSuccess -> later(1500) { advance(true) }
                else -> advance(false)
            }
        }

        private var lastCopied: String? = null
        /** True after a copy step found nothing to copy, so the paste after it doesn't paste old clipboard text. */
        private var copyFailed = false
        /** What the copy step found on the last look; it is copied only once the same words show twice in a row. */
        private var copySeen: String? = null
        /** True after an app's own copy button was tapped and Replay hasn't learned what it put on the clipboard. */
        private var appCopied = false
        /** True while typing has borrowed the clipboard, so it is given back even if the task stops right then. */
        private var clipOnLoan = false

        /**
         * What was on the clipboard when the task started, read while Replay's own screen is still in front (the only
         * moment Android lets it). Only tasks that type need it: a stubborn text box borrows the clipboard, and this is
         * what goes back on it afterwards.
         */
        private val clipBeforeRun: String? =
            if (macro.steps.any { it.type == StepType.SET_TEXT && it.input.isNotEmpty() }) readClipboard(this@MacroService)
            else null

        /**
         * Gives the clipboard back after typing borrowed it: what this task copied, or else what was on it when the task
         * started. When neither is known it is emptied, so the typed words never stay on it as if they had been copied.
         */
        fun returnClipboard() {
            if (!clipOnLoan) return
            clipOnLoan = false
            val keep = lastCopied ?: clipBeforeRun.takeUnless { appCopied }
            if (keep != null) setClipboard(keep, hidden = true) else clearClipboard()
            // Whatever an app's copy button put there is gone now.
            appCopied = false
        }

        /**
         * Learns what an app's copy button copied from Android's "copied" preview (Android 13+), so it can be given back
         * after typing borrows the clipboard. A preview cut short, or shown as dots, isn't the copied text.
         */
        private fun learnAppCopy() {
            val seen = clipboardPreview()
                ?.takeIf { it.length < CLIP_PREVIEW_MAX && it.any(Char::isLetterOrDigit) }
                ?: return
            lastCopied = seen
            appCopied = false
        }

        private fun pastesLater(): Boolean = macro.steps.drop(index + 1).any {
            it.type == StepType.PASTE || (it.type == StepType.SET_TEXT && it.input.contains(CLIP_MARK))
        }

        /**
         * Typing may borrow the clipboard, except while it holds what an app's copy button put there for a later paste:
         * Replay can't tell what that was, so it couldn't give it back.
         */
        private fun canBorrowClipboard(): Boolean = lastCopied != null || !appCopied || !pastesLater()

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
                appCopied = false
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
            val roots = rootsFor(step.pkg)
            if (roots.isEmpty()) return null
            val r = Rect()
            val usable = { n: AccessibilityNodeInfo ->
                n.isVisibleToUser && copyText(n).isNotEmpty() && !coversHalfScreen(n) &&
                    run { n.getBoundsInScreen(r); !r.isEmpty }
            }
            val nearest = { nodes: List<AccessibilityNodeInfo> ->
                nodes.minByOrNull { if (step.bounds.isEmpty) 0.0 else distance(it, step.bounds) }
            }
            val anchored = { n: AccessibilityNodeInfo -> step.context.isEmpty() || hasAnchorNear(n, step.context) }
            val sameKind = { n: AccessibilityNodeInfo ->
                step.className.isEmpty() || n.className?.toString() == step.className
            }
            // Recorded before fixed labels were saved: the spot must still be the same element, not a neighbour.
            val sameSpot = { n: AccessibilityNodeInfo ->
                if (step.context.isNotEmpty()) sameKind(n) && hasAnchorNear(n, step.context)
                else !step.bounds.isEmpty && overlap(n, step.bounds) >= 0.5f
            }
            // Whatever is found other than by its exact words must still look like what was copied (a code for a code).
            val fits = { n: AccessibilityNodeInfo -> looksLikeCopied(copyText(n), step.input) }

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
                val byId = roots.flatMap { it.findAccessibilityNodeInfosByViewId(step.viewId) }.filter { usable(it) && fits(it) }
                nearest(byId.filter(anchored))?.let { return it }
            }
            // 3. Its place in the screen's layout, still the same kind of element next to the same label.
            if (step.nodePath.isNotEmpty()) {
                roots.firstNotNullOfOrNull { root ->
                    nodeAtPath(root, step.nodePath)?.takeIf { usable(it) && sameSpot(it) && fits(it) }
                }?.let { return it }
            }
            // 4. Next to the same fixed label, wherever the page put it this time.
            if (step.context.isNotEmpty()) {
                nearest(textsNearLabel(roots, step.context).filter { usable(it) && sameKind(it) && fits(it) })?.let { return it }
            }
            // 5. The words at the recorded spot, under the same conditions.
            if (step.bounds.isEmpty) return null
            val x = step.bounds.centerX()
            val y = step.bounds.centerY()
            return roots.firstNotNullOfOrNull { root -> smallestTextNode(root) { it.contains(x, y) } }
                ?.takeIf { sameSpot(it) && fits(it) }
        }

        private fun paste(step: Step, deadline: Long) {
            if (copyFailed) {
                // The clipboard still holds something from before the task; pasting it would fill the box with junk.
                toast("Nothing was pasted, because the copy before it found no text")
                advance(false)
                return
            }
            val field = findEditable(step)
            val row = field?.let(::codeBoxRow)
            when {
                row != null -> fillCodeRow(row, CLIP_MARK)
                field != null -> pasteClipboard(field)
                now() < deadline -> later(pollMs()) { paste(step, deadline) }
                else -> advance(false)
            }
        }

        /**
         * The clipboard's text for a paste that needs it, like a code going in one digit per box: what this task copied,
         * or the clipboard itself. Android 10 and later hide the clipboard from Replay, so then a see-through window
         * takes focus for a moment to read it, which can close the keyboard. Null when it can't be read.
         */
        private fun withClipboardText(done: (String?) -> Unit) {
            val known = lastCopied ?: readClipboard(this@MacroService)
            if (known != null) {
                done(known)
                return
            }
            bar.readClipboardWithFocus { text ->
                if (cancelled) return@readClipboardWithFocus
                if (text != null) {
                    // What later pastes in this run use, and what goes back on the clipboard after typing borrows it.
                    lastCopied = text
                    appCopied = false
                }
                done(text)
            }
        }

        /**
         * Pastes the clipboard into [field]. A box made for a one-time code (its boxes drawn over one text box, or
         * limited to the code's length) gets just the code: it would keep only the start of "Your code is 482913", or
         * refuse it for not being digits.
         */
        private fun pasteClipboard(field: AccessibilityNodeInfo) {
            val size = codeBoxSize(field)
            if (size == null) {
                plainPaste(field)
                return
            }
            withClipboardText { clip ->
                val code = clip?.let { codeForBox(it, size) }
                if (code != null && field.refresh()) putCode(field, code) else plainPaste(field)
            }
        }

        private fun plainPaste(field: AccessibilityNodeInfo) {
            field.refresh()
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
            later(300) { confirmPlainPaste(field, ok) }
        }

        /**
         * A box can say it took a paste and still stay empty or keep only its start, like a code box Replay can't tell
         * is one. It then gets the whole text this task copied, or if it refuses that too, just the code in it.
         */
        private fun confirmPlainPaste(field: AccessibilityNodeInfo, pasted: Boolean, rechecked: Boolean = false) {
            val clip = lastCopied
            if (clip == null || !field.refresh() || shows(field, clip) || codeBoxText(field).length > CODE_BOXES_MAX) {
                advance(pasted)
                return
            }
            // Web pages can take a moment to show a paste.
            if (!rechecked) {
                later(paced(TYPED_RECHECK_MS, 300L)) { confirmPlainPaste(field, pasted, rechecked = true) }
                return
            }
            val accepted = setBoxText(field, clip)
            lastTyped = field
            later(300) {
                val code = if (field.refresh()) codeStillMissing(field, clip) else null
                if (code != null) putCode(field, code) else advance(accepted || pasted)
            }
        }

        /**
         * The code to put in [box] when a paste of [clip] went in cut short or not at all, as a box made for a code
         * does: it keeps 6 characters, or digits only. Null when the box shows the paste, or [clip] holds no code.
         */
        private fun codeStillMissing(box: AccessibilityNodeInfo, clip: String?): String? {
            if (clip == null || shows(box, clip)) return null
            val code = codeForBox(clip, codeBoxSize(box) ?: 0) ?: return null
            // A box holding more than a code has text of its own, which isn't overwritten.
            if (shows(box, code) || codeBoxText(box).length > CODE_BOXES_MAX) return null
            return code
        }

        /** Puts a one-time code into one text box that holds the whole code, then checks that it shows. */
        private fun putCode(field: AccessibilityNodeInfo, code: String) {
            lastTyped = field
            val accepted = setBoxText(field, code)
            later(300) { confirmTyped(field, code, accepted) }
        }

        private fun launch(step: Step, deadline: Long) {
            // Coming back to an app used earlier in this run resumes it, like reopening it yourself. Recordings made
            // before 1.20 saved every return from the Home screen as a fresh open, so this is decided here, at run time.
            val opening = if (step.fresh && usedEarlier(step)) step.copy(fresh = false) else step
            val intent = appIntent(opening)
            if (intent == null) {
                toast("${appLabel(this@MacroService, step.pkg)} is not installed")
                advance(false)
                return
            }
            try {
                startActivity(intent)
            } catch (e: Exception) {
                advance(false)
                return
            }
            waitForApp(step.pkg, deadline, launched = opening)
        }

        /**
         * True when this run already used the app of [step] before this step: it was left for the Home screen or
         * another app and is now opened again, which Android resumes on the screen it was left on. The first open of
         * an app in each run stays fresh. Another copy of the app (a clone) doesn't count as the same app.
         */
        private fun usedEarlier(step: Step): Boolean {
            val before = macro.steps.take(index).filter { it.pkg == step.pkg && it.type != StepType.WAIT }
            if (before.isEmpty()) return false
            val opens = before.filter { it.type == StepType.LAUNCH_APP || it.type == StepType.OPEN_URL }
            return opens.isEmpty() || opens.any { sameCopy(it, step) }
        }

        /** False only when one open names a copy of the app (a clone) and the other names the original. */
        private fun sameCopy(a: Step, b: Step): Boolean {
            val first = copyMark(a) ?: return true
            val second = copyMark(b) ?: return true
            return first == second
        }

        /** True for an open of a copy of the app, false for the original, null when the recording doesn't say. */
        private fun copyMark(step: Step): Boolean? {
            val name = step.appCopy.ifEmpty { step.desc }.trim()
            if (name.isEmpty()) return null
            val label = appLabel(this@MacroService, step.pkg).trim()
            return isCopyName(if (label.isEmpty()) name else name.replace(label, " ", ignoreCase = true))
        }

        /**
         * Opens an app with exactly the intent its Home screen icon sends. Android brings an app's task back as it
         * was only when the new intent matches the one that started the task; the package that
         * getLaunchIntentForPackage adds made it differ, so Android put the app's first screen on top instead. A
         * [Step.fresh] open clears the app first, so every run begins in the same state.
         */
        private fun appIntent(step: Step): Intent? {
            val component = launcherActivity(step.pkg) ?: return null
            return Intent.makeMainActivity(component).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    if (step.fresh) Intent.FLAG_ACTIVITY_CLEAR_TASK else Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        }

        /** The activity the Home screen icon of [pkg] opens. */
        private fun launcherActivity(pkg: String): ComponentName? {
            val icon = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
            packageManager.queryIntentActivities(icon, 0).firstOrNull()?.activityInfo?.let {
                return ComponentName(it.packageName, it.name)
            }
            return packageManager.getLaunchIntentForPackage(pkg)?.component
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
            windows.mapNotNull { it.root }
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
                val intent = appIntent(step)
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

        /** The step before the current one, leaving out Wait button pauses. */
        private fun stepBefore(): Step? {
            var i = index - 1
            while (i >= 0 && macro.steps[i].type == StepType.WAIT) i--
            return macro.steps.getOrNull(i)
        }

        /**
         * Taps the Paste button of the menu that the long-press before it opened. If the menu doesn't show, the box is
         * held once more the way the recording did; if it still doesn't, the clipboard is pasted into the box directly,
         * which is what the menu's Paste does.
         */
        private fun tapPasteMenu(step: Step, deadline: Long, waitFrom: Long = now(), pressedAgain: Boolean = false) {
            if (findTarget(step, strict = true) != null) {
                click(step, deadline)
                return
            }
            if (now() - waitFrom < PASTE_MENU_WAIT_MS) {
                later(pollMs()) { tapPasteMenu(step, deadline, waitFrom, pressedAgain) }
                return
            }
            val held = stepBefore()
            val box = held?.let(::heldBox)
            val point = if (!pressedAgain && held != null && box != null) resolveTapPoint(held, box) else null
            if (held != null && point != null) {
                bar.showTapIndicator(point.x, point.y, R.color.primary)
                tap(point.x, point.y, long = true, holdMs = held.holdMs) {
                    later(pollMs()) { tapPasteMenu(step, deadline + PASTE_MENU_WAIT_MS, now(), pressedAgain = true) }
                }
                return
            }
            pasteIntoBox(box)
        }

        /** The text box the long-press before held its finger on, as it shows now. */
        private fun heldBox(held: Step): AccessibilityNodeInfo? =
            boxAt(held) ?: findTarget(held, strict = false)?.let(::editableNear) ?: findEditable(held)

        /**
         * Pastes the clipboard into [box], as a long-press menu's Paste does. A row of code boxes gets one digit per
         * box (many apps keep only the first digit of a paste), and a box made for a code gets just the code.
         */
        private fun pasteIntoBox(box: AccessibilityNodeInfo?) {
            val target = box?.takeIf { it.refresh() }
            // A copy that found nothing leaves the clipboard holding something from before the task.
            if (target == null || copyFailed) {
                advance(false)
                return
            }
            val row = codeBoxRow(target)
            if (row != null) fillCodeRow(row, CLIP_MARK) else pasteClipboard(target)
        }

        private fun click(
            step: Step,
            deadline: Long,
            wentHome: Boolean = false,
            triedAutoEnter: Boolean = false,
            autoScrolls: Int = 0,
        ) {
            if (sentBack(step)) {
                reopenSite()
                return
            }
            // Home screen taps (widgets like the Google search bar) need the home screen to be showing.
            if (step.pkg in launcherPkgs && !wentHome && rootsFor(step.pkg).isEmpty()) {
                performGlobalAction(GLOBAL_ACTION_HOME)
                later(900) { click(step, deadline + 900, wentHome = true) }
                return
            }
            val appExpected = step.pkg.isNotEmpty() && step.pkg !in launcherPkgs
            if (appExpected && rootsFor(step.pkg).isEmpty() && now() < deadline) {
                later(pollMs()) { click(step, deadline, wentHome = true, triedAutoEnter = triedAutoEnter, autoScrolls = autoScrolls) }
                return
            }
            // A tap set to pick a random item works on whatever the list shows now, not on the recorded item.
            if (step.random) {
                clickRandom(step, deadline)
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
            // Search bars often have no stable label, so don't spend the full timeout looking before tapping.
            val giveUpAt = if (search) minOf(deadline, deadline - FIND_TIMEOUT_MS + 3000) else deadline
            val waiting = now() < giveUpAt
            // Wait for the exact element while time remains; only then settle for the closest partial match.
            val node = when {
                step.link.isNotEmpty() -> findLink(step)
                step.hasIdentity -> findTarget(step, strict = waiting)
                // A long-press on a text box recorded by its spot: the box is looked for under the spot even when the
                // keyboard's window claims it, instead of waiting out the timeout first.
                step.nodePath.isNotEmpty() || !step.bounds.isEmpty ->
                    findTarget(step, strict = false) ?: if (long) boxAt(step) else null
                else -> null
            }
            val fallbackPoint = recordedTapPoint(step)
            val prevStep = macro.steps.getOrNull(index - 1)
            when {
                node != null && step.link.isNotEmpty() -> {
                    beginVisit(step)
                    openResult(step, node, long)
                }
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
                    val focused = rootsFor(prevStep.pkg).firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
                    if (focused != null && focused.isEditable) {
                        focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        later(1200) { click(step, deadline + 3000, wentHome = true, triedAutoEnter = true, autoScrolls = autoScrolls) }
                    } else {
                        later(pollMs()) { click(step, deadline, wentHome = true, triedAutoEnter = true, autoScrolls = autoScrolls) }
                    }
                }
                step.hasIdentity && waiting && !search && shouldSeek(step) -> seek(step, deadline)
                // If the previous step scrolled a list and the labeled item is still off-screen, scroll a bit further.
                !scrollSkipped && prevStep?.type == StepType.SCROLL && (step.text.isNotEmpty() || step.desc.isNotEmpty()) &&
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
                step.link.isNotEmpty() -> {
                    beginVisit(step)
                    openLinkDirectly(step)
                }
                // Tapping the same-looking button on another card would open the wrong thing.
                step.context.isNotEmpty() -> advance(false)
                search -> openSearch(step, null)
                fallbackPoint == null -> {
                    if (!step.canBeLocated) warnUnrecorded()
                    advance(false)
                }
                // The labelled element never showed up and its old spot now holds something else (another list item,
                // another button): tapping there would open the wrong thing, so the step is skipped instead.
                spotHoldsSomethingElse(step, fallbackPoint) -> advance(false)
                else -> {
                    bar.showTapIndicator(fallbackPoint.x, fallbackPoint.y, R.color.primary)
                    tap(fallbackPoint.x, fallbackPoint.y, long, step.holdMs) { ok ->
                        advance(ok && (!step.hasIdentity || step.hasTapPoint))
                    }
                }
            }
        }

        /**
         * Taps a random item of the same kind as the recorded one, in the list the recorded scrolls brought to the same
         * depth as while recording. A list still loading gets a moment; if no other item like it shows up, the recorded
         * item is tapped the usual way instead.
         */
        private fun clickRandom(step: Step, deadline: Long) {
            val key = "${macro.id}#$index"
            val pick = if (isAppUiReady(step.pkg)) pickRandomItem(step, seekList(step), recentPicks[key].orEmpty()) else null
            if (pick == null) {
                if (now() - stepStartedAt < paced(RANDOM_LOOK_MS, 1500L)) {
                    later(pollMs()) { clickRandom(step, deadline) }
                } else {
                    toast("Step ${index + 1}: no other item like it was showing, so the recorded one was tapped.")
                    click(step.copy(random = false), deadline, wentHome = true)
                }
                return
            }
            val long = step.type == StepType.LONG_CLICK
            whenSettled(pick.node, boundsOf(pick.node), 0) { present ->
                if (!present) {
                    // The list moved on while settling: pick again from what it shows now.
                    if (regrabs < MAX_REGRABS) {
                        regrabs++
                        clickRandom(step, deadline)
                    } else {
                        click(step.copy(random = false), deadline, wentHome = true)
                    }
                    return@whenSettled
                }
                if (pick.name.isNotEmpty()) {
                    val recent = recentPicks.getOrPut(key) { ArrayDeque() }
                    recent.remove(pick.name)
                    recent.addLast(pick.name)
                    while (recent.size > RANDOM_RECENT_PICKS) recent.removeFirst()
                }
                val point = pointOn(pick.node, pick.relX, pick.relY)?.let { safePoint(pick.node, it) }
                tapSignature = screenSignature(step.pkg)
                lastTapGesture = point != null
                val confirm = { confirmTap(step, pick.node, long, now() + TAP_REACTION_MS, retried = false) }
                when {
                    point != null -> {
                        bar.showTapIndicator(point.x, point.y, R.color.primary)
                        tap(point.x, point.y, long, step.holdMs) { ok ->
                            if (!ok) {
                                lastTapGesture = false
                                performClickAction(pick.node, long)
                            }
                            confirm()
                        }
                    }
                    performClickAction(pick.node, long) -> confirm()
                    else -> advance(false)
                }
            }
        }

        /**
         * Opens the matching search result. A result further down the page is brought into view first. Web pages
         * follow a link on the accessibility click, which also can't land on a toolbar drawn over the page; a real
         * tap follows only if the page stayed put.
         */
        private fun openResult(
            step: Step,
            node: AccessibilityNodeInfo,
            long: Boolean,
            shown: Boolean = false,
            done: () -> Unit = { advance(true) },
        ) {
            if (!shown && !onScreen(node) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                later(600) { openResult(step, findLink(step) ?: node, long, shown = true, done = done) }
                return
            }
            val windowBefore = rootInActiveWindow?.windowId
            if (!performClickAction(node, long)) {
                clickNode(node, long) { done() }
                return
            }
            later(LINK_CHECK_MS) {
                val stayed = node.refresh() && onScreen(node) && rootInActiveWindow?.windowId == windowBefore
                if (stayed) {
                    clickNode(node, long) { done() }
                } else {
                    // The results page made way for the site, so seeing it again later means the site sent the task back.
                    visit?.takeIf { it.host == step.linkHost }?.left = true
                    done()
                }
            }
        }

        private fun openLinkDirectly(step: Step, announce: Boolean = true, done: (Boolean) -> Unit = { advance(it) }) {
            if (announce) toast("The result for ${step.linkHost} wasn't on the page, so Replay opened it directly")
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(step.link))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // The app the result was tapped in keeps the next steps working, when it can open links itself.
            val opened = runCatching { startActivity(Intent(view).setPackage(step.pkg)) }.isSuccess ||
                runCatching { startActivity(view) }.isSuccess
            if (opened) later(LINK_CHECK_MS) { done(true) } else done(false)
        }

        /** The site opened from search results that the steps after it work on, while those steps run. */
        private var visit: SiteVisit? = null

        /** Remembers the results page [step] taps a site's result on, unless the tap only goes deeper into that site. */
        private fun beginVisit(step: Step) {
            val host = step.linkHost
            if (host.isEmpty()) return
            val pages = linkedPages(step.pkg, except = host)
            if (sitesOf(pages).size < RESULTS_MIN_SITES) return
            val current = visit
            if (current != null && current.host == host && !showsResults(current, pages)) return
            val started = SiteVisit(step, index, pages)
            visit = started
            watchSite(started)
        }

        /** True when the links showing now are mostly those of the results page [v] was opened from. */
        private fun showsResults(v: SiteVisit, pages: Set<String>): Boolean {
            val shared = pages.count { it in v.resultPages }
            return shared >= RESULTS_MIN_SITES && shared * 2 >= v.resultPages.size
        }

        /** True while the results page [v] was opened from shows; anything else showing means the site took over. */
        private fun resultsShowing(v: SiteVisit): Boolean {
            val showing = showsResults(v, linkedPages(v.step.pkg, except = v.host))
            if (!showing) v.left = true
            return showing
        }

        /**
         * Looks every second whether the site has taken over from its results page yet. Steps only look when they
         * start, so a slow site that shows during a pause and throws the task back before the next step would
         * otherwise never be seen at all, and the results page would look like the site hadn't opened yet.
         */
        private fun watchSite(v: SiteVisit) {
            later(SITE_WATCH_MS) {
                if (visit !== v) return@later
                if (!v.left && index > v.at) resultsShowing(v)
                watchSite(v)
            }
        }

        /**
         * True when the site opened from search results threw the task back to them (a site that reloads itself and
         * closes): the results page shows again though no step left the site, and [step] isn't meant for that page.
         */
        private fun sentBack(step: Step): Boolean {
            val v = visit ?: return false
            if (index <= v.at || v.reopens >= MAX_SITE_REOPENS) return false
            return resultsShowing(v) && v.left && !tapsResultsLink(step)
        }

        /** True when [step] taps a link the results page itself shows, like another result. */
        private fun tapsResultsLink(step: Step): Boolean =
            step.link.isNotEmpty() &&
                findLink(step)?.let { linkPage(targetUrl(it).orEmpty()) == linkPage(step.link) } == true

        /**
         * Opens the site again from its search result, then does the task's steps on the site again from the first
         * one: whatever they did there was lost when the site threw the task out.
         */
        private fun reopenSite() {
            val v = visit ?: return
            v.reopens++
            v.left = false
            toast("${v.host} sent the task back to the search results, so Replay opened it again")
            val carryOn = {
                index = v.at + 1
                next()
            }
            val result = findLink(v.step)
            if (result != null) openResult(v.step, result, long = false, done = carryOn)
            else openLinkDirectly(v.step, announce = false) { carryOn() }
        }

        /**
         * Steps that leave the site on purpose. Going back may only go back a page on the site, so the results page
         * showing after it is expected until the site shows again. Home, the recent apps and opening an app end it.
         */
        private fun noteLeavingSite(step: Step) {
            val v = visit ?: return
            when {
                step.type == StepType.OPEN_URL && linkHostOf(step.input) == v.host -> Unit
                step.type == StepType.LAUNCH_APP || step.type == StepType.HOME || step.type == StepType.RECENTS ||
                    step.type == StepType.OPEN_URL || step.pkg in launcherPkgs -> visit = null
                step.type == StepType.BACK || isLeaveTap(step) -> v.left = false
            }
        }

        /** A tap on a page's or browser's back button, or on the close button of an app's built-in browser. */
        private fun isLeaveTap(step: Step): Boolean {
            if (step.type != StepType.CLICK) return false
            val label = step.desc.ifEmpty { step.text }.trim().lowercase()
            return label in LEAVE_LABELS || step.viewId.substringAfterLast('/') in LEAVE_IDS
        }

        private var stepStartedAt = 0L
        private var seekForward = true
        private var seeks = 0
        private var seekDone = false
        /** Set when the recorded swipes before this tap were skipped, so the item is searched for right away. */
        private var seekSoon = false
        private var skippedForward: Boolean? = null
        /** True for a tap whose recorded scrolls before it were skipped: seeking finds its item, not more scrolling. */
        private var scrollSkipped = false
        private var jumped = false

        /** True when a recorded scroll only led to the next tap's item, which replay can find by itself. */
        private fun scrollIsOnlyToFind(scroll: Step): Boolean {
            val target = macro.steps.drop(index + 1)
                .firstOrNull { it.type != StepType.SCROLL && it.type != StepType.WAIT } ?: return false
            // A tap on a random item picks from wherever the list is, so the scrolls take it as deep as the recording.
            return target.isTap && !target.random &&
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
        private fun jumpToEdge(
            list: AccessibilityNodeInfo,
            forward: Boolean,
            moves: Int,
            maxMoves: Int = MAX_JUMP_MOVES,
            done: () -> Unit,
        ) {
            if (moves == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val rows = list.collectionInfo?.rowCount ?: 0
                val toPosition = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_TO_POSITION.id
                // A one-row list runs sideways (a carousel): its row 0 is its start whichever way it should go.
                if (rows > 1 && list.actionList.any { it.id == toPosition }) {
                    list.performAction(toPosition, Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, if (forward) rows - 1 else 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, 0)
                    })
                    later(300) { jumpToEdge(list, forward, 1, maxMoves, done) }
                    return
                }
            }
            if (moves >= maxMoves || !list.refresh() || !canScroll(list, forward)) {
                done()
                return
            }
            val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (!list.performAction(action)) {
                done()
                return
            }
            later(JUMP_MOVE_MS) { jumpToEdge(list, forward, moves + 1, maxMoves, done) }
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
            // A web page takes a while to show what it loads (a new email in an inbox), so it isn't scrolled to look
            // for the element before then, even when the recorded scroll before this tap was skipped.
            if (isWebContent(list) && now() - stepStartedAt < paced(SEEK_AFTER_MS, 600L)) {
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

        /** The list the element was in: the one around its recorded spot, otherwise the largest one on screen. */
        private fun seekList(step: Step): AccessibilityNodeInfo? {
            val lists = scrollables(step.pkg)
            val r = Rect()
            val area = { n: AccessibilityNodeInfo -> n.getBoundsInScreen(r); r.width().toLong() * r.height() }
            if (!step.bounds.isEmpty) {
                lists.filter { n -> n.getBoundsInScreen(r); r.contains(step.bounds.centerX(), step.bounds.centerY()) }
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
            val area = node?.let { n -> Rect().also { n.getBoundsInScreen(it) } } ?: Rect(step.bounds)
            val point = node?.let { n -> resolveTapPoint(step, n)?.let { safePoint(n, it) ?: it } } ?: recordedTapPoint(step)
            val attempts = mutableListOf<(() -> Unit) -> Unit>()
            if (point != null) {
                attempts += { done ->
                    bar.showTapIndicator(point.x, point.y, R.color.primary)
                    tap(point.x, point.y, long = false) { done() }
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
                    gesture(GestureDescription.StrokeDescription(path, 0, 180L)) { done() }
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
            whenSettled(node, Rect().also(node::getBoundsInScreen), 0) { present ->
                if (!present && onGone != null) {
                    onGone()
                    return@whenSettled
                }
                val preferred = if (step != null) resolveTapPoint(step, node) else tapPoint(node)
                val point = preferred?.let { safePoint(node, it) }
                val holdMs = step?.holdMs ?: 0L
                // A text box opens its Paste menu only for a finger held on it; Android's long-click command doesn't.
                val holdOnBox = long && node.isEditable
                tapSignature = screenSignature(step?.pkg ?: node.packageName?.toString().orEmpty())
                lastTapGesture = point != null
                when {
                    point != null -> {
                        bar.showTapIndicator(point.x, point.y, R.color.primary)
                        tap(point.x, point.y, long, holdMs) { ok ->
                            if (!ok) {
                                lastTapGesture = false
                                performClickAction(node, long)
                            }
                            done()
                        }
                    }
                    // Covered by a bar, the keyboard or a dialog: bring it into the open, then measure again.
                    !revealed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id) ->
                        later(400) { clickNode(node, long, step, onGone, revealed = true, done = done) }
                    // A text box that still looks covered, most often by a keyboard window reported taller than its
                    // keys: the finger is held on it anyway, since only that opens its Paste menu.
                    holdOnBox && preferred != null -> {
                        lastTapGesture = true
                        bar.showTapIndicator(preferred.x, preferred.y, R.color.primary)
                        tap(preferred.x, preferred.y, long, holdMs) { done() }
                    }
                    // Still covered: the accessibility click reaches exactly this element without touching what's on top.
                    performClickAction(node, long) -> done()
                    preferred != null -> {
                        lastTapGesture = true
                        bar.showTapIndicator(preferred.x, preferred.y, R.color.primary)
                        tap(preferred.x, preferred.y, long, holdMs) { done() }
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
            val viaAction = lastTapGesture && performClickAction(node, long = false)
            if (!viaAction && point != null) {
                lastTapGesture = true
                bar.showTapIndicator(point.x, point.y, R.color.primary)
                tap(point.x, point.y, long = false) { }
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
                // A tap on a random item doesn't need the recorded item to show up.
                StepType.CLICK, StepType.LONG_CLICK -> !next.random &&
                    next.hasIdentity && next.link.isEmpty() && !isSearchStep(next) && findTarget(next, strict = true) == null
                else -> false
            }
        }

        /**
         * Waits until [node] stops moving (a screen sliding in, a list still loading) so the tap lands where the element
         * really is, not where it was a moment ago. Reports false if it disappeared meanwhile.
         */
        private fun whenSettled(node: AccessibilityNodeInfo, last: Rect, checks: Int, done: (Boolean) -> Unit) {
            later(SETTLE_CHECK_MS) {
                if (!node.refresh() || !node.isVisibleToUser) {
                    done(false)
                    return@later
                }
                val current = Rect().also(node::getBoundsInScreen)
                if (current == last || checks >= MAX_SETTLE_CHECKS) done(true) else whenSettled(node, current, checks + 1, done)
            }
        }

        private var regrabs = 0

        private fun isRepeatTap(step: Step, prev: Step?): Boolean =
            prev != null && step.hasIdentity && step.delayMs < REPEAT_TAP_MS &&
                (prev.type == StepType.CLICK || prev.type == StepType.LONG_CLICK) &&
                prev.pkg == step.pkg && prev.viewId == step.viewId && prev.text == step.text && prev.desc == step.desc

        private fun type(step: Step, deadline: Long, triedOpening: Boolean = false) {
            // The results page has a search box of its own, so this is checked before looking for a box to type in.
            if (sentBack(step)) {
                reopenSite()
                return
            }
            if (copyFailed && step.input.contains(CLIP_MARK)) {
                toast("Nothing was pasted, because the copy before it found no text")
                advance(false)
                return
            }
            // Tasks recorded before 1.22 can hold a page's title as typed words: browsers put it in their own
            // hidden address box when a page opens. Typing it would fill the page's own box with the title.
            if (isPageTitle(step)) {
                advance(true)
                return
            }
            val node = findEditable(step)
            val row = node?.let(::codeBoxRow)
            // The long-press menu's Paste, tapped just before, already put the clipboard in. Pasting again would empty
            // the first box and paste into it alone.
            if (node != null && step.input == CLIP_MARK && stepBefore()?.let(::isPasteTap) == true) {
                val boxes = row ?: listOf(node)
                val filled = boxes.count { it.refresh(); codeBoxText(it).isNotEmpty() }
                if (filled == boxes.size) {
                    // A box made for a code can keep just the start of the paste ("Your c" of "Your code is 482913").
                    val missing = if (row == null) codeStillMissing(node, lastCopied) else null
                    if (missing != null) putCode(node, missing) else advance(true)
                    return
                }
                // The app is still putting the digits in, one box after another.
                if (filled > 0 && now() - stepStartedAt < PASTE_MENU_WAIT_MS) {
                    later(pollMs()) { type(step, deadline, triedOpening) }
                    return
                }
            }
            when {
                row != null && fillCodeRow(row, step.input) -> Unit
                node != null && step.input == CLIP_MARK && codeBoxSize(node) != null -> pasteClipboard(node)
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
                    val bar = if (step.pkg in launcherPkgs) null else findSearchBar(step.pkg)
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
                // A box made for a code can keep just the start of the paste ("Your c" of "Your code is 482913").
                val missing = if (typed.isEmpty()) codeStillMissing(node, lastCopied) else null
                if (missing != null) putCode(node, missing) else advance(true)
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
            later(300) {
                // A box that refuses the whole text may still take the code in it, like a box for digits only.
                val missing = if (typed.isEmpty() && node.refresh()) codeStillMissing(node, copied) else null
                if (missing != null) putCode(node, missing) else confirmTyped(node, full, accepted)
            }
        }

        /**
         * Fills a row of one-digit code boxes with [input], the clipboard going where it holds [CLIP_MARK]: one
         * character per box, since a box given the whole code keeps only its first digit. When Replay can't read the
         * clipboard, it is pasted into the first box for the app to spread. False when there is nothing to put in.
         */
        private fun fillCodeRow(row: List<AccessibilityNodeInfo>, input: String): Boolean {
            val parts = input.split(CLIP_MARK)
            if (parts.size == 1) {
                val code = codeFor(input, row.size)
                if (code.isEmpty()) return false
                putCodeInRow(row, code)
                return true
            }
            withClipboardText { clip ->
                val text = clip?.let { parts.joinToString(it) }
                // Only a code goes in, never the start of other words that happen to be on the clipboard.
                val code = text?.let { codeIn(it, row.size) ?: it.filter(Char::isLetterOrDigit).takeIf { c -> c.length <= row.size } }
                if (code.isNullOrEmpty()) pasteIntoRow(row) else putCodeInRow(row, code)
            }
            return true
        }

        private fun putCodeInRow(row: List<AccessibilityNodeInfo>, code: String) {
            putInRow(row, code)
            lastTyped = row[minOf(code.length, row.size) - 1]
            later(300) { confirmCodeRow(row, code, tries = 1) }
        }

        /** The clipboard couldn't be read: it is pasted into the first box, for the app to spread over the row. */
        private fun pasteIntoRow(row: List<AccessibilityNodeInfo>) {
            val first = row.first()
            first.refresh()
            first.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (!first.performAction(AccessibilityNodeInfo.ACTION_PASTE)) keyboardPaste(first)
            later(400) {
                val gone = !first.refresh() || !first.isVisibleToUser
                advance(gone || row.all { it.refresh(); codeBoxText(it).isNotEmpty() })
            }
        }

        private fun confirmCodeRow(row: List<AccessibilityNodeInfo>, code: String, tries: Int) {
            val first = row.first()
            // The boxes went away once filled (a code row that sends itself): the code went in.
            if (!first.refresh() || !first.isVisibleToUser) {
                advance(true)
                return
            }
            val shown = row.joinToString("") { it.refresh(); codeBoxText(it) }
            // Some rows hide each digit behind a dot once it is in.
            if (shown.length >= code.length && (shown.equals(code, ignoreCase = true) || shown.none(Char::isLetterOrDigit))) {
                advance(true)
                return
            }
            if (tries == 1 && canBorrowClipboard()) {
                // Some rows only take the code as one paste into the first box, and spread it over the boxes themselves.
                clipOnLoan = true
                setClipboard(code, hidden = true)
                first.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                if (!first.performAction(AccessibilityNodeInfo.ACTION_PASTE)) keyboardPaste(first)
                later(300) {
                    returnClipboard()
                    confirmCodeRow(row, code, tries = 2)
                }
                return
            }
            if (tries <= 2 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Some rows only react to typing: each key goes into its own box, as the keyboard sends it.
                typeIntoRow(row, code, at = 0) { later(300) { confirmCodeRow(row, code, tries = 3) } }
                return
            }
            advance(false)
        }

        /** Types [code] through the keyboard connection, one character into each box in turn (Android 13 and later). */
        private fun typeIntoRow(row: List<AccessibilityNodeInfo>, code: String, at: Int, done: () -> Unit) {
            val box = row.getOrNull(at)
            if (at >= code.length || box == null || !box.refresh()) {
                done()
                return
            }
            box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            // The keyboard connection moves to the box a moment after it takes focus.
            later(KEY_GAP_MS) {
                if (!box.refresh() || !keyboardReplaceText(box, code[at].toString())) {
                    done()
                    return@later
                }
                later(KEY_GAP_MS) { typeIntoRow(row, code, at + 1, done) }
            }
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
        private fun confirmTyped(
            node: AccessibilityNodeInfo,
            input: String,
            accepted: Boolean,
            triedKeyboard: Boolean = false,
            rechecked: Boolean = false,
        ) {
            if (input.isEmpty() || !node.refresh() || shows(node, input)) {
                advance(accepted || input.isEmpty())
                return
            }
            // The keyboard connection leaves the clipboard alone, so a paste later in the task still gets what it copied.
            if (!triedKeyboard && keyboardReplaceText(node, input)) {
                later(300) { confirmTyped(node, input, accepted, triedKeyboard = true, rechecked = rechecked) }
                return
            }
            // Web pages can take a moment to show typed text. Only a box that really stayed empty borrows the clipboard.
            if (!rechecked) {
                later(paced(TYPED_RECHECK_MS, 300L)) { confirmTyped(node, input, accepted, triedKeyboard, rechecked = true) }
                return
            }
            if (!canBorrowClipboard()) {
                advance(false)
                return
            }
            clipOnLoan = true
            setClipboard(input, hidden = true)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val length = node.text?.length ?: 0
            if (length > 0) {
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, length)
                })
            }
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            later(300) {
                // Given back only once the box has taken the paste (some apps read the clipboard a moment later).
                returnClipboard()
                advance(node.refresh() && shows(node, input))
            }
        }

        private var lastTyped: AccessibilityNodeInfo? = null

        /** The box this task typed into last, when it is still on screen (setting text doesn't always focus it). */
        private fun lastTypedBox(pkg: String): AccessibilityNodeInfo? = lastTyped?.takeIf { box ->
            box.refresh() && box.isVisibleToUser && (pkg.isEmpty() || box.packageName?.toString() == pkg)
        }

        private fun shows(node: AccessibilityNodeInfo, input: String): Boolean {
            val showingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
            val shown = if (showingHint) "" else node.text?.toString().orEmpty()
            if (shown.trim() == input.trim() || (input.isNotBlank() && shown.contains(input.trim()))) return true
            // Boxes that format what is typed still hold it: spaces in a card number, brackets and dashes in a phone
            // number, capitals in a code.
            val wanted = formatFree(input)
            return wanted.length >= 2 && formatFree(shown).contains(wanted)
        }

        private fun formatFree(text: String): String = text.filterNot { it.isWhitespace() || it in "-()" }.lowercase()

        /**
         * Presses Enter in the text box. Many apps ignore Android's Enter command, so when nothing happens the
         * keyboard's own Enter key is tapped, just like a finger would.
         */
        private fun enter(step: Step, deadline: Long, raisedKeyboard: Boolean = false) {
            val prevTyped = macro.steps.getOrNull(index - 1)?.takeIf { it.type == StepType.SET_TEXT }
            val node = rootsFor(step.pkg).firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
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
            if (sentBack(step)) {
                reopenSite()
                return
            }
            // A scroll that only leads to text being copied. Tasks recorded before Replay 1.18 can hold scrolls the page
            // made by itself while the email loaded; replaying one carries the text away and leaves other words in its
            // spot. The copy reads the text wherever it sits, so when the text is already showing, the scroll is skipped.
            copyAfter(step)?.let { copy ->
                val source = findCopySource(copy)
                if (source != null && onScreen(source)) {
                    advance(true)
                    return
                }
                // The page may still be loading it. Text found further down the page really needs the scroll.
                val waitFor = if (isWebScroll(step)) paced(COPY_READY_WEB_MS, 1500L) else paced(COPY_READY_MS, 400L)
                if (source == null && now() < deadline - FIND_TIMEOUT_MS + waitFor) {
                    later(pollMs()) { scroll(step, deadline) }
                    return
                }
            }
            val node = findScrollable(step)
            // Give the list a moment to appear, but not the full timeout: a list that never shows up usually means
            // a different screen is open.
            val giveUpAt = deadline - FIND_TIMEOUT_MS + 3000
            when {
                // A list still loading may not scroll that way yet; it gets a moment before counting as already there.
                node != null && step.toEnd && !canScroll(node, step.forward) &&
                    now() < deadline - FIND_TIMEOUT_MS + END_SCROLL_WAIT_MS -> later(pollMs()) { scroll(step, deadline) }
                node != null && step.toEnd -> scrollToEnd(node, step)
                node != null -> scrollNode(node, step, step.count)
                now() < giveUpAt -> later(pollMs()) { scroll(step, deadline) }
                // Swiping a different list would only move the wrong thing, so skip the step instead.
                rootsFor(step.pkg).isEmpty() || scrollables(step.pkg).isNotEmpty() -> advance(false)
                // Screens with nothing Android can scroll (games, custom drawing) only respond to a real swipe.
                else -> swipeTimes(step, step.count)
            }
        }

        /** The copy step a scroll leads to, when only scrolls and pauses come between them in the same app. */
        private fun copyAfter(scroll: Step): Step? =
            macro.steps.drop(index + 1)
                .firstOrNull { it.type != StepType.SCROLL && it.type != StepType.WAIT }
                ?.takeIf { it.type == StepType.COPY && (scroll.pkg.isEmpty() || it.pkg == scroll.pkg) }

        private fun isWebScroll(step: Step): Boolean =
            step.pkg in browserPkgs || step.className == "android.webkit.WebView" ||
                findScrollable(step)?.let(::isWebContent) == true

        /**
         * The recording scrolled the list all the way to its end (or back to its start). It may be longer this time,
         * so replay keeps going until the list can't move any further, not just the recorded number of screens. A
         * list that keeps loading more as it nears its end is stopped a fair way past the recorded distance.
         */
        private fun scrollToEnd(node: AccessibilityNodeInfo, step: Step) {
            if (!canScroll(node, forward = true) && !canScroll(node, forward = false)) {
                scrollNode(node, step, step.count)
                return
            }
            jumpToEdge(node, step.forward, 0, maxMoves = step.count * 2 + END_EXTRA_MOVES) {
                later(paced(500, 250)) { advance(true) }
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
