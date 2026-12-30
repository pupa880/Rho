package app.rho.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static contract guardrails enforcing Rho's unified Lucide [app.rho.ui.icons.RhoIcons] registry
 * and borderless vector connector icons.
 */
class DesignSystemContractTest {

    private fun locateAppMainRoot(): File {
        val candidates = listOf(
            File("src/main"),
            File("app/src/main"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Unable to locate app/src/main from ${File(".").absolutePath}")
    }

    @Test
    fun noDirectMaterialIconsImportsInUi() {
        val uiRoot = File(locateAppMainRoot(), "java/app/rho/ui")
        val violations = mutableListOf<String>()
        uiRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val text = file.readText()
                if ("androidx.compose.material.icons." in text) {
                    violations += file.path
                }
            }
        assertTrue(
            "Use app.rho.ui.icons.RhoIcons instead of direct Material Icons imports:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun noRasterConnectorBitmapsInRes() {
        val resDir = File(locateAppMainRoot(), "res")
        val rasterConnectors = resDir.walkTopDown()
            .filter { it.isFile && it.name.startsWith("ic_connector_") && it.extension.lowercase() in setOf("png", "jpg", "webp") }
            .map { it.path }
            .toList()
        assertTrue(
            "Connector icons must be crisp borderless vector drawables or RhoIcons vectors, not raster bitmaps:\n${rasterConnectors.joinToString("\n")}",
            rasterConnectors.isEmpty(),
        )
    }
}
