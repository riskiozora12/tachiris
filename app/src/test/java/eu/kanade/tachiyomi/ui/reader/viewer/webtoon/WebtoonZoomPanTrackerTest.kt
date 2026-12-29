package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * P13-101: zoom pan must follow the finger 1:1 (minus the one-time touch
 * slop), however many MOVE events the drag is split into.
 */
class WebtoonZoomPanTrackerTest {

    private fun drag(tracker: WebtoonZoomPanTracker, steps: Int, stepPx: Int): Pair<Int, Int> {
        var totalX = 0
        var totalY = 0
        for (i in 1..steps) {
            val (dx, dy) = tracker.onMove(0, i * stepPx, 0, panEnabled = true, allowY = false)
            totalX += dx
            totalY += dy
        }
        return totalX to totalY
    }

    @Test
    fun `60px drag in 10 moves pans 42px with 18px slop, not cumulative`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 18)
        tracker.onDown(0, 0, 0)
        assertEquals(42 to 0, drag(tracker, steps = 10, stepPx = 6))
    }

    @Test
    fun `same drag at double event rate pans the same distance`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 18)
        tracker.onDown(0, 0, 0)
        assertEquals(42 to 0, drag(tracker, steps = 20, stepPx = 3))
    }

    @Test
    fun `movement within slop does not pan and does not latch dragging`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 18)
        tracker.onDown(0, 100, 100)
        assertEquals(0 to 0, tracker.onMove(0, 110, 100, panEnabled = true, allowY = true))
        assertEquals(0 to 0, tracker.onMove(0, 118, 100, panEnabled = true, allowY = true))
        assertFalse(tracker.isDragging)
        // Crossing the slop pays it once: 25px from down pans 7px.
        assertEquals(7 to 0, tracker.onMove(0, 125, 100, panEnabled = true, allowY = true))
        assertTrue(tracker.isDragging)
    }

    @Test
    fun `negative drag pans negative minus slop once`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 18)
        tracker.onDown(0, 200, 0)
        var total = 0
        for (i in 1..10) {
            total += tracker.onMove(0, 200 - i * 6, 0, panEnabled = true, allowY = false).first
        }
        assertEquals(-42, total)
    }

    @Test
    fun `vertical pan only when allowed, no jump when it becomes allowed`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 10)
        tracker.onDown(0, 0, 0)
        // Y moves 50px while disallowed (mid-chapter): nothing, anchor follows.
        assertEquals(0 to 0, tracker.onMove(0, 0, 50, panEnabled = true, allowY = false))
        // Now at the edge: only movement from here counts, minus slop once.
        assertEquals(0 to 0, tracker.onMove(0, 0, 58, panEnabled = true, allowY = true))
        assertEquals(0 to 12, tracker.onMove(0, 0, 72, panEnabled = true, allowY = true))
        assertEquals(0 to 8, tracker.onMove(0, 0, 80, panEnabled = true, allowY = true))
    }

    @Test
    fun `pan disabled at scale 1 does not accumulate a jump for later`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 10)
        tracker.onDown(0, 0, 0)
        assertEquals(0 to 0, tracker.onMove(0, 80, 0, panEnabled = false, allowY = false))
        assertFalse(tracker.isDragging)
        // Zoomed in mid-touch: pan starts from the current finger position.
        assertEquals(0 to 0, tracker.onMove(0, 88, 0, panEnabled = true, allowY = false))
        assertEquals(18 to 0, tracker.onMove(0, 108, 0, panEnabled = true, allowY = false))
    }

    @Test
    fun `second finger freezes pan and lifting it resumes without jump or dead pointer`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 10)
        tracker.onDown(0, 0, 0)
        assertEquals(20 to 0, tracker.onMove(0, 30, 0, panEnabled = true, allowY = false))
        tracker.onPointerDown(1, 200, 0)
        // Pinch movement of the tracked finger must not pan.
        assertEquals(0 to 0, tracker.onMove(0, 60, 0, panEnabled = true, allowY = false))
        // Scroll finger lifts; remaining finger is adopted at its own position.
        tracker.onPointerUp(upPointerId = 0, remainingPointerId = 1, remainingX = 210, remainingY = 0, remainingCount = 1)
        assertEquals(1, tracker.pointerId)
        assertEquals(0 to 0, tracker.onMove(1, 218, 0, panEnabled = true, allowY = false))
        assertEquals(20 to 0, tracker.onMove(1, 240, 0, panEnabled = true, allowY = false))
    }

    @Test
    fun `lifting the other finger keeps tracking the scroll finger`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 10)
        tracker.onDown(0, 0, 0)
        tracker.onPointerDown(1, 200, 0)
        assertEquals(0 to 0, tracker.onMove(0, 40, 0, panEnabled = true, allowY = false))
        tracker.onPointerUp(upPointerId = 1, remainingPointerId = 0, remainingX = 40, remainingY = 0, remainingCount = 1)
        assertEquals(0, tracker.pointerId)
        assertEquals(10 to 0, tracker.onMove(0, 60, 0, panEnabled = true, allowY = false))
    }

    @Test
    fun `moves from an untracked pointer are ignored`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 10)
        tracker.onDown(0, 0, 0)
        assertEquals(0 to 0, tracker.onMove(7, 500, 500, panEnabled = true, allowY = true))
        assertEquals(10 to 0, tracker.onMove(0, 20, 0, panEnabled = true, allowY = false))
    }

    @Test
    fun `reset on up or cancel clears dragging for the next touch`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 10)
        tracker.onDown(0, 0, 0)
        tracker.onMove(0, 50, 0, panEnabled = true, allowY = false)
        assertTrue(tracker.isDragging)
        tracker.reset()
        assertFalse(tracker.isDragging)
        assertEquals(-1, tracker.pointerId)
        tracker.onDown(0, 500, 0)
        assertEquals(0 to 0, tracker.onMove(0, 505, 0, panEnabled = true, allowY = false))
    }

    @Test
    fun `resync during quick scale prevents a jump afterwards`() {
        val tracker = WebtoonZoomPanTracker(touchSlop = 10)
        tracker.onDown(0, 0, 0)
        tracker.resync(0, 300, 0)
        assertEquals(0 to 0, tracker.onMove(0, 308, 0, panEnabled = true, allowY = false))
        assertEquals(20 to 0, tracker.onMove(0, 330, 0, panEnabled = true, allowY = false))
    }
}
