package com.wanderwildwood.komadori

import java.util.concurrent.ArrayBlockingQueue

/**
 * Review playback's frames, decoded on a worker a few steps ahead of the film's clock.
 *
 * QuickPlayer does the same for the viewfinder's Play chip. Review used to decode each
 * frame on the UI thread at its tick, and then one frame ahead; on a slow phone a frame
 * that took longer to decode than its hold still made the picture fall behind the
 * film, and the UI thread waited on the decode. Here the worker walks the same order
 * the clock will take ([Play.next]) and keeps a small ring of decoded frames, so the
 * clock only ever takes a picture that is ready.
 *
 * Kept apart from Bitmap, so the ring's rules can be tested off the phone: [free] is
 * how an item that will never be shown is let go of (a bitmap is recycled).
 *
 * ⚠ Every item made after [stop] is freed by the worker itself rather than put
 * where the clock could take it, so no picture lands after playback stopped.
 */
class PlayAhead<T : Any>(private val depth: Int = 3, private val free: (T) -> Unit) {

    /** What [take] found for the frame the clock wants. */
    sealed class Take<out T> {
        /** Still being decoded: the picture on screen stays. */
        object NotYet : Take<Nothing>()

        /** The ring is walking another order (the mode, the marks or the line changed): start it again here. */
        object Elsewhere : Take<Nothing>()

        /** The frame, or null when it could not be decoded. */
        class Ready<T>(val item: T?) : Take<T>()
    }

    private class Slot<T>(val index: Int, val item: T?)

    @Volatile private var gen = 0
    private var worker: Thread? = null
    private var queue: ArrayBlockingQueue<Slot<T>>? = null

    /**
     * While a line is recorded the clock passes over a frame whose time has gone, so
     * the worker does not decode anything before this one: decoding frames that will
     * only be thrown away would keep it behind for good.
     */
    @Volatile var floor = Int.MIN_VALUE

    val running: Boolean get() = worker != null

    /**
     * Start decoding at [first], then each frame [after] gives, until it gives null or
     * [stop]. [skipBehind] lets [floor] move the worker on, which is right only for an
     * order that only goes forward.
     */
    fun start(
        first: Play.Cursor,
        skipBehind: Boolean,
        after: (Play.Cursor) -> Play.Cursor?,
        decode: (Int) -> T?,
    ) {
        stop()
        val q = ArrayBlockingQueue<Slot<T>>(depth)
        queue = q
        floor = first.index
        val mine = ++gen
        worker = Thread {
            try {
                var at: Play.Cursor? = first
                while (at != null && mine == gen) {
                    var c: Play.Cursor = at
                    val f = floor
                    if (skipBehind && c.index < f) c = c.copy(index = f)
                    val item = try { decode(c.index) } catch (_: Throwable) { null }
                    if (mine != gen) { item?.let(free); break }
                    // Blocks while the ring is full; stop() interrupts it, and the frame
                    // that was waiting to go in is let go of rather than left to the GC.
                    try { q.put(Slot(c.index, item)) } catch (e: InterruptedException) { item?.let(free); throw e }
                    at = after(c)
                }
            } catch (_: InterruptedException) {
            } finally {
                // stop() may have emptied the ring just before the last put: whatever
                // is left in a ring nobody reads any more is let go of here.
                if (mine != gen) drain(q)
            }
        }.also { it.isDaemon = true; it.start() }
    }

    /**
     * The decoded frame [index] when it is at the head of the ring. With [dropEarlier]
     * (a line being recorded) frames before it that the clock passed over are let go.
     */
    fun take(index: Int, dropEarlier: Boolean): Take<T> {
        val q = queue ?: return Take.Elsewhere
        while (true) {
            val head = q.peek() ?: return if (worker?.isAlive == false) Take.Elsewhere else Take.NotYet
            if (head.index == index) { q.poll(); return Take.Ready(head.item) }
            if (dropEarlier && head.index < index) { q.poll(); head.item?.let(free); continue }
            return Take.Elsewhere
        }
    }

    /** Stop the worker and let go of every frame not yet shown. Safe when nothing runs. */
    fun stop() {
        gen++
        worker?.interrupt()
        worker = null
        queue?.let { drain(it) }
        queue = null
    }

    private fun drain(q: ArrayBlockingQueue<Slot<T>>) {
        while (true) { val s = q.poll() ?: break; s.item?.let(free) }
    }
}
