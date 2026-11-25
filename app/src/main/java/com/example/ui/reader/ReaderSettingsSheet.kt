package com.example.ui.reader

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.preferences.SettingsRepository
import com.example.model.AudioSettings
import com.example.model.AudioSkipUnit
import com.example.model.BookFormat
import com.example.model.ComicColorMode
import com.example.model.ComicLayoutMode
import com.example.model.ComicSettings
import com.example.model.DjvuSettings
import com.example.model.PageDirection
import com.example.model.PageTurnAnimation
import com.example.model.PdfSettings
import com.example.model.RflBackgroundType
import com.example.model.RflDisplayMode
import com.example.model.RflFontFace
import com.example.model.RflSettings
import com.example.model.SecuritySettings
import com.example.model.SettingValue
import com.example.model.SvgSettings
import com.example.model.TocViewMode
import com.example.model.ToolbarAppearanceMode
import com.example.model.ToolbarSettings
import com.example.model.ViewerCategory
import com.example.model.XpsSettings
import com.example.services.security.SecurityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SettingsFragmentTab(val label: String) {
    RFL("RFL"),
    FXL("FXL"),
    COMIC("Comic"),
    AUDIO("Audio"),
    TOOLBAR("Toolbar & Appearance"),
    SECURITY("Security & Dict")
}

@Composable
fun ReaderSettingsSheet(
    activeCategory: ViewerCategory,
    activeFormat: BookFormat,
    settingsRepo: SettingsRepository,
    comicSettings: ComicSettings,
    rflSettings: RflSettings,
    pdfSettings: PdfSettings,
    djvuSettings: DjvuSettings,
    xpsSettings: XpsSettings,
    svgSettings: SvgSettings,
    audioSettings: AudioSettings,
    toolbarSettings: ToolbarSettings,
    securitySettings: SecuritySettings,
    onSettingsApplied: () -> Unit,
    onTriggerPdfReflow: () -> Unit,
    onImportDictionary: () -> Unit,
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

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.66f) // Identical fixed height across all tabs regardless of contents
            .testTag("reader_settings_sheet"),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        tonalElevation = 10.dp,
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

            // Separate RFL, FXL, Comic, Audio, Toolbar, Appearance (last in toolbar tabs), Security
            ScrollableTabRow(
                selectedTabIndex = SettingsFragmentTab.entries.indexOf(currentTab),
                edgePadding = 12.dp
            ) {
                SettingsFragmentTab.entries.forEach { tab ->
                    Tab(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        text = { Text(tab.label) },
                        modifier = Modifier.testTag("settings_tab_${tab.name.lowercase()}")
                    )
                }
            }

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
                        toolbar = toolbarSettings,
                        onUpdate = { transform ->
                            scope.launch {
                                settingsRepo.updateRflSettings(transform)
                                onSettingsApplied()
                            }
                        },
                        onUpdateToolbar = { t ->
                            scope.launch {
                                settingsRepo.updateToolbarSettings(t)
                                onSettingsApplied()
                            }
                        }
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
                    SettingsFragmentTab.TOOLBAR -> ToolbarAppearanceFragment(
                        toolbar = toolbarSettings,
                        onUpdate = { t -> scope.launch { settingsRepo.updateToolbarSettings(t); onSettingsApplied() } }
                    )
                    SettingsFragmentTab.SECURITY -> SecuritySettingsFragment(
                        security = securitySettings,
                        onUpdate = { t -> scope.launch { settingsRepo.updateSecuritySettings(t); onSettingsApplied() } },
                        onImportDictionary = onImportDictionary
                    )
                }
            }
        }
    }
}

@Composable
private fun RflSettingsFragment(
    rfl: RflSettings,
    toolbar: ToolbarSettings,
    onUpdate: ((RflSettings) -> RflSettings) -> Unit,
    onUpdateToolbar: ((ToolbarSettings) -> ToolbarSettings) -> Unit
) {
    Text("Page Turn Controls (Independent)", style = MaterialTheme.typography.titleMedium)
    PageTurnControlToggles(toolbar = toolbar, onUpdateToolbar = onUpdateToolbar)

    HorizontalDivider()
    Text("Typography & Animation — Per-Item Book vs User", style = MaterialTheme.typography.titleMedium)

    RflPerItemChipRow(
        label = "Font Face: ${rfl.fontFace.effective().label}",
        setting = rfl.fontFace,
        options = RflFontFace.entries,
        optionLabel = { it.label },
        onToggleBookValue = { useBook -> onUpdate { it.copy(fontFace = it.fontFace.copy(useBookValue = useBook)) } },
        onSelectOption = { f -> onUpdate { it.copy(fontFace = it.fontFace.copy(userValue = f)) } }
    )

    RflPerItemChipRow(
        label = "Page Turn Animation: ${rfl.pageTurnAnimation.effective().label}",
        setting = rfl.pageTurnAnimation,
        options = PageTurnAnimation.entries,
        optionLabel = { it.label },
        onToggleBookValue = { useBook -> onUpdate { it.copy(pageTurnAnimation = it.pageTurnAnimation.copy(useBookValue = useBook)) } },
        onSelectOption = { anim -> onUpdate { it.copy(pageTurnAnimation = it.pageTurnAnimation.copy(userValue = anim)) } }
    )

    RflPerItemSliderRow(
        label = "Font Size",
        unit = "em",
        setting = rfl.fontSizeEm,
        range = 0.7f..2.2f,
        onToggleBookValue = { useBook -> onUpdate { it.copy(fontSizeEm = it.fontSizeEm.copy(useBookValue = useBook)) } },
        onValueChange = { v -> onUpdate { it.copy(fontSizeEm = it.fontSizeEm.copy(userValue = v)) } }
    )
    RflPerItemSliderRow(
        label = "Line Height",
        unit = "em",
        setting = rfl.lineHeightEm,
        range = 1.1f..2.4f,
        onToggleBookValue = { useBook -> onUpdate { it.copy(lineHeightEm = it.lineHeightEm.copy(useBookValue = useBook)) } },
        onValueChange = { v -> onUpdate { it.copy(lineHeightEm = it.lineHeightEm.copy(userValue = v)) } }
    )
    RflPerItemSliderRow(
        label = "Paragraph Spacing",
        unit = "em",
        setting = rfl.paragraphSpacingEm,
        range = 0.0f..2.0f,
        onToggleBookValue = { useBook -> onUpdate { it.copy(paragraphSpacingEm = it.paragraphSpacingEm.copy(useBookValue = useBook)) } },
        onValueChange = { v -> onUpdate { it.copy(paragraphSpacingEm = it.paragraphSpacingEm.copy(userValue = v)) } }
    )
    RflPerItemSliderRow(
        label = "Paragraph Indent",
        unit = "em",
        setting = rfl.paragraphIndentEm,
        range = 0.0f..3.0f,
        onToggleBookValue = { useBook -> onUpdate { it.copy(paragraphIndentEm = it.paragraphIndentEm.copy(useBookValue = useBook)) } },
        onValueChange = { v -> onUpdate { it.copy(paragraphIndentEm = it.paragraphIndentEm.copy(userValue = v)) } }
    )

    HorizontalDivider()
    Text("Page Margins (rem) — Per-Item Book vs User", style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text("Sync Opposite Margins", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(
            checked = rfl.syncOppositeMargins,
            onCheckedChange = { sync -> onUpdate { it.copy(syncOppositeMargins = sync) } },
            modifier = Modifier.testTag("sync_opposite_margins_switch")
        )
    }

    if (rfl.syncOppositeMargins) {
        RflPerItemSliderRow(
            label = "Top / Bottom Margin",
            unit = "rem",
            setting = rfl.marginTopRem,
            range = 0.25f..4.0f,
            onToggleBookValue = { useBook ->
                onUpdate {
                    it.copy(
                        marginTopRem = it.marginTopRem.copy(useBookValue = useBook),
                        marginBottomRem = it.marginBottomRem.copy(useBookValue = useBook)
                    )
                }
            },
            onValueChange = { v ->
                onUpdate {
                    it.copy(
                        marginTopRem = it.marginTopRem.copy(userValue = v),
                        marginBottomRem = it.marginBottomRem.copy(userValue = v)
                    )
                }
            }
        )
        RflPerItemSliderRow(
            label = "Left / Right Margin",
            unit = "rem",
            setting = rfl.marginLeftRem,
            range = 0.25f..4.0f,
            onToggleBookValue = { useBook ->
                onUpdate {
                    it.copy(
                        marginLeftRem = it.marginLeftRem.copy(useBookValue = useBook),
                        marginRightRem = it.marginRightRem.copy(useBookValue = useBook)
                    )
                }
            },
            onValueChange = { v ->
                onUpdate {
                    it.copy(
                        marginLeftRem = it.marginLeftRem.copy(userValue = v),
                        marginRightRem = it.marginRightRem.copy(userValue = v)
                    )
                }
            }
        )
    } else {
        RflPerItemSliderRow("Top Margin", "rem", rfl.marginTopRem, 0.25f..4.0f,
            { b -> onUpdate { it.copy(marginTopRem = it.marginTopRem.copy(useBookValue = b)) } },
            { v -> onUpdate { it.copy(marginTopRem = it.marginTopRem.copy(userValue = v)) } }
        )
        RflPerItemSliderRow("Bottom Margin", "rem", rfl.marginBottomRem, 0.25f..4.0f,
            { b -> onUpdate { it.copy(marginBottomRem = it.marginBottomRem.copy(useBookValue = b)) } },
            { v -> onUpdate { it.copy(marginBottomRem = it.marginBottomRem.copy(userValue = v)) } }
        )
        RflPerItemSliderRow("Left Margin", "rem", rfl.marginLeftRem, 0.25f..4.0f,
            { b -> onUpdate { it.copy(marginLeftRem = it.marginLeftRem.copy(useBookValue = b)) } },
            { v -> onUpdate { it.copy(marginLeftRem = it.marginLeftRem.copy(userValue = v)) } }
        )
        RflPerItemSliderRow("Right Margin", "rem", rfl.marginRightRem, 0.25f..4.0f,
            { b -> onUpdate { it.copy(marginRightRem = it.marginRightRem.copy(useBookValue = b)) } },
            { v -> onUpdate { it.copy(marginRightRem = it.marginRightRem.copy(userValue = v)) } }
        )
    }

    HorizontalDivider()
    Text("Layout, Chapter Split & Background Texture", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = rfl.displayMode == RflDisplayMode.PAGE,
            onClick = { onUpdate { it.copy(displayMode = RflDisplayMode.PAGE) } },
            label = { Text("Page Mode") }
        )
        FilterChip(
            selected = rfl.displayMode == RflDisplayMode.SCROLL,
            onClick = { onUpdate { it.copy(displayMode = RflDisplayMode.SCROLL) } },
            label = { Text("Scroll Mode") }
        )
        FilterChip(
            selected = rfl.columns == 2,
            onClick = { onUpdate { it.copy(columns = if (it.columns == 2) 1 else 2) } },
            label = { Text("${rfl.columns} Col") }
        )
    }

    if (rfl.displayMode == RflDisplayMode.SCROLL) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Viewport Page Breaks (Word style)", modifier = Modifier.weight(1f))
            Switch(
                checked = rfl.scrollPageBreaks,
                onCheckedChange = { v -> onUpdate { it.copy(scrollPageBreaks = v) } }
            )
        }
    }

    Text("Oversized Chapter Split Threshold: ${rfl.chapterByteThresholdKb} KB")
    Slider(
        value = rfl.chapterByteThresholdKb.toFloat(),
        onValueChange = { v -> onUpdate { it.copy(chapterByteThresholdKb = v.toInt()) } },
        valueRange = 64f..1024f
    )

    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        listOf(
            RflBackgroundType.TEXTURE_PARCHMENT to "Parchment",
            RflBackgroundType.TEXTURE_PAPER to "Paper",
            RflBackgroundType.TEXTURE_LINEN to "Linen",
            RflBackgroundType.TEXTURE_SLATE to "Slate",
            RflBackgroundType.SOLID to "Solid"
        ).forEach { (bgType, label) ->
            FilterChip(
                selected = rfl.backgroundType == bgType,
                onClick = { onUpdate { it.copy(backgroundType = bgType) } },
                label = { Text(label) }
            )
        }
    }
}

/**
 * Per-item Book vs User switcher for discrete enum choices (Font Face, Page Turn Animation):
 * when Book value is chosen, the selector dims (0.45 alpha) and becomes unmodifiable.
 */
@Composable
private fun <T> RflPerItemChipRow(
    label: String,
    setting: SettingValue<T>,
    options: List<T>,
    optionLabel: (T) -> String,
    onToggleBookValue: (Boolean) -> Unit,
    onSelectOption: (T) -> Unit
) {
    val isBook = setting.useBookValue
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isBook) 0.45f else 1f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(if (isBook) "Book" else "User", style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.width(6.dp))
            Switch(
                checked = isBook,
                onCheckedChange = onToggleBookValue,
                modifier = Modifier.testTag("book_user_switch_${label.substringBefore(':').lowercase().replace(" ", "_")}")
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { opt ->
                FilterChip(
                    selected = setting.effective() == opt,
                    enabled = !isBook,
                    onClick = { onSelectOption(opt) },
                    label = { Text(optionLabel(opt)) }
                )
            }
        }
    }
}

/**
 * Per-item Book vs User switcher: when Book value is chosen, the item dims (0.45 alpha)
 * and becomes unmodifiable/non-interactive.
 */
@Composable
private fun RflPerItemSliderRow(
    label: String,
    unit: String,
    setting: SettingValue<Float>,
    range: ClosedFloatingPointRange<Float>,
    onToggleBookValue: (Boolean) -> Unit,
    onValueChange: (Float) -> Unit
) {
    val isBook = setting.useBookValue
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isBook) 0.45f else 1f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "$label: ${String.format("%.2f", setting.effective())} $unit",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Text(if (isBook) "Book" else "User", style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.width(6.dp))
            Switch(
                checked = isBook,
                onCheckedChange = onToggleBookValue,
                modifier = Modifier.testTag("book_user_switch_${label.lowercase().replace(" ", "_")}")
            )
        }
        Slider(
            value = setting.effective().coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            enabled = !isBook,
            valueRange = range
        )
    }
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

    Text("Page Turn Controls (Independent)", style = MaterialTheme.typography.titleMedium)
    PageTurnControlToggles(toolbar = toolbar, onUpdateToolbar = onUpdateToolbar)
    HorizontalDivider()

    Text("Independent FXL Settings Classes", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(BookFormat.PDF, BookFormat.DJVU, BookFormat.XPS, BookFormat.SVG).forEach { fmt ->
            FilterChip(
                selected = selectedSub == fmt,
                onClick = { selectedSub = fmt },
                label = { Text(fmt.displayLabel) }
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
        }
        BookFormat.XPS -> {
            ToggleRow("Two-Page Mode", xps.twoPageMode) { v -> onUpdateXps { it.copy(twoPageMode = v) } }
            ToggleRow("Skip Cover in Two-Page", xps.skipCoverInTwoPage) { v -> onUpdateXps { it.copy(skipCoverInTwoPage = v) } }
            ToggleRow("Zoom Lock (XPS)", xps.zoomLock) { v -> onUpdateXps { it.copy(zoomLock = v) } }
            ToggleRow("High-Res Rendering", xps.highResRendering) { v -> onUpdateXps { it.copy(highResRendering = v) } }
            ToggleRow("Invert Raster in Night Mode", xps.invertRasterInNightMode) { v ->
                onUpdateXps { it.copy(invertRasterInNightMode = v) }
            }
        }
        BookFormat.SVG -> {
            ToggleRow("Two-Page Mode", svg.twoPageMode) { v -> onUpdateSvg { it.copy(twoPageMode = v) } }
            ToggleRow("Zoom Lock (SVG)", svg.zoomLock) { v -> onUpdateSvg { it.copy(zoomLock = v) } }
            ToggleRow("SVG Text Selection", svg.enableTextSelection) { v -> onUpdateSvg { it.copy(enableTextSelection = v) } }
            ToggleRow("Invert Raster in Night Mode", svg.invertRasterInNightMode) { v ->
                onUpdateSvg { it.copy(invertRasterInNightMode = v) }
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
    Text("Page Turn Controls (Independent)", style = MaterialTheme.typography.titleMedium)
    PageTurnControlToggles(toolbar = toolbar, onUpdateToolbar = onUpdateToolbar)
    HorizontalDivider()
    Text("Comic Layout & Color Mode", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ComicLayoutMode.entries.forEach { mode ->
            FilterChip(
                selected = comic.layoutMode == mode,
                onClick = { onUpdate { it.copy(layoutMode = mode) } },
                label = { Text(mode.name.replace('_', ' ')) }
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PageDirection.entries.forEach { dir ->
            FilterChip(
                selected = comic.direction == dir,
                onClick = { onUpdate { it.copy(direction = dir) } },
                label = { Text(dir.name) }
            )
        }
    }
    ToggleRow("Skip Cover in Two-Page Mode", comic.skipCoverInTwoPage) { v -> onUpdate { it.copy(skipCoverInTwoPage = v) } }
    ToggleRow("Zoom Lock (Comic)", comic.zoomLock) { v -> onUpdate { it.copy(zoomLock = v) } }

    Text("Comic Color Mode (80% Reflowable BG Tint)", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            ComicColorMode.COLOR to "Color",
            ComicColorMode.BLACK_AND_WHITE to "B/W",
            ComicColorMode.THEMED_80 to "Themed 80%"
        ).forEach { (cm, lbl) ->
            FilterChip(
                selected = comic.colorMode == cm,
                onClick = { onUpdate { it.copy(colorMode = cm) } },
                label = { Text(lbl) },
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
    Text("Playback Speed: ${String.format("%.2fx", audio.playbackSpeed)}")
    Slider(
        value = audio.playbackSpeed,
        onValueChange = { v -> onUpdate { it.copy(playbackSpeed = v) } },
        valueRange = 0.5f..2.5f
    )
    Text("Skip / Revert Granularity", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AudioSkipUnit.entries.forEach { unit ->
            FilterChip(
                selected = audio.skipUnit == unit,
                onClick = { onUpdate { it.copy(skipUnit = unit) } },
                label = { Text(unit.name) }
            )
        }
    }
}

@Composable
private fun ToolbarAppearanceFragment(
    toolbar: ToolbarSettings,
    onUpdate: ((ToolbarSettings) -> ToolbarSettings) -> Unit
) {
    Text("Page Turn Controls (Independent)", style = MaterialTheme.typography.titleMedium)
    PageTurnControlToggles(toolbar = toolbar, onUpdateToolbar = onUpdate)
    HorizontalDivider()

    Text("Toolbar Sizing & Visibility", style = MaterialTheme.typography.titleMedium)
    Text("Icon Size: ${toolbar.iconSizeDp} dp")
    Slider(
        value = toolbar.iconSizeDp.toFloat(),
        onValueChange = { v -> onUpdate { it.copy(iconSizeDp = v.toInt()) } },
        valueRange = 18f..36f
    )
    Text("Base Font Size: ${toolbar.baseFontSizeSp.toInt()} sp")
    Slider(
        value = toolbar.baseFontSizeSp,
        onValueChange = { v -> onUpdate { it.copy(baseFontSizeSp = v) } },
        valueRange = 10f..20f
    )

    ToggleRow("Show KMC Player Button", toolbar.showKmcButton) { v -> onUpdate { it.copy(showKmcButton = v) } }
    ToggleRow("Show TTS Button", toolbar.showTtsButton) { v -> onUpdate { it.copy(showTtsButton = v) } }
    ToggleRow("Show TOC Button", toolbar.showTocButton) { v -> onUpdate { it.copy(showTocButton = v) } }
    ToggleRow("Show Library Button", toolbar.showLibraryButton) { v -> onUpdate { it.copy(showLibraryButton = v) } }
    ToggleRow("Show Companion Button", toolbar.showCompanionButton) { v -> onUpdate { it.copy(showCompanionButton = v) } }

    if (!toolbar.showTocButton) {
        Text(
            "Chapter Readout TOC Bump: ${String.format("%.1f", toolbar.effectiveChapterReadoutSp())} sp (5% step ${toolbar.tocBumpStepIndex})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
        )
        Slider(
            value = toolbar.tocBumpStepIndex.toFloat(),
            onValueChange = { v -> onUpdate { it.copy(tocBumpStepIndex = v.toInt()) } },
            valueRange = 0f..20f,
            steps = 19
        )
    }

    Text("TOC View & Sizes", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TocViewMode.entries.forEach { m ->
            FilterChip(
                selected = toolbar.tocViewMode == m,
                onClick = { onUpdate { it.copy(tocViewMode = m) } },
                label = { Text(m.name) }
            )
        }
    }
    Text("TOC List Size: ${toolbar.tocListItemSizeDp} dp")
    Slider(
        value = toolbar.tocListItemSizeDp.toFloat(),
        onValueChange = { v -> onUpdate { it.copy(tocListItemSizeDp = v.toInt()) } },
        valueRange = 44f..96f
    )
    Text("TOC Grid Item Size: ${toolbar.tocGridItemSizeDp} dp")
    Slider(
        value = toolbar.tocGridItemSizeDp.toFloat(),
        onValueChange = { v -> onUpdate { it.copy(tocGridItemSizeDp = v.toInt()) } },
        valueRange = 96f..220f
    )

    HorizontalDivider()
    Text("Appearance", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            ToolbarAppearanceMode.DEVICE to "Device",
            ToolbarAppearanceMode.CUSTOM_PALETTE to "Custom Palette",
            ToolbarAppearanceMode.SYNC_VIEWER_BG to "Sync Viewer BG"
        ).forEach { (mode, lbl) ->
            FilterChip(
                selected = toolbar.appearanceMode == mode,
                onClick = { onUpdate { it.copy(appearanceMode = mode) } },
                label = { Text(lbl) }
            )
        }
    }
    if (toolbar.appearanceMode == ToolbarAppearanceMode.CUSTOM_PALETTE) {
        val swatches = listOf(0xFF134E4AL, 0xFF1E293BL, 0xFFB45309L, 0xFF4338CAL, 0xFF881337L)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            swatches.forEach { hex ->
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(hex))
                        .clickable { onUpdate { it.copy(customPrimaryHex = hex) } }
                )
            }
        }
    }
}

@Composable
private fun SecuritySettingsFragment(
    security: SecuritySettings,
    onUpdate: ((SecuritySettings) -> SecuritySettings) -> Unit,
    onImportDictionary: () -> Unit
) {
    var newPin by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    ToggleRow("Allow Book JavaScript (RFXL / Interactive)", security.allowBookJs) { v ->
        onUpdate { it.copy(allowBookJs = v) }
    }
    ToggleRow("Enable Biometric Unlock", security.biometricEnabled) { v ->
        onUpdate { it.copy(biometricEnabled = v) }
    }

    HorizontalDivider()
    Text("Startup Password (Argon2id • 80 MiB • 16B Salt)", style = MaterialTheme.typography.titleSmall)
    OutlinedTextField(
        value = newPin,
        onValueChange = { newPin = it },
        label = { Text("Set New Startup Password") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            enabled = newPin.length >= 4,
            onClick = {
                val chars = newPin.toCharArray()
                scope.launch {
                    val res = withContext(Dispatchers.Default) { SecurityManager.hashPasswordArgon2id(chars) }
                    chars.fill('\u0000')
                    onUpdate {
                        it.copy(
                            passwordEnabled = true,
                            passwordHashBase64 = res.hashBase64,
                            saltBase64 = res.saltBase64,
                            argon2MemoryKiB = res.memoryKiB
                        )
                    }
                    newPin = ""
                    statusMsg = "Password hash saved (Argon2id)"
                }
            }
        ) {
            Text("Enable Lock")
        }
        if (security.passwordEnabled) {
            OutlinedButton(onClick = {
                onUpdate { it.copy(passwordEnabled = false, passwordHashBase64 = "", saltBase64 = "") }
                statusMsg = "Startup password disabled"
            }) {
                Text("Disable")
            }
        }
    }
    statusMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }

    HorizontalDivider()
    Text("Dictionaries (StarDict, slob, MDict, Babylon)", style = MaterialTheme.typography.titleSmall)
    OutlinedButton(onClick = onImportDictionary, modifier = Modifier.fillMaxWidth()) {
        Text("Import Dictionary File (.ifo/.idx/.dict/.slob/.mdx/.bgl)")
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
