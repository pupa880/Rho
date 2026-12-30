package app.rho.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import app.rho.R
import app.rho.core.model.ConnectorId
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoThemeTokens

private val GRAYSCALE_COLOR_FILTER = ColorFilter.colorMatrix(
    ColorMatrix().apply { setToSaturation(0f) },
)

/**
 * Renders the unified built-in icon for a connector:
 * - Third-party platforms use official-color borderless vector marks (muted when disabled).
 * - System/protocol connectors ([ConnectorId.MCP], [ConnectorId.DEVICE]) use unified [RhoIcons]
 *   monochrome vectors tinted by the active theme so they match across Tools and Connectors screens.
 */
@Composable
fun ConnectorIcon(
    connectorId: ConnectorId,
    size: Dp = RhoIconSize.lg,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    when (connectorId) {
        ConnectorId.MCP,
        ConnectorId.DEVICE,
        -> {
            val icon = if (connectorId == ConnectorId.MCP) RhoIcons.Mcp else RhoIcons.Device
            val tint = if (enabled) {
                MaterialTheme.colorScheme.primary
            } else {
                RhoThemeTokens.colors.disabledContent
            }
            Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = connectorId.label,
                    tint = tint,
                    modifier = Modifier.size(size),
                )
            }
        }

        else -> {
            val (resId, opticalScale) = when (connectorId) {
                ConnectorId.BILIBILI -> R.drawable.ic_connector_bilibili to 1.0f
                ConnectorId.DOUBAN -> R.drawable.ic_connector_douban to 0.94f
                ConnectorId.HUPU -> R.drawable.ic_connector_hupu to 0.92f
                ConnectorId.WEIBO -> R.drawable.ic_connector_weibo to 1.02f
                ConnectorId.ZHIHU -> R.drawable.ic_connector_zhihu to 1.02f
                ConnectorId.TIEBA -> R.drawable.ic_connector_tieba to 0.96f
                ConnectorId.COOLAPK -> R.drawable.ic_connector_coolapk to 1.02f
                ConnectorId.TONGHUASHUN -> R.drawable.ic_connector_tonghuashun to 1.02f
                ConnectorId.MCP, ConnectorId.DEVICE -> error("Handled above")
            }
            Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
                Image(
                    painter = painterResource(id = resId),
                    contentDescription = connectorId.label,
                    alpha = if (enabled) 1f else 0.45f,
                    colorFilter = if (enabled) null else GRAYSCALE_COLOR_FILTER,
                    modifier = Modifier.size(size * opticalScale),
                )
            }
        }
    }
}
