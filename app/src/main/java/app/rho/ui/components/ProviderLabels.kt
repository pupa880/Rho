package app.rho.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.WebProviderKind
import app.rho.ui.BrandIcon
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoThemeTokens

@Composable
fun WebProviderIcon(
    kind: WebProviderKind,
    size: Dp = RhoIconSize.lg,
    modifier: Modifier = Modifier,
) {
    when (kind) {
        WebProviderKind.DEEPSEEK -> BrandIcon(modelId = null, providerName = "deepseek", size = size, modifier = modifier)
        WebProviderKind.ZHIPU -> BrandIcon(modelId = null, providerName = "zhipu", size = size, modifier = modifier)
        WebProviderKind.FIRECRAWL,
        WebProviderKind.TAVILY,
        WebProviderKind.EXA,
        WebProviderKind.BOCHA,
        -> Icon(
            imageVector = RhoIcons.Web,
            contentDescription = null,
            tint = RhoThemeTokens.colors.mutedContent,
            modifier = modifier.size(size),
        )
    }
}

fun ReasoningEffort.menuLabel(): String = when (this) {
    ReasoningEffort.AUTO -> "默认"
    ReasoningEffort.NONE -> "关闭"
    ReasoningEffort.MINIMAL -> "极低"
    ReasoningEffort.LOW -> "低"
    ReasoningEffort.MEDIUM -> "中"
    ReasoningEffort.HIGH -> "高"
    ReasoningEffort.XHIGH -> "超高"
    ReasoningEffort.MAX -> "极高"
}

fun ReasoningEffort.badgeLabel(): String? = when (this) {
    ReasoningEffort.AUTO -> null
    ReasoningEffort.NONE -> "关"
    ReasoningEffort.MINIMAL -> "极低"
    ReasoningEffort.LOW -> "低"
    ReasoningEffort.MEDIUM -> "中"
    ReasoningEffort.HIGH -> "高"
    ReasoningEffort.XHIGH -> "超高"
    ReasoningEffort.MAX -> "极高"
}
