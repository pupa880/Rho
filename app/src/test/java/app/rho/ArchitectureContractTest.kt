package app.rho

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automated architecture guardrails enforcing Rho's layering boundaries, file size limits,
 * and function parameter limits defined in `AGENTS.md`.
 */
class ArchitectureContractTest {

    private fun locateRepoRoot(): File {
        val candidates = listOf(
            File(".."),
            File("."),
        )
        return candidates.firstOrNull { File(it, "app/src/main").isDirectory && File(it, "shell-core/src/main").isDirectory }
            ?: error("Unable to locate repository root from ${File(".").absolutePath}")
    }

    private fun ktFilesUnder(dir: File, excludeNames: Set<String> = emptySet()): List<File> {
        if (!dir.isDirectory) return emptyList()
        return dir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name !in excludeNames }
            .sortedBy { it.path }
            .toList()
    }

    private fun importsOf(file: File): List<String> =
        file.readLines()
            .map { it.trim() }
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").trim() }

    private fun assertNoForbiddenImports(
        layerLabel: String,
        dir: File,
        forbiddenPrefixes: List<String>,
    ) {
        val violations = mutableListOf<String>()
        for (file in ktFilesUnder(dir)) {
            for (imp in importsOf(file)) {
                if (forbiddenPrefixes.any { imp.startsWith(it) }) {
                    violations += "${file.path} -> $imp"
                }
            }
        }
        assertTrue(
            "$layerLabel must not import forbidden layers:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun coreModelHasZeroExternalLayerDependencies() {
        val root = locateRepoRoot()
        assertNoForbiddenImports(
            layerLabel = "core.model",
            dir = File(root, "app/src/main/java/app/rho/core/model"),
            forbiddenPrefixes = listOf(
                "app.rho.core.protocol.",
                "app.rho.core.data.",
                "app.rho.platform.",
                "app.rho.ui.",
                "android.",
                "androidx.",
            ),
        )
    }

    @Test
    fun coreProtocolHasZeroDataPlatformUiOrAndroidDependencies() {
        val root = locateRepoRoot()
        assertNoForbiddenImports(
            layerLabel = "core.protocol",
            dir = File(root, "app/src/main/java/app/rho/core/protocol"),
            forbiddenPrefixes = listOf(
                "app.rho.core.data.",
                "app.rho.platform.",
                "app.rho.ui.",
                "android.",
                "androidx.",
            ),
        )
    }

    @Test
    fun coreDataHasZeroPlatformUiOrAndroidDependencies() {
        val root = locateRepoRoot()
        assertNoForbiddenImports(
            layerLabel = "core.data",
            dir = File(root, "app/src/main/java/app/rho/core/data"),
            forbiddenPrefixes = listOf(
                "app.rho.platform.",
                "app.rho.ui.",
                "android.",
                "androidx.",
            ),
        )
    }

    @Test
    fun platformHasZeroReverseUiDependencies() {
        val root = locateRepoRoot()
        assertNoForbiddenImports(
            layerLabel = "platform",
            dir = File(root, "app/src/main/java/app/rho/platform"),
            forbiddenPrefixes = listOf("app.rho.ui."),
        )
    }

    @Test
    fun uiScreensHaveZeroDirectCoreDataOrPlatformDependencies() {
        val root = locateRepoRoot()
        assertNoForbiddenImports(
            layerLabel = "ui.screens",
            dir = File(root, "app/src/main/java/app/rho/ui/screens"),
            forbiddenPrefixes = listOf(
                "app.rho.core.data.",
                "app.rho.platform.",
            ),
        )
    }

    @Test
    fun sourceFilesStayWithinLineCountBudget() {
        val root = locateRepoRoot()
        val violations = mutableListOf<String>()

        val mainDirs = listOf(
            File(root, "app/src/main/java"),
            File(root, "shell-core/src/main"),
        )
        for (dir in mainDirs) {
            for (file in ktFilesUnder(dir, excludeNames = GENERATED_SOURCE_FILES)) {
                val lines = file.readLines().size
                if (lines > MAX_MAIN_FILE_LINES) {
                    violations += "${file.relativeTo(root).path}: $lines lines (limit $MAX_MAIN_FILE_LINES)"
                }
            }
        }

        val auxDirs = listOf(
            File(root, "app/src/debug/java"),
            File(root, "app/src/test/java"),
        )
        for (dir in auxDirs) {
            for (file in ktFilesUnder(dir)) {
                val lines = file.readLines().size
                if (lines > MAX_AUX_FILE_LINES) {
                    violations += "${file.relativeTo(root).path}: $lines lines (limit $MAX_AUX_FILE_LINES)"
                }
            }
        }

        assertTrue(
            "Source files exceeded line count budget (AGENTS.md):\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun functionsAndComposablesStayWithinParameterBudget() {
        val root = locateRepoRoot()
        val funDeclRegex = Regex(
            pattern = """^[ \t]*(?:(?:public|private|internal|protected|override|suspend|inline|operator|infix|tailrec|external|actual|expect)\s+)*fun\s+(?:<[^>\n]+>\s*)?(?:[\w.<>?,\s]+\.)?(\w+)\s*\(""",
            option = RegexOption.MULTILINE,
        )
        val violations = mutableListOf<String>()
        val mainDirs = listOf(
            File(root, "app/src/main/java"),
            File(root, "shell-core/src/main"),
        )
        for (dir in mainDirs) {
            for (file in ktFilesUnder(dir, excludeNames = GENERATED_SOURCE_FILES)) {
                val content = file.readText()
                for (match in funDeclRegex.findAll(content)) {
                    val count = countParametersInSignature(content, match.range.last)
                    if (count > MAX_FUNCTION_PARAMS) {
                        val line = content.substring(0, match.range.first).count { it == '\n' } + 1
                        violations += "${file.relativeTo(root).path}:$line fun ${match.groupValues[1]} has $count params (limit $MAX_FUNCTION_PARAMS)"
                    }
                }
            }
        }

        assertTrue(
            "Functions/Composables exceeded $MAX_FUNCTION_PARAMS-parameter limit (AGENTS.md):\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    private fun countParametersInSignature(text: String, openParenIndex: Int): Int {
        var depth = 0
        var angle = 0
        var inString = false
        var inChar = false
        var escaped = false
        var count = 0
        var hasContent = false
        var i = openParenIndex
        val n = text.length

        while (i < n) {
            val ch = text[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
                i++
                continue
            }
            if (inChar) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '\'') inChar = false
                i++
                continue
            }
            when {
                ch == '"' -> {
                    inString = true
                    if (depth >= 1) hasContent = true
                }
                ch == '\'' -> {
                    inChar = true
                    if (depth >= 1) hasContent = true
                }
                ch == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    while (i < n && text[i] != '\n') i++
                    continue
                }
                ch == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < n && !(text[i] == '*' && text[i + 1] == '/')) i++
                    i += 2
                    continue
                }
                ch == '(' -> {
                    if (depth >= 1) hasContent = true
                    depth++
                }
                ch == ')' -> {
                    depth--
                    if (depth == 0) {
                        if (hasContent) count++
                        return count
                    }
                }
                ch == '<' -> {
                    angle++
                    if (depth >= 1) hasContent = true
                }
                ch == '>' -> {
                    if (angle > 0) angle--
                    if (depth >= 1) hasContent = true
                }
                ch == ',' && depth == 1 && angle == 0 -> {
                    if (hasContent) count++
                    hasContent = false
                }
                !ch.isWhitespace() && depth >= 1 -> {
                    hasContent = true
                }
            }
            i++
        }
        return count
    }

    companion object {
        private val GENERATED_SOURCE_FILES = setOf("LucideVectors.kt")
        private const val MAX_MAIN_FILE_LINES = 700
        private const val MAX_AUX_FILE_LINES = 800
        private const val MAX_FUNCTION_PARAMS = 8
    }
}
