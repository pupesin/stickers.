package com.example.stickers

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

class ScrollService : AccessibilityService() {
    companion object { @Volatile var instance: ScrollService? = null }

    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun swipe(x: Float, from: Float, to: Float) {
        val move = Path().apply { moveTo(x, from); lineTo(x, to) }
        val first = GestureDescription.StrokeDescription(move, 0, 800, true)
        dispatchGesture(GestureDescription.Builder().addStroke(first).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    // задержка пальца, чтобы не было инерции
                    val hold = Path().apply { moveTo(x, to); lineTo(x, to + 1) }
                    val second = first.continueStroke(hold, 0, 300, false)
                    dispatchGesture(GestureDescription.Builder().addStroke(second).build(), null, null)
                }
            }, null)
    }
}
