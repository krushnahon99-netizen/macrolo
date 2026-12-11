package com.stepreplay.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.hypot

/** Small draggable control bar drawn above other apps while recording or playing. */
class FloatingBar(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var root: View? = null
    private var rootParams: WindowManager.LayoutParams? = null
    private var statusView: TextView? = null
    private var catcher: View? = null
    private var tapIndicator: View? = null
    private var capture: View? = null
    private var captureParams: WindowManager.LayoutParams? = null

    private fun px(dp: Int) = (dp * density).toInt()

    /**
     * Lets a full-screen layer reach into the camera cutout area, so its (0, 0) is the screen's top-left corner. Without
     * it the touch layer misses touches near the cutout and the tap ring is drawn shifted from the real tap.
     */
    private fun WindowManager.LayoutParams.fillCutout() = apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    fun show(
        dotColor: Int,
        status: String,
        alignEnd: Boolean,
        actions: List<Pair<String, () -> Unit>>,
        active: Set<String> = emptySet(),
    ) {
        hide()
        val compact = actions.size > 4
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(if (compact) 8 else 12), px(5), px(5), px(5))
            background = GradientDrawable().apply {
                setColor(color(R.color.ink))
                cornerRadius = px(26).toFloat()
            }
            elevation = px(8).toFloat()
        }
        bar.addView(View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(dotColor)
            }
            layoutParams = LinearLayout.LayoutParams(px(8), px(8)).apply { marginEnd = px(6) }
        })
        val label = TextView(context).apply {
            text = status
            setTextColor(color(R.color.on_ink))
            textSize = if (compact) 11.5f else 13f
            maxLines = 1
            isSingleLine = true
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, px(if (compact) 3 else 6), 0)
        }
        bar.addView(label)
        addActions(bar, actions, active)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or if (alignEnd) Gravity.END else Gravity.START
            x = px(8)
            y = px(96)
        }
        enableDragging(bar, params, alignEnd)
        windowManager.addView(bar, params)
        root = bar
        rootParams = params
        statusView = label
    }

    /** Swaps the bar's buttons in place, keeping wherever the user dragged it. Buttons in [active] are highlighted. */
    fun setActions(actions: List<Pair<String, () -> Unit>>, active: Set<String> = emptySet()) {
        val bar = root as? LinearLayout ?: return
        while (bar.childCount > 2) bar.removeViewAt(bar.childCount - 1)
        addActions(bar, actions, active)
    }

    private fun addActions(bar: LinearLayout, actions: List<Pair<String, () -> Unit>>, active: Set<String>) {
        val compact = actions.size > 4
        val chipPadding = when {
            actions.size > 5 -> px(6)
            actions.size > 4 -> px(8)
            else -> px(12)
        }
        val chipMargin = if (compact) px(3) else px(4)
        actions.forEach { (name, action) ->
            bar.addView(TextView(context).apply {
                text = name
                setTextColor(color(R.color.on_ink))
                textSize = if (compact) 11.5f else 13f
                maxLines = 1
                isSingleLine = true
                gravity = Gravity.CENTER
                minHeight = px(32)
                setPadding(chipPadding, px(5), chipPadding, px(5))
                background = GradientDrawable().apply {
                    setColor(
                        when {
                            name == "Stop" -> color(R.color.record)
                            name in active -> color(R.color.primary)
                            else -> color(R.color.chip)
                        },
                    )
                    cornerRadius = px(16).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = chipMargin }
                setOnClickListener { action() }
            })
        }
    }

    fun setStatus(status: String) {
        statusView?.text = status
    }

    /** While true, touches (including injected taps) go straight through the bar and touch layer to the app below. */
    fun setPassThrough(enabled: Boolean) {
        setTouchable(root, rootParams, !enabled)
        setTouchable(capture, captureParams, !enabled)
    }

    private fun setTouchable(view: View?, params: WindowManager.LayoutParams?, touchable: Boolean) {
        if (view == null || params == null) return
        val flags = if (touchable) {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (flags == params.flags) return
        params.flags = flags
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    val isCapturing: Boolean get() = capture != null

    /**
     * Covers the screen with a see-through layer that catches every touch and reports it once the finger lifts:
     * the path it took (in screen pixels) and how long it lasted. The bar stays on top so its buttons keep working.
     * A touch with a second finger is dropped.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun showTouchCapture(onTouch: (List<PointF>, Long) -> Unit) {
        hideTouchCapture()
        val points = mutableListOf<PointF>()
        var downAt = 0L
        val minStep = px(4).toFloat()
        val layer = View(context)
        layer.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    points.clear()
                    points += PointF(event.rawX, event.rawY)
                    downAt = event.eventTime
                }
                MotionEvent.ACTION_MOVE -> if (points.isNotEmpty()) {
                    val last = points.last()
                    if (hypot(event.rawX - last.x, event.rawY - last.y) >= minStep) {
                        points += PointF(event.rawX, event.rawY)
                    }
                }
                MotionEvent.ACTION_UP -> if (points.isNotEmpty()) {
                    points += PointF(event.rawX, event.rawY)
                    val path = points.toList()
                    points.clear()
                    onTouch(path, event.eventTime - downAt)
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> points.clear()
            }
            true
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }.fillCutout()
        windowManager.addView(layer, params)
        capture = layer
        captureParams = params
        bringBarToFront()
    }

    /** Stops the touch layer at [bottom] (in screen pixels) so the keyboard below it is typed on directly. */
    fun setCaptureBottom(bottom: Int?) {
        val view = capture ?: return
        val params = captureParams ?: return
        val height = bottom?.coerceAtLeast(1) ?: WindowManager.LayoutParams.MATCH_PARENT
        if (params.height == height) return
        params.height = height
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    fun hideTouchCapture() {
        capture?.let { runCatching { windowManager.removeView(it) } }
        capture = null
        captureParams = null
    }

    private fun bringBarToFront() {
        val view = root ?: return
        val params = rootParams ?: return
        runCatching {
            windowManager.removeViewImmediate(view)
            windowManager.addView(view, params)
        }
    }

    /** Covers the screen until the next touch, then reports where it happened (in screen pixels). */
    @SuppressLint("ClickableViewAccessibility")
    fun showTapCatcher(hint: String, onTap: (Float, Float) -> Unit) {
        hideTapCatcher()
        val layer = FrameLayout(context).apply {
            setBackgroundColor(color(R.color.catcher))
        }
        layer.addView(TextView(context).apply {
            text = hint
            setTextColor(color(R.color.on_ink))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(16), px(10), px(16), px(10))
            background = GradientDrawable().apply {
                setColor(color(R.color.ink))
                cornerRadius = px(20).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = px(160) }
        })
        layer.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val x = event.rawX
                val y = event.rawY
                hideTapCatcher()
                onTap(x, y)
            }
            true
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).fillCutout()
        windowManager.addView(layer, params)
        catcher = layer
    }

    /** Briefly flashes a non-touchable ring at (x, y) to confirm the exact tapped spot on screen. */
    fun showTapIndicator(x: Float, y: Float, colorRes: Int) {
        hideTapIndicator()
        val size = px(36)
        val ring = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(60, Color.red(color(colorRes)), Color.green(color(colorRes)), Color.blue(color(colorRes))))
                setStroke(px(3), color(colorRes))
            }
        }
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = (x - size / 2f).toInt()
            this.y = (y - size / 2f).toInt()
        }.fillCutout()
        runCatching { windowManager.addView(ring, params) }.onSuccess {
            tapIndicator = ring
            mainHandler.postDelayed({
                if (tapIndicator === ring) hideTapIndicator()
            }, 320)
        }
    }

    private fun hideTapIndicator() {
        tapIndicator?.let { runCatching { windowManager.removeView(it) } }
        tapIndicator = null
    }

    fun hideTapCatcher() {
        catcher?.let { runCatching { windowManager.removeView(it) } }
        catcher = null
    }

    fun hide() {
        hideTapCatcher()
        hideTapIndicator()
        hideTouchCapture()
        root?.let { runCatching { windowManager.removeView(it) } }
        root = null
        rootParams = null
        statusView = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun enableDragging(view: View, params: WindowManager.LayoutParams, alignEnd: Boolean) {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    touchX = event.rawX; touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    params.x = if (alignEnd) startX - dx else startX + dx
                    params.y = startY + (event.rawY - touchY).toInt()
                    runCatching { windowManager.updateViewLayout(v, params) }
                    true
                }
                else -> false
            }
        }
    }
}
