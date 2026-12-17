package com.mido.nanocontrol

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button

/**
 * المؤشر الأزرق وزر الإيقاف، مرئيين طول الجلسة.
 * المؤشر يتحرك لمكان الضغط قبل ما يتنفّذ، باش المستخدم يشوف واش راح يصرا
 * ويقدر يوقف قبلها.
 */
class CursorOverlay(private val ctx: Context, private val onStop: () -> Unit) {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var cursor: View? = null
    private var stopBtn: View? = null
    private val cursorParams = params(touchable = false).apply { width = 160; height = 150 }
    private var x = 100f
    private var y = 300f

    private fun params(touchable: Boolean) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    fun show() = main.post {
        if (cursor != null) return@post
        cursor = CursorView(ctx)
        cursorParams.x = x.toInt(); cursorParams.y = y.toInt()
        runCatching { wm.addView(cursor, cursorParams) }
        stopBtn = Button(ctx).apply {
            text = "إيقاف التحكم"
            textSize = 16f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(200, 30, 40))
            setPadding(48, 20, 48, 20)
            setOnClickListener { onStop() }
        }
        val p = params(touchable = true).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 40
        }
        runCatching { wm.addView(stopBtn, p) }
    }

    fun hide() = main.post {
        cursor?.let { runCatching { wm.removeView(it) } }
        stopBtn?.let { runCatching { wm.removeView(it) } }
        cursor = null; stopBtn = null
    }

    /** يحرّك المؤشر بنعومة للهدف، ومن بعد ينادي done. */
    fun moveTo(tx: Float, ty: Float, done: () -> Unit) = main.post {
        val sx = x; val sy = y
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 340
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                x = sx + (tx - sx) * t
                y = sy + (ty - sy) * t
                cursorParams.x = x.toInt(); cursorParams.y = y.toInt()
                cursor?.let { runCatching { wm.updateViewLayout(it, cursorParams) } }
            }
            start()
        }
        main.postDelayed({ done() }, 370)
    }

    private class CursorView(ctx: Context) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 120, 255) }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 7f
        }
        override fun onDraw(c: Canvas) {
            val p = Path().apply {
                moveTo(6f, 6f); lineTo(6f, 96f); lineTo(32f, 72f)
                lineTo(48f, 112f); lineTo(68f, 104f); lineTo(52f, 66f)
                lineTo(92f, 66f); close()
            }
            c.drawPath(p, fill); c.drawPath(p, edge)
            // وردة نانو الصغيرة بجنب المؤشر، باش تعرف بلي يدي أنا
            c.drawText("🌹", 92f, 128f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 46f })
        }
    }
}
