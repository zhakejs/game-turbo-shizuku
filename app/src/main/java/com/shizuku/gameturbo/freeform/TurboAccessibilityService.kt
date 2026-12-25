package com.shizuku.gameturbo.freeform

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

class TurboAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var isServiceRunning: Boolean = false
            private set

        @Volatile
        var lastForegroundPackage: String = ""
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isServiceRunning = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString().orEmpty()
            if (pkg.isNotBlank() && pkg != packageName && pkg != "com.android.systemui") {
                lastForegroundPackage = pkg
            }
        }
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        isServiceRunning = false
        super.onDestroy()
    }
}
