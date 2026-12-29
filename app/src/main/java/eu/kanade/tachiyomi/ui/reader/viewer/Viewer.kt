package eu.kanade.tachiyomi.ui.reader.viewer

import android.view.ViewConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.requireView
import androidx.compose.ui.unit.IntSize
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import kotlin.math.pow

/**
 * Interface for implementing a viewer.
 */
interface Viewer {

    /**
     * Draws this viewer.
     */
    @Composable
    fun Content(modifier: Modifier)

    /**
     * Destroys this viewer. Called when leaving the reader or swapping viewers.
     */
    fun destroy() {}

    /**
     * Tells this viewer to set the given [chapters] as active.
     */
    fun setChapters(chapters: ViewerChapters)

    /**
     * Tells this viewer to move to the given [page].
     */
    fun moveToPage(page: ReaderPage)

    /**
     * Moves forward through the pages.
     */
    fun moveForward()

    /**
     * Moves backward through the pages.
     */
    fun moveBackward()

    /**
     * Zooms by [factor] around [focus], in pixels of the viewer's content, at once like a step of a pinch.
     */
    fun zoomBy(factor: Float, focus: Offset) {}

    /**
     * Whether this viewer scrolls through its pages, with [scrollBy], rather than turning them.
     */
    val isScrollable: Boolean get() = false

    /**
     * Scrolls by [distance] pixels, at once, if [isScrollable].
     */
    fun scrollBy(distance: Float) {}
}

/**
 * The reader's grayscale and inverted colours, for page images only: transition, loading and error pages keep
 * theirs. Null when both are off.
 */
val LocalPageColorFilter = compositionLocalOf<ColorFilter?> { null }

/**
 * Zooms with Ctrl and the mouse wheel, and otherwise scrolls with it, or turns pages in a viewer that doesn't scroll.
 */
fun Modifier.mouseWheelInput(viewer: Viewer, onUserInput: () -> Unit = {}): Modifier =
    this then MouseWheelInputElement(viewer, onUserInput)

private data class MouseWheelInputElement(val viewer: Viewer, val onUserInput: () -> Unit) :
    ModifierNodeElement<MouseWheelInputNode>() {
    override fun create() = MouseWheelInputNode(ViewerEasing(viewer), onUserInput)

    override fun update(node: MouseWheelInputNode) {
        if (node.easing.viewer != viewer) node.easing = ViewerEasing(viewer)
        node.onUserInput = onUserInput
    }
}

private class MouseWheelInputNode(var easing: ViewerEasing, var onUserInput: () -> Unit) :
    Modifier.Node(), PointerInputModifierNode {
    private var accumulatedDelta = 0f

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        // The initial pass comes before the content's own handling, so the wheel never scrolls it as well
        if (pass != PointerEventPass.Initial || pointerEvent.type != PointerEventType.Scroll) return
        val change = pointerEvent.changes.first()
        val delta = if (change.scrollDelta.y != 0f) change.scrollDelta.y else change.scrollDelta.x
        if (delta == 0f) return

        onUserInput()
        val viewer = easing.viewer
        when {
            // Zooms in by 1.25x for each notch the wheel turns up, and out by as much for each notch down
            pointerEvent.keyboardModifiers.isCtrlPressed -> {
                easing.zoomBy(1.25f.pow(-delta), change.position, coroutineScope)
            }
            // As far for a notch as the system scrolls views
            viewer.isScrollable -> {
                val scrollFactor = ViewConfiguration.get(requireView().context).scaledVerticalScrollFactor
                easing.scrollBy(delta * scrollFactor, coroutineScope)
            }
            else -> {
                // Trackpads emit many small deltas; only turn a page per full notch.
                accumulatedDelta += delta
                if (accumulatedDelta >= 1f) {
                    accumulatedDelta = 0f
                    viewer.moveForward()
                } else if (accumulatedDelta <= -1f) {
                    accumulatedDelta = 0f
                    viewer.moveBackward()
                }
            }
        }
        // Every wheel event, as once one is consumed Compose stops passing that pointer's events to an embedded view
        pointerEvent.changes.forEach { it.consume() }
    }

    override fun onCancelPointerInput() {}
}
