package app.rho.shell.core

import java.io.File

/**
 * Lightweight `.gitignore` matcher for sandboxed workspace traversal (`rg`, `fd`).
 * Evaluates rules from the workspace root down to each candidate's parent directory.
 */
class GitIgnoreMatcher(private val fs: VirtualFs) {

    private data class Rule(
        val baseRelDir: String,
        val regex: Regex,
        val negated: Boolean,
        val dirOnly: Boolean,
        val matchBasenameOnly: Boolean,
    )

    private val dirRulesCache = HashMap<String, List<Rule>>()

    fun isIgnored(file: File, isDir: Boolean): Boolean {
        val rel = runCatching { fs.toRelativePath(file) }.getOrNull().orEmpty()
        if (rel.isEmpty()) return false

        val segments = rel.split('/')
        var ignored = false
        var dirRel = ""
        for (i in 0 until segments.size) {
            if (i > 0) {
                dirRel = if (dirRel.isEmpty()) segments[i - 1] else "$dirRel/${segments[i - 1]}"
            }
            val rules = rulesForDir(dirRel)
            if (rules.isEmpty()) continue
            val subRel = if (dirRel.isEmpty()) rel else rel.removePrefix("$dirRel/")
            val baseName = file.name
            for (rule in rules) {
                if (rule.dirOnly && !isDir) continue
                val target = if (rule.matchBasenameOnly) baseName else subRel
                if (rule.regex.matches(target)) {
                    ignored = !rule.negated
                }
            }
        }
        return ignored
    }

    private fun rulesForDir(relDir: String): List<Rule> = dirRulesCache.getOrPut(relDir) {
        val dir = if (relDir.isEmpty()) fs.rootDir else File(fs.rootDir, relDir)
        val gitignore = File(dir, ".gitignore")
        if (!gitignore.isFile) return@getOrPut emptyList()
        val text = runCatching { gitignore.readText(Charsets.UTF_8) }.getOrNull() ?: return@getOrPut emptyList()
        text.lineSequence().mapNotNull { parseLine(relDir, it) }.toList()
    }

    private fun parseLine(baseRelDir: String, rawLine: String): Rule? {
        var line = rawLine.trimEnd('\r')
        if (line.isBlank() || line.startsWith('#')) return null
        if (line.startsWith("\\#") || line.startsWith("\\!")) line = line.substring(1)

        var negated = false
        if (line.startsWith('!')) {
            negated = true
            line = line.substring(1)
        }
        val dirOnly = line.endsWith('/')
        if (dirOnly) line = line.trimEnd('/')
        if (line.isEmpty()) return null

        val anchored = line.startsWith('/')
        if (anchored) line = line.trimStart('/')

        val matchBasenameOnly = !anchored && '/' !in line
        val regex = compileGitGlob(line)
        return Rule(
            baseRelDir = baseRelDir,
            regex = regex,
            negated = negated,
            dirOnly = dirOnly,
            matchBasenameOnly = matchBasenameOnly,
        )
    }

    private fun compileGitGlob(pattern: String): Regex {
        val sb = StringBuilder("^")
        var i = 0
        while (i < pattern.length) {
            when (val ch = pattern[i]) {
                '*' -> {
                    if (i + 1 < pattern.length && pattern[i + 1] == '*') {
                        if (i + 2 < pattern.length && pattern[i + 2] == '/') {
                            sb.append("(?:.*/)?")
                            i += 2
                        } else {
                            sb.append(".*")
                            i++
                        }
                    } else {
                        sb.append("[^/]*")
                    }
                }
                '?' -> sb.append("[^/]")
                '[' -> {
                    val close = pattern.indexOf(']', i + 1)
                    if (close > i + 1) {
                        val body = pattern.substring(i + 1, close)
                        sb.append('[').append(if (body.startsWith('!')) "^" + body.drop(1) else body).append(']')
                        i = close
                    } else sb.append("\\[")
                }
                '.', '(', ')', '{', '}', '+', '^', '$', '|', '\\' -> sb.append('\\').append(ch)
                else -> sb.append(ch)
            }
            i++
        }
        sb.append('$')
        return Regex(sb.toString())
    }
}
