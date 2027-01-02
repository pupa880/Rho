package app.rho.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.rho.ui.theme.RhoIconSize

/**
 * Consistent section label used across settings and tool overview lists.
 */
@Composable
fun SettingsSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}

@androidx.compose.runtime.Immutable
data class SettingsBarAction(
    val label: String,
    val enabled: Boolean = true,
    val icon: ImageVector? = null,
    val onClick: () -> Unit,
)

/**
 * Fixed bottom action bar shared by settings form screens.
 */
@Composable
fun SettingsSaveBottomBar(
    primary: SettingsBarAction,
    modifier: Modifier = Modifier,
    secondary: SettingsBarAction? = null,
) {
    Surface(
        tonalElevation = 2.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (secondary != null) {
                OutlinedButton(
                    onClick = secondary.onClick,
                    enabled = secondary.enabled,
                    modifier = Modifier.weight(1f),
                ) {
                    if (secondary.icon != null) {
                        Icon(secondary.icon, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(secondary.label)
                }
            }
            Button(
                onClick = primary.onClick,
                enabled = primary.enabled,
                modifier = Modifier.weight(1f),
            ) {
                if (primary.icon != null) {
                    Icon(primary.icon, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(primary.label)
            }
        }
    }
}
