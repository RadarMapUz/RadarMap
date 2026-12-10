package uz.radarmap.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.radarmap.domain.GeoPoint
import uz.radarmap.domain.Venue
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Сторож единого языка дизайна (`docs/design_language.md`, Этап 0):
 * проверяет контраст и различимость `IconTone`, инварианты `RadarSpace` / `RadarRadius` / `TypeRole`,
 * кромку `edgeOverMap`, `RecentPlaceLook` и сканирует исходники `:core:designsystem` на запрещённые
 * `.shadow(`, `FontWeight.Medium / ExtraBold / Black` и отступы вне 8pt-сетки.
 */
class DesignLintTest {

    // ==================== Инварианты токенов сетки, радиусов и типографики ====================

    @Test
    fun spaceTokensFollowStrict8ptGrid() {
        assertEquals(4.dp, RadarSpace.tight)
        assertEquals(8.dp, RadarSpace.gap)
        assertEquals(12.dp, RadarSpace.inset)
        assertEquals(16.dp, RadarSpace.edge)
        assertEquals(24.dp, RadarSpace.section)

        val banned = setOf(2f, 3f, 5f, 6f, 10f, 14f, 18f, 20f)
        for (space in RadarSpace.all) {
            assertEquals("Шаг сетки должен быть кратен 4 dp: $space", 0f, space.value % 4f, 0.001f)
            assertFalse("Запрещённый отступ $space", space.value in banned)
        }
        assertEquals(58.dp, RowMetrics.dividerLeading)
        assertEquals(16.dp, RowMetrics.dividerLeading(hasSymbol = false))
    }

    @Test
    fun radiusTokensRestrictedToThreeCanonicalValues() {
        assertEquals(20.dp, RadarRadius.cornerPanel)
        assertEquals(12.dp, RadarRadius.cornerInner)
        assertEquals(8.dp, RadarRadius.cornerSmall)
        assertEquals(44.dp, RadarRadius.controlSize)
        assertEquals(listOf(8.dp, 12.dp, 20.dp), RadarRadius.allowed)

        // cornerTile строго в трёх радиусах: 8 dp для < 44 dp, 12 dp для >= 44 dp
        assertEquals(RadarRadius.cornerSmall, cornerTile(22.dp))
        assertEquals(RadarRadius.cornerSmall, cornerTile(30.dp))
        assertEquals(RadarRadius.cornerInner, cornerTile(44.dp))
        assertEquals(RadarRadius.cornerInner, cornerTile(56.dp))
    }

    @Test
    fun typeRoleAndTypographyUseOnlyThreeAllowedWeights() {
        assertEquals(46.sp, TypeRole.hero)
        assertEquals(38.sp, TypeRole.maneuver)
        assertEquals(30.sp, TypeRole.figure)
        assertEquals(24.sp, TypeRole.sheetTitle)
        assertEquals(19.sp, TypeRole.heading)
        assertEquals(15.sp, TypeRole.body)
        assertEquals(12.sp, TypeRole.axis)
        assertEquals(listOf(12.sp, 15.sp, 19.sp, 24.sp, 30.sp, 38.sp, 46.sp), TypeRole.scale)

        val allowedWeights = setOf(FontWeight.Normal, FontWeight.SemiBold, FontWeight.Bold)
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
            assertTrue(
                "Стиль $name использует запрещённый вес ${style.fontWeight} (допустимы только Normal/SemiBold/Bold)",
                style.fontWeight in allowedWeights,
            )
        }
    }

    @Test
    fun paletteEdgeOverMapAttentionToneInvariants() {
        assertEquals(Color(0x2E000000), RadarPalette.Light.edgeOverMap)
        assertEquals(Color(0x24FFFFFF), RadarPalette.Dark.edgeOverMap)
        assertEquals(IconTone.AMBER, RadarTheme.attentionTone)
        assertEquals(IconTone.AMBER, RadarPalette.Light.attentionTone)
        assertEquals(IconTone.AMBER, RadarPalette.Dark.attentionTone)

        // Панель над картой отделяется от земли заливкой или кромкой >= 1.3:1 в обеих темах (PaletteTests)
        val dayGround = Color(0xFFF2F3F5)
        val dayEdge = composite(RadarPalette.Light.edgeOverMap, RadarPalette.Light.surface)
        val dayBest = max(contrast(RadarPalette.Light.surface, dayGround), contrast(dayEdge, dayGround))
        assertTrue("Кромка над картой днём слишком слабая: $dayBest", dayBest >= 1.3)

        val nightGround = Color(0xFF16181C)
        val nightEdge = composite(RadarPalette.Dark.edgeOverMap, RadarPalette.Dark.surface)
        val nightBest = max(contrast(RadarPalette.Dark.surface, nightGround), contrast(nightEdge, nightGround))
        assertTrue("Кромка над картой ночью слишком слабая: $nightBest", nightBest >= 1.3)
    }

    // ==================== Контраст и различимость IconTone (PaletteTests.swift) ====================

    @Test
    fun iconTonesHaveExactSixEntriesAndReadableContrastInBothThemes() {
        assertEquals(
            listOf(IconTone.NEUTRAL, IconTone.BLUE, IconTone.TEAL, IconTone.GREEN, IconTone.AMBER, IconTone.RED),
            IconTone.entries,
        )

        for (isDark in listOf(false, true)) {
            val palette = if (isDark) RadarPalette.Dark else RadarPalette.Light
            val theme = if (isDark) "Dark" else "Light"
            val quietOnSurface = composite(palette.quietFill, palette.surface)

            for (tone in IconTone.entries) {
                val fill = if (tone == IconTone.NEUTRAL) quietOnSurface else tone.fill(isDark)
                val glyph = tone.glyph(isDark)
                val ink = tone.ink(isDark)

                assertTrue(
                    "Глиф $tone на подложке в $theme: ${contrast(glyph, fill)} < 4.5",
                    contrast(glyph, fill) >= 4.5,
                )
                assertTrue(
                    "Глиф $tone на листе в $theme: ${contrast(glyph, palette.surface)} < 4.5",
                    contrast(glyph, palette.surface) >= 4.5,
                )
                assertTrue(
                    "Глиф $tone на белой плитке выбранного чипа: ${contrast(tone.glyphOnWhite, Color.White)} < 4.5",
                    contrast(tone.glyphOnWhite, Color.White) >= 4.5,
                )
                assertTrue(
                    "Ink $tone на листе в $theme: ${contrast(ink, palette.surface)} < 4.5",
                    contrast(ink, palette.surface) >= 4.5,
                )
                assertTrue(
                    "Ink $tone на фоне в $theme: ${contrast(ink, palette.background)} < 4.5",
                    contrast(ink, palette.background) >= 4.5,
                )
                assertTrue(
                    "Ink $tone на тихой плашке в $theme: ${contrast(ink, quietOnSurface)} < 4.5",
                    contrast(ink, quietOnSurface) >= 4.5,
                )
            }
        }
    }

    @Test
    fun iconTonesArePairwiseDistinguishableAndDoNotCollideWithCameraOrActionColors() {
        val cameraAndAction = listOf(
            "camera" to CameraEmblem.cameraFill,
            "accident" to CameraEmblem.accidentFill,
            "post" to CameraEmblem.postFill,
            "other" to CameraEmblem.otherFill,
            "liveActive" to CameraEmblem.liveActiveFill,
            "action" to RadarPalette.Light.action,
        )

        for (isDark in listOf(false, true)) {
            val theme = if (isDark) "Dark" else "Light"
            val tones = IconTone.entries
            for (i in tones.indices) {
                for (j in i + 1 until tones.size) {
                    val de = deltaE(tones[i].glyph(isDark), tones[j].glyph(isDark))
                    assertTrue(
                        "Тона ${tones[i]} и ${tones[j]} сливаются в $theme: ΔE=$de < 25",
                        de >= 25.0,
                    )
                }
            }
            for (tone in tones) {
                if (tone == IconTone.RED) continue
                for (color in listOf(tone.glyph(isDark), tone.ink(isDark))) {
                    for ((label, foreign) in cameraAndAction) {
                        val de = deltaE(color, foreign)
                        assertTrue(
                            "Тон $tone слишком близок к $label в $theme: ΔE=$de < 25",
                            de >= 25.0,
                        )
                    }
                    val deLive = deltaE(color, CameraEmblem.liveFadedFill)
                    val minLive = if (tone == IconTone.NEUTRAL) 8.0 else 25.0
                    assertTrue(
                        "Тон $tone слишком близок к графиту треноги в $theme: ΔE=$deLive < $minLive",
                        deLive >= minLive,
                    )
                }
            }
        }
    }

    @Test
    fun iconToneSemanticsMatchStage0Rules() {
        // 4 вида топлива — 4 разных тона; ни один вид места не красится красным камеры
        val fuelTones = listOf(Venue.Kind.FUEL, Venue.Kind.CNG, Venue.Kind.LPG, Venue.Kind.CHARGING)
            .map(IconTone::ofVenueKind)
        assertEquals(listOf(IconTone.BLUE, IconTone.TEAL, IconTone.AMBER, IconTone.GREEN), fuelTones)
        assertEquals(4, fuelTones.toSet().size)
        for (kind in Venue.Kind.entries) {
            assertNotEquals("Заведение $kind не должно быть RED", IconTone.RED, IconTone.ofVenueKind(kind))
        }

        // Дом и Работа
        assertEquals(IconTone.BLUE, IconTone.ofHome())
        assertEquals(IconTone.AMBER, IconTone.ofWork())
    }

    // ==================== RecentPlaceLook ====================

    @Test
    fun recentPlaceLookClassificationAndVisibility() {
        val home = GeoPoint(41.3111, 69.2797)
        val work = GeoPoint(41.3400, 69.2850)
        val far = GeoPoint(41.2900, 69.2100)

        assertEquals(RecentPlaceLook.Home, RecentPlaceLook.classify("ул. Навои, 1", home.lat, home.lon, home, work))
        assertEquals(IconTone.BLUE, RecentPlaceLook.Home.tone)
        assertEquals(RecentPlaceLook.Work, RecentPlaceLook.classify("Офис", work.lat, work.lon, home, work))
        assertEquals(IconTone.AMBER, RecentPlaceLook.Work.tone)

        // Заглушка / координаты -> Point (NEUTRAL)
        assertEquals(RecentPlaceLook.Point, RecentPlaceLook.classify("41.2900, 69.2100", far.lat, far.lon))
        assertEquals(RecentPlaceLook.Point, RecentPlaceLook.classify("Точка на карте", far.lat, far.lon))
        assertEquals(RecentPlaceLook.Point, RecentPlaceLook.classify("Xaritadagi nuqta", far.lat, far.lon))
        assertEquals(IconTone.NEUTRAL, RecentPlaceLook.Point.tone)

        // Метан и пропан определяются раньше бензина
        assertEquals(
            RecentPlaceLook.VenueMatch(Venue.Kind.CNG),
            RecentPlaceLook.classify("Заправка метан Сергели", far.lat, far.lon),
        )
        assertEquals(IconTone.TEAL, RecentPlaceLook.VenueMatch(Venue.Kind.CNG).tone)
        assertEquals(
            RecentPlaceLook.VenueMatch(Venue.Kind.LPG),
            RecentPlaceLook.classify("АГЗС пропан", far.lat, far.lon),
        )
        assertEquals(IconTone.AMBER, RecentPlaceLook.VenueMatch(Venue.Kind.LPG).tone)

        // Обычный адрес -> Address (NEUTRAL)
        assertEquals(
            RecentPlaceLook.Address,
            RecentPlaceLook.classify("проспект Амира Темура, 15", far.lat, far.lon),
        )
        assertEquals(IconTone.NEUTRAL, RecentPlaceLook.Address.tone)

        // Фильтрация дублей (Дом, Работа, Избранное, текущее место)
        assertFalse(RecentPlaceLook.isShown(home.lat, home.lon, home = home, work = work))
        assertFalse(RecentPlaceLook.isShown(work.lat, work.lon, home = home, work = work))
        assertFalse(RecentPlaceLook.isShown(far.lat, far.lon, saved = listOf(far)))
        assertFalse(RecentPlaceLook.isShown(far.lat, far.lon, here = far))
        assertTrue(RecentPlaceLook.isShown(far.lat, far.lon, home = home, work = work))
    }

    // ==================== Сканирование исходников :core:designsystem ====================

    @Test
    fun allUiModulesContainZeroBannedShadowsFontWeightsOrBareCollectAsState() {
        val androidRoot = locateAndroidProjectRoot()
        val moduleDirs = listOf(
            "core/designsystem/src/main/kotlin",
            "core/map/src/main/kotlin",
            "app/src/main/kotlin",
            "auto/src/main/kotlin",
            "widgets/src/main/kotlin",
            "feature/map/src/main/kotlin",
            "feature/search/src/main/kotlin",
            "feature/settings/src/main/kotlin",
            "feature/onboarding/src/main/kotlin",
            "feature/trip/src/main/kotlin",
            "feature/fines/src/main/kotlin",
        )
        val ktFiles = moduleDirs
            .map { File(androidRoot, it) }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
            .sortedBy { it.path }
        assertTrue("Исходники UI-модулей не найдены из ${androidRoot.absolutePath}", ktFiles.size >= 25)

        val bannedPatterns = listOf(
            "R8 shadow" to Regex("""\.shadow\("""),
            "R7 FontWeight.Medium" to Regex("""\bFontWeight\.Medium\b"""),
            "R7 FontWeight.ExtraBold" to Regex("""\bFontWeight\.ExtraBold\b"""),
            "R7 FontWeight.Black" to Regex("""\bFontWeight\.Black\b"""),
            "Lifecycle collectAsState" to Regex("""\.collectAsState\("""),
        )
        val bannedSpacingValues = setOf(1, 2, 3, 5, 6, 7, 10, 14, 15, 18, 20)
        val spacingCallRegex = Regex("""(?:\.padding|PaddingValues|spacedBy|Spacer\(Modifier\.(?:width|height))\(([^)\n]+)\)""")
        val dpLiteralRegex = Regex("""(?<![\w.])(\d+)\.dp\b""")

        val violations = mutableListOf<String>()
        for (file in ktFiles) {
            val checkGrid = file.path.contains("/core/designsystem/")
            val lines = file.readLines()
            var inBlockComment = false
            lines.forEachIndexed { idx, rawLine ->
                val trimmed = rawLine.trim()
                if (trimmed.startsWith("/*")) inBlockComment = true
                val skip = inBlockComment || trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.contains("lint:allow")
                if (trimmed.endsWith("*/")) inBlockComment = false
                if (skip) return@forEachIndexed

                val code = rawLine.substringBefore("//")
                for ((rule, regex) in bannedPatterns) {
                    if (regex.containsMatchIn(code)) {
                        violations.add("${file.name}:${idx + 1}: $rule -> $trimmed")
                    }
                }
                if (checkGrid) {
                    for (match in spacingCallRegex.findAll(code)) {
                        val args = match.groupValues[1]
                        for (dpMatch in dpLiteralRegex.findAll(args)) {
                            val value = dpMatch.groupValues[1].toIntOrNull() ?: continue
                            if (value in bannedSpacingValues) {
                                violations.add("${file.name}:${idx + 1}: R9 off-grid spacing ${value}.dp -> $trimmed")
                            }
                        }
                    }
                }
            }
        }

        assertTrue(
            "Нарушения единого языка дизайна в Android UI:\n" + violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    // ==================== Вспомогательные функции WCAG / CIELAB ====================

    private fun locateAndroidProjectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(
            cwd,
            cwd.parentFile,
            cwd.parentFile?.parentFile,
            File(cwd, "android"),
        ).filterNotNull()
        return candidates.firstOrNull { File(it, "core/designsystem/src/main/kotlin").isDirectory }
            ?: error("Не удалось найти корень Android-проекта из ${cwd.absolutePath}")
    }

    private fun linear(c: Float): Double {
        val d = c.toDouble()
        return if (d <= 0.04045) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(color: Color): Double =
        0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun composite(top: Color, over: Color): Color {
        val a = top.alpha
        return Color(
            red = top.red * a + over.red * (1f - a),
            green = top.green * a + over.green * (1f - a),
            blue = top.blue * a + over.blue * (1f - a),
            alpha = 1f,
        )
    }

    private fun lab(color: Color): Triple<Double, Double, Double> {
        val r = linear(color.red)
        val g = linear(color.green)
        val b = linear(color.blue)
        val x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047
        val y = 0.2126 * r + 0.7152 * g + 0.0722 * b
        val z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883
        fun f(t: Double): Double = if (t > 0.008856) t.pow(1.0 / 3.0) else 7.787 * t + 16.0 / 116.0
        val fx = f(x)
        val fy = f(y)
        val fz = f(z)
        return Triple(116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz))
    }

    private fun deltaE(a: Color, b: Color): Double {
        val (l1, a1, b1) = lab(a)
        val (l2, a2, b2) = lab(b)
        return sqrt((l1 - l2).pow(2) + (a1 - a2).pow(2) + (b1 - b2).pow(2))
    }
}
