package eu.kanade.presentation.theme.custom

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import java.io.File

/**
 * SY-specific file
 *
 * Wallpaper photo layer drawn behind the whole app, with its own
 * opacity/blur/dark-overlay sliders.
 */
object CustomWallpaperPhoto {
    fun file(context: Context): File = File(context.filesDir, "custom-themes/wallpaper-photo.jpg")
}

@Composable
fun CustomWallpaperBackground(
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
            val bitmap by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(
                initialValue = null,
                photoVersion,
            ) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    loadPhoto(context)
                }
            }
            val loadedBitmap = bitmap
            if (loadedBitmap != null) {
                Image(
                    bitmap = loadedBitmap,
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
