package app.rho.shell.commands

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.GitIgnoreMatcher
import app.rho.shell.core.ImageHeaderSniffer
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.VirtualFileInfo
import app.rho.shell.core.VirtualFs
import app.rho.shell.core.commandSpec
import java.io.File
import java.util.Locale

internal fun navCommands(): List<CommandSpec> = listOf(
    commandSpec("pwd", CommandCategory.NAV, "Print current working directory", "Usage: pwd") { ctx ->
        CommandResult.ok(ctx.session.formattedPwd() + "\n")
    },
    commandSpec("cd", CommandCategory.NAV, "Change current directory", "Usage: cd [DIR | -]") { ctx ->
        val raw = ctx.args.firstOrNull { it != "--" } ?: "/"
        if (raw == "-") {
            val prev = ctx.session.prevCwdRelative
                ?: return@commandSpec CommandResult.err("cd: OLDPWD not set", CliErrorCode.INVALID_ARGS, 1)
            val current = ctx.session.cwdRelative
            ctx.session.cwdRelative = prev
            ctx.session.prevCwdRelative = current
            return@commandSpec CommandResult.ok(ctx.session.formattedPwd() + "\n")
        }
        val resolved = ctx.fs.resolve(raw, ctx.cwd)
        if (!resolved.exists()) return@commandSpec CommandResult.err("cd: no such directory: '$raw'", CliErrorCode.NOT_FOUND, 1)
        if (!resolved.isDirectory) return@commandSpec CommandResult.err("cd: not a directory: '$raw'", CliErrorCode.INVALID_ARGS, 1)
        ctx.session.prevCwdRelative = ctx.session.cwdRelative
        ctx.session.cwdRelative = ctx.fs.toRelativePath(resolved)
        CommandResult.ok()
    },
    commandSpec(
        name = "ls",
        category = CommandCategory.NAV,
        summary = "List directory contents",
        usage = "Usage: ls [-l] [-a] [-h] [-R] [-1] [--tree] [PATH...]",
    ) { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "l", "a", "A", "R", "1", "tree", "human-readable"),
            shortAliases = mapOf("T" to "tree"),
        ).getOrElse { return@commandSpec CommandResult.err("ls: ${it.message}") }
        if (parsed.has("tree")) {
            val target = parsed.positionals.firstOrNull() ?: "."
            return@commandSpec CommandResult.ok(renderTree(ctx.fs, ctx.cwd, target, maxDepth = 4, includeHidden = parsed.has("a", "A"), showSize = parsed.has("l")))
        }
        val longFmt = parsed.has("l")
        val showAll = parsed.has("a", "A")
        val human = parsed.has("h", "human-readable")
        val recursive = parsed.has("R")
        val targets = parsed.positionals.ifEmpty { listOf(".") }
        val sb = StringBuilder()
        val multi = targets.size > 1 || recursive

        fun fmt(info: VirtualFileInfo): String {
            val suffix = if (info.isDirectory) "/" else ""
            if (!longFmt) return info.name + suffix
            val kind = if (info.isDirectory) "d" else "-"
            val sz = (if (human) VirtualFs.formatHumanSize(info.sizeBytes) else info.sizeBytes.toString()).padStart(8)
            return "$kind $sz  ${formatTimestamp(info.lastModifiedMs)}  ${info.name}$suffix"
        }

        fun listDir(rel: String, header: String?) {
            val entries = ctx.fs.listEntries(rel, ctx.cwd, showAll)
            if (header != null) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(header).append(":\n")
            }
            for (e in entries) sb.append(fmt(e)).append('\n')
            if (recursive) {
                for (e in entries) if (e.isDirectory) listDir("/${e.relativePath}", "/${e.relativePath}")
            }
        }

        for (t in targets) {
            val resolved = ctx.fs.resolve(t, ctx.cwd)
            if (!resolved.exists()) return@commandSpec CommandResult.err("ls: cannot access '$t': No such file or directory", CliErrorCode.NOT_FOUND, 1)
            if (resolved.isFile) {
                sb.append(fmt(ctx.fs.stat(t, ctx.cwd))).append('\n')
            } else {
                val rel = ctx.fs.toRelativePath(resolved)
                listDir(t, if (multi) rel.ifEmpty { "." } else null)
            }
        }
        CommandResult.ok(sb.toString())
    },
    commandSpec(
        name = "tree",
        category = CommandCategory.NAV,
        summary = "Display directory tree",
        usage = "Usage: tree [-L DEPTH] [-a] [-d] [-s] [DIR]",
    ) { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "a", "d", "s"),
            valueFlags = setOf("L"),
        ).getOrElse { return@commandSpec CommandResult.err("tree: ${it.message}") }
        val maxDepth = parsed.int("L", default = 4, min = 1, max = 16).getOrElse {
            return@commandSpec CommandResult.err("tree: ${it.message}")
        }
        val target = parsed.positionals.firstOrNull() ?: "."
        val out = renderTree(
            fs = ctx.fs,
            cwd = ctx.cwd,
            target = target,
            maxDepth = maxDepth,
            includeHidden = parsed.has("a"),
            dirsOnly = parsed.has("d"),
            showSize = parsed.has("s"),
        )
        CommandResult.ok(out)
    },
    commandSpec(
        name = "fd",
        category = CommandCategory.NAV,
        summary = "Modern fast file finder (alternative to find)",
        usage = "Usage: fd [-e EXT]... [-t f|d] [-d DEPTH] [-H] [-I] [-0] [-s|-i] [-g] [-E GLOB] [-x CMD...|-X CMD...] [PATTERN] [PATH]",
    ) { ctx ->
        // Split off -x / -X trailing command template so its flags belong to the subcommand, not fd.
        val execIdx = ctx.args.indexOfFirst { it == "-x" || it == "--exec" }
        val execBatchIdx = ctx.args.indexOfFirst { it == "-X" || it == "--exec-batch" }
        val splitAt = listOf(execIdx, execBatchIdx).filter { it >= 0 }.minOrNull()
        val fdArgs = if (splitAt != null) ctx.args.subList(0, splitAt) else ctx.args
        val execTemplate = if (splitAt != null) ctx.args.subList(splitAt + 1, ctx.args.size).filterNot { it == ";" } else emptyList()
        val execBatch = splitAt != null && splitAt == execBatchIdx

        val parsed = ParsedArgs.parse(
            fdArgs,
            booleanFlags = setOf("h", "help", "H", "hidden", "I", "no-ignore", "0", "print0", "i", "ignore-case", "s", "case-sensitive", "g", "glob", "F", "fixed-strings"),
            valueFlags = setOf("e", "extension", "t", "type", "d", "max-depth", "E", "exclude"),
            shortAliases = mapOf("e" to "extension", "t" to "type", "d" to "max-depth", "E" to "exclude", "I" to "no-ignore", "0" to "print0"),
        ).getOrElse { return@commandSpec CommandResult.err("fd: ${it.message}") }

        val pattern = parsed.positionals.getOrNull(0)
        val searchRoot = parsed.positionals.getOrNull(1) ?: "."
        val startFile = ctx.fs.resolve(searchRoot, ctx.cwd)
        if (!startFile.exists()) return@commandSpec CommandResult.err("fd: path not found: '$searchRoot'", CliErrorCode.NOT_FOUND, 1)

        val includeHidden = parsed.has("H", "hidden")
        val useGitIgnore = !parsed.has("no-ignore")
        val gitIgnore = if (useGitIgnore) GitIgnoreMatcher(ctx.fs) else null
        val maxDepth = parsed.int("max-depth", default = 32, min = 1, max = 64).getOrElse {
            return@commandSpec CommandResult.err("fd: ${it.message}")
        }
        val exts = parsed.all("extension").map { it.trimStart('.').lowercase(Locale.ROOT) }.toSet()
        val types = parsed.all("type").map { it.lowercase(Locale.ROOT) }.toSet()
        val excludeRegexes = parsed.all("exclude").map { VirtualFs.globToRegex(it, ignoreCase = true) }
        val ignoreCase = when {
            parsed.has("s", "case-sensitive") -> false
            parsed.has("i", "ignore-case") -> true
            pattern != null -> pattern.none { it.isUpperCase() } // smart case like real fd
            else -> true
        }
        val rxOpts = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
        val patternRx = when {
            pattern == null -> null
            parsed.has("F", "fixed-strings") -> Regex(Regex.escape(pattern), rxOpts)
            parsed.has("g", "glob") -> VirtualFs.globToRegex(pattern, ignoreCase)
            else -> runCatching { Regex(pattern, rxOpts) }.getOrElse {
                return@commandSpec CommandResult.err("fd: invalid regex '$pattern': ${it.message}")
            }
        }

        val cwdFile = ctx.fs.resolve(".", ctx.cwd)
        val results = ArrayList<String>()

        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth) return
            val children = dir.listFiles().orEmpty()
                .filter { includeHidden || !it.name.startsWith('.') }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
            for (child in children) {
                if (child.name == ".git" && useGitIgnore) continue
                val isDir = child.isDirectory
                if (gitIgnore != null && gitIgnore.isIgnored(child, isDir)) continue
                if (excludeRegexes.any { it.matches(child.name) }) continue
                val rel = runCatching { child.relativeTo(cwdFile).path.replace(File.separatorChar, '/') }
                    .getOrNull()?.takeIf { it.isNotEmpty() } ?: ctx.fs.toRelativePath(child)
                val typeOk = types.isEmpty() ||
                    ("f" in types && !isDir) || ("file" in types && !isDir) ||
                    ("d" in types && isDir) || ("directory" in types && isDir)
                val extOk = exts.isEmpty() || (!isDir && child.extension.lowercase(Locale.ROOT) in exts)
                val patOk = patternRx == null || patternRx.containsMatchIn(child.name) || patternRx.containsMatchIn(rel)
                if (typeOk && extOk && patOk) {
                    results.add(if (isDir) "$rel/" else rel)
                }
                if (isDir) walk(child, depth + 1)
            }
        }

        walk(startFile, 1)
        if (execTemplate.isNotEmpty()) {
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            var lastExit = 0
            if (execBatch) {
                if (results.isEmpty()) return@commandSpec CommandResult.ok()
                val argv = if (execTemplate.any { "{}" in it }) {
                    execTemplate.flatMap { t -> if (t == "{}") results else listOf(t) }
                } else {
                    execTemplate + results
                }
                val r = ctx.subExecutor(argv, "")
                outBuf.append(r.stdout); errBuf.append(r.stderr); lastExit = r.exitCode
            } else {
                for (item in results) {
                    val cleanItem = item.removeSuffix("/")
                    val argv = if (execTemplate.any { "{}" in it }) {
                        execTemplate.map { it.replace("{}", cleanItem) }
                    } else {
                        execTemplate + cleanItem
                    }
                    val r = ctx.subExecutor(argv, "")
                    if (r.stdout.isNotEmpty()) outBuf.append(r.stdout)
                    if (r.stderr.isNotEmpty()) errBuf.append(r.stderr)
                    if (r.exitCode != 0) lastExit = r.exitCode
                }
            }
            return@commandSpec CommandResult(stdout = outBuf.toString(), stderr = errBuf.toString(), exitCode = lastExit)
        }
        val sep = if (parsed.has("print0")) "\u0000" else "\n"
        CommandResult.ok(if (results.isEmpty()) "" else results.joinToString(sep) + sep)
    },
    commandSpec("stat", CommandCategory.NAV, "Display file metadata", "Usage: stat PATH...") { ctx ->
        if (ctx.args.isEmpty()) return@commandSpec CommandResult.err("stat: missing file operand")
        val sb = StringBuilder()
        for (p in ctx.args.filterNot { it == "--" }) {
            val info = ctx.fs.stat(p, ctx.cwd)
            sb.appendLine("Path: /${info.relativePath}".replace("//", "/"))
            sb.appendLine("Type: ${if (info.isDirectory) "directory" else "file"}")
            sb.appendLine("MIME: ${info.mimeType}")
            sb.appendLine("Size: ${info.sizeBytes} bytes (${VirtualFs.formatHumanSize(info.sizeBytes)})")
            sb.appendLine("Modified: ${formatTimestamp(info.lastModifiedMs)}")
        }
        CommandResult.ok(sb.toString())
    },
    commandSpec("file", CommandCategory.NAV, "Determine file type and basic info", "Usage: file PATH...") { ctx ->
        if (ctx.args.isEmpty()) return@commandSpec CommandResult.err("file: missing file operand")
        val sb = StringBuilder()
        for (p in ctx.args.filterNot { it == "--" || it.startsWith("-") }) {
            val f = ctx.fs.resolve(p, ctx.cwd)
            if (!f.exists()) return@commandSpec CommandResult.err("file: cannot open '$p': No such file or directory", CliErrorCode.NOT_FOUND, 1)
            val rel = ctx.fs.toRelativePath(f).ifEmpty { "/" }
            if (f.isDirectory) {
                val cnt = f.listFiles()?.count { !it.name.startsWith('.') } ?: 0
                sb.appendLine("$rel: directory ($cnt entries)")
            } else {
                val mime = VirtualFs.sniffMime(f)
                val extras = mutableListOf(mime)
                if (mime.startsWith("image/")) {
                    ImageHeaderSniffer.probe(f)?.let { info ->
                        extras.add("${info.width}x${info.height}")
                    }
                }
                extras.add(VirtualFs.formatHumanSize(f.length()))
                if (f.length() <= 5L * 1024L * 1024L && (mime.startsWith("text/") || mime in setOf("application/json", "application/yaml", "application/toml", "application/xml"))) {
                    runCatching {
                        if (!VirtualFs.isLikelyBinary(f.readBytes().take(8192).toByteArray())) {
                            extras.add("UTF-8 text")
                            extras.add("${countFileLines(f)} lines")
                        }
                    }
                }
                sb.appendLine("$rel: ${extras.joinToString(", ")}")
            }
        }
        CommandResult.ok(sb.toString())
    },
    commandSpec("du", CommandCategory.NAV, "Estimate file/directory space usage", "Usage: du [-h] [-s] [PATH...]") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "s")).getOrElse {
            return@commandSpec CommandResult.err("du: ${it.message}")
        }
        val human = parsed.has("h")
        val summary = parsed.has("s")
        val paths = parsed.positionals.ifEmpty { listOf(".") }
        val sb = StringBuilder()
        fun sizeOf(f: File): Long = if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        fun fmt(b: Long) = if (human) VirtualFs.formatHumanSize(b) else "${(b + 1023) / 1024}K"
        for (p in paths) {
            val target = ctx.fs.resolve(p, ctx.cwd)
            if (!target.exists()) return@commandSpec CommandResult.err("du: cannot access '$p'", CliErrorCode.NOT_FOUND, 1)
            if (summary || target.isFile) {
                sb.appendLine("${fmt(sizeOf(target))}\t${ctx.fs.toRelativePath(target).ifEmpty { "." }}")
            } else {
                target.listFiles().orEmpty().filter { !it.name.startsWith('.') }.sortedBy { it.name.lowercase(Locale.ROOT) }
                    .forEach { sb.appendLine("${fmt(sizeOf(it))}\t${ctx.fs.toRelativePath(it)}") }
                sb.appendLine("${fmt(sizeOf(target))}\t${ctx.fs.toRelativePath(target).ifEmpty { "." }}")
            }
        }
        CommandResult.ok(sb.toString())
    },
    commandSpec("basename", CommandCategory.NAV, "Strip directory and optional suffix from path", "Usage: basename PATH [SUFFIX]") { ctx ->
        val p = ctx.args.getOrNull(0) ?: return@commandSpec CommandResult.err("basename: missing operand")
        val trimmed = p.trimEnd('/').ifEmpty { "/" }
        var name = trimmed.substringAfterLast('/')
        val suffix = ctx.args.getOrNull(1)
        if (suffix != null && name.endsWith(suffix) && name != suffix) name = name.removeSuffix(suffix)
        CommandResult.ok("$name\n")
    },
    commandSpec("dirname", CommandCategory.NAV, "Strip last component from path", "Usage: dirname PATH") { ctx ->
        val p = ctx.args.getOrNull(0) ?: return@commandSpec CommandResult.err("dirname: missing operand")
        val trimmed = p.trimEnd('/')
        val dir = when {
            trimmed.isEmpty() -> "/"
            '/' !in trimmed -> "."
            else -> trimmed.substringBeforeLast('/').ifEmpty { "/" }
        }
        CommandResult.ok("$dir\n")
    },
    commandSpec("realpath", CommandCategory.NAV, "Print normalized sandbox path", "Usage: realpath PATH...") { ctx ->
        if (ctx.args.isEmpty()) return@commandSpec CommandResult.err("realpath: missing operand")
        val sb = StringBuilder()
        for (p in ctx.args) {
            val f = ctx.fs.resolve(p, ctx.cwd)
            sb.appendLine("/${ctx.fs.toRelativePath(f)}".replace("//", "/"))
        }
        CommandResult.ok(sb.toString())
    },
)

private fun renderTree(
    fs: VirtualFs,
    cwd: String,
    target: String,
    maxDepth: Int,
    includeHidden: Boolean = false,
    dirsOnly: Boolean = false,
    showSize: Boolean = false,
): String {
    val root = fs.resolve(target, cwd)
    if (!root.exists()) throw NoSuchFileException(root, reason = "No such directory: '$target'")
    val sb = StringBuilder()
    var dirs = 0
    var files = 0
    sb.appendLine(if (target == "." && cwd.isEmpty()) "." else target)

    fun walk(dir: File, prefix: String, depth: Int) {
        if (depth > maxDepth) return
        val entries = dir.listFiles().orEmpty()
            .filter { (includeHidden || !it.name.startsWith('.')) && (!dirsOnly || it.isDirectory) }
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
        entries.forEachIndexed { idx, entry ->
            val last = idx == entries.lastIndex
            val branch = if (last) "└── " else "├── "
            val sizeTag = if (showSize && entry.isFile) " (${VirtualFs.formatHumanSize(entry.length())})" else ""
            val suffix = if (entry.isDirectory) "/" else ""
            sb.appendLine("$prefix$branch${entry.name}$suffix$sizeTag")
            if (entry.isDirectory) {
                dirs++
                walk(entry, prefix + if (last) "    " else "│   ", depth + 1)
            } else {
                files++
            }
        }
    }

    if (root.isDirectory) walk(root, "", 1)
    val summary = if (dirsOnly) "$dirs directories" else "$dirs directories, $files files"
    sb.appendLine("\n$summary")
    return sb.toString()
}
