package krazy.books.reader.model


import kotlinx.serialization.Serializable
import krazy.books.reader.engine.reflowable.WallpaperPreset


@Serializable
data class ReaderPageBackgroundSettings(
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


    companion object {
        fun fromLegacy(r: RflSettings) = ReaderPageBackgroundSettings(
            backgroundType = r.backgroundType,
            backgroundColorHex = r.backgroundColorHex,
            backgroundImageUri = r.backgroundImageUri,
            wallpaperPresetId = r.wallpaperPresetId,
            wallpaperCustomUri = r.wallpaperCustomUri,
            wallpaperMode = r.wallpaperMode
        )
    }
}


@Serializable
data class ReaderThemeSettings(
    val appearanceMode: ToolbarAppearanceMode = ToolbarAppearanceMode.DEVICE,
    val customPrimaryHex: Long = 0xFF0B57D0,
    val customAccentHex: Long = 0xFF000000,
    val customTextHex: Long = 0xFF0B57D0,
    val customSurfaceHex: Long = 0xFFFFFFFF,
    val contrastRatio: Float = 7.0f,
    val eyeComfortMode: Boolean = false
) {
    companion object {
        fun fromLegacy(t: ToolbarSettings) = ReaderThemeSettings(
            appearanceMode = t.appearanceMode,
            customPrimaryHex = t.customPrimaryHex,
            customAccentHex = t.customAccentHex,
            customTextHex = t.customTextHex,
            customSurfaceHex = t.customSurfaceHex,
            contrastRatio = t.contrastRatio,
            eyeComfortMode = t.eyeComfortMode
        )
    }
}


/** Reader-only view of ToolbarSettings for KrazyTheme (until L2 splits KrazyTheme). */
fun ToolbarSettings.withReaderTheme(t: ReaderThemeSettings): ToolbarSettings = copy(
    appearanceMode = t.appearanceMode,
    customPrimaryHex = t.customPrimaryHex,
    customAccentHex = t.customAccentHex,
    customTextHex = t.customTextHex,
    customSurfaceHex = t.customSurfaceHex,
    contrastRatio = t.contrastRatio,
    eyeComfortMode = t.eyeComfortMode
)
