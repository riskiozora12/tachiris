package eu.kanade.presentation.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.colorscheme.BaseColorScheme
import eu.kanade.presentation.theme.colorscheme.CatppuccinColorScheme
import eu.kanade.presentation.theme.colorscheme.GreenAppleColorScheme
import eu.kanade.presentation.theme.colorscheme.LavenderColorScheme
import eu.kanade.presentation.theme.colorscheme.MidnightDuskColorScheme
import eu.kanade.presentation.theme.colorscheme.MonetColorScheme
import eu.kanade.presentation.theme.colorscheme.MonochromeColorScheme
import eu.kanade.presentation.theme.colorscheme.NordColorScheme
import eu.kanade.presentation.theme.colorscheme.StrawberryColorScheme
import eu.kanade.presentation.theme.colorscheme.TachiyomiColorScheme
import eu.kanade.presentation.theme.colorscheme.TakoColorScheme
import eu.kanade.presentation.theme.colorscheme.TealTurqoiseColorScheme
import eu.kanade.presentation.theme.colorscheme.TidalWaveColorScheme
import eu.kanade.presentation.theme.colorscheme.TokyoNightColorScheme
import eu.kanade.presentation.theme.colorscheme.YinYangColorScheme
import eu.kanade.presentation.theme.colorscheme.YotsubaColorScheme
import eu.kanade.presentation.theme.custom.CustomTheme
import eu.kanade.presentation.theme.custom.CustomWallpaperBackground
import eu.kanade.presentation.theme.custom.LocalThemeLayout
import eu.kanade.presentation.theme.custom.ThemeLayoutSpec
import mihon.app.di.appGraph
import tachiyomi.presentation.core.util.collectAsState

@Composable
fun TachiyomiTheme(
    appTheme: AppTheme? = null,
    amoled: Boolean? = null,
    // The reader draws its own opaque background; a procedural wallpaper
    // (hundreds of canvas shapes, optionally blurred) behind it only costs
    // a full-screen layer on every scroll frame.
    showWallpaper: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val uiPreferences = remember { context.appGraph.uiPreferences }
    // SY -->
    // Built-in theme previews never read the custom-theme preferences:
    // collecting them in every preview recomposed the whole row on each
    // wallpaper slider tick.
    if (appTheme != null) {
        BaseTachiyomiTheme(
            appTheme = appTheme,
            isAmoled = amoled ?: uiPreferences.themeDarkAmoled.get(),
            content = content,
        )
        return
    }
    // A downloaded theme only overrides the real app (appTheme == null);
    // built-in theme previews keep showing the built-in palette untouched.
    // Observed live, so toggling a theme applies without an activity recreate.
    val customThemeEnabled by uiPreferences.customThemeEnabled.collectAsState()
    val customThemeJson by uiPreferences.customThemeJson.collectAsState()
    val customTheme = remember(customThemeEnabled, customThemeJson, appTheme) {
        if (appTheme == null && customThemeEnabled) CustomTheme.parse(customThemeJson) else null
    }
    val wallpaperPhotoEnabled by uiPreferences.wallpaperPhotoEnabled.collectAsState()
    val wallpaperPhotoVersion by uiPreferences.wallpaperPhotoVersion.collectAsState()
    val wallpaperPhotoOpacity by uiPreferences.wallpaperPhotoOpacity.collectAsState()
    val wallpaperPhotoBlur by uiPreferences.wallpaperPhotoBlur.collectAsState()
    val wallpaperPhotoOverlay by uiPreferences.wallpaperPhotoOverlay.collectAsState()
    val wallpaperPhotoFocalX by uiPreferences.wallpaperPhotoFocalX.collectAsState()
    val wallpaperPhotoFocalY by uiPreferences.wallpaperPhotoFocalY.collectAsState()
    val hasWallpaperPhoto = remember(wallpaperPhotoVersion) {
        eu.kanade.presentation.theme.custom.CustomWallpaperPhoto.file(context).exists()
    }
    val wallpaperVisible = showWallpaper && appTheme == null &&
        (customTheme != null || (wallpaperPhotoEnabled && hasWallpaperPhoto))
    // SY <--
    BaseTachiyomiTheme(
        appTheme = appTheme ?: uiPreferences.appTheme.get(),
        isAmoled = amoled ?: uiPreferences.themeDarkAmoled.get(),
        // SY -->
        customTheme = customTheme,
        wallpaper = wallpaperVisible,
        // SY <--
        content = {
            // SY -->
            // Per-theme layout family; Default (no downloaded theme)
            // reproduces the exact previous arrangement.
            CompositionLocalProvider(
                LocalThemeLayout provides (customTheme?.layoutSpec() ?: ThemeLayoutSpec.Default),
            ) {
                if (wallpaperVisible) {
                    Box(Modifier.fillMaxSize()) {
                        CustomWallpaperBackground(
                            theme = customTheme,
                            photoEnabled = wallpaperPhotoEnabled,
                            photoVersion = wallpaperPhotoVersion,
                            photoOpacity = wallpaperPhotoOpacity,
                            photoBlurDp = wallpaperPhotoBlur,
                            photoOverlay = wallpaperPhotoOverlay,
                            context = context,
                        )
                        content()
                    }
                } else {
                    content()
                }
            }
            // SY <--
        },
    )
}

@Composable
fun TachiyomiPreviewTheme(
    appTheme: AppTheme = AppTheme.DEFAULT,
    isAmoled: Boolean = false,
    content: @Composable () -> Unit,
) = BaseTachiyomiTheme(appTheme = appTheme, isAmoled = isAmoled, content = content)

@Composable
private fun BaseTachiyomiTheme(
    appTheme: AppTheme,
    isAmoled: Boolean,
    // SY -->
    customTheme: CustomTheme? = null,
    wallpaper: Boolean = false,
    // SY <--
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    val colorScheme = remember(appTheme, isDark, isAmoled, customTheme, wallpaper) {
        // SY -->
        val scheme = customTheme?.colorScheme() ?: getThemeColorScheme(
            context = context,
            appTheme = appTheme,
            isDark = isDark,
            isAmoled = isAmoled,
        )
        // Slightly translucent surfaces let the wallpaper show through on
        // every screen (Library, Detail, Reader chrome, Browse, Settings,
        // navigation) instead of only behind transparent areas.
        if (wallpaper) {
            scheme.copy(
                // D-P18-1: keep text contrast over light wallpaper.
                background = scheme.background.copy(alpha = 0.85f),
                surface = scheme.surface.copy(alpha = 0.82f),
                surfaceVariant = scheme.surfaceVariant.copy(alpha = 0.84f),
                surfaceContainerLowest = scheme.surfaceContainerLowest.copy(alpha = 0.84f),
                surfaceContainerLow = scheme.surfaceContainerLow.copy(alpha = 0.84f),
                surfaceContainer = scheme.surfaceContainer.copy(alpha = 0.86f),
                surfaceContainerHigh = scheme.surfaceContainerHigh.copy(alpha = 0.88f),
                surfaceContainerHighest = scheme.surfaceContainerHighest.copy(alpha = 0.90f),
            )
        } else {
            scheme
        }
        // SY <--
    }
    // SY -->
    // Shapes/typography are only passed for a downloaded theme, so the
    // default keeps the exact expressive shapes/typography it had before.
    if (customTheme != null) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            shapes = customTheme.shapes(),
            typography = customTheme.typography(),
            content = content,
        )
    } else {
        // SY <--
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            content = content,
        )
        // SY -->
    }
    // SY <--
}

private fun getThemeColorScheme(
    context: Context,
    appTheme: AppTheme,
    isDark: Boolean,
    isAmoled: Boolean,
): ColorScheme {
    val colorScheme = if (appTheme == AppTheme.MONET) {
        MonetColorScheme(context)
    } else {
        colorSchemes.getOrDefault(appTheme, TachiyomiColorScheme)
    }
    return colorScheme.getColorScheme(
        isDark = isDark,
        isAmoled = isAmoled,
        overrideDarkSurfaceContainers = appTheme != AppTheme.MONET,
    )
}

private val colorSchemes: Map<AppTheme, BaseColorScheme> = mapOf(
    AppTheme.DEFAULT to TachiyomiColorScheme,
    AppTheme.CATPPUCCIN to CatppuccinColorScheme,
    AppTheme.TOKYONIGHT to TokyoNightColorScheme,
    AppTheme.GREEN_APPLE to GreenAppleColorScheme,
    AppTheme.LAVENDER to LavenderColorScheme,
    AppTheme.MIDNIGHT_DUSK to MidnightDuskColorScheme,
    AppTheme.MONOCHROME to MonochromeColorScheme,
    AppTheme.NORD to NordColorScheme,
    AppTheme.STRAWBERRY_DAIQUIRI to StrawberryColorScheme,
    AppTheme.TAKO to TakoColorScheme,
    AppTheme.TEALTURQUOISE to TealTurqoiseColorScheme,
    AppTheme.TIDAL_WAVE to TidalWaveColorScheme,
    AppTheme.YINYANG to YinYangColorScheme,
    AppTheme.YOTSUBA to YotsubaColorScheme,
)
