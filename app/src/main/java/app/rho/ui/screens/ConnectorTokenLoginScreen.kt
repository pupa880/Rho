package app.rho.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Reusable credential import screen for connectors that support optional Token / Cookie login
 * (Douban Frodo Bearer Token, Hupu Web Cookie).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectorTokenLoginScreen(
    title: String,
    hint: String,
    fieldLabel: String,
    fieldPlaceholder: String,
    optionalFieldLabel: String? = null,
    optionalFieldPlaceholder: String? = null,
    maskPrimary: Boolean = true,
    onSubmit: suspend (primary: String, optional: String?) -> Result<String>,
    onLoginSuccess: () -> Unit,
    onBack: () -> Unit,
) {
    var primaryText by remember { mutableStateOf("") }
    var optionalText by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !isSubmitting) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            OutlinedTextField(
                value = primaryText,
                onValueChange = {
                    primaryText = it
                    errorMessage = null
                },
                label = { Text(fieldLabel) },
                placeholder = { Text(fieldPlaceholder) },
                enabled = !isSubmitting,
                visualTransformation = if (maskPrimary) {
                    PasswordVisualTransformation()
                } else {
                    androidx.compose.ui.text.input.VisualTransformation.None
                },
                minLines = if (maskPrimary) 1 else 3,
                maxLines = if (maskPrimary) 2 else 6,
                modifier = Modifier.fillMaxWidth(),
            )

            if (optionalFieldLabel != null) {
                OutlinedTextField(
                    value = optionalText,
                    onValueChange = {
                        optionalText = it
                        errorMessage = null
                    },
                    label = { Text(optionalFieldLabel) },
                    placeholder = { optionalFieldPlaceholder?.let { Text(it) } },
                    enabled = !isSubmitting,
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (errorMessage != null) {
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = {
                    val trimmed = primaryText.trim()
                    if (trimmed.isEmpty()) {
                        errorMessage = "请输入$fieldLabel"
                        return@Button
                    }
                    isSubmitting = true
                    errorMessage = null
                    scope.launch {
                        val res = onSubmit(
                            trimmed,
                            optionalText.trim().takeIf { it.isNotEmpty() },
                        )
                        isSubmitting = false
                        res.fold(
                            onSuccess = { onLoginSuccess() },
                            onFailure = { err ->
                                errorMessage = err.message ?: "验证失败，请检查输入内容"
                            },
                        )
                    }
                },
                enabled = !isSubmitting && primaryText.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("正在验证…")
                } else {
                    Text("验证并保存")
                }
            }
        }
    }
}
