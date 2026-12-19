package krazy.books.reader.engine.reflowable


import androidx.compose.ui.graphics.Color
import krazy.books.reader.model.ReaderThemeSettings
import krazy.books.reader.model.ToolbarAppearanceMode
import java.util.Locale
import kotlin.math.roundToInt


data class ReflowThemeSpec(
    val bgHex: Long,
    val textHex: Long?,
    val linkHex: Long?,
    val accentHex: Long?,
    val contrastRatio: Float,
    val eyeComfort: Boolean
)


fun ReaderThemeSettings.toReflowSpec(palette: ReaderSurfacePalette): ReflowThemeSpec {
    val custom = appearanceMode == ToolbarAppearanceMode.CUSTOM_PALETTE
    return ReflowThemeSpec(
        bgHex = palette.surfaceHex,
        textHex = if (custom) customTextHex else palette.textHex,
        linkHex = if (custom) customPrimaryHex else palette.primaryHex,
        accentHex = if (custom) customAccentHex else palette.accentHex,
        contrastRatio = contrastRatio,
        eyeComfort = eyeComfortMode
    )
}


object ReflowThemeCss {
    data class Resolved(
        val bg: String,
        val fg: String,
        val link: String,
        val accent: String,
        val selection: String,
        val divider: String
    )


    fun resolve(spec: ReflowThemeSpec): Resolved {
        val bg = Color(spec.bgHex)
        val ratio = spec.contrastRatio
        val fg = ContrastAndTexture.enforceContrastHsl(spec.textHex?.let { Color(it) }, bg, ratio, spec.eyeComfort)
        val link = spec.linkHex?.let { ContrastAndTexture.enforceContrastHsl(Color(it), bg, ratio, spec.eyeComfort) } ?: fg
        val accent = spec.accentHex?.let { ContrastAndTexture.enforceContrastHsl(Color(it), bg, 4.5f, spec.eyeComfort) } ?: link
        return Resolved(
            bg = hex(bg), fg = hex(fg), link = hex(link), accent = hex(accent),
            selection = rgba(accent, 0.35f), divider = rgba(fg, 0.18f)
        )
    }


    fun rootCss(v: Resolved): String =
        ":root{--krazy-bg:${v.bg};--krazy-fg:${v.fg};--krazy-link:${v.link};" +
            "--krazy-accent:${v.accent};--krazy-selection:${v.selection};--krazy-divider:${v.divider};}" +
            "::selection{background:var(--krazy-selection);}"


    /** ASCII-only JS call executed through evaluateJavascript. */
    fun applyScript(v: Resolved): String =
        "if(window.krazyApplyTheme){window.krazyApplyTheme('${v.fg}','${v.link}','${v.accent}','${v.selection}','${v.divider}');}"


    private fun hex(c: Color): String = String.format(
        Locale.US, "#%02X%02X%02X",
        (c.red * 255).roundToInt(), (c.green * 255).roundToInt(), (c.blue * 255).roundToInt()
    )


    private fun rgba(c: Color, a: Float): String = String.format(
        Locale.US, "rgba(%d,%d,%d,%.2f)",
        (c.red * 255).roundToInt(), (c.green * 255).roundToInt(), (c.blue * 255).roundToInt(), a
    )
}
