package com.mido.nanocontrol

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator

/**
 * نقطة زرقاء صغيرة برك، هي الحاجة الوحيدة اللي تبان فوق الشاشات.
 * تتحرك لمكان الضغط قبل ما يتنفّذ باش المستخدم يشوف واش راح يصرا،
 * بلا ما تغطّي المحتوى. زر الإيقاف الأحمر الكبير راهو داخل التطبيق،
 * والإشعار الدائم فيه زر إيقاف ثاني للطوارئ.
 */
class CursorOverlay(private val ctx: Context) {

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var cursor: View? = null
    private val cursorParams = WindowManager.LayoutParams(
        DOT, DOT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }
    private var x = 100f
    private var y = 300f

    private fun place() {
        // مركز النقطة هو مكان الضغط بالضبط
        cursorParams.x = (x - DOT / 2).toInt()
        cursorParams.y = (y - DOT / 2).toInt()
    }

    fun show() = main.post {
        if (cursor != null) return@post
        cursor = DotView(ctx)
        place()
        runCatching { wm.addView(cursor, cursorParams) }
    }

    fun hide() = main.post {
        cursor?.let { runCatching { wm.removeView(it) } }
        cursor = null
    }

    /** يحرّك النقطة بنعومة للهدف، ومن بعد ينادي done. */
    fun moveTo(tx: Float, ty: Float, done: () -> Unit) = main.post {
        val sx = x; val sy = y
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                x = sx + (tx - sx) * t
                y = sy + (ty - sy) * t
                place()
                cursor?.let { runCatching { wm.updateViewLayout(it, cursorParams) } }
            }
            start()
        }
        main.postDelayed({ done() }, 330)
    }

    private class DotView(ctx: Context) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 120, 255) }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 4f
        }
        override fun onDraw(c: Canvas) {
            val r = DOT / 2f
            c.drawCircle(r, r, r - 3f, fill)
            c.drawCircle(r, r, r - 3f, edge)
        }
    }

    companion object { const val DOT = 36 }
}
