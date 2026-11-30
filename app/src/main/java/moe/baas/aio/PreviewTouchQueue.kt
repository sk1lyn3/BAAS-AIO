package moe.baas.aio

import android.view.MotionEvent
import java.util.ArrayDeque
import java.util.concurrent.Executor

/** Bounded manual input on the preview worker; automation keeps its own input path. */
internal class PreviewTouchQueue(
    private val worker: Executor,
    private val allowed: () -> Boolean,
    private val onError: (Throwable) -> Unit,
) {
    private data class Packet(val service: ISocketBroker, val event: MotionEvent)
    private val lock = Any()
    private val pending = ArrayDeque<Packet>()
    private var draining = false
    private var lastSent: Packet? = null
    private var accepting = false

    /** Takes ownership even when rejected. Only adjacent MOVEs in the same gesture merge. */
    fun offer(service: ISocketBroker, event: MotionEvent): Boolean {
        var overflow = false
        val accepted = synchronized(lock) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) accepting = true
            if (!accepting) { event.recycle(); return@synchronized false }
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) accepting = false
            val previous = pending.peekLast()
            if (previous != null && previous.service === service &&
                previous.event.actionMasked == MotionEvent.ACTION_MOVE && event.actionMasked == MotionEvent.ACTION_MOVE &&
                previous.event.downTime == event.downTime && previous.event.pointerCount == event.pointerCount &&
                (0 until event.pointerCount).all { previous.event.getPointerId(it) == event.getPointerId(it) }) {
                pending.removeLast().event.recycle()
            }
            if (pending.size >= 64) {
                event.recycle()
                cancelLocked()
                overflow = true
                false
            } else {
                pending.addLast(Packet(service, event))
                scheduleLocked()
                true
            }
        }
        if (overflow) onError(IllegalStateException("Preview input queue is full; gesture cancelled"))
        return accepted
    }

    /** Cancellation is ordered before Surface teardown or task resume on the same worker. */
    fun cancel() = synchronized(lock) { cancelLocked() }

    private fun cancelLocked() {
        accepting = false
        while (pending.isNotEmpty()) pending.removeFirst().event.recycle()
        lastSent?.let {
            val cancel = MotionEvent.obtainNoHistory(it.event).apply { action = MotionEvent.ACTION_CANCEL }
            pending.addLast(Packet(it.service, cancel))
        }
        scheduleLocked()
    }

    private fun scheduleLocked() {
        if (!draining && pending.isNotEmpty()) {
            draining = true
            worker.execute { drain() }
        }
    }

    private fun drain() {
        while (true) {
            val packet = synchronized(lock) {
                val next = pending.pollFirst()
                if (next == null) { draining = false; return }
                lastSent?.event?.recycle()
                lastSent = when (next.event.actionMasked) {
                    // Keep UP until dispatch finishes: a closed input gate must still send CANCEL.
                    MotionEvent.ACTION_CANCEL -> null
                    else -> Packet(next.service, MotionEvent.obtainNoHistory(next.event))
                }
                next
            }
            try {
                if (packet.event.actionMasked != MotionEvent.ACTION_CANCEL && !allowed()) {
                    cancel()
                } else {
                    check(packet.service.touch(packet.event)) { "Touch injection failed" }
                }
            } catch (error: Exception) {
                if (packet.event.actionMasked != MotionEvent.ACTION_CANCEL) {
                    cancel()
                    onError(error)
                }
            } finally {
                if (packet.event.actionMasked == MotionEvent.ACTION_UP) synchronized(lock) {
                    lastSent?.event?.recycle()
                    lastSent = null
                }
                packet.event.recycle()
            }
        }
    }
}
