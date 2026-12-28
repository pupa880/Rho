package app.rho.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rho.R
import app.rho.core.model.ConnectorId

/**
 * Renders the official built-in brand icon for a connector in its original brand color.
 */
@Composable
fun ConnectorIcon(
    connectorId: ConnectorId,
    size: Dp = 22.dp,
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
        modifier = modifier.size(size),
    )
}
