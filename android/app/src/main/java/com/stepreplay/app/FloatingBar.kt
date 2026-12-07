package com.stepreplay.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/** Small draggable control bar drawn above other apps while recording or playing. */
class FloatingBar(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private var root: View? = null
    private var rootParams: WindowManager.LayoutParams? = null
    private var statusView: TextView? = null
    private var catcher: View? = null

    private fun px(dp: Int) = (dp * density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    fun show(dotColor: Int, status: String, alignEnd: Boolean, actions: List<Pair<String, () -> Unit>>) {
        hide()
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(6), px(6), px(6))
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
            layoutParams = LinearLayout.LayoutParams(px(10), px(10)).apply { marginEnd = px(8) }
        })
        val label = TextView(context).apply {
            text = status
            setTextColor(color(R.color.on_ink))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, px(6), 0)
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
            x = px(12)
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
        val chipPadding = when {
            actions.size > 5 -> px(7)
            actions.size > 4 -> px(9)
            else -> px(12)
        }
        actions.forEach { (name, action) ->
            bar.addView(TextView(context).apply {
                text = name
                setTextColor(color(R.color.on_ink))
                textSize = 13f
                gravity = Gravity.CENTER
                minHeight = px(36)
                setPadding(chipPadding, px(6), chipPadding, px(6))
                background = GradientDrawable().apply {
                    setColor(if (name == "Stop") color(R.color.record) else color(R.color.chip))
                    cornerRadius = px(18).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = px(4) }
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
    }

    private fun hideTapCatcher() {
        catcher?.let { runCatching { windowManager.removeView(it) } }
        catcher = null
    }

    fun hide() {
        hideTapCatcher()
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
