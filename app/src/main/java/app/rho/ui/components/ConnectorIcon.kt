package app.rho.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rho.R
import app.rho.core.model.ConnectorId

private val GRAYSCALE_COLOR_FILTER = ColorFilter.colorMatrix(
    ColorMatrix().apply { setToSaturation(0f) },
)

/**
 * Renders the official built-in brand icon for a connector in its original brand color,
 * or desaturated/muted when [enabled] is false.
 */
@Composable
fun ConnectorIcon(
    connectorId: ConnectorId,
    size: Dp = 22.dp,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val resId = when (connectorId) {
        ConnectorId.BILIBILI -> R.drawable.ic_connector_bilibili
        ConnectorId.DOUBAN -> R.drawable.ic_connector_douban
        ConnectorId.HUPU -> R.drawable.ic_connector_hupu
        ConnectorId.WEIBO -> R.drawable.ic_connector_weibo
        ConnectorId.ZHIHU -> R.drawable.ic_connector_zhihu
        ConnectorId.TIEBA -> R.drawable.ic_connector_tieba
        ConnectorId.COOLAPK -> R.drawable.ic_connector_coolapk
        ConnectorId.TONGHUASHUN -> R.drawable.ic_connector_tonghuashun
        ConnectorId.MCP -> R.drawable.ic_connector_mcp
        ConnectorId.DEVICE -> R.drawable.ic_connector_device
    }
    Image(
        painter = painterResource(id = resId),
        contentDescription = connectorId.label,
        alpha = if (enabled) 1f else 0.45f,
        colorFilter = if (enabled) null else GRAYSCALE_COLOR_FILTER,
        modifier = modifier.size(size),
    )
}
