package uz.radarmap.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.domain.CameraType
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * WCAG 2.1 contrast & palette integrity tests for [RadarPalette], [IconTone], [CameraEmblem],
 * and [RadarTypography].
 */
class PaletteContrastTest {

    private val palettes = listOf(
        "Light" to RadarPalette.Light,
        "Dark" to RadarPalette.Dark,
    )

    @Test
    fun textRolesMeetWcagAaOnBackgroundAndSurface() {
        for ((theme, palette) in palettes) {
            val textRoles = listOf(
                "textPrimary" to palette.textPrimary,
                "textSecondary" to palette.textSecondary,
                "textTertiary" to palette.textTertiary,
            )
            val containers = listOf(
                "background" to palette.background,
                "surface" to palette.surface,
            )
            for ((roleName, fg) in textRoles) {
                for ((containerName, bg) in containers) {
                    val ratio = contrastRatio(fg, bg)
                    assertTrue(
                        "$theme $roleName on $containerName contrast=${formatRatio(ratio)} < 4.5:1",
                        ratio >= 4.5,
                    )
                }
            }
        }
    }

    @Test
    fun semanticRolesMeetWcagAaOnSurface() {
        for ((theme, palette) in palettes) {
            val roles = listOf(
                "accent" to palette.accent,
                "warning" to palette.warning,
                "danger" to palette.danger,
                "success" to palette.success,
            )
            for ((roleName, fg) in roles) {
                val ratio = contrastRatio(fg, palette.surface)
                assertTrue(
                    "$theme $roleName on surface contrast=${formatRatio(ratio)} < 4.5:1",
                    ratio >= 4.5,
                )
            }
        }
    }

    @Test
    fun actionAndSolidFillsMeetContrastThresholds() {
        for ((theme, palette) in palettes) {
            val actionRatio = contrastRatio(palette.onAction, palette.action)
            assertTrue(
                "$theme onAction on action contrast=${formatRatio(actionRatio)} < 7.0:1",
                actionRatio >= 7.0,
            )

            val fills = listOf(
                "accentFill" to palette.accentFill,
                "dangerFill" to palette.dangerFill,
                "successFill" to palette.successFill,
            )
            for ((fillName, fill) in fills) {
                val ratio = contrastRatio(Color.White, fill)
                assertTrue(
                    "$theme white on $fillName contrast=${formatRatio(ratio)} < 4.5:1",
                    ratio >= 4.5,
                )
            }
        }
    }

    @Test
    fun chartBarMeetsUiContrastOnSurfaceInBothThemes() {
        for ((theme, palette) in palettes) {
            val ratio = contrastRatio(palette.chart.bar, palette.surface)
            assertTrue(
                "$theme chart.bar on surface contrast=${formatRatio(ratio)} < 3.5:1",
                ratio >= 3.5,
            )
        }
    }

    @Test
    fun iconToneGlyphOnFillMeetsWcagAaAndBlueMatchesAccent() {
        assertEquals(RadarPalette.Light.accent, IconTone.BLUE.glyphLight)
        assertEquals(RadarPalette.Light.accent, IconTone.BLUE.inkLight)
        assertEquals(RadarPalette.Dark.accent, IconTone.BLUE.glyphDark)
        assertEquals(RadarPalette.Dark.accent, IconTone.BLUE.inkDark)

        for (isDark in listOf(false, true)) {
            val theme = if (isDark) "Dark" else "Light"
            for (tone in IconTone.entries) {
                val ratio = contrastRatio(tone.glyph(isDark), tone.fill(isDark))
                assertTrue(
                    "$theme IconTone.$tone glyph on fill contrast=${formatRatio(ratio)} < 4.5:1",
                    ratio >= 4.5,
                )
            }
        }
    }

    @Test
    fun cameraEmblemInkOnFillMeetsWcagAaAcrossAllStates() {
        val allTypes = listOf(
            CameraType.StationaryCamera,
            CameraType.StationaryRadar,
            CameraType.IntelligentRadar,
            CameraType.MobileRadar,
            CameraType.Tripod,
            CameraType.DpsPost,
            CameraType.Accident,
            CameraType.Other("other"),
        )
        for (kind in allTypes) {
            for (alert in listOf(false, true)) {
                for (active in listOf(false, true)) {
                    val fill = CameraEmblem.fill(kind = kind, alert = alert, active = active)
                    val ink = CameraEmblem.ink(kind = kind, alert = alert, active = active)
                    val ratio = contrastRatio(ink, fill)
                    assertTrue(
                        "CameraEmblem($kind, alert=$alert, active=$active) ink on fill contrast=${formatRatio(ratio)} < 4.5:1",
                        ratio >= 4.5,
                    )
                }
            }
        }
    }

    @Test
    fun edgePanelAndTypographyGuardrailsHold() {
        assertEquals(Color(0x1C000000), RadarPalette.Light.edgePanel)
        assertEquals(Color(0x24FFFFFF), RadarPalette.Dark.edgePanel)

        val allStyles = mapOf(
            "caption" to RadarTypography.caption,
            "captionMedium" to RadarTypography.captionMedium,
            "captionSemibold" to RadarTypography.captionSemibold,
            "captionBold" to RadarTypography.captionBold,
            "body" to RadarTypography.body,
            "bodyMediumRegular" to RadarTypography.bodyMediumRegular,
            "bodyMedium" to RadarTypography.bodyMedium,
            "bodyBoldNumeral" to RadarTypography.bodyBoldNumeral,
            "navTitle" to RadarTypography.navTitle,
            "headline" to RadarTypography.headline,
            "headlineNumeral" to RadarTypography.headlineNumeral,
            "title" to RadarTypography.title,
            "titleNumeral" to RadarTypography.titleNumeral,
            "metric" to RadarTypography.metric,
            "speedHud" to RadarTypography.speedHud,
            "alertHero" to RadarTypography.alertHero,
            "alertMega" to RadarTypography.alertMega,
        )
        for ((name, style) in allStyles) {
            assertEquals("Style $name must pin FontFamily.SansSerif", FontFamily.SansSerif, style.fontFamily)
        }

        val tabularStyles = mapOf(
            "caption" to RadarTypography.caption,
            "captionMedium" to RadarTypography.captionMedium,
            "captionSemibold" to RadarTypography.captionSemibold,
            "captionBold" to RadarTypography.captionBold,
            "bodyMediumRegular" to RadarTypography.bodyMediumRegular,
            "bodyBoldNumeral" to RadarTypography.bodyBoldNumeral,
            "headlineNumeral" to RadarTypography.headlineNumeral,
            "titleNumeral" to RadarTypography.titleNumeral,
            "metric" to RadarTypography.metric,
            "speedHud" to RadarTypography.speedHud,
            "alertHero" to RadarTypography.alertHero,
            "alertMega" to RadarTypography.alertMega,
        )
        for ((name, style) in tabularStyles) {
            assertEquals("Numeric/HUD style $name must enable tabular numerals", "tnum", style.fontFeatureSettings)
        }

        val m3 = RadarTypography.materialTypography
        val m3Styles = listOf(
            m3.displayLarge, m3.displayMedium, m3.displaySmall,
            m3.headlineLarge, m3.headlineMedium, m3.headlineSmall,
            m3.titleLarge, m3.titleMedium, m3.titleSmall,
            m3.bodyLarge, m3.bodyMedium, m3.bodySmall,
            m3.labelLarge, m3.labelMedium, m3.labelSmall,
        )
        for (style in m3Styles) {
            assertEquals(FontFamily.SansSerif, style.fontFamily)
        }
    }

    // ==================== WCAG 2.1 Relative Luminance & Contrast ====================

    private fun linearizeChannel(channel: Float): Double {
        val c = channel.toDouble()
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun relativeLuminance(color: Color): Double =
        0.2126 * linearizeChannel(color.red) +
            0.7152 * linearizeChannel(color.green) +
            0.0722 * linearizeChannel(color.blue)

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val l1 = relativeLuminance(foreground)
        val l2 = relativeLuminance(background)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun formatRatio(ratio: Double): String = String.format(java.util.Locale.US, "%.2f:1", ratio)
}
