package com.kryptos.android.screen

import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.accessibility.AccessibilityNodeInfo

data class PanelShift(val dx: Int, val dy: Int)

class PanelTracker(
    private val main: Handler,
    private val onShift: (job: Int, shifts: Map<Int, PanelShift?>) -> Unit,
    private val onSettled: () -> Unit,
) {
    class Anchor(val window: Int, val node: AccessibilityNodeInfo, val text: String, val left: Int, val top: Int)

    private class Job(val id: Int, val windows: Map<Int, List<Anchor>>) {
        val preferred = HashMap<Int, Int>()
    }

    private val thread = HandlerThread("kryptos-track").apply { start() }
    private val looper = Handler(thread.looper)
    private val bounds = Rect()
    private var job: Job? = null
    private var last: Map<Int, PanelShift?>? = null
    private var running = false
    private var stillSince = 0L
    private var choreographer: Choreographer? = null

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val current = job
            if (current == null) {
                running = false
                return
            }
            val shifts = measure(current)
            if (shifts != last) {
                last = shifts
                stillSince = frameTimeNanos
                main.post { onShift(current.id, shifts) }
            } else {
                if (stillSince == 0L) stillSince = frameTimeNanos
                if (frameTimeNanos - stillSince >= SETTLE_NANOS) {
                    running = false
                    main.post { onSettled() }
                    return
                }
            }
            choreographer().postFrameCallback(this)
        }
    }

    fun submit(id: Int, anchors: List<Anchor>) {
        looper.post {
            val next = Job(id, anchors.groupBy { it.window })
            job = next
            val shifts = measure(next)
            last = shifts
            stillSince = 0L
            main.post { onShift(id, shifts) }
        }
    }

    fun wake() {
        looper.post {
            if (job == null || running) return@post
            running = true
            stillSince = 0L
            choreographer().postFrameCallback(frame)
        }
    }

    fun clear() {
        looper.post {
            job = null
            last = null
            if (running) {
                running = false
                choreographer().removeFrameCallback(frame)
            }
        }
    }

    fun quit() {
        clear()
        thread.quitSafely()
    }

    private fun choreographer(): Choreographer =
        choreographer ?: Choreographer.getInstance().also { choreographer = it }

    private fun measure(job: Job): Map<Int, PanelShift?> {
        val out = HashMap<Int, PanelShift?>(job.windows.size)
        for ((window, anchors) in job.windows) {
            val first = job.preferred[window] ?: 0
            var shift: PanelShift? = null
            for (step in anchors.indices) {
                val index = (first + step) % anchors.size
                shift = shiftOf(anchors[index]) ?: continue
                job.preferred[window] = index
                break
            }
            out[window] = shift
        }
        return out
    }

    private fun shiftOf(anchor: Anchor): PanelShift? {
        val node = anchor.node
        if (!runCatching { node.refresh() }.getOrDefault(false) || !node.isVisibleToUser) return null
        val text = node.text?.toString()?.takeIf { it.isNotBlank() } ?: node.contentDescription?.toString()
        if (text != anchor.text) return null
        node.getBoundsInScreen(bounds)
        return PanelShift(bounds.left - anchor.left, bounds.top - anchor.top)
    }

    private companion object {
        const val SETTLE_NANOS = 150_000_000L
    }
}
