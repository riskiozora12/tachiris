package eu.kanade.tachiyomi.ui.reader.viewer

import android.content.Context
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.annotation.AttrRes
import androidx.annotation.CallSuper
import androidx.annotation.StyleRes
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.os.postDelayed
import androidx.core.view.isVisible
import coil3.asDrawable
import coil3.dispose
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.ViewSizeResolver
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.EASE_IN_OUT_QUAD
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.EASE_OUT_QUAD
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.SCALE_TYPE_CENTER_INSIDE
import com.github.chrisbanes.photoview.PhotoView
import eu.kanade.tachiyomi.data.coil.ImageDecoder
import eu.kanade.tachiyomi.data.coil.cropBorders
import eu.kanade.tachiyomi.data.coil.readerLowRam
import eu.kanade.tachiyomi.data.coil.webtoonStrips
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonStripImageView
import eu.kanade.tachiyomi.util.system.animatorDurationScale
import eu.kanade.tachiyomi.util.view.isVisibleOnScreen
import mihon.app.di.appGraph
import okio.BufferedSource

/**
 * A wrapper view for showing page image.
 *
 * Animated image will be drawn by [PhotoView] while [SubsamplingScaleImageView] will take non-animated image.
 *
 * @param isWebtoon if true, [WebtoonStripImageView] will be used instead of [SubsamplingScaleImageView]
 * and [AppCompatImageView] will be used instead of [PhotoView]
 */
open class ReaderPageImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    @AttrRes defStyleAttrs: Int = 0,
    @StyleRes defStyleRes: Int = 0,
    private val isWebtoon: Boolean = false,
) : FrameLayout(context, attrs, defStyleAttrs, defStyleRes) {

    private var pageView: View? = null

    /**
     * The reader's grayscale and inverted colours for the page image alone, so the transition and error views
     * keep theirs - see [LocalPageColorFilter].
     */
    var pageColorFilter: ColorFilter? = null
        set(value) {
            if (field == value) return
            field = value
            applyPageColorFilter()
        }

    private fun applyPageColorFilter() {
        val filter = pageColorFilter
        when (val view = pageView) {
            is ImageView -> view.colorFilter = filter
            is WebtoonStripImageView -> view.colorFilter = filter
            // Drawn with its own paints: a layer takes the filter instead, as wide as the screen it fills.
            is SubsamplingScaleImageView -> view.setLayerType(
                if (filter == null) LAYER_TYPE_NONE else LAYER_TYPE_HARDWARE,
                filter?.let { Paint().apply { colorFilter = it } },
            )
        }
    }

    private var stripRequest: Disposable? = null
    private var landscapeZoomToken = 0

    // SY -->
    // The animated request used to be fire-and-forget: no Disposable, no
    // size (Coil decoded at ORIGINAL), recycle() could neither cancel it
    // nor stop the Animatable, and a late result could land on a holder
    // already rebound to another page (G4-02). Track it like stripRequest,
    // with a generation counter so stale results are dropped even if the
    // decoder ignores cancellation.
    private var animatedRequest: Disposable? = null
    private var animatedGeneration = 0
    // SY <--

    private var config: Config? = null

    var onImageLoaded: (() -> Unit)? = null
    var onImageLoadError: ((Throwable?) -> Unit)? = null
    var onScaleChanged: ((newScale: Float) -> Unit)? = null
    var onViewClicked: (() -> Unit)? = null

    /**
     * For automatic background. Will be set as background color when [onImageLoaded] is called.
     */
    var pageBackground: Drawable? = null

    @CallSuper
    open fun onImageLoaded() {
        onImageLoaded?.invoke()
        background = pageBackground
    }

    @CallSuper
    open fun onImageLoadError(error: Throwable?) {
        onImageLoadError?.invoke(error)
    }

    @CallSuper
    open fun onScaleChanged(newScale: Float) {
        onScaleChanged?.invoke(newScale)
    }

    @CallSuper
    open fun onViewClicked() {
        onViewClicked?.invoke()
    }

    /** Zooms by [factor], keeping the image point at [x], [y] of this view in place. */
    fun zoomBy(factor: Float, x: Float, y: Float) {
        when (val view = pageView) {
            is SubsamplingScaleImageView -> {
                if (!view.isReady) return
                val newScale = (view.scale * factor).coerceIn(view.minScale, view.maxScale)
                // The image point under x, y has to stay there, so the new centre is that point less the offset
                // from the view's centre to x, y, in image pixels at the new scale
                val focus = view.viewToSourceCoord(x, y) ?: return
                view.setScaleAndCenter(
                    newScale,
                    PointF(
                        focus.x - (x - view.width / 2f) / newScale,
                        focus.y - (y - view.height / 2f) / newScale,
                    ),
                )
                onScaleChanged(newScale)
            }
            is PhotoView -> {
                val newScale = (view.scale * factor).coerceIn(view.minimumScale, view.maximumScale)
                view.setScale(newScale, x, y, false)
                onScaleChanged(view.scale)
            }
        }
    }

    open fun onPageSelected(forward: Boolean) {
        with(pageView as? SubsamplingScaleImageView) {
            if (this == null) return
            if (isReady) {
                landscapeZoom(forward)
            } else {
                setOnImageEventListener(
                    object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                        override fun onReady() {
                            setupZoom(config)
                            landscapeZoom(forward)
                            this@ReaderPageImageView.onImageLoaded()
                        }

                        override fun onImageLoadError(e: Exception) {
                            onImageLoadError(e)
                        }
                    },
                )
            }
        }
    }

    private fun SubsamplingScaleImageView.landscapeZoom(forward: Boolean) {
        // SY -->
        val config = config
        if (config != null &&
            config.landscapeZoom &&
            config.minimumScaleType == SCALE_TYPE_CENTER_INSIDE &&
            sWidth > sHeight &&
            scale == minScale
        ) {
            val token = ++landscapeZoomToken
            handler?.postDelayed(500) {
                // RG2-02: user may have pinched / page recycled / offscreen meanwhile
                if (token != landscapeZoomToken || !isAttachedToWindow || !isVisibleOnScreen() ||
                    scale != minScale || sWidth <= sHeight || this@ReaderPageImageView.config !== config
                ) {
                    return@postDelayed
                }
                val point = when (config.zoomStartPosition) {
                    ZoomStartPosition.LEFT -> if (forward) PointF(0F, 0F) else PointF(sWidth.toFloat(), 0F)
                    ZoomStartPosition.RIGHT -> if (forward) PointF(sWidth.toFloat(), 0F) else PointF(0F, 0F)
                    ZoomStartPosition.CENTER -> center
                }

                val targetScale = height.toFloat() / sHeight.toFloat()
                (animateScaleAndCenter(targetScale, point) ?: return@postDelayed)
                    .withDuration(500)
                    .withEasing(EASE_IN_OUT_QUAD)
                    .withInterruptible(true)
                    .start()
            }
        }
        // SY <--
    }

    fun setImage(drawable: Drawable, config: Config) {
        this.config = config
        if (drawable is Animatable) {
            prepareAnimatedImageView()
            setAnimatedImage(drawable, config)
        } else {
            prepareNonAnimatedImageView()
            setNonAnimatedImage(drawable, config)
        }
    }

    fun setImage(source: BufferedSource, isAnimated: Boolean, config: Config) {
        this.config = config
        if (isAnimated) {
            prepareAnimatedImageView()
            setAnimatedImage(source, config)
        } else if (isWebtoon) {
            prepareStripImageView()
            setStripImage(source, config)
        } else {
            prepareNonAnimatedImageView()
            setNonAnimatedImage(source, config)
        }
    }

    fun recycle() {
        landscapeZoomToken++
        stripRequest?.dispose()
        stripRequest = null
        // SY --> cancel the animated decode and stop playback (G4-02)
        animatedGeneration++
        animatedRequest?.dispose()
        animatedRequest = null
        // SY <--
        pageView?.let {
            when (it) {
                is SubsamplingScaleImageView -> it.recycle()
                is AppCompatImageView -> {
                    // SY --> stop the animation, not just Coil's request (G4-02)
                    (it.drawable as? Animatable)?.stop()
                    it.setImageDrawable(null)
                    // SY <--
                    it.dispose()
                }
                is WebtoonStripImageView -> it.recycle()
            }
            it.isVisible = false
        }
    }

    // SY -->

    /** Cleans up the outgoing page view before another kind replaces it. */
    private fun disposePageView() {
        animatedGeneration++
        animatedRequest?.dispose()
        animatedRequest = null
        stripRequest?.dispose()
        stripRequest = null
        when (val old = pageView) {
            is SubsamplingScaleImageView -> old.recycle()
            is AppCompatImageView -> {
                (old.drawable as? Animatable)?.stop()
                old.setImageDrawable(null)
                old.dispose()
            }
            is WebtoonStripImageView -> old.recycle()
            else -> {}
        }
        removeView(pageView)
        pageView = null
    }
    // SY <--

    /**
     * Check if the image can be panned to the left
     */
    fun canPanLeft(): Boolean = canPan { it.left }

    /**
     * Check if the image can be panned to the right
     */
    fun canPanRight(): Boolean = canPan { it.right }

    fun canPanDown(): Boolean = canPan { it.bottom }

    fun canPanUp(): Boolean = canPan { it.top }

    /**
     * Check whether the image can be panned.
     * @param fn a function that returns the direction to check for
     */
    private fun canPan(fn: (RectF) -> Float): Boolean {
        (pageView as? SubsamplingScaleImageView)?.let { view ->
            RectF().let {
                view.getPanRemaining(it)
                return fn(it) > 1
            }
        }
        // RG2-07: animated pages (PhotoView) pan too
        (pageView as? PhotoView)?.let { view ->
            val rect = view.displayRect ?: return false
            val remaining = RectF(
                (-rect.left).coerceAtLeast(0f),
                (-rect.top).coerceAtLeast(0f),
                (rect.right - view.width).coerceAtLeast(0f),
                (rect.bottom - view.height).coerceAtLeast(0f),
            )
            return fn(remaining) > 1
        }
        return false
    }

    /**
     * Pans the image to the left by a screen's width worth.
     */
    fun panLeft() {
        if (!panPhotoView(left = true)) {
            pan { center, view -> center.also { it.x -= view.width / view.scale } }
        }
    }

    /**
     * Pans the image to the right by a screen's width worth.
     */
    fun panRight() {
        if (!panPhotoView(left = false)) {
            pan { center, view -> center.also { it.x += view.width / view.scale } }
        }
    }

    private fun panPhotoView(left: Boolean): Boolean {
        val view = pageView as? PhotoView ?: return false
        val rect = view.displayRect ?: return true
        val dx = if (left) {
            minOf(view.width.toFloat(), -rect.left).coerceAtLeast(0f)
        } else {
            -minOf(view.width.toFloat(), rect.right - view.width).coerceAtLeast(0f)
        }
        if (dx == 0f) return true
        val matrix = Matrix()
        view.getSuppMatrix(matrix)
        matrix.postTranslate(dx, 0f)
        view.setSuppMatrix(matrix)
        return true
    }

    fun panDown() {
        pan { center, view -> center.also { it.y += view.height / view.scale } }
    }

    fun panUp() {
        pan { center, view -> center.also { it.y -= view.height / view.scale } }
    }

    /**
     * Pans the image.
     * @param fn a function that computes the new center of the image
     */
    private fun pan(fn: (PointF, SubsamplingScaleImageView) -> PointF) {
        (pageView as? SubsamplingScaleImageView)?.let { view ->

            val target = fn(view.center ?: return@let, view)
            view.animateCenter(target)?.let { animation ->
                animation.withEasing(EASE_OUT_QUAD)
                    .withDuration(250)
                    .withInterruptible(true)
                    .start()
            }
        }
    }

    private fun prepareNonAnimatedImageView() {
        if (pageView is SubsamplingScaleImageView) {
            pageView?.isVisible = true
            return
        }
        // SY --> dispose the old view, don't just detach it (G4-02)
        disposePageView()

        pageView = SubsamplingScaleImageView(context).apply {
            setDoubleTapZoomStyle(SubsamplingScaleImageView.ZOOM_FOCUS_CENTER)
            setPanLimit(SubsamplingScaleImageView.PAN_LIMIT_INSIDE)
            setMinimumTileDpi(if (context.appGraph.uiPreferences.lightDecodeToScreen.get()) 360 else 180)
            setOnStateChangedListener(
                object : SubsamplingScaleImageView.OnStateChangedListener {
                    override fun onScaleChanged(newScale: Float, origin: Int) {
                        this@ReaderPageImageView.onScaleChanged(newScale)
                    }

                    override fun onCenterChanged(newCenter: PointF?, origin: Int) {
                        // Not used
                    }
                },
            )
            setOnClickListener { this@ReaderPageImageView.onViewClicked() }
        }
        addView(pageView, MATCH_PARENT, MATCH_PARENT)
        applyPageColorFilter()
    }

    private fun SubsamplingScaleImageView.setupZoom(config: Config?) {
        // 5x zoom
        maxScale = scale * MAX_ZOOM_SCALE
        setDoubleTapZoomScale(scale * 2)

        when (config?.zoomStartPosition) {
            ZoomStartPosition.LEFT -> setScaleAndCenter(scale, PointF(0F, 0F))
            ZoomStartPosition.RIGHT -> setScaleAndCenter(scale, PointF(sWidth.toFloat(), 0F))
            ZoomStartPosition.CENTER -> setScaleAndCenter(scale, center)
            null -> {}
        }
    }

    private fun setNonAnimatedImage(
        data: Any,
        config: Config,
    ) = (pageView as? SubsamplingScaleImageView)?.apply {
        setDoubleTapZoomDuration(config.zoomDuration.getSystemScaledDuration())
        setMinimumScaleType(config.minimumScaleType)
        setMinimumDpi(1) // Just so that very small image will be fit for initial load
        setCropBorders(config.cropBorders)
        setOnImageEventListener(
            object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                override fun onReady() {
                    setupZoom(config)
                    if (isVisibleOnScreen()) landscapeZoom(true)
                    this@ReaderPageImageView.onImageLoaded()
                }

                override fun onImageLoadError(e: Exception) {
                    this@ReaderPageImageView.onImageLoadError(e)
                }
            },
        )

        when (data) {
            is BitmapDrawable -> {
                setImage(ImageSource.bitmap(data.bitmap))
                isVisible = true
            }
            is BufferedSource -> {
                setImage(ImageSource.inputStream(data.inputStream()))
                isVisible = true
            }
            else -> {
                throw IllegalArgumentException("Not implemented for class ${data::class.simpleName}")
            }
        }
    }

    private fun prepareStripImageView() {
        if (pageView is WebtoonStripImageView) {
            pageView?.isVisible = true
            return
        }
        // SY --> dispose the old view, don't just detach it (G4-02)
        disposePageView()

        pageView = WebtoonStripImageView(context)
        addView(pageView, MATCH_PARENT, WRAP_CONTENT)
        applyPageColorFilter()
    }

    private fun setStripImage(data: BufferedSource, config: Config) {
        val view = pageView as? WebtoonStripImageView ?: return
        view.onReload = { requestStrips(view, data, config, isReload = true) }
        requestStrips(view, data, config, isReload = false)
    }

    private fun requestStrips(view: WebtoonStripImageView, data: BufferedSource, config: Config, isReload: Boolean) {
        // A recycled view is reused for another page, where a request still running for the old one must not land
        stripRequest?.dispose()
        stripRequest = ImageRequest.Builder(context)
            // Peeking leaves the data whole for decoding again after the strips were freed off screen
            .data(data.peek())
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .target(
                onSuccess = { result ->
                    view.setImage(result as ImageDecoder.StripsImage)
                    // A reload after recycle() hid the view must show it
                    // again, otherwise the page stays black.
                    view.isVisible = true
                    if (!isReload) {
                        onImageLoaded()
                    }
                },
            )
            .listener(
                onError = { _, result ->
                    onImageLoadError(result.throwable)
                },
            )
            .size(ViewSizeResolver(this))
            .precision(Precision.INEXACT)
            .cropBorders(config.cropBorders)
            .webtoonStrips(true)
            // SY -->
            .readerLowRam(config.lowRam)
            // SY <--
            .crossfade(false)
            .build()
            .let(context.imageLoader::enqueue)
    }

    private fun prepareAnimatedImageView() {
        if (pageView is AppCompatImageView) {
            pageView?.isVisible = true
            return
        }
        // SY --> dispose the old view, don't just detach it (G4-02)
        disposePageView()

        pageView = if (isWebtoon) {
            AppCompatImageView(context)
        } else {
            PhotoView(context)
        }.apply {
            adjustViewBounds = true

            if (this is PhotoView) {
                setScaleLevels(1F, 2F, MAX_ZOOM_SCALE)
                // Force 2 scale levels on double tap
                setOnDoubleTapListener(
                    object : GestureDetector.SimpleOnGestureListener() {
                        override fun onDoubleTap(e: MotionEvent): Boolean {
                            if (scale > 1F) {
                                setScale(1F, e.x, e.y, true)
                            } else {
                                setScale(2F, e.x, e.y, true)
                            }
                            return true
                        }

                        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                            this@ReaderPageImageView.onViewClicked()
                            return super.onSingleTapConfirmed(e)
                        }
                    },
                )
                setOnScaleChangeListener { _, _, _ ->
                    this@ReaderPageImageView.onScaleChanged(scale)
                }
            }
        }
        addView(pageView, MATCH_PARENT, MATCH_PARENT)
        applyPageColorFilter()
    }

    private fun setAnimatedImage(
        data: Any,
        config: Config,
    ) = (pageView as? AppCompatImageView)?.apply {
        if (this is PhotoView) {
            setZoomTransitionDuration(config.zoomDuration.getSystemScaledDuration())
        }

        // SY --> Bounded size (was ORIGINAL: a 2000x3000 GIF decoded full
        // frame), stored Disposable, generation guard against landing on a
        // rebound holder (G4-02). Same size resolver as the strip path.
        animatedRequest?.dispose()
        val generation = ++animatedGeneration
        val targetView = this
        animatedRequest = ImageRequest.Builder(context)
            .data(data)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .size(ViewSizeResolver(this@ReaderPageImageView))
            .precision(Precision.INEXACT)
            .target(
                onSuccess = { result ->
                    if (generation != animatedGeneration || pageView !== targetView) return@target
                    val drawable = result.asDrawable(context.resources)
                    (targetView.drawable as? Animatable)?.stop()
                    setImageDrawable(drawable)
                    (drawable as? Animatable)?.start()
                    isVisible = true
                    this@ReaderPageImageView.onImageLoaded()
                },
            )
            .listener(
                onError = { _, result ->
                    if (generation == animatedGeneration && pageView === targetView) {
                        onImageLoadError(result.throwable)
                    }
                },
            )
            .crossfade(false)
            .build()
            .let(context.imageLoader::enqueue)
        // SY <--
    }

    private fun Int.getSystemScaledDuration(): Int {
        return (this * context.animatorDurationScale).toInt().coerceAtLeast(1)
    }

    /**
     * All of the config except [zoomDuration] will only be used for non-animated image.
     */
    data class Config(
        val zoomDuration: Int,
        val minimumScaleType: Int = SCALE_TYPE_CENTER_INSIDE,
        val cropBorders: Boolean = false,
        val zoomStartPosition: ZoomStartPosition = ZoomStartPosition.CENTER,
        val landscapeZoom: Boolean = false,
        // SY -->
        val lowRam: Boolean = false,
        // SY <--
    )

    enum class ZoomStartPosition {
        LEFT,
        CENTER,
        RIGHT,
    }
}

private const val MAX_ZOOM_SCALE = 5F
