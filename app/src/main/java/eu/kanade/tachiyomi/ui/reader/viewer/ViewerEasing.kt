package eu.kanade.tachiyomi.ui.reader.viewer

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.pow

/**
 * Zooms and scrolls the [viewer] over the next frames rather than at once, each frame taking about a third of what is
 * left, so a step eases out like a pinch or a fling instead of jumping. Steps asked for meanwhile add to what is left,
 * and zoom around the focus given last.
 */
class ViewerEasing(val viewer: Viewer) {

    private var pendingZoom = 1f
    private var zoomFocus = Offset.Zero

    /** In pixels. */
    private var pendingScroll = 0f

    private var job: Job? = null

    /** Eases in a zoom by [factor] around [focus], in pixels of the viewer's content, on [scope]'s frames. */
    fun zoomBy(factor: Float, focus: Offset, scope: CoroutineScope) {
        pendingZoom *= factor
        zoomFocus = focus
        ease(scope)
    }

    /** Eases in scrolling by [distance] pixels on [scope]'s frames. */
    fun scrollBy(distance: Float, scope: CoroutineScope) {
        pendingScroll += distance
        ease(scope)
    }

    private fun ease(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                var lastFrameNanos = 0L
                while (abs(pendingZoom - 1f) > 0.001f || abs(pendingScroll) > 0.5f) {
                    val frameNanos = withFrameNanos { it }
                    // P20-RG-03: share scaled by elapsed time (60Hz reference), not per frame
                    val dtMs = if (lastFrameNanos == 0L) 16.667f else ((frameNanos - lastFrameNanos) / 1_000_000f).coerceIn(1f, 100f)
                    lastFrameNanos = frameNanos
                    val share = 1f - (1f - EASE_SHARE).pow(dtMs / 16.667f)
                    val zoomStep = pendingZoom.pow(share)
                    pendingZoom /= zoomStep
                    if (zoomStep != 1f) viewer.zoomBy(zoomStep, zoomFocus)

                    val scrollStep = pendingScroll * share
                    pendingScroll -= scrollStep
                    if (scrollStep != 0f) viewer.scrollBy(scrollStep)
                }
                // What is left is too little to see, but applying it keeps steps up and down cancelling out
                if (pendingZoom != 1f) viewer.zoomBy(pendingZoom, zoomFocus)
                if (pendingScroll != 0f) viewer.scrollBy(pendingScroll)
            } finally {
                pendingZoom = 1f
                pendingScroll = 0f
            }
        }
    }
}

private const val EASE_SHARE = 0.35f
