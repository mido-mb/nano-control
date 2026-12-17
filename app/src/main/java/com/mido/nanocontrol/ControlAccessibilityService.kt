package com.mido.nanocontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * اليد اللي تضغط وتسحب، أثناء جلسة مقبولة برك.
 *
 * ما تقراش محتوى الشاشة وما تجمع حتى حدث: onAccessibilityEvent فارغة
 * عن قصد. الاستثناء الوحيد هو عقدة الإدخال المركّزة وقت أمر كتابة،
 * وترفض الكتابة في خانات كلمة السر.
 */
class ControlAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { /* بلا جمع */ }
    override fun onInterrupt() {}

    fun tap(x: Float, y: Float, done: (Boolean) -> Unit) =
        gesture(Path().apply { moveTo(x, y) }, 90L, done)

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, done: (Boolean) -> Unit) =
        gesture(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, 420L, done)

    private fun gesture(path: Path, ms: Long, done: (Boolean) -> Unit) {
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, ms))
            .build()
        val sent = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) = done(true)
            override fun onCancelled(d: GestureDescription?) = done(false)
        }, null)
        if (!sent) done(false)
    }

    /** يكتب في الخانة المركّزة. يرجّع وصف النتيجة، ويرفض كلمات السر. */
    fun typeText(text: String): String {
        val node: AccessibilityNodeInfo? = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (node == null) return "no-focused-field"
        if (node.isPassword) return "refused-password-field"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "ok" else "set-text-failed"
    }

    fun global(type: String): Boolean = when (type) {
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        else -> false
    }

    companion object {
        @Volatile var instance: ControlAccessibilityService? = null
    }
}
