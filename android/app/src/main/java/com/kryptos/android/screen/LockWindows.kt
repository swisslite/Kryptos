package com.kryptos.android.screen

import android.view.accessibility.AccessibilityWindowInfo

class LockWindow(val id: Int, val type: Int, val focused: Boolean, val active: Boolean)

object LockWindows {

    fun app(windows: List<LockWindow>): LockWindow? {
        val focused = windows.firstOrNull {
            it.focused && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
        }
        return when {
            focused == null -> windows.firstOrNull { it.active && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            focused.type == AccessibilityWindowInfo.TYPE_APPLICATION -> focused
            else -> null
        }
    }

    fun pane(area: LockBounds, divider: LockBounds?, window: LockBounds): LockBounds? {
        val pane = when {
            divider == null -> area
            divider.width >= divider.height ->
                if (window.top + window.bottom < divider.top + divider.bottom) {
                    LockBounds(area.left, area.top, area.right, minOf(area.bottom, divider.top))
                } else {
                    LockBounds(area.left, maxOf(area.top, divider.bottom), area.right, area.bottom)
                }
            window.left + window.right < divider.left + divider.right ->
                LockBounds(area.left, area.top, minOf(area.right, divider.left), area.bottom)
            else -> LockBounds(maxOf(area.left, divider.right), area.top, area.right, area.bottom)
        }
        return pane.takeIf { it.width > 0 && it.height > 0 }
    }
}
