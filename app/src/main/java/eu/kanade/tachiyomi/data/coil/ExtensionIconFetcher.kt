package eu.kanade.tachiyomi.data.coil

import android.content.Context
import android.content.pm.PackageInfo
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toBitmap
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import java.util.concurrent.ConcurrentHashMap

/**
 * The icon of an installed extension, drawn at [density].
 */
data class InstalledExtensionIcon(
    val pkgName: String,
    val versionCode: Long,
    val density: Int,
)

/**
 * The icon of the installed extension that provides the source with [sourceId].
 */
data class InstalledSourceIcon(val sourceId: Long)

class ExtensionIconFetcher(
    private val context: Context,
    private val getPkgName: suspend () -> String?,
    private val density: Int?,
    private val targetSizePx: Int = 192,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val pkgName = getPkgName() ?: error("No installed extension")
        // SY -->
        // Every row scrolling into view used to re-query PackageManager
        // (binder IPC + archive parse for private extensions) just to draw
        // a 40dp icon. Cache per package; the generation bump that already
        // invalidates source-icon cache keys clears this too, so an updated
        // extension never serves a stale icon.
        val appInfo = cachedPackageInfo(context, pkgName)?.applicationInfo
            ?: error("Extension $pkgName isn't installed")
        // SY <--
        val drawable: Drawable = if (density == null) {
            appInfo.loadIcon(context.packageManager)
        } else {
            context.packageManager.getResourcesForApplication(appInfo)
                .getDrawableForDensity(appInfo.icon, density, null)
                ?: error("Extension $pkgName has no icon")
        }
        // Adaptive icons aren't bitmaps, and only bitmaps are kept in the memory cache
        return ImageFetchResult(
            image = drawable.toBitmap(targetSizePx, targetSizePx).asImage(),
            isSampled = false,
            dataSource = DataSource.DISK,
        )
    }

    // SY -->
    companion object {
        private val packageInfoCache = ConcurrentHashMap<String, PackageInfo>()

        @Volatile private var cacheGeneration: Long = -1L

        private fun cachedPackageInfo(context: Context, pkgName: String): PackageInfo? {
            val generation = SourceIconGeneration.value
            if (generation != cacheGeneration) {
                packageInfoCache.clear()
                cacheGeneration = generation
            }
            return packageInfoCache[pkgName]
                ?: ExtensionLoader.getExtensionPackageInfoFromPkgName(context, pkgName)
                    ?.also { packageInfoCache[pkgName] = it }
        }
    }
    // SY <--

    class ExtensionFactory(private val context: Context) : Fetcher.Factory<InstalledExtensionIcon> {
        override fun create(data: InstalledExtensionIcon, options: Options, imageLoader: ImageLoader): Fetcher {
            return ExtensionIconFetcher(context, { data.pkgName }, data.density, options.iconTargetSizePx())
        }
    }

    class SourceFactory(
        private val context: Context,
        private val extensionManager: Lazy<ExtensionManager>,
    ) : Fetcher.Factory<InstalledSourceIcon> {
        override fun create(data: InstalledSourceIcon, options: Options, imageLoader: ImageLoader): Fetcher {
            return ExtensionIconFetcher(
                context = context,
                getPkgName = { extensionManager.value.getExtensionPackage(data.sourceId) },
                density = null,
                targetSizePx = options.iconTargetSizePx(),
            )
        }
    }
}

class InstalledExtensionIconKeyer : Keyer<InstalledExtensionIcon> {
    override fun key(data: InstalledExtensionIcon, options: Options): String {
        return "extension;${data.pkgName};${data.versionCode};${data.density}"
    }
}

/**
 * P22-API-07: bumped whenever the installed-extension set changes, so a
 * source icon cached under only its sourceId cannot survive an extension
 * update (new icon) or a different extension providing the same sourceId.
 */
object SourceIconGeneration {
    @Volatile
    var value: Long = 0L
        private set

    fun bump() {
        value++
    }
}

class InstalledSourceIconKeyer : Keyer<InstalledSourceIcon> {
    override fun key(data: InstalledSourceIcon, options: Options): String {
        return "source;${data.sourceId};${options.iconTargetSizePx()};${SourceIconGeneration.value}"
    }
}

/** Icons are shown small; decoding at full adaptive-icon size wastes memory while scrolling. */
private fun Options.iconTargetSizePx(): Int {
    val px = size.widthPx(scale) { 192 }
    return px.coerceIn(48, 192)
}
