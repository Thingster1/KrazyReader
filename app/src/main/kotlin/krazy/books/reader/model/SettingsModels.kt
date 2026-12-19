package krazy.books.reader.model

import kotlinx.serialization.Serializable
import krazy.books.reader.engine.reflowable.WallpaperPreset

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
    val colorMode: ComicColorMode = ComicColorMode.COLOR,
    val tintWithTheme: Boolean = false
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
enum class HyphenationMode(val label: String) {
    OFF("Off"),
    MANUAL("Manual"),
    AUTO("Auto")
}

@Serializable
enum class RflFontFace(val label: String, val cssFamily: String, val assetFontName: String?) {
    BOOK_DEFAULT("Book Default", "inherit", null),
    LITERATA("Literata", "'KrazyLiterata', Georgia, serif", "literata.ttf"),
    PLUS_JAKARTA("Plus Jakarta", "'KrazyJakarta', sans-serif", "plus_jakarta_sans.ttf"),
    JETBRAINS_MONO("JetBrains Mono", "'KrazyMono', monospace", "jetbrains_mono.ttf"),
    SERIF("System Serif", "Georgia, 'Times New Roman', serif", null),
    SANS_SERIF("System Sans", "-apple-system, Roboto, sans-serif", null),
    MONOSPACE("Monospace", "monospace", null),
    CUSTOM_FOLDER("Custom Font", "'KrazyCustomFont', serif", null)
}

@Serializable
enum class PageTurnAnimation(val label: String) {
    NONE("None"),
    SLIDE("Slide"),
    FADE("Fade"),
    CURL("Page Curl")
}

@Serializable
data class AnimationSettings(
    val pageTurnAnimation: PageTurnAnimation = PageTurnAnimation.CURL,
    val enableWrinkleMesh: Boolean = true,
    val meshPoints: Int = 128,
    val durationMs: Int = 380
)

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
enum class RflWallpaperMode { NONE, DIRECT, ADAPTIVE }

/**
 * By default ONLY fontFace and fontSizeEm belong to the user (useBookValue = false);
 * all spacing, indent, and margins belong to the book (useBookValue = true).
 */
@Serializable
data class RflSettings(
    val fontFace: SettingValue<RflFontFace> = SettingValue(false, RflFontFace.LITERATA, RflFontFace.BOOK_DEFAULT),
    val fontSizeEm: SettingValue<Float> = SettingValue(false, 1.1f, 1.0f),
    val lineHeightEm: SettingValue<Float> = SettingValue(true, 1.5f, 1.45f),
    val paragraphSpacingEm: SettingValue<Float> = SettingValue(true, 0.6f, 0.5f),
    val paragraphIndentEm: SettingValue<Float> = SettingValue(true, 1.2f, 1.0f),
    val marginTopRem: SettingValue<Float> = SettingValue(true, 1.5f, 1.25f),
    val marginBottomRem: SettingValue<Float> = SettingValue(true, 1.5f, 1.25f),
    val marginLeftRem: SettingValue<Float> = SettingValue(true, 1.25f, 1.15f),
    val marginRightRem: SettingValue<Float> = SettingValue(true, 1.25f, 1.15f),
    val syncOppositeMargins: Boolean = true,
    val hyphenation: Boolean = true,
    val hyphenationMode: HyphenationMode = HyphenationMode.AUTO,
    val hyphenationLanguage: String = "en",
    val fontsFolderPath: String = "",
    val customFontFamily: String = "",
    val customFontPath: String = "",
    val displayMode: RflDisplayMode = RflDisplayMode.PAGE,
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val columns: Int = 1,
    val scrollPageBreaks: Boolean = false,
    val chapterByteThresholdKb: Int = 256,
    val backgroundType: RflBackgroundType = RflBackgroundType.SOLID,
    val backgroundColorHex: Long = 0xFFFFFFFF,
    val backgroundImageUri: String = "",
    val wallpaperPresetId: String = "",
    val wallpaperCustomUri: String = "",
    val wallpaperMode: RflWallpaperMode = RflWallpaperMode.NONE
) {
    fun primaryBgColorHex(): Long {
        if (wallpaperMode != RflWallpaperMode.NONE && wallpaperPresetId.isNotBlank()) {
            return WallpaperPreset.fromId(wallpaperPresetId).midColor.toLong() and 0xFFFFFFFFL
        }
        return when (backgroundType) {
            RflBackgroundType.TEXTURE_PAPER -> 0xFFFBFBFD
            RflBackgroundType.TEXTURE_PARCHMENT -> 0xFFF3F6FC
            RflBackgroundType.TEXTURE_LINEN -> 0xFFF1F5F9
            RflBackgroundType.TEXTURE_SLATE -> 0xFF0F172A
            RflBackgroundType.SOLID, RflBackgroundType.IMAGE -> backgroundColorHex
        }
    }

    fun effectiveHyphenationMode(): HyphenationMode =
        if (!hyphenation && hyphenationMode == HyphenationMode.AUTO) HyphenationMode.OFF else hyphenationMode
}

@Serializable
data class PdfSettings(
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val twoPageMode: Boolean = false,
    val skipCoverInTwoPage: Boolean = true,
    val zoomLock: Boolean = false,
    val highResRendering: Boolean = false,
    val invertRasterInNightMode: Boolean = false,
    val tintWithTheme: Boolean = true
)

@Serializable
data class DjvuSettings(
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val twoPageMode: Boolean = false,
    val skipCoverInTwoPage: Boolean = true,
    val zoomLock: Boolean = false,
    val renderDpi: Int = 200,
    val invertRasterInNightMode: Boolean = false,
    val tintWithTheme: Boolean = true
)

@Serializable
data class XpsSettings(
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val twoPageMode: Boolean = false,
    val skipCoverInTwoPage: Boolean = true,
    val zoomLock: Boolean = false,
    val highResRendering: Boolean = true,
    val invertRasterInNightMode: Boolean = false,
    val tintWithTheme: Boolean = true
)

@Serializable
data class SvgSettings(
    val direction: PageDirection = PageDirection.HORIZONTAL,
    val twoPageMode: Boolean = false,
    val skipCoverInTwoPage: Boolean = false,
    val zoomLock: Boolean = false,
    val enableTextSelection: Boolean = true,
    val invertRasterInNightMode: Boolean = false,
    val tintWithTheme: Boolean = true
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
    val swipeThresholdDp: Float = 48f,
    val flingVelocityThreshold: Float = 900f,
    val tapZoneWidthFraction: Float = 0.25f,
    val iconSizeDp: Int = 24,
    val baseFontSizeSp: Float = 12f,
    val tocBumpStepIndex: Int = 0,
    val showKmcButton: Boolean = true,
    val showTtsButton: Boolean = true,
    val showTocButton: Boolean = true,
    val showLibraryButton: Boolean = true,
    val showCompanionButton: Boolean = true,
    val showSettingsButton: Boolean = true,
    val tocViewMode: TocViewMode = TocViewMode.LIST,
    val tocListItemSizeDp: Int = 56,
    val tocGridItemSizeDp: Int = 132,
    val appearanceMode: ToolbarAppearanceMode = ToolbarAppearanceMode.DEVICE,
    val customPrimaryHex: Long = 0xFF0B57D0,
    val customAccentHex: Long = 0xFF000000,
    val customTextHex: Long = 0xFF0B57D0,
    val customSurfaceHex: Long = 0xFFFFFFFF,
    val contrastRatio: Float = 7.0f,
    val eyeComfortMode: Boolean = false,
    val wallpaperMenuOnLeft: Boolean = false
) {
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
enum class LibraryGroupBy(val label: String) {
    NONE("None"),
    TITLE("Title"),
    FOLDER("Folder"),
    AUTHOR("Author"),
    SERIES("Series"),
    GENRE("Genre"),
    YEAR("Year"),
    PUBLISHER("Publisher")
}

@Serializable
enum class LibraryBgMode { THEME, CUSTOM_COLOR, IMAGE_ADAPTIVE, IMAGE_DIRECT }

@Serializable
enum class LibraryToolbarMode(val label: String) {
    ICONS("Icons"),
    TEXT("Text"),
    TEXT_AND_ICONS("Text + Icons")
}

@Serializable
enum class LibraryToolbarAction(val label: String) {
    BOOKS("Books"),
    FOLDERS("Folders"),
    SYNC("Books Web"),
    COMPANION("Companion"),
    THEME("Theme")
}

@Serializable
data class LibrarySettings(
    val viewMode: LibraryViewMode = LibraryViewMode.GRID,
    val sortBy: LibrarySortBy = LibrarySortBy.TIME_ADDED_LIBRARY,
    val sortAscending: Boolean = false,
    val group1: LibraryGroupBy = LibraryGroupBy.NONE,
    val group2: LibraryGroupBy = LibraryGroupBy.NONE,
    val listCoverSizePoint: Int = 6, // 1..25 -> 15%..40% screen width
    val gridColumns: Int = 3, // 2..10
    val filterFormat: String = "ALL",
    val scrollPercentage: Float = 0f,
    val bgMode: LibraryBgMode = LibraryBgMode.IMAGE_ADAPTIVE,
    val bgColorHex: Long = 0xFFFFFFFF,
    val bgImageUri: String = "",
    val selectedWallpaperPreset: String = "dusk",
    val customWallpaperUris: List<String> = emptyList(),
    val toolbarMode: LibraryToolbarMode = LibraryToolbarMode.TEXT_AND_ICONS,
    val toolbarOrder: List<LibraryToolbarAction> = LibraryToolbarAction.entries,
    val kmcFolders: List<String> = emptyList(),
    val m3uPlaylists: List<String> = emptyList(),
    val autoScanOnStartup: Boolean = true,
    val krazyDirPromptHandled: Boolean = false
) {
    /**
     * Maps 1..25 points linearly to 15%..40% of screen width.
     */
    fun listCoverWidthFraction(): Float {
        val clamped = listCoverSizePoint.coerceIn(1, 25)
        return 0.15f + ((clamped - 1) / 24f) * 0.25f
    }
}
