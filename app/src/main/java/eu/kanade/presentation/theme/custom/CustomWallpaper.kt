package eu.kanade.presentation.theme.custom

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * SY-specific file
 *
 * Wallpaper layer drawn behind the whole app. Procedural wallpapers are
 * rendered from the theme JSON (gradient + pattern + seed) on a Canvas, so no
 * image is downloaded. A custom photo wallpaper is a separate toggle with its
 * own opacity/blur/dark-overlay sliders and wins over the procedural one.
 */
object CustomWallpaperPhoto {
    fun file(context: Context): File = File(context.filesDir, "custom-themes/wallpaper-photo.jpg")
}

@Composable
fun CustomWallpaperBackground(
    theme: CustomTheme?,
    photoEnabled: Boolean,
    photoVersion: Int,
    photoOpacity: Int,
    photoBlurDp: Int,
    photoOverlay: Int,
    context: Context,
    photoFocalX: Int = 50,
    photoFocalY: Int = 50,
    modifier: Modifier = Modifier,
    baseColor: Color = Color.Black,
) {
    // An opaque base under everything: with a low photo opacity and no
    // overlay, the light window background used to wash out the text of
    // every (dark) custom theme.
    Box(modifier = modifier.fillMaxSize().background(baseColor)) {
        if (photoEnabled) {
            val bitmap = remember(photoVersion) { loadPhoto(context) }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = androidx.compose.ui.BiasAlignment(
                        horizontalBias = (photoFocalX.coerceIn(0, 100) - 50) / 50f,
                        verticalBias = (photoFocalY.coerceIn(0, 100) - 50) / 50f,
                    ),
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(photoOpacity.coerceIn(0, 100) / 100f)
                        .then(if (photoBlurDp > 0) Modifier.blurIfSupported(photoBlurDp) else Modifier),
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = photoOverlay.coerceIn(0, 90) / 100f)),
                )
                return@Box
            }
        }
        if (theme != null) {
            ProceduralWallpaper(theme = theme, modifier = Modifier.fillMaxSize())
            // Tint with the theme background instead of pure black, so the
            // applied wallpaper keeps the hue shown in the gallery preview.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        theme.background.copy(
                            alpha = (theme.overlayDarkOpacity * 0.75f).coerceIn(0f, 0.9f),
                        ),
                    ),
            )
        }
    }
}

private fun Modifier.blurIfSupported(radiusDp: Int): Modifier =
    // Modifier.blur is a no-op below API 31 in practice; guard anyway so old
    // devices just get the unblurred photo instead of a clipped one.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) blur(radiusDp.dp) else this

private fun loadPhoto(context: Context): ImageBitmap? = runCatching {
    val file = CustomWallpaperPhoto.file(context)
    if (!file.exists()) return null
    // Downsample to screen-ish size; full ARGB_8888 photos cost ~33 MB.
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
    BitmapFactory.decodeFile(
        file.absolutePath,
        BitmapFactory.Options().apply { inSampleSize = sample },
    )?.asImageBitmap()
}.getOrNull()

@Composable
fun ProceduralWallpaper(theme: CustomTheme, modifier: Modifier = Modifier) {
    // P18-T03: blur_dp from the catalog is actually applied.
    Canvas(modifier = modifier.then(if (theme.blurDp > 0) Modifier.blurIfSupported(theme.blurDp / 4) else Modifier)) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        drawRect(
            brush = Brush.linearGradient(
                colors = theme.gradient,
                start = Offset(0f, 0f),
                end = Offset(w, h),
            ),
        )
        val random = Random(theme.seed)
        val accent = theme.accent
        val primary = theme.primary
        when (theme.pattern) {
            "waves" -> {
                for (layer in 0..4) {
                    val baseY = h * (0.35f + layer * 0.14f)
                    val amplitude = h * 0.045f
                    val path = Path().apply {
                        moveTo(0f, h)
                        var x = 0f
                        while (x <= w) {
                            val y = baseY + sin((x / w * 2f * PI + layer * 1.3f).toFloat()) * amplitude
                            lineTo(x, y)
                            x += w / 40f
                        }
                        lineTo(w, h)
                        close()
                    }
                    drawPath(path, color = accent.copy(alpha = 0.10f + layer * 0.05f))
                }
            }
            "mountains" -> {
                for (layer in 0..3) {
                    val baseY = h * (0.45f + layer * 0.15f)
                    val path = Path().apply {
                        moveTo(0f, h)
                        var x = 0f
                        while (x <= w) {
                            lineTo(x, baseY - random.nextFloat() * h * 0.22f)
                            x += w / (6f + layer * 2f)
                        }
                        lineTo(w, h)
                        close()
                    }
                    drawPath(path, color = primary.copy(alpha = 0.12f + layer * 0.07f))
                }
            }
            "stars" -> {
                repeat(180) {
                    val x = random.nextFloat() * w
                    val y = random.nextFloat() * h
                    val r = 1f + random.nextFloat() * 2.6f
                    drawCircle(Color.White.copy(alpha = 0.25f + random.nextFloat() * 0.65f), r, Offset(x, y))
                }
                repeat(14) {
                    val x = random.nextFloat() * w
                    val y = random.nextFloat() * h * 0.7f
                    drawCircle(accent.copy(alpha = 0.5f), 3.5f, Offset(x, y))
                }
            }
            "circles" -> {
                repeat(26) {
                    val center = Offset(random.nextFloat() * w, random.nextFloat() * h)
                    val radius = (0.04f + random.nextFloat() * 0.16f) * w
                    drawCircle(
                        color = (if (it % 2 == 0) accent else primary).copy(alpha = 0.10f),
                        radius = radius,
                        center = center,
                    )
                    drawCircle(
                        color = accent.copy(alpha = 0.16f),
                        radius = radius,
                        center = center,
                        style = Stroke(width = 2f),
                    )
                }
            }
            "diagonal" -> {
                val step = w / 9f
                var i = -6
                while (i < 16) {
                    drawLine(
                        color = accent.copy(alpha = if (i % 3 == 0) 0.20f else 0.08f),
                        start = Offset(i * step, h),
                        end = Offset(i * step + h * 0.6f, 0f),
                        strokeWidth = if (i % 3 == 0) 10f else 4f,
                    )
                    i++
                }
            }
            "aurora" -> {
                for (band in 0..3) {
                    val path = Path().apply {
                        val baseY = h * (0.12f + band * 0.13f)
                        moveTo(0f, baseY)
                        var x = 0f
                        while (x <= w) {
                            val y = baseY + sin((x / w * 3f * PI + band * 2.1f).toFloat()) * h * 0.07f
                            lineTo(x, y)
                            x += w / 40f
                        }
                        lineTo(w, baseY + h * 0.16f)
                        lineTo(0f, baseY + h * 0.16f)
                        close()
                    }
                    drawPath(path, color = (if (band % 2 == 0) accent else primary).copy(alpha = 0.16f))
                }
                repeat(90) {
                    drawCircle(
                        Color.White.copy(alpha = 0.3f + random.nextFloat() * 0.5f),
                        1.4f,
                        Offset(random.nextFloat() * w, random.nextFloat() * h * 0.6f),
                    )
                }
            }
            "rain" -> {
                repeat(140) {
                    val x = random.nextFloat() * w
                    val y = random.nextFloat() * h
                    val len = h * (0.03f + random.nextFloat() * 0.06f)
                    drawLine(
                        color = accent.copy(alpha = 0.18f + random.nextFloat() * 0.25f),
                        start = Offset(x, y),
                        end = Offset(x - len * 0.25f, y + len),
                        strokeWidth = 2f,
                    )
                }
            }
            "grid" -> {
                val step = w / 10f
                var x = 0f
                while (x <= w) {
                    drawLine(accent.copy(alpha = 0.13f), Offset(x, 0f), Offset(x, h), strokeWidth = 1.5f)
                    x += step
                }
                var y = 0f
                while (y <= h) {
                    drawLine(accent.copy(alpha = 0.13f), Offset(0f, y), Offset(w, y), strokeWidth = 1.5f)
                    y += step
                }
                repeat(18) {
                    drawCircle(
                        primary.copy(alpha = 0.35f),
                        4f,
                        Offset((random.nextInt(11)) * step, (random.nextInt(20)) * step % h),
                    )
                }
            }
            "petals" -> {
                repeat(70) {
                    val center = Offset(random.nextFloat() * w, random.nextFloat() * h)
                    val radius = 6f + random.nextFloat() * 16f
                    drawCircle(
                        color = (if (it % 3 == 0) primary else accent).copy(alpha = 0.16f),
                        radius = radius,
                        center = center,
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.10f),
                        radius = radius * 0.45f,
                        center = center + Offset(radius * 0.3f, -radius * 0.3f),
                    )
                }
            }
            else -> {
                // "gradient" and anything unknown: soft glow orbs over the gradient.
                repeat(8) {
                    val center = Offset(random.nextFloat() * w, random.nextFloat() * h)
                    val radius = w * (0.18f + random.nextFloat() * 0.3f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                (if (it % 2 == 0) accent else primary).copy(alpha = 0.20f),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = radius,
                        ),
                        radius = radius,
                        center = center,
                    )
                }
            }
        }
    }
}
