package app.rho.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.rho.ui.theme.buildRhoSemanticColors
import app.rho.ui.theme.onWhiteCanvas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeColorsTest {
    @Test
    fun whiteCanvasKeepsWallpaperAccentsOutOfLargeSurfaces() {
        val original = lightColorScheme(primaryContainer = Color(0xFFFFD7F0))
        val light = original.onWhiteCanvas()
        assertEquals(Color.White, light.surface)
        assertEquals(light.surface, light.background)
        assertEquals(original.primaryContainer, light.primaryContainer)
        val second = original.copy(primaryContainer = Color(0xFFACF3D6)).onWhiteCanvas()
        assertEquals(second.surfaceContainerLow, light.surfaceContainerLow)
        assertEquals(second.surfaceContainerHigh, light.surfaceContainerHigh)
        val layers = listOf(light.surface, light.surfaceContainerLow, light.surfaceContainer,
            light.surfaceContainerHigh, light.surfaceContainerHighest)
        assertTrue(layers.zipWithNext().all { (a, b) -> a.luminance() > b.luminance() })
    }

    @Test
    fun agentReplyUsesWhiteCardWithSubtleBorderInLightModeAndKeepsDarkElevation() {
        val light = lightColorScheme().onWhiteCanvas()
        val colors = buildRhoSemanticColors(light, isDark = false)
        val alternate = light.copy(tertiaryContainer = Color(0xFFBBF4DD))
        val alternateColors = buildRhoSemanticColors(alternate, isDark = false)
        assertEquals(light.surface, colors.agentBubbleContainer)
        assertEquals(colors.agentBubbleContainer, alternateColors.agentBubbleContainer)
        assertNotNull(colors.agentBubbleBorder)
        assertTrue(colors.agentBubbleBorder!!.alpha > 0f)
        assertEquals(colors.userBubbleContainer, alternateColors.userBubbleContainer)
        assertNotEquals(colors.userBubbleContainer, colors.agentBubbleContainer)
        assertNotEquals(colors.inlineCodeContainer, colors.agentBubbleContainer)

        val dark = darkColorScheme()
        val darkColors = buildRhoSemanticColors(dark, isDark = true)
        assertEquals(dark.surfaceContainerLow, darkColors.agentBubbleContainer)
        assertNull(darkColors.agentBubbleBorder)
    }

    @Test
    fun quotedTextStaysDistinctFromTheBubbleAndComposer() {
        for (dark in listOf(false, true)) {
            val scheme = if (dark) darkColorScheme() else lightColorScheme().onWhiteCanvas()
            val colors = buildRhoSemanticColors(scheme, dark)
            assertNotEquals(colors.quoteContainer, colors.userBubbleContainer)
            assertNotEquals(colors.quoteContainer, colors.composerContainer)
            assertNotEquals(colors.userBubbleContainer, scheme.surface)
            for ((fg, bg) in listOf(
                scheme.onSurface to colors.agentBubbleContainer,
                colors.onQuoteContainer to colors.quoteContainer,
                colors.onUserBubbleContainer to colors.userBubbleContainer,
            )) {
                val a = fg.luminance()
                val b = bg.luminance()
                assertTrue((maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f) >= 4.5f)
            }
        }
    }
}
