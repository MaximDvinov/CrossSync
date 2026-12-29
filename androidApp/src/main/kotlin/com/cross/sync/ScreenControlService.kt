package com.cross.sync

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import com.cross.sync.syncing.network.ScreenInput
import com.cross.sync.syncing.network.ScreenInputKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class ScreenControlService : AccessibilityService() {
    private var gestureInProgress = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        connectedService = this
        available.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    private fun disconnect() {
        if (connectedService !== this) return
        connectedService = null
        available.value = false
    }

    private fun perform(input: ScreenInput, width: Int, height: Int) {
        if (gestureInProgress) return
        when (input.kind) {
            ScreenInputKind.Back -> performGlobalAction(GLOBAL_ACTION_BACK)
            ScreenInputKind.Home -> performGlobalAction(GLOBAL_ACTION_HOME)
            ScreenInputKind.Gesture -> {
                val maxX = (width - 1).toFloat()
                val maxY = (height - 1).toFloat()
                val path = Path().apply {
                    moveTo(input.x.toFloat() * maxX, input.y.toFloat() * maxY)
                    lineTo(input.endX.toFloat() * maxX, input.endY.toFloat() * maxY)
                }
                val stroke = GestureDescription.StrokeDescription(path, 0, input.durationMillis.toLong())
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                gestureInProgress = dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        gestureInProgress = false
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        gestureInProgress = false
                    }
                }, null)
            }
        }
    }

    companion object {
        private var connectedService: ScreenControlService? = null
        private val available = MutableStateFlow(false)
        internal val isAvailable = available.asStateFlow()

        // Called on the main thread only by the active screen projection.
        internal fun perform(input: ScreenInput, width: Int, height: Int) {
            connectedService?.perform(input, width, height)
        }
    }
}
