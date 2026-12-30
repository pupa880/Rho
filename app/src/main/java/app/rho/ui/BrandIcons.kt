package app.rho.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rho.R
import app.rho.ui.theme.LocalRhoIsDark

private val RHO_MARK_PATH = Path().apply {
    moveTo(19f, 48.5f)
    cubicTo(19f, 38.5f, 20f, 30f, 22f, 24f)
    cubicTo(25f, 15f, 41.5f, 14f, 45.5f, 23.5f)
    cubicTo(49f, 31.8f, 40.5f, 40.5f, 26.5f, 38f)
}
private val RHO_MARK_STROKE = Stroke(width = 4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
private val RHO_MARK_DOT1 = Offset(27.8f, 28.4f)
private val RHO_MARK_DOT2 = Offset(34f, 27.6f)
private val RHO_MARK_DOT3 = Offset(40.2f, 26.8f)

/**
 * Pure ρ brand mark (stroke + 3 colored dots, no card/background).
 * Respects manual in-app ThemeMode overrides immediately via [LocalRhoIsDark].
 */
@Composable
fun RhoMark(
    size: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    val isDark = LocalRhoIsDark.current
    val strokeColor = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val dot1 = if (isDark) Color(0xFF94A3B8) else Color(0xFF334155)
    val dot2 = if (isDark) Color(0xFF38BDF8) else Color(0xFF0284C7)
    val dot3 = if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)

    Canvas(modifier = modifier.size(size)) {
        val sx = this.size.width / 36f
        val sy = this.size.height / 40f
        val s = minOf(sx, sy)
        val dx = (this.size.width - 36f * s) / 2f
        val dy = (this.size.height - 40f * s) / 2f

        withTransform({
            translate(dx - 14f * s, dy - 13f * s)
            scale(s, s, pivot = Offset.Zero)
        }) {
            drawPath(
                path = RHO_MARK_PATH,
                color = strokeColor,
                style = RHO_MARK_STROKE,
            )
            drawCircle(color = dot1, radius = 2.2f, center = RHO_MARK_DOT1)
            drawCircle(color = dot2, radius = 2.2f, center = RHO_MARK_DOT2)
            drawCircle(color = dot3, radius = 2.2f, center = RHO_MARK_DOT3)
        }
    }
}

data class BrandIconSpec(
    @param:DrawableRes val resId: Int,
    val monochrome: Boolean = true,
    /** Optical scale correction so dense glyphs (OpenRouter/Grok) match lighter ones (DeepSeek). */
    val opticalScale: Float = 1f,
)

object BrandIconMatcher {
    private val OPENAI_O_SERIES_RE = Regex("""(^|.*[/: ])o[134](-|$|:| ).*""")

    /** Matches [modelId] first so mixed relays show each model's true vendor icon; falls back to [providerName]. */
    fun match(modelId: String?, providerName: String? = null): BrandIconSpec {
        matchText(modelId.orEmpty().lowercase())?.let { return it }
        matchText(providerName.orEmpty().lowercase())?.let { return it }
        return BrandIconSpec(R.drawable.ic_rho_logo, monochrome = false, opticalScale = 1f)
    }

    private fun matchText(value: String): BrandIconSpec? {
        if (value.isBlank()) return null
        return when {
            value.contains("deepseek") -> BrandIconSpec(R.drawable.ic_brand_deepseek, monochrome = false, opticalScale = 1.05f)
            value.contains("claude") || value.contains("anthropic") -> BrandIconSpec(R.drawable.ic_brand_claude, monochrome = false, opticalScale = 0.96f)
            value.contains("gemini") || value.contains("google") || value.contains("gemma") -> BrandIconSpec(R.drawable.ic_brand_gemini, monochrome = false, opticalScale = 0.94f)
            value.contains("qwen") || value.contains("qvq") || value.contains("dashscope") || value.contains("通义") -> BrandIconSpec(R.drawable.ic_brand_qwen, monochrome = false, opticalScale = 0.94f)
            value.contains("glm") || value.contains("zhipu") || value.contains("chatglm") || value.contains("智谱") -> BrandIconSpec(R.drawable.ic_brand_zhipu, monochrome = false, opticalScale = 0.96f)
            value.contains("kimi") || value.contains("moonshot") -> BrandIconSpec(R.drawable.ic_brand_moonshot, monochrome = true, opticalScale = 0.90f)
            value.contains("grok") || value.contains("xai") -> BrandIconSpec(R.drawable.ic_brand_grok, monochrome = true, opticalScale = 0.88f)
            value.contains("mistral") || value.contains("mixtral") || value.contains("codestral") -> BrandIconSpec(R.drawable.ic_brand_mistral, monochrome = false, opticalScale = 0.92f)
            value.contains("llama") || value.contains("meta/") -> BrandIconSpec(R.drawable.ic_brand_meta, monochrome = false, opticalScale = 1.0f)
            value.contains("siliconflow") || value.contains("siliconcloud") -> BrandIconSpec(R.drawable.ic_brand_siliconflow, monochrome = false, opticalScale = 0.96f)
            value.contains("gpt") || OPENAI_O_SERIES_RE.matches(value) || value.contains("openai") -> BrandIconSpec(R.drawable.ic_brand_openai, monochrome = true, opticalScale = 0.96f)
            value.contains("openrouter") -> BrandIconSpec(R.drawable.ic_brand_openrouter, monochrome = true, opticalScale = 0.82f)
            else -> null
        }
    }
}

@Composable
fun BrandIcon(
    modelId: String?,
    providerName: String? = null,
    size: Dp = 18.dp,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier,
) {
    val spec = BrandIconMatcher.match(modelId, providerName)
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        val innerSize = size * spec.opticalScale
        if (spec.resId == R.drawable.ic_rho_logo) {
            RhoMark(size = innerSize)
        } else if (spec.monochrome) {
            Icon(
                painter = painterResource(id = spec.resId),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(innerSize),
            )
        } else {
            Image(
                painter = painterResource(id = spec.resId),
                contentDescription = null,
                modifier = Modifier.size(innerSize),
            )
        }
    }
}
