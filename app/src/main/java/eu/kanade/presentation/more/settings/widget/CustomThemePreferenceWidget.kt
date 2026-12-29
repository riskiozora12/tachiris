package eu.kanade.presentation.more.settings.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.theme.custom.CustomTheme
import eu.kanade.presentation.theme.custom.CustomThemeStore
import eu.kanade.presentation.theme.custom.CustomWallpaperPhoto
import eu.kanade.presentation.theme.custom.ProceduralWallpaper
import eu.kanade.tachiyomi.util.system.launchOrToast
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Photo
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import java.io.FileOutputStream

/**
 * SY-specific file
 *
 * Gallery for the downloadable themes plus the custom photo wallpaper
 * controls. Applying a theme downloads its small JSON once (cached, then
 * offline); turning it off or resetting returns to the untouched default.
 */
@Composable
fun CustomThemePreferenceWidget(uiPreferences: UiPreferences) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val themeEnabled by uiPreferences.customThemeEnabled.collectAsState()
    val activeThemeId by uiPreferences.customThemeId.collectAsState()

    var themes by remember { mutableStateOf<List<CustomTheme>>(emptyList()) }
    var catalogLoaded by remember { mutableStateOf(false) }
    var downloadedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // Saveable so an activity recreate (built-in theme change) does not
    // throw away the gallery search/filter the user was in the middle of.
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var busyThemeId by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    // Bumped by Turn off / Back to default; an apply that finishes after
    // that must not turn the theme back on against the last action.
    var applyGeneration by remember { mutableStateOf(0) }

    val offlineText = stringResource(SYMR.strings.theme_catalog_offline)
    val appliedFromCatalogText = stringResource(SYMR.strings.theme_applied_from_catalog)

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val cached = CustomThemeStore.cachedCatalog(context)
            val downloaded = CustomThemeStore.downloadedIds(context)
            withContext(Dispatchers.Main) {
                themes = cached
                downloadedIds = downloaded
                catalogLoaded = true
            }
        }
    }

    val categories = remember(themes) { themes.map { it.category }.distinct() }
    val visible = remember(themes, query, category) {
        themes.filter { theme ->
            (category == null || theme.category == category) &&
                (
                    query.isBlank() || theme.name.contains(query, ignoreCase = true) ||
                        theme.category.contains(query, ignoreCase = true)
                    )
        }
    }

    Column(
        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Text(
            text = stringResource(SYMR.strings.theme_gallery_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            Text(
                text = if (activeThemeId.isNotEmpty()) {
                    val name = themes.firstOrNull { it.id == activeThemeId }?.name ?: activeThemeId
                    if (themeEnabled) name else "$name (off)"
                } else {
                    stringResource(SYMR.strings.theme_default_active)
                },
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (themeEnabled) {
                TextButton(
                    onClick = {
                        applyGeneration++
                        busyThemeId = null
                        uiPreferences.customThemeEnabled.set(false)
                    },
                ) {
                    Text(stringResource(SYMR.strings.theme_turn_off))
                }
            } else if (activeThemeId.isNotEmpty()) {
                TextButton(onClick = { uiPreferences.customThemeEnabled.set(true) }) {
                    Text("Turn on")
                }
            }
            if (activeThemeId.isNotEmpty()) {
                TextButton(
                    onClick = {
                        applyGeneration++
                        busyThemeId = null
                        uiPreferences.customThemeEnabled.set(false)
                        uiPreferences.customThemeId.set("")
                        uiPreferences.customThemeJson.set("")
                    },
                ) {
                    Text(stringResource(SYMR.strings.theme_back_to_default))
                }
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(stringResource(SYMR.strings.theme_search_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        ) {
            FilterChip(
                selected = category == null,
                onClick = { category = null },
                label = { Text(stringResource(SYMR.strings.theme_all_categories)) },
            )
            categories.forEach { name ->
                FilterChip(
                    selected = category == name,
                    onClick = { category = if (category == name) null else name },
                    label = { Text(name) },
                )
            }
            androidx.compose.material3.AssistChip(
                onClick = {
                    if (!refreshing) {
                        refreshing = true
                        scope.launch {
                            val fresh = withContext(Dispatchers.IO) {
                                CustomThemeStore.downloadCatalog(context)
                            }
                            refreshing = false
                            if (fresh != null) {
                                themes = fresh
                            } else {
                                context.toast(offlineText)
                            }
                        }
                    }
                },
                label = { Text(stringResource(SYMR.strings.theme_refresh_catalog)) },
                leadingIcon = {
                    if (refreshing) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(MaterialSymbols.Rounded.Refresh, contentDescription = null, Modifier.size(16.dp))
                    }
                },
            )
        }

        LazyVerticalGrid(
            state = androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
            columns = GridCells.Fixed(3),
            modifier = Modifier
                .fillMaxWidth()
                .height(460.dp),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            items(visible, key = { it.id }) { theme ->
                val isActive = themeEnabled && theme.id == activeThemeId
                val isDownloaded = theme.id in downloadedIds
                Surface(
                    shape = theme.shapes().medium,
                    color = theme.surface,
                    contentColor = theme.text,
                    border = if (isActive) {
                        BorderStroke(2.dp, theme.primary)
                    } else {
                        null
                    },
                    modifier = Modifier.clickable(
                        role = androidx.compose.ui.semantics.Role.RadioButton,
                    ) {
                        if (busyThemeId == theme.id) return@clickable
                        busyThemeId = theme.id
                        val generation = applyGeneration
                        scope.launch {
                            // Downloaded/active themes apply offline (P21-THEME-01).
                            val online = if (isDownloaded || theme.id == activeThemeId) {
                                true
                            } else {
                                withContext(Dispatchers.IO) {
                                    CustomThemeStore.downloadTheme(context, theme)
                                }
                            }
                            val appliedJson = withContext(Dispatchers.IO) {
                                runCatching {
                                    CustomThemeStore.themeFile(context, theme.id).readText()
                                }.getOrDefault(theme.rawJson)
                            }
                            if (generation == applyGeneration) {
                                uiPreferences.customThemeJson.set(appliedJson)
                                uiPreferences.customThemeId.set(theme.id)
                                uiPreferences.customThemeEnabled.set(true)
                            }
                            downloadedIds = downloadedIds + theme.id
                            if (busyThemeId == theme.id) busyThemeId = null
                            if (!online && !isDownloaded) {
                                context.toast(appliedFromCatalogText)
                            }
                        }
                    },
                ) {
                    Column(
                        modifier = Modifier.semantics {
                            selected = isActive
                            contentDescription = theme.name
                        },
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(64.dp)
                                .clip(theme.shapes().medium),
                        ) {
                            ProceduralWallpaper(theme = theme, modifier = Modifier.matchParentSize())
                            Box(
                                Modifier
                                    .matchParentSize()
                                    .background(
                                        theme.background.copy(
                                            alpha = (theme.overlayDarkOpacity * 0.75f)
                                                .coerceIn(0f, 0.9f),
                                        ),
                                    ),
                            )
                            // Mini layout preview: cover spacing and the
                            // reader bar shape follow the same layout
                            // family the theme applies when installed.
                            val previewLayout = theme.layoutSpec()
                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(previewLayout.libraryGridPadding / 2),
                                horizontalArrangement = Arrangement.spacedBy(
                                    previewLayout.libraryGridSpacing / 2,
                                ),
                            ) {
                                repeat(3) {
                                    Box(
                                        Modifier
                                            .width(14.dp)
                                            .height(20.dp)
                                            .clip(theme.shapes().small)
                                            .background(theme.surface.copy(alpha = 0.9f)),
                                    )
                                }
                            }
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = previewLayout.readerBarInset / 2,
                                        vertical = previewLayout.readerBarInset / 4,
                                    )
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(previewLayout.readerBarCorner / 2))
                                    .background(theme.primary.copy(alpha = 0.85f)),
                            )
                            if (busyThemeId == theme.id) {
                                CircularProgressIndicator(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(22.dp),
                                    strokeWidth = 2.dp,
                                    color = theme.primary,
                                )
                            }
                        }
                        Column(Modifier.padding(MaterialTheme.padding.extraSmall)) {
                            Text(
                                text = theme.name,
                                color = theme.text,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                when {
                                    isActive -> {
                                        Icon(
                                            MaterialSymbols.Rounded.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = theme.primary,
                                        )
                                        Text(
                                            text = stringResource(SYMR.strings.theme_active),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = theme.primary,
                                        )
                                    }
                                    isDownloaded -> Text(
                                        text = stringResource(SYMR.strings.theme_downloaded),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    else -> {
                                        Icon(
                                            MaterialSymbols.Rounded.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = theme.textSecondary,
                                        )
                                        Text(
                                            text = stringResource(SYMR.strings.theme_apply),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CustomWallpaperPhotoWidget(uiPreferences: UiPreferences) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val enabled by uiPreferences.wallpaperPhotoEnabled.collectAsState()
    val version by uiPreferences.wallpaperPhotoVersion.collectAsState()
    val opacity by uiPreferences.wallpaperPhotoOpacity.collectAsState()
    val blur by uiPreferences.wallpaperPhotoBlur.collectAsState()
    val overlay by uiPreferences.wallpaperPhotoOverlay.collectAsState()
    val hasPhoto = remember(version) { CustomWallpaperPhoto.file(context).exists() }

    var pendingPhoto by remember { mutableStateOf<Uri?>(null) }
    var pendingFocalX by remember { mutableStateOf(uiPreferences.wallpaperPhotoFocalX.get()) }
    var pendingFocalY by remember { mutableStateOf(uiPreferences.wallpaperPhotoFocalY.get()) }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        // Preview first; the old photo is only replaced on confirm (P21-THEME-04).
        pendingPhoto = uri
    }
    pendingPhoto?.let { uri ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingPhoto = null },
            title = { Text(stringResource(SYMR.strings.wallpaper_photo_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                    val bitmap: androidx.compose.ui.graphics.ImageBitmap? = remember(uri) {
                        runCatching<androidx.compose.ui.graphics.ImageBitmap?> {
                            context.contentResolver.openInputStream(uri)?.use {
                                BitmapFactory.decodeStream(it)
                            }?.let { it.asImageBitmap() }
                        }.getOrNull()
                    }
                    if (bitmap != null) {
                        androidx.compose.foundation.Image(
                            bitmap = bitmap,
                            contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            alignment = androidx.compose.ui.BiasAlignment(
                                (pendingFocalX - 50) / 50f,
                                (pendingFocalY - 50) / 50f,
                            ),
                            modifier = Modifier.fillMaxWidth().height(220.dp),
                        )
                    }
                    WallpaperSlider("Focal X", pendingFocalX, 0f..100f) { pendingFocalX = it }
                    WallpaperSlider("Focal Y", pendingFocalY, 0f..100f) { pendingFocalY = it }
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPhoto = null }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingPhoto = null
                        scope.launch {
                            val saved = withContext(Dispatchers.IO) { saveWallpaperPhoto(context, uri) }
                            if (saved) {
                                uiPreferences.wallpaperPhotoFocalX.set(pendingFocalX)
                                uiPreferences.wallpaperPhotoFocalY.set(pendingFocalY)
                                uiPreferences.wallpaperPhotoVersion.set(version + 1)
                                uiPreferences.wallpaperPhotoEnabled.set(true)
                            }
                        }
                    },
                ) { Text("Apply") }
            },
        )
    }

    Column(
        modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(SYMR.strings.wallpaper_photo_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(SYMR.strings.wallpaper_photo_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = { uiPreferences.wallpaperPhotoEnabled.set(it) },
                // Always allow turning off, even if the photo file is gone (P21-THEME-03).
                enabled = hasPhoto || enabled,
            )
        }

        OutlinedButton(onClick = { pickPhoto.launchOrToast(context, "image/*") }) {
            Icon(MaterialSymbols.Rounded.Photo, contentDescription = null, Modifier.size(18.dp))
            Text(
                text = stringResource(
                    if (hasPhoto) SYMR.strings.wallpaper_photo_change else SYMR.strings.wallpaper_photo_pick,
                ),
                modifier = Modifier.padding(start = MaterialTheme.padding.extraSmall),
            )
        }

        if (hasPhoto) {
            WallpaperSlider(
                label = stringResource(SYMR.strings.wallpaper_opacity),
                value = opacity,
                valueRange = 10f..100f,
                onValueChange = { uiPreferences.wallpaperPhotoOpacity.set(it) },
            )
            WallpaperSlider(
                label = stringResource(SYMR.strings.wallpaper_blur),
                value = blur,
                valueRange = 0f..25f,
                onValueChange = { uiPreferences.wallpaperPhotoBlur.set(it) },
            )
            WallpaperSlider(
                label = "Focal X",
                value = uiPreferences.wallpaperPhotoFocalX.collectAsState().value,
                valueRange = 0f..100f,
                onValueChange = { uiPreferences.wallpaperPhotoFocalX.set(it) },
            )
            WallpaperSlider(
                label = "Focal Y",
                value = uiPreferences.wallpaperPhotoFocalY.collectAsState().value,
                valueRange = 0f..100f,
                onValueChange = { uiPreferences.wallpaperPhotoFocalY.set(it) },
            )
            WallpaperSlider(
                label = stringResource(SYMR.strings.wallpaper_overlay),
                value = overlay,
                valueRange = 0f..90f,
                onValueChange = { uiPreferences.wallpaperPhotoOverlay.set(it) },
            )
        }
    }
}

@Composable
private fun WallpaperSlider(
    label: String,
    value: Int,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Int) -> Unit,
) {
    var draggingValue by remember(value) { mutableStateOf<Float?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = (draggingValue?.toInt() ?: value).toString(),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    // Local state while dragging; the preference (and the full-screen
    // re-blur it triggers) is written once, when the drag finishes.
    Slider(
        value = draggingValue ?: value.toFloat(),
        onValueChange = { draggingValue = it },
        onValueChangeFinished = {
            draggingValue?.let { onValueChange(it.toInt()) }
            draggingValue = null
        },
        valueRange = valueRange,
    )
}

/** Copies the picked photo into app storage, downscaled so a huge camera photo cannot OOM the background. */
private fun saveWallpaperPhoto(context: android.content.Context, uri: Uri): Boolean = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= 1440 || bounds.outHeight / (sample * 2) >= 1440) {
        sample *= 2
    }
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, options)
    } ?: return false
    val file = CustomWallpaperPhoto.file(context)
    file.parentFile?.mkdirs()
    // Write beside the target and rename, so a concurrent reader (or a
    // process death) never sees a half-written JPEG as the wallpaper.
    val temp = java.io.File(file.parentFile, file.name + ".part")
    val written = FileOutputStream(temp).use { out ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
    }
    bitmap.recycle()
    if (!written) {
        temp.delete()
        return false
    }
    if (!temp.renameTo(file)) {
        temp.copyTo(file, overwrite = true)
        temp.delete()
    }
    true
}.getOrDefault(false)
