package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import kotlin.math.abs

/**
 * SY-specific file
 * Tracks one finger for zoom pan in the webtoon reader.
 *
 * Each move reports only the distance since the previous move, so the pan
 * follows the finger 1:1 however many move events a drag is split into.
 * The touch slop is paid once, when the drag first crosses it. A second
 * finger freezes the pan (pinch zoom owns the gesture), and lifting either
 * finger re-anchors on the remaining one instead of losing the pointer.
 */
internal class WebtoonZoomPanTracker(private val touchSlop: Int) {

    var pointerId: Int = -1
        private set

    var isDragging: Boolean = false
        private set

    private var lastX = 0
    private var lastY = 0
    private var pendingX = 0
    private var pendingY = 0
    private var multiTouch = false

    fun onDown(pointerId: Int, x: Int, y: Int) {
        this.pointerId = pointerId
        lastX = x
        lastY = y
        pendingX = 0
        pendingY = 0
        isDragging = false
        multiTouch = false
    }

    fun onPointerDown(pointerId: Int, x: Int, y: Int) {
        // Keep tracking the first finger; its moves only re-anchor while
        // pinching, so the pinch itself never pans.
        if (this.pointerId == -1) {
            this.pointerId = pointerId
            lastX = x
            lastY = y
        }
        multiTouch = true
        isDragging = false
        pendingX = 0
        pendingY = 0
    }

    fun onPointerUp(
        upPointerId: Int,
        remainingPointerId: Int?,
        remainingX: Int,
        remainingY: Int,
        remainingCount: Int,
    ) {
        multiTouch = remainingCount > 1
        isDragging = false
        pendingX = 0
        pendingY = 0
        if (upPointerId == pointerId && remainingPointerId != null) {
            pointerId = remainingPointerId
            lastX = remainingX
            lastY = remainingY
        }
    }

    /**
     * Returns the pan delta for this move. The anchor always follows the
     * finger, even while panning is disabled or vertical pan is not allowed,
     * so enabling either mid-touch cannot jump.
     */
    fun onMove(pointerId: Int, x: Int, y: Int, panEnabled: Boolean, allowY: Boolean): Pair<Int, Int> {
        if (pointerId != this.pointerId) return 0 to 0
        val rawDx = x - lastX
        val rawDy = y - lastY
        lastX = x
        lastY = y

        if (multiTouch || (!panEnabled && !isDragging)) {
            pendingX = 0
            pendingY = 0
            return 0 to 0
        }
        if (isDragging) {
            return rawDx to if (allowY) rawDy else 0
        }

        pendingX += rawDx
        if (allowY) pendingY += rawDy
        if (abs(pendingX) <= touchSlop && abs(pendingY) <= touchSlop) {
            return 0 to 0
        }
        isDragging = true
        val dx = paySlop(pendingX)
        val dy = if (allowY) paySlop(pendingY) else 0
        pendingX = 0
        pendingY = 0
        return dx to dy
    }

    /** Re-anchor without panning, e.g. while double-tap quick scale owns the move. */
    fun resync(pointerId: Int, x: Int, y: Int) {
        if (pointerId != this.pointerId) return
        lastX = x
        lastY = y
        pendingX = 0
        pendingY = 0
        isDragging = false
    }

    /** Adopt a pointer when the tracked one vanished without a pointer-up. */
    fun adopt(pointerId: Int, x: Int, y: Int) {
        this.pointerId = pointerId
        lastX = x
        lastY = y
        pendingX = 0
        pendingY = 0
        isDragging = false
    }

    fun reset() {
        pointerId = -1
        isDragging = false
        multiTouch = false
        pendingX = 0
        pendingY = 0
    }

    private fun paySlop(value: Int): Int {
        return when {
            value > touchSlop -> value - touchSlop
            value < -touchSlop -> value + touchSlop
            else -> value
        }
    }
}
