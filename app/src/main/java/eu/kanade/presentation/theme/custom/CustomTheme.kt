package eu.kanade.presentation.theme.custom

import android.content.Context
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import mihon.app.di.appGraph
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/*
 * SY-specific file
 *
 * Downloadable themes (300 in the catalog). One small JSON per theme; the
 * wallpaper is procedural and rendered in-app from the JSON, so nothing large
 * is ever downloaded. The catalog lives in this repo under `themes/` and is
 * fetched from the raw GitHub URL; a copy of the catalog is bundled in assets
 * so the gallery and applying a theme still work before that folder is pushed
 * or while offline. A downloaded theme is cached in filesDir and then works
 * fully offline. Turning the theme off (or resetting) returns to the exact
 * previous default UI; the app logo/icon is never touched.
 */
/**
 * [preferred] when it reads on [background] at WCAG AA contrast (4.5:1),
 * otherwise whichever of black/white reads better. One of black/white
 * always reaches 4.5:1, so the result is guaranteed readable.
 */
internal fun readableColorOn(background: Color, preferred: Color): Color {
    if (contrastRatio(preferred, background) >= 4.5f) return preferred
    return if (contrastRatio(Color.Black, background) >= contrastRatio(Color.White, background)) {
        Color.Black
    } else {
        Color.White
    }
}

internal fun contrastRatio(foreground: Color, background: Color): Float {
    val lighter = maxOf(foreground.luminance(), background.luminance())
    val darker = minOf(foreground.luminance(), background.luminance())
    return (lighter + 0.05f) / (darker + 0.05f)
}

data class CustomTheme(
    val id: String,
    val name: String,
    val category: String,
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val primary: Color,
    val accent: Color,
    val text: Color,
    val textSecondary: Color,
    val outline: Color,
    val pattern: String,
    val seed: Long,
    val gradient: List<Color>,
    val overlayDarkOpacity: Float,
    val blurDp: Int,
    /** Raw JSON this theme was parsed from, kept so it can be cached/applied verbatim. */
    val rawJson: String,
) {
    val isDark: Boolean get() = background.luminance() < 0.5f

    /** Layout family for this theme's category; see [ThemeLayoutSpec]. */
    fun layoutSpec(): ThemeLayoutSpec = ThemeLayoutSpec.forCategory(category)

    fun colorScheme(): ColorScheme {
        // Some catalog primaries/accents sit below WCAG AA (4.5:1) on the
        // theme background; lift them at apply time so already-downloaded
        // themes are fixed too, without re-downloading the catalog.
        val primary = ensureContrast(ensureContrast(primary, background), surface)
        val accent = ensureContrast(ensureContrast(accent, background), surface)
        val text = ensureContrast(text, surface)
        val textSecondary = ensureContrast(textSecondary, surface)
        val onPrimary = readableColorOn(primary, Color.White)
        val onAccent = readableColorOn(accent, Color.White)
        val base = if (isDark) darkColorScheme() else lightColorScheme()
        return base.copy(
            primary = primary,
            onPrimary = onPrimary,
            primaryContainer = lerp(surfaceVariant, primary, 0.35f),
            onPrimaryContainer = text,
            secondary = accent,
            onSecondary = onAccent,
            secondaryContainer = lerp(surfaceVariant, accent, 0.3f),
            onSecondaryContainer = text,
            tertiary = accent,
            onTertiary = onAccent,
            tertiaryContainer = lerp(surface, accent, 0.25f),
            onTertiaryContainer = text,
            background = background,
            onBackground = text,
            surface = surface,
            onSurface = text,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = textSecondary,
            surfaceTint = primary,
            inverseSurface = text,
            inverseOnSurface = background,
            // Snackbar actions sit on inverseSurface (= text, near-white in
            // most themes); a pastel primary there was unreadable (T7-01)
            inversePrimary = readableColorOn(text, primary),
            outline = outline,
            outlineVariant = lerp(outline, surface, 0.5f),
            surfaceBright = lerp(surface, text, 0.08f),
            surfaceDim = lerp(surface, background, 0.5f),
            surfaceContainerLowest = lerp(background, Color.Black, if (isDark) 0.25f else 0f),
            surfaceContainerLow = lerp(background, surface, 0.5f),
            surfaceContainer = surface,
            surfaceContainerHigh = lerp(surface, surfaceVariant, 0.5f),
            surfaceContainerHighest = surfaceVariant,
        )
    }

    /** Card/dialog corner radius follows the theme family, so shape changes too, not only color. */
    fun shapes(): Shapes {
        val radius = when (category) {
            "Sakura" -> 28
            "Aurora", "Galaxy" -> 22
            "Tropis", "Ocean", "Bambu", "Hutan" -> 18
            "Gunung" -> 12
            "Desert" -> 20
            "Charcoal", "Espresso" -> 8
            "Kota" -> 4
            else -> 14
        }
        // P18-T04: per-theme radius offset from the seed, so themes in one
        // category do not share identical shapes. D-P18-2: cap extraLarge.
        val varied = (radius + ((seed % 5).toInt() - 2) * 2).coerceAtLeast(2)
        return Shapes(
            extraSmall = RoundedCornerShape((varied / 3).dp),
            small = RoundedCornerShape((varied / 2).dp),
            medium = RoundedCornerShape(varied.dp),
            large = RoundedCornerShape((varied + 6).dp),
            extraLarge = RoundedCornerShape(minOf(varied + 14, 32).dp),
        )
    }

    /**
     * The catalog JSON carries no font field, so the family is derived from the
     * category using fonts already on the device (no download). Headlines get
     * the character family; body text stays readable.
     */
    fun typography(): Typography {
        val headlineFamily = when (category) {
            "Sakura", "Espresso", "Desert" -> FontFamily.Serif
            "Galaxy", "Kota", "Charcoal", "Gunung" -> FontFamily.Monospace
            else -> FontFamily.SansSerif
        }
        // P18-T04: body family also varies per theme (seed), not only headline.
        val bodyFamily = when ((seed % 3).toInt()) {
            0 -> FontFamily.SansSerif
            1 -> FontFamily.Serif
            else -> FontFamily.Default
        }
        val base = Typography()
        fun TextStyle.headline() = copy(fontFamily = headlineFamily)
        fun TextStyle.body() = copy(fontFamily = bodyFamily)
        return base.copy(
            bodyLarge = base.bodyLarge.body(),
            bodyMedium = base.bodyMedium.body(),
            bodySmall = base.bodySmall.body(),
            labelLarge = base.labelLarge.body(),
            labelMedium = base.labelMedium.body(),
            labelSmall = base.labelSmall.body(),
            displayLarge = base.displayLarge.headline(),
            displayMedium = base.displayMedium.headline(),
            displaySmall = base.displaySmall.headline(),
            headlineLarge = base.headlineLarge.headline(),
            headlineMedium = base.headlineMedium.headline(),
            headlineSmall = base.headlineSmall.headline(),
            // D-P18-3: monospace titles widen PIN/top bars; keep titleLarge sans.
            titleLarge = base.titleLarge.copy(fontFamily = FontFamily.SansSerif),
            titleMedium = base.titleMedium.headline(),
            titleSmall = base.titleSmall.headline(),
        )
    }

    companion object {
        fun parse(json: String): CustomTheme? = runCatching { JSONObject(json) }.getOrNull()?.let { parse(it, json) }

        // PERF-17-05: catalog entries parse in place, no reserialize+reparse
        fun parse(root: JSONObject, rawJson: String = root.toString()): CustomTheme? = runCatching {
            val colors = root.getJSONObject("colors")
            val wallpaper = root.optJSONObject("wallpaper") ?: JSONObject()
            val gradientArray: JSONArray = wallpaper.optJSONArray("gradient") ?: JSONArray()
            val gradient = (0 until gradientArray.length()).map { parseColor(gradientArray.getString(it)) }
            CustomTheme(
                id = root.getString("id"),
                name = root.optText("name", root.getString("id")),
                category = root.optText("category", ""),
                background = parseColor(colors.getString("background")),
                surface = parseColor(colors.getString("surface")),
                surfaceVariant = parseColor(colors.getString("surface_variant")),
                primary = parseColor(colors.getString("primary")),
                accent = parseColor(colors.optText("accent", colors.getString("primary"))),
                text = parseColor(colors.getString("text")),
                textSecondary = parseColor(colors.optText("text_secondary", colors.getString("text"))),
                outline = parseColor(colors.optText("outline", colors.getString("surface_variant"))),
                pattern = wallpaper.optText("pattern", "gradient"),
                seed = wallpaper.optLong("seed", 0L),
                gradient = gradient.ifEmpty { listOf(parseColor(colors.getString("background"))) },
                overlayDarkOpacity = wallpaper.optDouble("overlay_dark_opacity", 0.55).toFloat(),
                blurDp = wallpaper.optInt("blur_dp", 12),
                rawJson = rawJson,
            )
        }.getOrNull()

        private fun parseColor(hex: String): Color {
            val value = hex.removePrefix("#").toLong(16)
            return if (hex.removePrefix("#").length <= 6) {
                Color(0xFF000000 or value)
            } else {
                Color(value)
            }
        }
    }
}

/**
 * [color] moved toward white (dark background) or black (light background)
 * just far enough to reach [minRatio] against [background]. Colours that
 * already pass are returned unchanged.
 */
internal fun ensureContrast(color: Color, background: Color, minRatio: Float = 4.5f): Color {
    if (contrastRatio(color, background) >= minRatio) return color
    val target = if (background.luminance() < 0.5f) Color.White else Color.Black
    var step = 0.05f
    while (step < 1f) {
        val candidate = lerp(color, target, step)
        if (contrastRatio(candidate, background) >= minRatio) return candidate
        step += 0.05f
    }
    return target
}

object CustomThemeStore {

    /** Raw catalog in this repo (themes/ at the repo root, branch main). */
    const val CATALOG_URL = "https://raw.githubusercontent.com/riskiozora12/tachiris/main/themes/catalog.json"
    private const val THEME_BASE_URL = "https://raw.githubusercontent.com/riskiozora12/tachiris/main/themes/"

    private fun dir(context: Context): File = File(context.filesDir, "custom-themes").apply { mkdirs() }

    fun themeFile(context: Context, id: String): File = File(dir(context), "$id.json")

    fun isDownloaded(context: Context, id: String): Boolean = themeFile(context, id).exists()

    fun downloadedIds(context: Context): Set<String> =
        dir(context).listFiles()?.map { it.name.removeSuffix(".json") }?.toSet().orEmpty()

    private fun catalogCacheFile(context: Context): File = File(dir(context), "catalog-cache.json")

    /** Bundled catalog: the gallery works before the online catalog exists and while offline. */
    fun bundledCatalog(context: Context): List<CustomTheme> = runCatching {
        val json = context.assets.open("themes/catalog.json").bufferedReader().use { it.readText() }
        parseCatalog(json)
    }.getOrDefault(emptyList())

    fun cachedCatalog(context: Context): List<CustomTheme> {
        val cache = catalogCacheFile(context)
        if (cache.exists()) {
            val parsed = runCatching { parseCatalog(cache.readText()) }.getOrDefault(emptyList())
            if (parsed.isNotEmpty()) return parsed
        }
        return bundledCatalog(context)
    }

    /** Fetches the online catalog and caches it. Returns null when unreachable; caller keeps the cache/bundle. */
    fun downloadCatalog(context: Context): List<CustomTheme>? {
        val json = fetch(context, CATALOG_URL) ?: return null
        val parsed = parseCatalog(json)
        if (parsed.isEmpty()) return null
        runCatching { catalogCacheFile(context).writeText(json) }
        return parsed
    }

    /**
     * Downloads one theme JSON into the cache. When the network copy is
     * unreachable, falls back to the catalog entry the user already sees and
     * caches that, so applying never dead-ends offline. Returns true when the
     * fresh online copy was used.
     */
    fun downloadTheme(context: Context, theme: CustomTheme): Boolean {
        val json = fetch(context, "$THEME_BASE_URL${theme.id}.json")
        val parsed = json?.let { CustomTheme.parse(it) }
        return if (parsed != null && parsed.id == theme.id) {
            runCatching { themeFile(context, theme.id).writeText(json) }
            true
        } else {
            runCatching { themeFile(context, theme.id).writeText(theme.rawJson) }
            false
        }
    }

    @Volatile
    private var catalogCache: Pair<Int, List<CustomTheme>>? = null

    fun parseCatalog(json: String): List<CustomTheme> {
        // PERF-17-05: cache by content hash; gallery reopen does not reparse ~455KB
        val hash = json.hashCode()
        catalogCache?.takeIf { it.first == hash }?.let { return it.second }
        val parsed = runCatching {
            val themes = JSONObject(json).getJSONArray("themes")
            (0 until themes.length()).mapNotNull { CustomTheme.parse(themes.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        if (parsed.isNotEmpty()) catalogCache = hash to parsed
        return parsed
    }

    private fun fetch(context: Context, url: String): String? = runCatching {
        // Same OkHttp stack as the rest of the app (DoH, proxy, interceptors),
        // with a hard size cap so a bloated catalog can't OOM the phone.
        val request = okhttp3.Request.Builder().url(url).header("User-Agent", "TachiRust").build()
        context.appGraph.networkHelper.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            if (body.contentLength() > MAX_FETCH_BYTES) return null
            val bytes = readUpToBytes(body.byteStream(), MAX_FETCH_BYTES)
            if (bytes.size > MAX_FETCH_BYTES) return null
            bytes.decodeToString()
        }
    }.getOrNull()

    private const val MAX_FETCH_BYTES = 2 * 1024 * 1024
}

// SY -->

/**
 * optString that treats an explicit JSON null as missing. On Android 11
 * org.json returns the text "null" for an explicit null instead of the
 * fallback, which would otherwise pass blank checks as a real value.
 */
private fun org.json.JSONObject.optText(name: String, fallback: String = ""): String {
    return if (isNull(name)) fallback else optString(name, fallback)
}
// SY <--

private fun readUpToBytes(input: java.io.InputStream, limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (total <= limit) {
        val n = input.read(buf, 0, minOf(buf.size, limit + 1 - total))
        if (n < 0) break
        out.write(buf, 0, n)
        total += n
    }
    return out.toByteArray()
}
