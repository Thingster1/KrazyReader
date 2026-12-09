package krazy.books.reader.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import krazy.books.reader.data.preferences.SettingsRepository
import krazy.books.reader.engine.reflowable.ContrastAndTexture
import krazy.books.reader.engine.reflowable.ReflowableBookEngine
import krazy.books.reader.engine.reflowable.WallpaperPreset
import krazy.books.reader.model.AnimationSettings
import krazy.books.reader.model.AudioSettings
import krazy.books.reader.model.AudioSkipUnit
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.ComicColorMode
import krazy.books.reader.model.ComicLayoutMode
import krazy.books.reader.model.ComicSettings
import krazy.books.reader.model.DjvuSettings
import krazy.books.reader.model.HyphenationMode
import krazy.books.reader.model.LibrarySettings
import krazy.books.reader.model.PageDirection
import krazy.books.reader.model.PageTurnAnimation
import krazy.books.reader.model.PdfSettings
import krazy.books.reader.model.RflDisplayMode
import krazy.books.reader.model.RflFontFace
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.SecuritySettings
import krazy.books.reader.model.SettingValue
import krazy.books.reader.model.SvgSettings
import krazy.books.reader.model.TocViewMode
import krazy.books.reader.model.ToolbarAppearanceMode
import krazy.books.reader.model.ToolbarSettings
import krazy.books.reader.model.ViewerCategory
import krazy.books.reader.model.XpsSettings
import krazy.books.reader.services.security.SecurityManager
import krazy.books.reader.ui.components.KrazyOutlinedChip
import krazy.books.reader.ui.components.KrazyTooltipIconButton
import krazy.books.reader.ui.components.KrazyUnderlinedTab
import krazy.books.reader.ui.components.WallpaperApplyAction
import krazy.books.reader.ui.components.WallpaperTileGridPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

enum class SettingsFragmentTab(val label: String) {
    RFL("RFL"),
    FXL("FXL"),
    COMIC("Comic"),
    AUDIO("Audio"),
    PAGE("Page"),
    SECURITY("Security")
}

@Composable
fun ReaderSettingsSheet(
    activeCategory: ViewerCategory,
    activeFormat: BookFormat,
    settingsRepo: SettingsRepository,
    comicSettings: ComicSettings,
    rflSettings: RflSettings,
    animationSettings: AnimationSettings,
    pdfSettings: PdfSettings,
    djvuSettings: DjvuSettings,
    xpsSettings: XpsSettings,
    svgSettings: SvgSettings,
    audioSettings: AudioSettings,
    toolbarSettings: ToolbarSettings,
    securitySettings: SecuritySettings,
    librarySettings: LibrarySettings,
    onSettingsApplied: () -> Unit,
    onTriggerPdfReflow: () -> Unit,
    onImportDictionary: () -> Unit,
    onPickFontsFolder: () -> Unit,
    onImportWallpaper: () -> Unit,
    onApplyWallpaperPreset: (WallpaperPreset, WallpaperApplyAction) -> Unit,
    onApplyCustomWallpaper: (String, WallpaperApplyAction) -> Unit,
    onDismiss: () -> Unit
) {
    val defaultTab = when (activeCategory) {
        ViewerCategory.COMIC -> SettingsFragmentTab.COMIC
        ViewerCategory.REFLOWABLE -> SettingsFragmentTab.RFL
        ViewerCategory.FXL -> SettingsFragmentTab.FXL
        ViewerCategory.AUDIO -> SettingsFragmentTab.AUDIO
    }
    var currentTab by remember(activeCategory) { mutableStateOf(defaultTab) }
    val scope = rememberCoroutineScope()

    // Debounced RFL updates to avoid spamming repo/apply on every slider tick
    val rflDebounceScope = rememberCoroutineScope()
    var rflDebounceJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val debouncedRflUpdate: ((RflSettings) -> RflSettings) -> Unit = remember(settingsRepo) {
        { transform ->
            rflDebounceJob?.cancel()
            rflDebounceJob = rflDebounceScope.launch {
                kotlinx.coroutines.delay(220)
                settingsRepo.updateRflSettings(transform)
                onSettingsApplied()
            }
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.62f) // Identical fixed height across all tabs regardless of contents
            .testTag("reader_settings_sheet"),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Reader Settings",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close settings")
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SettingsFragmentTab.entries.forEach { tab ->
                    KrazyUnderlinedTab(
                        label = tab.label,
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        modifier = Modifier.testTag("settings_tab_${tab.name.lowercase()}")
                    )
                }
            }
            HorizontalDivider()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (currentTab) {
                    SettingsFragmentTab.RFL -> RflSettingsFragment(
                        rfl = rflSettings,
                        onUpdate = debouncedRflUpdate,
                        onImportDictionary = onImportDictionary,
                        onPickFontsFolder = onPickFontsFolder
                    )
                    SettingsFragmentTab.FXL -> FxlSettingsFragment(
                        activeFormat = activeFormat,
                        pdf = pdfSettings,
                        djvu = djvuSettings,
                        xps = xpsSettings,
                        svg = svgSettings,
                        toolbar = toolbarSettings,
                        onUpdatePdf = { t -> scope.launch { settingsRepo.updatePdfSettings(t); onSettingsApplied() } },
                        onUpdateDjvu = { t -> scope.launch { settingsRepo.updateDjvuSettings(t); onSettingsApplied() } },
                        onUpdateXps = { t -> scope.launch { settingsRepo.updateXpsSettings(t); onSettingsApplied() } },
                        onUpdateSvg = { t -> scope.launch { settingsRepo.updateSvgSettings(t); onSettingsApplied() } },
                        onUpdateToolbar = { t -> scope.launch { settingsRepo.updateToolbarSettings(t); onSettingsApplied() } },
                        onTriggerPdfReflow = onTriggerPdfReflow
                    )
                    SettingsFragmentTab.COMIC -> ComicSettingsFragment(
                        comic = comicSettings,
                        toolbar = toolbarSettings,
                        onUpdate = { t -> scope.launch { settingsRepo.updateComicSettings(t); onSettingsApplied() } },
                        onUpdateToolbar = { t -> scope.launch { settingsRepo.updateToolbarSettings(t); onSettingsApplied() } }
                    )
                    SettingsFragmentTab.AUDIO -> AudioSettingsFragment(
                        audio = audioSettings,
                        onUpdate = { t -> scope.launch { settingsRepo.updateAudioSettings(t); onSettingsApplied() } }
                    )
                    SettingsFragmentTab.PAGE -> PageAppearanceAndAnimationFragment(
                        animation = animationSettings,
                        toolbar = toolbarSettings,
                        rfl = rflSettings,
                        librarySettings = librarySettings,
                        onUpdateAnimation = { t ->
                            scope.launch {
                                settingsRepo.updateAnimationSettings(t)
                                onSettingsApplied()
                            }
                        },
                        onUpdateToolbar = { t ->
                            scope.launch {
                                settingsRepo.updateToolbarSettings(t)
                                onSettingsApplied()
                            }
                        },
                        onImportWallpaper = onImportWallpaper,
                        onApplyWallpaperPreset = onApplyWallpaperPreset,
                        onApplyCustomWallpaper = onApplyCustomWallpaper
                    )
                    SettingsFragmentTab.SECURITY -> SecuritySettingsFragment(
                        security = securitySettings,
                        onUpdate = { t -> scope.launch { settingsRepo.updateSecuritySettings(t); onSettingsApplied() } }
                    )
                }
            }
        }
    }
}

@Composable
private fun RflSettingsFragment(
    rfl: RflSettings,
    onUpdate: ((RflSettings) -> RflSettings) -> Unit,
    onImportDictionary: () -> Unit,
    onPickFontsFolder: () -> Unit
) {
    val context = LocalContext.current
    val customFonts = remember(rfl.fontsFolderPath, context) {
        ReflowableBookEngine.discoverCustomFonts(context, rfl.fontsFolderPath)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Typography", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(
            if (rfl.fontFace.useBookValue) "Book" else "User",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Switch(
            checked = rfl.fontFace.useBookValue,
            onCheckedChange = { b -> onUpdate { it.copy(fontFace = it.fontFace.copy(useBookValue = b)) } },
            modifier = Modifier.testTag("rfl_usebook_font_face")
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RflFontFace.entries.forEach { face ->
            KrazyOutlinedChip(
                label = face.label,
                selected = rfl.fontFace.effective() == face,
                onClick = {
                    onUpdate {
                        it.copy(fontFace = it.fontFace.copy(useBookValue = false, userValue = face))
                    }
                },
                enabled = !rfl.fontFace.useBookValue
            )
        }
    }

    // Fonts Folder Browser & Discovered Fonts (TTF/OTF/TTC/OTC/WOFF/WOFF2/EOT)
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Custom Fonts Folder", style = MaterialTheme.typography.labelLarge)
                    Text(
                        rfl.fontsFolderPath.ifBlank { "No folder mounted" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = onPickFontsFolder,
                    modifier = Modifier.testTag("pick_fonts_folder_button")
                ) {
                    Text("Folder")
                }
            }
            if (customFonts.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    customFonts.forEach { font ->
                        val selected = rfl.fontFace.effective() == RflFontFace.CUSTOM_FOLDER &&
                            rfl.customFontPath == font.filePath
                        KrazyOutlinedChip(
                            label = font.displayName,
                            selected = selected,
                            onClick = {
                                onUpdate {
                                    it.copy(
                                        fontFace = it.fontFace.copy(useBookValue = false, userValue = RflFontFace.CUSTOM_FOLDER),
                                        customFontFamily = font.displayName,
                                        customFontPath = font.filePath
                                    )
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    RflSliderRow(
        label = "Font Size",
        unit = "em",
        setting = rfl.fontSizeEm,
        range = 0.7f..2.2f,
        onValueChange = { v -> onUpdate { it.copy(fontSizeEm = it.fontSizeEm.copy(useBookValue = false, userValue = v)) } },
        useBookValue = rfl.fontSizeEm.useBookValue,
        onUseBookValueChange = { b -> onUpdate { it.copy(fontSizeEm = it.fontSizeEm.copy(useBookValue = b)) } }
    )
    RflSliderRow(
        label = "Line Height",
        unit = "em",
        setting = rfl.lineHeightEm,
        range = 1.1f..2.4f,
        onValueChange = { v -> onUpdate { it.copy(lineHeightEm = it.lineHeightEm.copy(useBookValue = false, userValue = v)) } },
        useBookValue = rfl.lineHeightEm.useBookValue,
        onUseBookValueChange = { b -> onUpdate { it.copy(lineHeightEm = it.lineHeightEm.copy(useBookValue = b)) } }
    )
    RflSliderRow(
        label = "Paragraph Spacing",
        unit = "em",
        setting = rfl.paragraphSpacingEm,
        range = 0.0f..2.0f,
        onValueChange = { v -> onUpdate { it.copy(paragraphSpacingEm = it.paragraphSpacingEm.copy(useBookValue = false, userValue = v)) } },
        useBookValue = rfl.paragraphSpacingEm.useBookValue,
        onUseBookValueChange = { b -> onUpdate { it.copy(paragraphSpacingEm = it.paragraphSpacingEm.copy(useBookValue = b)) } }
    )
    RflSliderRow(
        label = "Paragraph Indent",
        unit = "em",
        setting = rfl.paragraphIndentEm,
        range = 0.0f..3.0f,
        onValueChange = { v -> onUpdate { it.copy(paragraphIndentEm = it.paragraphIndentEm.copy(useBookValue = false, userValue = v)) } },
        useBookValue = rfl.paragraphIndentEm.useBookValue,
        onUseBookValueChange = { b -> onUpdate { it.copy(paragraphIndentEm = it.paragraphIndentEm.copy(useBookValue = b)) } }
    )

    Text("Hyphenation", style = MaterialTheme.typography.titleSmall)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HyphenationMode.entries.forEach { mode ->
            KrazyOutlinedChip(
                label = mode.label,
                selected = rfl.effectiveHyphenationMode() == mode,
                onClick = {
                    onUpdate {
                        it.copy(
                            hyphenationMode = mode,
                            hyphenation = mode != HyphenationMode.OFF
                        )
                    }
                },
                modifier = Modifier.testTag("rfl_hyphen_${mode.name.lowercase()}")
            )
        }
        Spacer(Modifier.weight(1f))
        OutlinedTextField(
            value = rfl.hyphenationLanguage,
            onValueChange = { lang -> onUpdate { it.copy(hyphenationLanguage = lang.take(8)) } },
            label = { Text("Lang") },
            singleLine = true,
            modifier = Modifier.width(84.dp)
        )
    }

    HorizontalDivider()
    Text("Margins (rem)", style = MaterialTheme.typography.titleMedium)
    ToggleRow(
        label = "Sync Opposite Margins",
        checked = rfl.syncOppositeMargins,
        testTag = "sync_opposite_margins_switch",
        onCheckedChange = { sync -> onUpdate { it.copy(syncOppositeMargins = sync) } }
    )

    if (rfl.syncOppositeMargins) {
        RflSliderRow(
            label = "Top / Bottom Margin",
            unit = "rem",
            setting = rfl.marginTopRem,
            range = 0.25f..4.0f,
            onValueChange = { v ->
                onUpdate {
                    it.copy(
                        marginTopRem = it.marginTopRem.copy(useBookValue = false, userValue = v),
                        marginBottomRem = it.marginBottomRem.copy(useBookValue = false, userValue = v)
                    )
                }
            },
            useBookValue = rfl.marginTopRem.useBookValue,
            onUseBookValueChange = { b ->
                onUpdate {
                    it.copy(
                        marginTopRem = it.marginTopRem.copy(useBookValue = b),
                        marginBottomRem = it.marginBottomRem.copy(useBookValue = b)
                    )
                }
            }
        )
        RflSliderRow(
            label = "Left / Right Margin",
            unit = "rem",
            setting = rfl.marginLeftRem,
            range = 0.25f..4.0f,
            onValueChange = { v ->
                onUpdate {
                    it.copy(
                        marginLeftRem = it.marginLeftRem.copy(useBookValue = false, userValue = v),
                        marginRightRem = it.marginRightRem.copy(useBookValue = false, userValue = v)
                    )
                }
            },
            useBookValue = rfl.marginLeftRem.useBookValue,
            onUseBookValueChange = { b ->
                onUpdate {
                    it.copy(
                        marginLeftRem = it.marginLeftRem.copy(useBookValue = b),
                        marginRightRem = it.marginRightRem.copy(useBookValue = b)
                    )
                }
            }
        )
    } else {
        RflSliderRow(
            label = "Top Margin",
            unit = "rem",
            setting = rfl.marginTopRem,
            range = 0.25f..4.0f,
            onValueChange = { v -> onUpdate { it.copy(marginTopRem = it.marginTopRem.copy(useBookValue = false, userValue = v)) } },
            useBookValue = rfl.marginTopRem.useBookValue,
            onUseBookValueChange = { b -> onUpdate { it.copy(marginTopRem = it.marginTopRem.copy(useBookValue = b)) } }
        )
        RflSliderRow(
            label = "Bottom Margin",
            unit = "rem",
            setting = rfl.marginBottomRem,
            range = 0.25f..4.0f,
            onValueChange = { v -> onUpdate { it.copy(marginBottomRem = it.marginBottomRem.copy(useBookValue = false, userValue = v)) } },
            useBookValue = rfl.marginBottomRem.useBookValue,
            onUseBookValueChange = { b -> onUpdate { it.copy(marginBottomRem = it.marginBottomRem.copy(useBookValue = b)) } }
        )
        RflSliderRow(
            label = "Left Margin",
            unit = "rem",
            setting = rfl.marginLeftRem,
            range = 0.25f..4.0f,
            onValueChange = { v -> onUpdate { it.copy(marginLeftRem = it.marginLeftRem.copy(useBookValue = false, userValue = v)) } },
            useBookValue = rfl.marginLeftRem.useBookValue,
            onUseBookValueChange = { b -> onUpdate { it.copy(marginLeftRem = it.marginLeftRem.copy(useBookValue = b)) } }
        )
        RflSliderRow(
            label = "Right Margin",
            unit = "rem",
            setting = rfl.marginRightRem,
            range = 0.25f..4.0f,
            onValueChange = { v -> onUpdate { it.copy(marginRightRem = it.marginRightRem.copy(useBookValue = false, userValue = v)) } },
            useBookValue = rfl.marginRightRem.useBookValue,
            onUseBookValueChange = { b -> onUpdate { it.copy(marginRightRem = it.marginRightRem.copy(useBookValue = b)) } }
        )
    }

    HorizontalDivider()
    Text("Page Layout", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        KrazyOutlinedChip(
            label = "Page",
            selected = rfl.displayMode == RflDisplayMode.PAGE,
            onClick = { onUpdate { it.copy(displayMode = RflDisplayMode.PAGE) } }
        )
        KrazyOutlinedChip(
            label = "Scroll",
            selected = rfl.displayMode == RflDisplayMode.SCROLL,
            onClick = { onUpdate { it.copy(displayMode = RflDisplayMode.SCROLL) } }
        )
        KrazyOutlinedChip(
            label = "1 Col",
            selected = rfl.columns == 1,
            onClick = { onUpdate { it.copy(columns = 1) } }
        )
        KrazyOutlinedChip(
            label = "2 Col",
            selected = rfl.columns == 2,
            onClick = { onUpdate { it.copy(columns = 2) } }
        )
    }

    if (rfl.displayMode == RflDisplayMode.SCROLL) {
        ToggleRow(
            label = "Viewport Page Breaks",
            checked = rfl.scrollPageBreaks,
            onCheckedChange = { v -> onUpdate { it.copy(scrollPageBreaks = v) } }
        )
    }
}

@Composable
private fun RflSliderRow(
    label: String,
    unit: String,
    setting: SettingValue<Float>,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    useBookValue: Boolean,
    onUseBookValueChange: (Boolean) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "$label: ${String.format(Locale.US, "%.2f", setting.effective())} $unit",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                if (useBookValue) "Book" else "User",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Switch(
                checked = useBookValue,
                onCheckedChange = onUseBookValueChange,
                modifier = Modifier.testTag("rfl_usebook_${label.lowercase().replace(' ', '_')}")
            )
        }
        Slider(
            value = setting.effective().coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            enabled = !useBookValue
        )
    }
}

/**
 * Unified PAGE Tab combining Wallpaper/Background Tiles, Contrast & Eye Comfort,
 * App Theme Palette, OpenGL Page Turn Animation, Turn Sensitivity, and Bottom Bar Visibility.
 */
@Composable
private fun PageAppearanceAndAnimationFragment(
    animation: AnimationSettings,
    toolbar: ToolbarSettings,
    rfl: RflSettings,
    librarySettings: LibrarySettings,
    onUpdateAnimation: ((AnimationSettings) -> AnimationSettings) -> Unit,
    onUpdateToolbar: ((ToolbarSettings) -> ToolbarSettings) -> Unit,
    onImportWallpaper: () -> Unit,
    onApplyWallpaperPreset: (WallpaperPreset, WallpaperApplyAction) -> Unit,
    onApplyCustomWallpaper: (String, WallpaperApplyAction) -> Unit
) {
    Text("Wallpapers & Surface", style = MaterialTheme.typography.titleMedium)
    WallpaperTileGridPicker(
        selectedPresetId = rfl.wallpaperPresetId.ifBlank { "dusk" },
        activeCustomUri = rfl.wallpaperCustomUri,
        customWallpaperUris = librarySettings.customWallpaperUris,
        menuOnLeft = toolbar.wallpaperMenuOnLeft,
        onApplyPreset = onApplyWallpaperPreset,
        onApplyCustomUri = onApplyCustomWallpaper,
        onImportWallpaper = onImportWallpaper
    )

    ToggleRow(
        label = "Wallpaper Menu on Left Corner",
        checked = toolbar.wallpaperMenuOnLeft,
        testTag = "wallpaper_menu_left_switch",
        onCheckedChange = { left -> onUpdateToolbar { it.copy(wallpaperMenuOnLeft = left) } }
    )

    HorizontalDivider()
    Text("Contrast & Eye Comfort (HSL)", style = MaterialTheme.typography.titleMedium)
    val maxContrast = if (toolbar.eyeComfortMode) 11.0f else 14.0f
    Text(
        "Target Contrast: ${String.format(Locale.US, "%.1f", toolbar.contrastRatio.coerceIn(4.5f, maxContrast))}:1",
        style = MaterialTheme.typography.bodyMedium
    )
    Slider(
        value = toolbar.contrastRatio.coerceIn(4.5f, maxContrast),
        onValueChange = { v -> onUpdateToolbar { it.copy(contrastRatio = v) } },
        valueRange = 4.5f..14.0f,
        modifier = Modifier.testTag("page_contrast_slider")
    )
    ToggleRow(
        label = "Eye Comfort Mode (Soften #FFF/#000 & Cap ~11:1)",
        checked = toolbar.eyeComfortMode,
        testTag = "eye_comfort_switch",
        onCheckedChange = { v -> onUpdateToolbar { it.copy(eyeComfortMode = v) } }
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        listOf(
            ToolbarAppearanceMode.DEVICE to "Default Blue/Black/White",
            ToolbarAppearanceMode.CUSTOM_PALETTE to "Custom Palette",
            ToolbarAppearanceMode.SYNC_VIEWER_BG to "Sync Viewer BG"
        ).forEach { (mode, lbl) ->
            KrazyOutlinedChip(
                label = lbl,
                selected = toolbar.appearanceMode == mode,
                onClick = { onUpdateToolbar { it.copy(appearanceMode = mode) } }
            )
        }
    }

    if (toolbar.appearanceMode == ToolbarAppearanceMode.CUSTOM_PALETTE) {
        val rawSurface = Color(toolbar.customSurfaceHex)
        val surfaceColor = if (toolbar.eyeComfortMode) {
            ContrastAndTexture.softenSurfaceForEyeComfort(rawSurface)
        } else rawSurface
        val safeTextColor = ContrastAndTexture.enforceContrastHsl(
            Color(toolbar.customTextHex),
            surfaceColor,
            toolbar.contrastRatio,
            toolbar.eyeComfortMode
        )
        val ratioLabel = ContrastAndTexture.formatContrastRatio(safeTextColor, surfaceColor)

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = surfaceColor,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("theme_contrast_badge")
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "Live Ink Sample",
                    color = safeTextColor,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "Contrast $ratioLabel",
                    color = safeTextColor,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }

        Text("Surface", style = MaterialTheme.typography.labelMedium)
        val surfaceSwatches = listOf(0xFFFFFFFFL, 0xFFF8FAFC, 0xFFEFF6FFL, 0xFF0F172AL, 0xFF0B0F17L)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            surfaceSwatches.forEach { hex ->
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(hex))
                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                        .clickable { onUpdateToolbar { it.copy(customSurfaceHex = hex) } }
                )
            }
        }

        Text("Ink & Primary", style = MaterialTheme.typography.labelMedium)
        val textSwatches = listOf(0xFF0B57D0L, 0xFF1E3A8AL, 0xFF111827L, 0xFF0F766EL, 0xFF90CAF9L, 0xFFFFFFFFL)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            textSwatches.forEach { hex ->
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(hex))
                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                        .clickable { onUpdateToolbar { it.copy(customTextHex = hex, customPrimaryHex = hex) } }
                )
            }
        }

        Text("Accent", style = MaterialTheme.typography.labelMedium)
        val accentSwatches = listOf(0xFF000000L, 0xFF0B57D0L, 0xFF1E293BL, 0xFF0F766EL, 0xFF475569L)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            accentSwatches.forEach { hex ->
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(hex))
                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                        .clickable { onUpdateToolbar { it.copy(customAccentHex = hex) } }
                )
            }
        }
    }

    HorizontalDivider()
    Text("Page Turn Animation", style = MaterialTheme.typography.titleMedium)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PageTurnAnimation.entries.forEach { anim ->
            KrazyOutlinedChip(
                label = anim.label,
                selected = animation.pageTurnAnimation == anim,
                onClick = { onUpdateAnimation { it.copy(pageTurnAnimation = anim) } },
                modifier = Modifier.testTag("anim_option_${anim.name.lowercase()}")
            )
        }
    }

    if (animation.pageTurnAnimation == PageTurnAnimation.CURL) {
        ToggleRow(
            label = "OpenGL ES 2.0 Wrinkle Mesh",
            checked = animation.enableWrinkleMesh,
            testTag = "anim_wrinkle_switch",
            onCheckedChange = { v -> onUpdateAnimation { it.copy(enableWrinkleMesh = v) } }
        )
        Text("Mesh Control Points", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(128, 192, 256).forEach { pts ->
                KrazyOutlinedChip(
                    label = "$pts pts",
                    selected = animation.meshPoints == pts,
                    onClick = { onUpdateAnimation { it.copy(meshPoints = pts) } }
                )
            }
        }
    }

    Text("Turn Duration: ${animation.durationMs} ms")
    Slider(
        value = animation.durationMs.toFloat(),
        onValueChange = { v -> onUpdateAnimation { it.copy(durationMs = v.toInt().coerceIn(200, 700)) } },
        valueRange = 200f..700f
    )

    HorizontalDivider()
    Text("Turn Gestures & Sensitivity", style = MaterialTheme.typography.titleMedium)
    PageTurnControlToggles(toolbar = toolbar, onUpdateToolbar = onUpdateToolbar)
    Text("Tap Edge Zone Width: ${(toolbar.tapZoneWidthFraction * 100).toInt()}%")
    Slider(
        value = toolbar.tapZoneWidthFraction.coerceIn(0.15f, 0.40f),
        onValueChange = { v -> onUpdateToolbar { it.copy(tapZoneWidthFraction = v) } },
        valueRange = 0.15f..0.40f
    )
    Text("Swipe Distance Threshold: ${toolbar.swipeThresholdDp.toInt()} dp")
    Slider(
        value = toolbar.swipeThresholdDp.coerceIn(24f, 160f),
        onValueChange = { v -> onUpdateToolbar { it.copy(swipeThresholdDp = v) } },
        valueRange = 24f..160f
    )
    Text("Fling Velocity Threshold: ${toolbar.flingVelocityThreshold.toInt()} px/s")
    Slider(
        value = toolbar.flingVelocityThreshold.coerceIn(300f, 2400f),
        onValueChange = { v -> onUpdateToolbar { it.copy(flingVelocityThreshold = v) } },
        valueRange = 300f..2400f
    )

    HorizontalDivider()
    Text("Toolbar Visibility & Sizes", style = MaterialTheme.typography.titleMedium)
    Text("Icon Size: ${toolbar.iconSizeDp} dp")
    Slider(
        value = toolbar.iconSizeDp.toFloat(),
        onValueChange = { v -> onUpdateToolbar { it.copy(iconSizeDp = v.toInt()) } },
        valueRange = 18f..36f
    )
    Text("Base Font Size: ${toolbar.baseFontSizeSp.toInt()} sp")
    Slider(
        value = toolbar.baseFontSizeSp,
        onValueChange = { v -> onUpdateToolbar { it.copy(baseFontSizeSp = v) } },
        valueRange = 10f..20f
    )

    ToggleRow("Show KMC Button", toolbar.showKmcButton) { v -> onUpdateToolbar { it.copy(showKmcButton = v) } }
    ToggleRow("Show TTS Button", toolbar.showTtsButton) { v -> onUpdateToolbar { it.copy(showTtsButton = v) } }
    ToggleRow("Show TOC Button", toolbar.showTocButton) { v -> onUpdateToolbar { it.copy(showTocButton = v) } }
    ToggleRow("Show Books Button", toolbar.showLibraryButton) { v -> onUpdateToolbar { it.copy(showLibraryButton = v) } }
    ToggleRow("Show Companion Button", toolbar.showCompanionButton) { v -> onUpdateToolbar { it.copy(showCompanionButton = v) } }
    ToggleRow("Show Settings Button", toolbar.showSettingsButton) { v -> onUpdateToolbar { it.copy(showSettingsButton = v) } }

    if (!toolbar.showTocButton) {
        Text(
            "Chapter Readout Bump: ${String.format(Locale.US, "%.1f", toolbar.effectiveChapterReadoutSp())} sp",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
        )
        Slider(
            value = toolbar.tocBumpStepIndex.toFloat(),
            onValueChange = { v -> onUpdateToolbar { it.copy(tocBumpStepIndex = v.toInt()) } },
            valueRange = 0f..20f,
            steps = 19
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TocViewMode.entries.forEach { m ->
            KrazyOutlinedChip(
                label = "TOC ${m.name}",
                selected = toolbar.tocViewMode == m,
                onClick = { onUpdateToolbar { it.copy(tocViewMode = m) } }
            )
        }
    }
    Text("TOC List Size: ${toolbar.tocListItemSizeDp} dp")
    Slider(
        value = toolbar.tocListItemSizeDp.toFloat(),
        onValueChange = { v -> onUpdateToolbar { it.copy(tocListItemSizeDp = v.toInt()) } },
        valueRange = 44f..96f
    )
    Text("TOC Grid Item Size: ${toolbar.tocGridItemSizeDp} dp")
    Slider(
        value = toolbar.tocGridItemSizeDp.toFloat(),
        onValueChange = { v -> onUpdateToolbar { it.copy(tocGridItemSizeDp = v.toInt()) } },
        valueRange = 96f..220f
    )
}

@Composable
private fun FxlSettingsFragment(
    activeFormat: BookFormat,
    pdf: PdfSettings,
    djvu: DjvuSettings,
    xps: XpsSettings,
    svg: SvgSettings,
    toolbar: ToolbarSettings,
    onUpdatePdf: ((PdfSettings) -> PdfSettings) -> Unit,
    onUpdateDjvu: ((DjvuSettings) -> DjvuSettings) -> Unit,
    onUpdateXps: ((XpsSettings) -> XpsSettings) -> Unit,
    onUpdateSvg: ((SvgSettings) -> SvgSettings) -> Unit,
    onUpdateToolbar: ((ToolbarSettings) -> ToolbarSettings) -> Unit,
    onTriggerPdfReflow: () -> Unit
) {
    var selectedSub by remember(activeFormat) {
        mutableStateOf(
            when (activeFormat) {
                BookFormat.DJVU -> BookFormat.DJVU
                BookFormat.XPS -> BookFormat.XPS
                BookFormat.SVG -> BookFormat.SVG
                else -> BookFormat.PDF
            }
        )
    }

    PageTurnControlToggles(toolbar = toolbar, onUpdateToolbar = onUpdateToolbar)
    HorizontalDivider()

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(BookFormat.PDF, BookFormat.DJVU, BookFormat.XPS, BookFormat.SVG).forEach { fmt ->
            KrazyOutlinedChip(
                label = fmt.displayLabel,
                selected = selectedSub == fmt,
                onClick = { selectedSub = fmt }
            )
        }
    }

    when (selectedSub) {
        BookFormat.PDF -> {
            ToggleRow("Two-Page Mode", pdf.twoPageMode) { v -> onUpdatePdf { it.copy(twoPageMode = v) } }
            ToggleRow("Skip Cover in Two-Page", pdf.skipCoverInTwoPage) { v -> onUpdatePdf { it.copy(skipCoverInTwoPage = v) } }
            ToggleRow("Zoom Lock (PDF)", pdf.zoomLock) { v -> onUpdatePdf { it.copy(zoomLock = v) } }
            ToggleRow("High-Res Rendering", pdf.highResRendering) { v -> onUpdatePdf { it.copy(highResRendering = v) } }
            ToggleRow("Invert Raster in Night Mode", pdf.invertRasterInNightMode) { v ->
                onUpdatePdf { it.copy(invertRasterInNightMode = v) }
            }
            ToggleRow("Tint Pages with App Theme", pdf.tintWithTheme) { v ->
                onUpdatePdf { it.copy(tintWithTheme = v) }
            }
            Button(
                onClick = onTriggerPdfReflow,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pdf_reflow_button")
            ) {
                Text("Reflow PDF as Temporary EPUB")
            }
        }
        BookFormat.DJVU -> {
            ToggleRow("Two-Page Mode", djvu.twoPageMode) { v -> onUpdateDjvu { it.copy(twoPageMode = v) } }
            ToggleRow("Skip Cover in Two-Page", djvu.skipCoverInTwoPage) { v -> onUpdateDjvu { it.copy(skipCoverInTwoPage = v) } }
            ToggleRow("Zoom Lock (DjVu)", djvu.zoomLock) { v -> onUpdateDjvu { it.copy(zoomLock = v) } }
            ToggleRow("Invert Raster in Night Mode", djvu.invertRasterInNightMode) { v ->
                onUpdateDjvu { it.copy(invertRasterInNightMode = v) }
            }
            ToggleRow("Tint Pages with App Theme", djvu.tintWithTheme) { v ->
                onUpdateDjvu { it.copy(tintWithTheme = v) }
            }
        }
        BookFormat.XPS -> {
            ToggleRow("Two-Page Mode", xps.twoPageMode) { v -> onUpdateXps { it.copy(twoPageMode = v) } }
            ToggleRow("Skip Cover in Two-Page", xps.skipCoverInTwoPage) { v -> onUpdateXps { it.copy(skipCoverInTwoPage = v) } }
            ToggleRow("Zoom Lock (XPS)", xps.zoomLock) { v -> onUpdateXps { it.copy(zoomLock = v) } }
            ToggleRow("High-Res Rendering", xps.highResRendering) { v -> onUpdateXps { it.copy(highResRendering = v) } }
            ToggleRow("Invert Raster in Night Mode", xps.invertRasterInNightMode) { v ->
                onUpdateXps { it.copy(invertRasterInNightMode = v) }
            }
            ToggleRow("Tint Pages with App Theme", xps.tintWithTheme) { v ->
                onUpdateXps { it.copy(tintWithTheme = v) }
            }
        }
        BookFormat.SVG -> {
            ToggleRow("Two-Page Mode", svg.twoPageMode) { v -> onUpdateSvg { it.copy(twoPageMode = v) } }
            ToggleRow("Zoom Lock (SVG)", svg.zoomLock) { v -> onUpdateSvg { it.copy(zoomLock = v) } }
            ToggleRow("SVG Text Selection", svg.enableTextSelection) { v -> onUpdateSvg { it.copy(enableTextSelection = v) } }
            ToggleRow("Invert Raster in Night Mode", svg.invertRasterInNightMode) { v ->
                onUpdateSvg { it.copy(invertRasterInNightMode = v) }
            }
            ToggleRow("Tint Pages with App Theme", svg.tintWithTheme) { v ->
                onUpdateSvg { it.copy(tintWithTheme = v) }
            }
        }
        else -> Unit
    }
}

@Composable
private fun ComicSettingsFragment(
    comic: ComicSettings,
    toolbar: ToolbarSettings,
    onUpdate: ((ComicSettings) -> ComicSettings) -> Unit,
    onUpdateToolbar: ((ToolbarSettings) -> ToolbarSettings) -> Unit
) {
    PageTurnControlToggles(toolbar = toolbar, onUpdateToolbar = onUpdateToolbar)
    HorizontalDivider()
    Text("Comic Layout & Color", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ComicLayoutMode.entries.forEach { mode ->
            KrazyOutlinedChip(
                label = mode.name.replace('_', ' '),
                selected = comic.layoutMode == mode,
                onClick = { onUpdate { it.copy(layoutMode = mode) } }
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PageDirection.entries.forEach { dir ->
            KrazyOutlinedChip(
                label = dir.name,
                selected = comic.direction == dir,
                onClick = { onUpdate { it.copy(direction = dir) } }
            )
        }
    }
    ToggleRow("Skip Cover in Two-Page", comic.skipCoverInTwoPage) { v -> onUpdate { it.copy(skipCoverInTwoPage = v) } }
    ToggleRow("Zoom Lock", comic.zoomLock) { v -> onUpdate { it.copy(zoomLock = v) } }
    ToggleRow("Tint Artwork with App Theme", comic.tintWithTheme) { v -> onUpdate { it.copy(tintWithTheme = v) } }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            ComicColorMode.COLOR to "Color",
            ComicColorMode.BLACK_AND_WHITE to "B/W",
            ComicColorMode.THEMED_80 to "Themed 80%"
        ).forEach { (cm, lbl) ->
            KrazyOutlinedChip(
                label = lbl,
                selected = comic.colorMode == cm,
                onClick = { onUpdate { it.copy(colorMode = cm) } },
                modifier = Modifier.testTag("comic_color_${cm.name.lowercase()}")
            )
        }
    }
}

@Composable
private fun AudioSettingsFragment(
    audio: AudioSettings,
    onUpdate: ((AudioSettings) -> AudioSettings) -> Unit
) {
    Text("Playback Speed: ${String.format(Locale.US, "%.2fx", audio.playbackSpeed)}")
    Slider(
        value = audio.playbackSpeed,
        onValueChange = { v -> onUpdate { it.copy(playbackSpeed = v) } },
        valueRange = 0.5f..2.5f
    )
    Text("Skip / Revert Granularity", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AudioSkipUnit.entries.forEach { unit ->
            KrazyOutlinedChip(
                label = unit.name,
                selected = audio.skipUnit == unit,
                onClick = { onUpdate { it.copy(skipUnit = unit) } }
            )
        }
    }
}

@Composable
private fun SecuritySettingsFragment(
    security: SecuritySettings,
    onUpdate: ((SecuritySettings) -> SecuritySettings) -> Unit
) {
    var newPin by remember { mutableStateOf("") }
    var genLength by remember { mutableIntStateOf(24) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var passwordActive by remember(security.passwordEnabled) {
        mutableStateOf(security.passwordEnabled)
    }
    val scope = rememberCoroutineScope()

    ToggleRow("Allow Book JavaScript", security.allowBookJs) { v ->
        onUpdate { it.copy(allowBookJs = v) }
    }
    ToggleRow("Enable Biometric Unlock", security.biometricEnabled) { v ->
        onUpdate { it.copy(biometricEnabled = v) }
    }

    HorizontalDivider()
    Text("Startup Password (Argon2id)", style = MaterialTheme.typography.titleSmall)

    if (passwordActive) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Status: Startup Password Active (Argon2id secured)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text("To change your password, enter a new password below and click Update. To remove security entirely, click Disable.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    } else {
        Text("Status: No startup password set. App is open without lock prompt.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        OutlinedTextField(
            value = newPin,
            onValueChange = { newPin = it },
            label = { Text(if (passwordActive) "New Password" else "Password") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier
                .weight(1f)
                .testTag("security_password_input")
        )
        KrazyTooltipIconButton(
            tooltip = "Generate strong random password ($genLength chars)",
            onClick = {
                val chars = SecurityManager.generateRandomPassword(genLength)
                newPin = String(chars)
                chars.fill('\u0000')
                statusMsg = "Generated $genLength-char password"
            },
            modifier = Modifier.testTag("security_generate_password_button")
        ) {
            Icon(Icons.Default.Casino, contentDescription = "Generate Random Password", tint = MaterialTheme.colorScheme.primary)
        }
    }

    Text("Generated Password Length: $genLength chars (16–256)", style = MaterialTheme.typography.labelMedium)
    Slider(
        value = genLength.toFloat(),
        onValueChange = { genLength = it.toInt().coerceIn(16, 256) },
        valueRange = 16f..256f,
        modifier = Modifier.testTag("security_gen_length_slider")
    )

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            enabled = newPin.length >= 4 && !isBusy,
            onClick = {
                val candidate = newPin
                isBusy = true
                statusMsg = "Hashing password…"
                scope.launch {
                    val res = runCatching {
                        withContext(Dispatchers.Default) {
                            val chars = candidate.toCharArray()
                            try {
                                SecurityManager.hashPasswordArgon2id(chars)
                            } finally {
                                chars.fill('\u0000')
                            }
                        }
                    }
                    res.onSuccess { hash ->
                        onUpdate {
                            it.copy(
                                passwordEnabled = true,
                                passwordHashBase64 = hash.hashBase64,
                                saltBase64 = hash.saltBase64,
                                argon2MemoryKiB = hash.memoryKiB
                            )
                        }
                        passwordActive = true
                        newPin = ""
                        statusMsg = "Password hash saved & active (Argon2id)"
                    }.onFailure { err ->
                        statusMsg = "Could not set password: ${err.message ?: "unknown error"}"
                    }
                    isBusy = false
                }
            }
        ) {
            Text(
                when {
                    isBusy -> "Saving…"
                    passwordActive -> "Update Password"
                    else -> "Enable Lock"
                }
            )
        }
        if (passwordActive) {
            OutlinedButton(
                enabled = !isBusy,
                onClick = {
                    passwordActive = false
                    onUpdate {
                        it.copy(
                            passwordEnabled = false,
                            passwordHashBase64 = "",
                            saltBase64 = ""
                        )
                    }
                    statusMsg = "Startup password disabled"
                }
            ) {
                Text("Disable")
            }
        }
    }
    statusMsg?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = if (it.startsWith("Could not")) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun PageTurnControlToggles(
    toolbar: ToolbarSettings,
    onUpdateToolbar: ((ToolbarSettings) -> ToolbarSettings) -> Unit
) {
    ToggleRow(
        label = "Tap Edges to Turn Pages",
        checked = toolbar.tapToTurnPages,
        testTag = "toggle_tap_to_turn",
        onCheckedChange = { v -> onUpdateToolbar { it.copy(tapToTurnPages = v) } }
    )
    ToggleRow(
        label = "Swipe to Turn Pages",
        checked = toolbar.swipeToTurnPages,
        testTag = "toggle_swipe_to_turn",
        onCheckedChange = { v -> onUpdateToolbar { it.copy(swipeToTurnPages = v) } }
    )
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    testTag: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}
