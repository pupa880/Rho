package app.rho.ui

import app.rho.core.model.WebProviderKind

sealed interface RhoScreen {
    data object Onboarding : RhoScreen
    data object Chat : RhoScreen
    data object Settings : RhoScreen
    data object Providers : RhoScreen
    data class ProviderEditor(val editingProviderId: String?) : RhoScreen
    data object ToolsSettings : RhoScreen
    data object WebToolsSettings : RhoScreen
    data class WebProviderEditor(val kind: WebProviderKind) : RhoScreen
    data class HtmlPreview(val html: String, val title: String = "HTML 预览") : RhoScreen
    data class CodeViewer(val code: String, val language: String = "") : RhoScreen
    data object About : RhoScreen
}
