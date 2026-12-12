package com.stepreplay.app

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Stands in a typed step's text for a part that was pasted from the clipboard while recording. When the task runs,
 * the clipboard is pasted there, so the box gets what the task copied this time, not what was pasted back then.
 */
const val CLIP_MARK = "\u0000clipboard\u0000"

/** The text on the clipboard, or null when it is empty or Android doesn't let Replay see it right now. */
fun readClipboard(context: Context): String? = runCatching {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
    if (clip == null || clip.itemCount == 0) null else clip.getItemAt(0).coerceToText(context)?.toString()
}.getOrNull()?.takeIf { it.isNotBlank() }

enum class StepType { LAUNCH_APP, CLICK, LONG_CLICK, SET_TEXT, ENTER, SCROLL, DRAG, BACK, HOME, RECENTS, WAIT, COPY, PASTE, OPEN_URL }

data class Step(
    val type: StepType,
    val pkg: String = "",
    val viewId: String = "",
    val text: String = "",
    val desc: String = "",
    val className: String = "",
    val bounds: Rect = Rect(),
    val tapX: Float = -1f,
    val tapY: Float = -1f,
    val screenW: Int = 0,
    val screenH: Int = 0,
    val holdMs: Long = 0L,
    val nodePath: String = "",
    val input: String = "",
    val forward: Boolean = true,
    val count: Int = 1,
    val fresh: Boolean = true,
    val delayMs: Long = 0L,
    /** Another label from the card holding the element, to tell identical buttons apart (e.g. a profile's name). */
    val context: String = "",
    /** The name typed earlier in this task when the tap opens what the task itself just created (a new account). */
    val created: String = "",
    /** Where new items showed up in the list: "start", "end", or "" when unknown. */
    val edge: String = "",
    /** The web address a tapped link leads to (a Google search result, for example), or "" for anything else. */
    val link: String = "",
    /** For opening a cloned app: the copy picked in Android's "which app" question, by the name shown there. */
    val appCopy: String = "",
    /** Screen bounds of the window this step happened in (or the pop-up window a chrome tap/drag controls). */
    val winBounds: Rect = Rect(),
    /** True when this step ran inside or on a floating/pop-up window rather than the full-screen main window. */
    val inPopup: Boolean = false,
    /** End coordinates for [StepType.DRAG] gestures (moving/resizing a pop-up window, edge swipes, drags). */
    val endX: Float = -1f,
    val endY: Float = -1f,
    /** For [StepType.DRAG]: the pop-up window's screen bounds after the move or resize finished. */
    val targetWinBounds: Rect = Rect(),
    /** Optional polyline ("x,y;x,y;...") for curved [StepType.DRAG] gestures. */
    val pathPoints: String = "",
    /** The app package owning the pop-up window when [pkg] is a system chrome/sidebar window. */
    val winPkg: String = "",
) {
    val hasIdentity: Boolean get() = viewId.isNotEmpty() || text.isNotEmpty() || desc.isNotEmpty() || link.isNotEmpty()
    val hasTapPoint: Boolean get() = tapX >= 0f && tapY >= 0f
    val hasDragEnd: Boolean get() = endX >= 0f && endY >= 0f

    /** Which window kind this step belongs to (pop-up vs main screen), or null for older tasks without window info. */
    val windowPreference: Boolean? get() = if (!winBounds.isEmpty || inPopup) inPopup else null

    /** False for a tap saved with nothing to find it by: no label, no place in the screen's layout, no position. */
    val canBeLocated: Boolean get() =
        hasIdentity || hasTapPoint || !bounds.isEmpty || nodePath.isNotEmpty() ||
            (type == StepType.DRAG && hasTapPoint && hasDragEnd)

    /** The site a link leads to, without "www.", like "example.vercel.app". */
    val linkHost: String get() = linkHostOf(link)

    fun sameTarget(other: Step): Boolean =
        pkg == other.pkg && viewId == other.viewId && bounds == other.bounds && inPopup == other.inPopup

    fun toJson(): JSONObject = JSONObject()
        .put("type", type.name)
        .put("pkg", pkg)
        .put("viewId", viewId)
        .put("text", text)
        .put("desc", desc)
        .put("className", className)
        .put("bounds", bounds.flattenToString())
        .put("tapX", tapX.toDouble())
        .put("tapY", tapY.toDouble())
        .put("screenW", screenW)
        .put("screenH", screenH)
        .put("holdMs", holdMs)
        .put("nodePath", nodePath)
        .put("input", input)
        .put("forward", forward)
        .put("count", count)
        .put("fresh", fresh)
        .put("delayMs", delayMs)
        .put("context", context)
        .put("created", created)
        .put("edge", edge)
        .put("link", link)
        .put("appCopy", appCopy)
        .put("winBounds", winBounds.flattenToString())
        .put("inPopup", inPopup)
        .put("endX", endX.toDouble())
        .put("endY", endY.toDouble())
        .put("targetWinBounds", targetWinBounds.flattenToString())
        .put("pathPoints", pathPoints)
        .put("winPkg", winPkg)

    fun label(context: Context): String {
        val popupTag = if (inPopup) " [pop-up]" else ""
        val pointLabel = when {
            hasTapPoint -> "screen point (${tapX.toInt()}, ${tapY.toInt()})"
            !bounds.isEmpty -> "screen point (${bounds.centerX()}, ${bounds.centerY()})"
            canBeLocated -> "screen point"
            else -> "(spot not recorded, record again)"
        }
        val target = when {
            text.isNotEmpty() -> "\"${text.take(40)}\""
            desc.isNotEmpty() -> "\"${desc.take(40)}\""
            viewId.isNotEmpty() -> viewId.substringAfter(":id/")
            else -> pointLabel
        } + when {
            created.isNotEmpty() ->
                " in new \"${created.take(30)}\"" + if (edge.isNotEmpty()) " ($edge of list)" else ""
            this.context.isNotEmpty() -> " in \"${this.context.take(30)}\""
            else -> ""
        } + if (linkHost.isNotEmpty()) " (link to $linkHost)" else ""
        return when (type) {
            StepType.LAUNCH_APP -> "Open ${appCopy.ifEmpty { appLabel(context, pkg) }}$popupTag"
            StepType.CLICK -> "Tap $target$popupTag"
            StepType.LONG_CLICK -> "Long-press $target$popupTag"
            StepType.SET_TEXT ->
                (if (input == CLIP_MARK) "Paste clipboard" + if (desc.isNotEmpty()) " into \"${desc.take(30)}\"" else ""
                else "Type \"${input.replace(CLIP_MARK, "[clipboard]").take(40)}\"") + popupTag
            StepType.ENTER -> "Press keyboard Enter"
            StepType.SCROLL -> "Scroll ${if (forward) "forward" else "back"}" + (if (count > 1) " x$count" else "") + popupTag
            StepType.DRAG -> {
                val targetAppPkg = winPkg.ifEmpty { pkg }.takeIf { it.isNotEmpty() && it != "com.android.systemui" }
                val appSuffix = targetAppPkg?.let { " — ${appLabel(context, it)}" }.orEmpty()
                if (desc.isNotEmpty()) "$desc$appSuffix"
                else "Drag (${tapX.toInt()}, ${tapY.toInt()}) to (${endX.toInt()}, ${endY.toInt()})$appSuffix"
            }
            StepType.BACK -> "Press Back"
            StepType.HOME -> "Go to Home screen"
            StepType.RECENTS -> "Open recent apps"
            StepType.WAIT -> "Wait ${formatDuration(delayMs)}"
            StepType.COPY -> "Copy text" + (if (input.isNotEmpty()) " (was \"${input.take(30)}\")" else "") + popupTag
            StepType.PASTE -> "Paste clipboard" + (if (desc.isNotEmpty()) " into \"${desc.take(30)}\"" else "") + popupTag
            StepType.OPEN_URL ->
                (if (input.isEmpty()) "Open ${appLabel(context, pkg)}"
                else "Open link ${input.removePrefix("https://").removePrefix("http://").take(40)}") + popupTag
        }
    }

    companion object {
        fun fromJson(o: JSONObject) = Step(
            type = StepType.valueOf(o.getString("type")),
            pkg = o.optString("pkg"),
            viewId = o.optString("viewId"),
            text = o.optString("text"),
            desc = o.optString("desc"),
            className = o.optString("className"),
            bounds = Rect.unflattenFromString(o.optString("bounds")) ?: Rect(),
            tapX = o.optDouble("tapX", -1.0).toFloat(),
            tapY = o.optDouble("tapY", -1.0).toFloat(),
            screenW = o.optInt("screenW", 0),
            screenH = o.optInt("screenH", 0),
            holdMs = o.optLong("holdMs", 0L),
            nodePath = o.optString("nodePath"),
            input = o.optString("input"),
            forward = o.optBoolean("forward", true),
            count = o.optInt("count", 1),
            fresh = o.optBoolean("fresh", true),
            delayMs = o.optLong("delayMs", 0L),
            context = o.optString("context"),
            created = o.optString("created"),
            edge = o.optString("edge"),
            link = o.optString("link"),
            appCopy = o.optString("appCopy"),
            winBounds = Rect.unflattenFromString(o.optString("winBounds")) ?: Rect(),
            inPopup = o.optBoolean("inPopup", false),
            endX = o.optDouble("endX", -1.0).toFloat(),
            endY = o.optDouble("endY", -1.0).toFloat(),
            targetWinBounds = Rect.unflattenFromString(o.optString("targetWinBounds")) ?: Rect(),
            pathPoints = o.optString("pathPoints"),
            winPkg = o.optString("winPkg"),
        )
    }
}

/**
 * The real destination of a web link. Google often links results through "google.com/url?q=<site>", which would
 * make every result look like the same Google address.
 */
fun linkDestination(raw: String): String {
    val url = raw.trim()
    if (url.isEmpty()) return ""
    val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return url
    val host = uri.host.orEmpty().lowercase()
    if (host.contains("google.") && uri.path == "/url") {
        val target = runCatching { uri.getQueryParameter("q") ?: uri.getQueryParameter("url") }.getOrNull()
        if (!target.isNullOrEmpty() && target.startsWith("http")) return target
    }
    return url
}

fun linkHostOf(link: String): String {
    if (link.isEmpty()) return ""
    val host = runCatching { android.net.Uri.parse(link).host }.getOrNull().orEmpty().lowercase()
    return host.removePrefix("www.")
}

/** The page a link opens, ignoring "www.", a trailing slash and tracking extras: "site.com/path". */
fun linkPage(link: String): String {
    if (link.isEmpty()) return ""
    val path = runCatching { android.net.Uri.parse(link).path }.getOrNull().orEmpty().trimEnd('/')
    return linkHostOf(link) + path
}

data class Macro(
    val id: String,
    var name: String,
    val steps: MutableList<Step>,
    var repeat: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    /** How fast steps follow each other: 1 to 6 times the recorded pace, or [Speed.MAX]. */
    var speed: Int = 1,
    /** Which recorder saved the steps ([RECORDER_VERSION] at the time), so older tasks can be replayed accordingly. */
    val recorder: Int = 1,
    /** Whether each run goes to the Home screen first or keeps open apps and pop-up windows on screen. */
    var startMode: String = StartMode.AUTO,
) {
    /** True when Wait button pauses are counted inside the pause of the step after them. */
    val waitsInGap: Boolean get() = recorder in WAIT_IN_GAP_RECORDER until OWN_GAP_RECORDER

    /** The same task with every step holding only its own pause, ready to be edited step by step. */
    fun forEditing(): Macro =
        if (waitsInGap) copy(steps = ownGaps(steps), recorder = OWN_GAP_RECORDER) else copy(steps = steps.toMutableList())

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("repeat", repeat)
        .put("speed", speed)
        .put("createdAt", createdAt)
        .put("recorder", recorder)
        .put("startMode", startMode)
        .put("steps", JSONArray().also { arr -> steps.forEach { arr.put(it.toJson()) } })

    companion object {
        /** Goes up when the recorder changes what it saves. Tasks saved before it was tracked count as 1. */
        const val RECORDER_VERSION = 4
        /** The first recorder (Replay 1.13) that never saved copies of the taps it passed on to the app. */
        const val ECHO_FREE_RECORDER = 2
        /** The first recorder (Replay 1.15) whose Wait button doesn't restart the clock, so a step's pause includes it. */
        const val WAIT_IN_GAP_RECORDER = 4
        /**
         * Tasks changed in the step editor (Replay 1.16). Every step keeps only its own pause, apart from any Wait
         * before it, so removing, adding or shortening one step never changes the timing of the others.
         */
        const val OWN_GAP_RECORDER = 5

        /** Takes Wait button pauses out of the pause of the step after them (the 1.15 recorder counts them in it). */
        fun ownGaps(steps: List<Step>): MutableList<Step> {
            val out = ArrayList<Step>(steps.size)
            var waited = 0L
            for (step in steps) {
                if (step.type == StepType.WAIT) {
                    waited += step.delayMs
                    out += step
                } else {
                    out += step.copy(delayMs = (step.delayMs - waited).coerceAtLeast(0L))
                    waited = 0L
                }
            }
            return out
        }

        fun fromJson(o: JSONObject): Macro {
            val arr = o.optJSONArray("steps") ?: JSONArray()
            val startMode = o.optString("startMode", StartMode.AUTO)
                .takeIf { it in StartMode.CHOICES } ?: StartMode.AUTO
            return Macro(
                id = o.getString("id"),
                name = o.optString("name", "Task"),
                steps = MutableList(arr.length()) { Step.fromJson(arr.getJSONObject(it)) },
                repeat = o.optInt("repeat", 1),
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                speed = o.optInt("speed", 1).takeIf { it in Speed.CHOICES } ?: 1,
                recorder = o.optInt("recorder", 1),
                startMode = startMode,
            )
        }
    }
}

object StartMode {
    const val AUTO = "auto"
    const val CURRENT = "current"
    const val HOME = "home"
    val CHOICES = listOf(AUTO, CURRENT, HOME)

    fun label(mode: String) = when (mode) {
        CURRENT -> "Keep open windows"
        HOME -> "Home screen"
        else -> "Auto"
    }
}

object Speed {
    const val MAX = 0
    val CHOICES = listOf(1, 2, 3, 4, 5, 6, MAX)

    fun label(speed: Int) = if (speed == MAX) "Max" else "${speed}x"

    fun next(speed: Int): Int = CHOICES[(CHOICES.indexOf(speed).coerceAtLeast(0) + 1) % CHOICES.size]
}

/** A pause as people read it: "0.4s", "12s", "1:05". */
fun formatDuration(ms: Long): String {
    if (ms < 10_000L) return "%.1fs".format(Locale.US, ms / 1000.0)
    val seconds = ms / 1000
    return if (seconds < 60) "${seconds}s" else "%d:%02d".format(Locale.US, seconds / 60, seconds % 60)
}

fun appLabel(context: Context, pkg: String): String = try {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
} catch (e: Exception) {
    pkg
}

object MacroStore {
    private const val FILE_NAME = "macros.json"

    @Synchronized
    fun load(context: Context): MutableList<Macro> {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(file.readText())
            MutableList(arr.length()) { Macro.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    @Synchronized
    fun saveAll(context: Context, macros: List<Macro>) {
        val arr = JSONArray().also { a -> macros.forEach { a.put(it.toJson()) } }
        val tmp = File(context.filesDir, "$FILE_NAME.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(File(context.filesDir, FILE_NAME))
    }

    fun get(context: Context, id: String): Macro? = load(context).firstOrNull { it.id == id }

    fun upsert(context: Context, macro: Macro) {
        val all = load(context)
        val index = all.indexOfFirst { it.id == macro.id }
        if (index >= 0) all[index] = macro else all.add(0, macro)
        saveAll(context, all)
    }

    fun delete(context: Context, id: String) {
        saveAll(context, load(context).filterNot { it.id == id })
    }

    fun exportBackup(context: Context): String {
        val macros = JSONArray().also { a -> load(context).forEach { a.put(it.toJson()) } }
        return JSONObject()
            .put("app", "replay")
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("macros", macros)
            .toString(2)
    }

    /**
     * Adds the tasks from a backup file. A task that already exists (same ID) is replaced by the backup copy.
     * Returns how many tasks were restored, or throws if the file is not a Replay backup.
     */
    fun importBackup(context: Context, content: String): Int {
        val trimmed = content.trim()
        val arr = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            val root = JSONObject(trimmed)
            require(root.optString("app") == "replay") { "Not a Replay backup" }
            root.getJSONArray("macros")
        }
        val restored = (0 until arr.length()).mapNotNull { i ->
            runCatching { Macro.fromJson(arr.getJSONObject(i)) }.getOrNull()
        }
        require(restored.isNotEmpty() || arr.length() == 0) { "No tasks could be read" }
        val all = load(context)
        restored.forEach { macro ->
            val index = all.indexOfFirst { it.id == macro.id }
            if (index >= 0) all[index] = macro else all.add(macro)
        }
        saveAll(context, all)
        return restored.size
    }
}
