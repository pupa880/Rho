package app.rho.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Static & unit guardrails enforcing Rho's unified `ui/motion/` abstraction layer so new UI
 * screens automatically keep consistent transitions without requiring manual audits every time.
 */
class MotionContractTest {

    private fun locateUiRoot(): File {
        val candidates = listOf(
            File("src/main/java/app/rho/ui"),
            File("app/src/main/java/app/rho/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Unable to locate app/src/main/java/app/rho/ui from ${File(".").absolutePath}")
    }

    private fun uiSourceFiles(): List<File> =
        locateUiRoot()
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .toList()

    @Test
    fun noBareExpandLessToggleIconsInUi() {
        val violations = mutableListOf<String>()
        for (file in uiSourceFiles()) {
            val content = file.readText()
            if ("Icons.Outlined.ExpandLess" in content || "Icons.Rounded.ExpandLess" in content) {
                violations += file.path
            }
        }
        assertTrue(
            "Use RhoExpandChevron or RhoCollapsibleSection from app.rho.ui.motion instead of swapping ExpandLess/ExpandMore icons:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun noHardcodedNavSlideDelaysInScreens() {
        val screensDir = File(locateUiRoot(), "screens")
        val delayRegex = Regex("""\bdelay\(\s*(29\d|3[0-5]\d)L?\s*\)""")
        val violations = mutableListOf<String>()
        for (file in screensDir.walkTopDown().filter { it.isFile && it.extension == "kt" }) {
            file.readLines().forEachIndexed { idx, line ->
                if (delayRegex.containsMatchIn(line)) {
                    violations += "${file.path}:${idx + 1}: ${line.trim()}"
                }
            }
        }
        assertTrue(
            "Use rememberOverlayTransitionSettled() / LocalOverlayTransitionSettled instead of hardcoding ~300ms navigation slide delays:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun noBareUnconfiguredAnimatedVisibilityInUi() {
        // Matches AnimatedVisibility(visible = ...) where no enter= or exit= parameter is passed.
        val callStartRegex = Regex("""\bAnimatedVisibility\s*\(""")
        val violations = mutableListOf<String>()
        for (file in uiSourceFiles()) {
            val text = file.readText()
            for (match in callStartRegex.findAll(text)) {
                val args = extractParenthesizedArgs(text, match.range.last)
                val hasTransitionSpec = args.contains("enter =") || args.contains("exit =") ||
                    args.contains("enter=") || args.contains("exit=")
                if (!hasTransitionSpec) {
                    val lineNumber = text.substring(0, match.range.first).count { it == '\n' } + 1
                    violations += "${file.path}:$lineNumber: AnimatedVisibility($args)"
                }
            }
        }
        assertTrue(
            "Prefer RhoReveal / RhoHorizontalBadgeReveal / RhoToolbarActionReveal or pass explicit enter=/exit= specs from RhoMotion:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun animateContentSizeRestrictedToAllowlistedContainers() {
        val allowlist = setOf(
            "PreviewTransition.kt",
            "QueuedMessagePanel.kt",
        )
        val violations = mutableListOf<String>()
        for (file in uiSourceFiles()) {
            if (file.name in allowlist) continue
            val lines = file.readLines()
            lines.forEachIndexed { idx, line ->
                if (line.contains(".animateContentSize(")) {
                    violations += "${file.path}:${idx + 1}: ${line.trim()}"
                }
            }
        }
        assertTrue(
            "Avoid ad-hoc animateContentSize() (especially inside LazyColumn items). Use PreviewTransition.previewHeightTransition or add a documented non-list wrapper in ui/motion:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun overlayPredictiveBackStateMapsProgressBoundsSafely() {
        val state = OverlayPredictiveBackState()
        assertEquals(0f, state.dragFraction, 0.0001f)
        assertTrue(NAV_PREDICTIVE_BACK_MAX_DRAG in 0.4f..0.75f)
    }

    private fun extractParenthesizedArgs(text: String, openParenIndex: Int): String {
        var depth = 0
        var i = openParenIndex
        while (i < text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) {
                        return text.substring(openParenIndex + 1, i)
                    }
                }
            }
            i++
        }
        return ""
    }
}
