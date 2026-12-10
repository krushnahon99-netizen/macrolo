package com.stepreplay.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
    private var catcherParams: WindowManager.LayoutParams? = null
    private var tapIndicator: View? = null

    private fun px(dp: Int) = (dp * density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    fun show(dotColor: Int, status: String, alignEnd: Boolean, actions: List<Pair<String, () -> Unit>>) {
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
        addActions(bar, actions)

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

    /** Swaps the bar's buttons in place, keeping wherever the user dragged it. */
    fun setActions(actions: List<Pair<String, () -> Unit>>) {
        val bar = root as? LinearLayout ?: return
        while (bar.childCount > 2) bar.removeViewAt(bar.childCount - 1)
        addActions(bar, actions)
    }

    private fun addActions(bar: LinearLayout, actions: List<Pair<String, () -> Unit>>) {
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
                    val chipColor = when (name) {
                        "Stop" -> color(R.color.record)
                        "Tap ON" -> color(R.color.primary)
                        else -> color(R.color.chip)
                    }
                    setColor(chipColor)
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

    /** While true, touches (including injected taps) go straight through the bar to the app below. */
    fun setPassThrough(enabled: Boolean) {
        val view = root ?: return
        val params = rootParams ?: return
        val flags = if (enabled) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (flags == params.flags) return
        params.flags = flags
        runCatching { windowManager.updateViewLayout(view, params) }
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
        )
        windowManager.addView(layer, params)
        catcher = layer
        catcherParams = params
    }

    /**
     * Transparent full-screen touch catcher kept behind the floating bar so every tap, long-press,
     * or swipe is captured with exact screen coordinates while the floating bar stays clickable.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun showContinuousTapCatcher(
        onTap: (x: Float, y: Float, holdMs: Long) -> Unit,
        onSwipe: (x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) -> Unit,
    ) {
        hideTapCatcher()
        var downX = 0f
        var downY = 0f
        var downTime = 0L
        val layer = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        layer.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    downTime = event.downTime
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val upX = event.rawX
                    val upY = event.rawY
                    val duration = (event.eventTime - downTime).coerceAtLeast(1L)
                    val dist = hypot((upX - downX).toDouble(), (upY - downY).toDouble()).toFloat()
                    if (dist > touchSlop * 2f) {
                        onSwipe(downX, downY, upX, upY, duration)
                    } else {
                        onTap(upX, upY, duration)
                    }
                    true
                }
                else -> true
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )
        windowManager.addView(layer, params)
        catcher = layer
        catcherParams = params
        // Re-attach the floating bar above the catcher so its buttons remain tappable.
        val barView = root
        val barParams = rootParams
        if (barView != null && barParams != null) {
            runCatching {
                windowManager.removeView(barView)
                windowManager.addView(barView, barParams)
            }
        }
    }

    /** Temporarily lets injected taps/swipes pass through the continuous catcher to the app below. */
    fun setCatcherPassThrough(enabled: Boolean) {
        val view = catcher ?: return
        val params = catcherParams ?: return
        val flags = if (enabled) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (flags == params.flags) return
        params.flags = flags
        runCatching { windowManager.updateViewLayout(view, params) }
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
        }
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
        catcherParams = null
    }

    fun hide() {
        hideTapCatcher()
        hideTapIndicator()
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
