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
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/** Small draggable control bar drawn above other apps while recording or playing. */
class FloatingBar(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private var root: View? = null
    private var statusView: TextView? = null

    private fun px(dp: Int) = (dp * density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    fun show(dotColor: Int, status: String, alignEnd: Boolean, actions: List<Pair<String, () -> Unit>>) {
        hide()
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(6), px(6), px(6))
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
        actions.forEach { (name, action) ->
            bar.addView(TextView(context).apply {
                text = name
                setTextColor(color(R.color.on_ink))
                textSize = 13f
                gravity = Gravity.CENTER
                minHeight = px(36)
                setPadding(px(12), px(6), px(12), px(6))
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
        statusView = label
    }

    fun setStatus(status: String) {
        statusView?.text = status
    }

    fun hide() {
        root?.let { runCatching { windowManager.removeView(it) } }
        root = null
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
