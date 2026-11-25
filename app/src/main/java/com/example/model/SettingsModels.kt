package com.example.model

import kotlinx.serialization.Serializable

@Serializable
enum class PageDirection { HORIZONTAL, VERTICAL }

@Serializable
enum class ComicLayoutMode { SINGLE, TWO_PAGE, SCROLL }

@Serializable
enum class ComicColorMode { COLOR, BLACK_AND_WHITE, THEMED_80 }

@Serializable
data class ComicSettings(
    val layoutMode: ComicLayoutMode = ComicLayoutMode.SINGLE,
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val zoomLock: Boolean = false,
    val skipCoverInTwoPage: Boolean = true,
    val colorMode: ComicColorMode = ComicColorMode.COLOR
)

@Serializable
data class SettingValue<T>(
    val useBookValue: Boolean = false,
    val userValue: T,
    val bookValue: T? = null
) {
    fun effective(): T = if (useBookValue && bookValue != null) bookValue else userValue
}

@Serializable
enum class RflDisplayMode { PAGE, SCROLL }

@Serializable
enum class RflFontFace(val label: String, val cssFamily: String, val assetFontName: String?) {
    BOOK_DEFAULT("Book Default", "inherit", null),
    LITERATA("Literata", "'KrazyLiterata', Georgia, serif", "literata.ttf"),
    PLUS_JAKARTA("Plus Jakarta", "'KrazyJakarta', sans-serif", "plus_jakarta_sans.ttf"),
    JETBRAINS_MONO("JetBrains Mono", "'KrazyMono', monospace", "jetbrains_mono.ttf"),
    SERIF("System Serif", "Georgia, 'Times New Roman', serif", null),
    SANS_SERIF("System Sans", "-apple-system, Roboto, sans-serif", null),
    MONOSPACE("Monospace", "monospace", null)
}

@Serializable
enum class PageTurnAnimation(val label: String) {
    NONE("None"),
    SLIDE("Slide"),
    FADE("Fade"),
    CURL("Page Curl")
}

@Serializable
enum class RflBackgroundType {
    SOLID,
    TEXTURE_PAPER,
    TEXTURE_PARCHMENT,
    TEXTURE_LINEN,
    TEXTURE_SLATE,
    IMAGE
}

@Serializable
data class RflSettings(
    val fontFace: SettingValue<RflFontFace> = SettingValue(false, RflFontFace.LITERATA, RflFontFace.BOOK_DEFAULT),
    val pageTurnAnimation: SettingValue<PageTurnAnimation> = SettingValue(false, PageTurnAnimation.SLIDE, PageTurnAnimation.NONE),
    val fontSizeEm: SettingValue<Float> = SettingValue(false, 1.1f, 1.0f),
    val lineHeightEm: SettingValue<Float> = SettingValue(false, 1.5f, 1.4f),
    val paragraphSpacingEm: SettingValue<Float> = SettingValue(false, 0.6f, 0.5f),
    val paragraphIndentEm: SettingValue<Float> = SettingValue(false, 1.2f, 1.0f),
    val marginTopRem: SettingValue<Float> = SettingValue(false, 1.5f, 1.0f),
    val marginBottomRem: SettingValue<Float> = SettingValue(false, 1.5f, 1.0f),
    val marginLeftRem: SettingValue<Float> = SettingValue(false, 1.25f, 1.0f),
    val marginRightRem: SettingValue<Float> = SettingValue(false, 1.25f, 1.0f),
    val syncOppositeMargins: Boolean = true,
    val displayMode: RflDisplayMode = RflDisplayMode.PAGE,
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val columns: Int = 1,
    val scrollPageBreaks: Boolean = false,
    val chapterByteThresholdKb: Int = 256,
    val backgroundType: RflBackgroundType = RflBackgroundType.TEXTURE_PARCHMENT,
    val backgroundColorHex: Long = 0xFFF7F1E3,
    val backgroundImageUri: String = ""
) {
    fun primaryBgColorHex(): Long = when (backgroundType) {
        RflBackgroundType.TEXTURE_PAPER -> 0xFFFBF8F1
        RflBackgroundType.TEXTURE_PARCHMENT -> 0xFFF3EAD6
        RflBackgroundType.TEXTURE_LINEN -> 0xFFEFECE6
        RflBackgroundType.TEXTURE_SLATE -> 0xFF182230
        RflBackgroundType.SOLID, RflBackgroundType.IMAGE -> backgroundColorHex
    }
}

@Serializable
data class PdfSettings(
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val twoPageMode: Boolean = false,
    val skipCoverInTwoPage: Boolean = true,
    val zoomLock: Boolean = false,
    val highResRendering: Boolean = false,
    val invertRasterInNightMode: Boolean = false
)

@Serializable
data class DjvuSettings(
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val twoPageMode: Boolean = false,
    val skipCoverInTwoPage: Boolean = true,
    val zoomLock: Boolean = false,
    val renderDpi: Int = 200,
    val invertRasterInNightMode: Boolean = false
)

@Serializable
data class XpsSettings(
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val twoPageMode: Boolean = false,
    val skipCoverInTwoPage: Boolean = true,
    val zoomLock: Boolean = false,
    val highResRendering: Boolean = true,
    val invertRasterInNightMode: Boolean = false
)

@Serializable
data class SvgSettings(
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val twoPageMode: Boolean = false,
    val skipCoverInTwoPage: Boolean = false,
    val zoomLock: Boolean = false,
    val enableTextSelection: Boolean = true,
    val invertRasterInNightMode: Boolean = false
)

@Serializable
enum class AudioSkipUnit { SENTENCE, PARAGRAPH, PAGE }

@Serializable
data class AudioSettings(
    val playbackSpeed: Float = 1.0f,
    val skipUnit: AudioSkipUnit = AudioSkipUnit.PARAGRAPH,
    val sentenceSkipSeconds: Int = 10,
    val paragraphSkipSeconds: Int = 30,
    val pageSkipSeconds: Int = 60,
    val ttsSpeechRate: Float = 1.0f,
    val ttsPitch: Float = 1.0f,
    val streamRetryCount: Int = 5
)

@Serializable
enum class ToolbarAppearanceMode { DEVICE, CUSTOM_PALETTE, SYNC_VIEWER_BG }

@Serializable
enum class TocViewMode { LIST, GRID }

@Serializable
data class ToolbarSettings(
    val tapToTurnPages: Boolean = true,
    val swipeToTurnPages: Boolean = true,
    val iconSizeDp: Int = 24,
    val baseFontSizeSp: Float = 12f,
    val tocBumpStepIndex: Int = 0, // 0 = +8sp, steps down by 5% each step to 0%
    val showKmcButton: Boolean = true,
    val showTtsButton: Boolean = true,
    val showTocButton: Boolean = true,
    val showLibraryButton: Boolean = true,
    val showCompanionButton: Boolean = true,
    val tocViewMode: TocViewMode = TocViewMode.LIST,
    val tocListItemSizeDp: Int = 56,
    val tocGridItemSizeDp: Int = 132,
    val appearanceMode: ToolbarAppearanceMode = ToolbarAppearanceMode.SYNC_VIEWER_BG,
    val customPrimaryHex: Long = 0xFF134E4A,
    val customSurfaceHex: Long = 0xFFFBF8F1
) {
    /**
     * When the TOC button is hidden, the chapter readout acts as the TOC toggle
     * and gains +8sp over the 12sp base, scaling down by 5% steps to a 0% bump.
     */
    fun effectiveChapterReadoutSp(): Float {
        if (showTocButton) return baseFontSizeSp
        val clampedStep = tocBumpStepIndex.coerceIn(0, 20)
        val fraction = (1.0f - clampedStep * 0.05f).coerceAtLeast(0f)
        return baseFontSizeSp + (8f * fraction)
    }
}

@Serializable
data class SecuritySettings(
    val passwordEnabled: Boolean = false,
    val biometricEnabled: Boolean = false,
    val passwordHashBase64: String = "",
    val saltBase64: String = "",
    val argon2MemoryKiB: Int = 80000,
    val allowBookJs: Boolean = false
)

@Serializable
enum class LibraryViewMode { LIST, COLUMNED, GRID }

@Serializable
enum class LibrarySortBy {
    TITLE,
    AUTHOR,
    SERIES,
    GENRE,
    YEAR,
    PUBLISHER,
    TIME_MODIFIED,
    TIME_ADDED_LIBRARY,
    TIME_ADDED_DEVICE
}

@Serializable
enum class LibraryBgMode { THEME, CUSTOM_COLOR, IMAGE_ADAPTIVE, IMAGE_DIRECT }

@Serializable
data class LibrarySettings(
    val viewMode: LibraryViewMode = LibraryViewMode.GRID,
    val sortBy: LibrarySortBy = LibrarySortBy.TIME_ADDED_LIBRARY,
    val sortAscending: Boolean = false,
    val filterFormat: String = "ALL",
    val scrollPercentage: Float = 0f,
    val bgMode: LibraryBgMode = LibraryBgMode.THEME,
    val bgColorHex: Long = 0xFFFBF8F1,
    val bgImageUri: String = ""
)
