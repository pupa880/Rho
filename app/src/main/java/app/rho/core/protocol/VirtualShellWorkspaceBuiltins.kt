package app.rho.core.protocol

import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

internal class ShellWorkspaceContext(
    val fs: WorkspaceFs,
    var cwdRelative: String = "",
    val pdfDriver: PdfToolDriver? = null,
)

/**
 * Sandboxed filesystem, inspection, encoding, and hashing built-ins for Rho's session workspace.
 */
internal object VirtualShellWorkspaceBuiltins {

    private val NAMES = setOf(
        "pwd", "cd", "ls", "find", "stat", "file", "du",
        "mkdir", "touch", "cp", "mv", "rm", "tee",
        "base64", "sha256sum", "md5sum",
    )

    fun isBuiltin(name: String): Boolean = name in NAMES

    fun execute(
        name: String,
        args: List<String>,
        stdin: String,
        workspace: ShellWorkspaceContext,
    ): ShellStepResult = try {
        when (name) {
            "pwd" -> ShellStepResult(stdout = workspace.fs.formatVirtualPwd(workspace.cwdRelative) + "\n", exitCode = 0)
            "cd" -> execCd(args, workspace)
            "ls" -> execLs(args, workspace)
            "find" -> execFind(args, workspace)
            "stat" -> execStat(args, workspace)
            "file" -> execFile(args, workspace)
            "du" -> execDu(args, workspace)
            "mkdir" -> execMkdir(args, workspace)
            "touch" -> execTouch(args, workspace)
            "cp" -> execCp(args, workspace)
            "mv" -> execMv(args, workspace)
            "rm" -> execRm(args, workspace)
            "tee" -> execTee(args, stdin, workspace)
            "base64" -> execBase64(args, stdin, workspace)
            "sha256sum" -> execHash(name, "SHA-256", args, stdin, workspace)
            "md5sum" -> execHash(name, "MD5", args, stdin, workspace)
            else -> VirtualShellBuiltins.err("Unknown workspace command `$name`.")
        }
    } catch (e: SecurityException) {
        errWithCode(CliErrorCode.PERMISSION_DENIED, "$name: ${e.message ?: "Access denied."}")
    } catch (e: NoSuchFileException) {
        errWithCode(CliErrorCode.NOT_FOUND, "$name: ${e.reason ?: e.message ?: "File not found."}")
    } catch (e: BinaryFileException) {
        errWithCode(CliErrorCode.INVALID_ARGS, "$name: ${e.message}")
    } catch (e: IllegalArgumentException) {
        errWithCode(CliErrorCode.INVALID_ARGS, "$name: ${e.message ?: "Invalid arguments."}")
    } catch (e: IllegalStateException) {
        errWithCode(CliErrorCode.INVALID_ARGS, "$name: ${e.message ?: "Workspace limit exceeded."}")
    } catch (e: Exception) {
        errWithCode(CliErrorCode.UPSTREAM_ERROR, "$name: ${e.message ?: e.javaClass.simpleName}")
    }

    internal fun errWithCode(code: CliErrorCode, message: String): ShellStepResult = ShellStepResult(
        stdout = "ERR [${code.code}]: $message",
        exitCode = 1,
        errorCode = code,
    )

    private fun execCd(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        val target = args.firstOrNull()?.takeIf { it != "--" } ?: "/"
        val resolved = workspace.fs.resolve(target, workspace.cwdRelative)
        if (!resolved.exists()) {
            return errWithCode(CliErrorCode.NOT_FOUND, "cd: no such directory: `$target`.")
        }
        if (!resolved.isDirectory) {
            return errWithCode(CliErrorCode.INVALID_ARGS, "cd: not a directory: `$target`.")
        }
        workspace.cwdRelative = workspace.fs.toRelativePath(resolved)
        return ShellStepResult(stdout = "", exitCode = 0)
    }

    private fun execLs(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        var longFmt = false
        var showAll = false
        var human = false
        var recursive = false
        val targets = ArrayList<String>()
        var endOpts = false
        for (a in args) {
            if (!endOpts && a == "--") {
                endOpts = true
            } else if (!endOpts && a.startsWith("-") && a.length > 1) {
                for (c in a.drop(1)) {
                    when (c) {
                        'l' -> longFmt = true
                        'a', 'A' -> showAll = true
                        'h' -> human = true
                        'R' -> recursive = true
                        '1' -> Unit
                        else -> return VirtualShellBuiltins.err("ls: unsupported flag `-$c`.")
                    }
                }
            } else {
                targets.add(a)
            }
        }
        val effectiveTargets = if (targets.isEmpty()) listOf(".") else targets
        val sb = StringBuilder()
        val multi = effectiveTargets.size > 1 || recursive

        fun formatEntry(info: WorkspaceFileInfo): String {
            val suffix = if (info.isDirectory) "/" else ""
            if (!longFmt) return info.name + suffix
            val kind = if (info.isDirectory) "d" else "-"
            val sizeStr = if (human) WorkspaceFs.formatHumanSize(info.sizeBytes).padStart(9) else info.sizeBytes.toString().padStart(9)
            val ts = formatTimestamp(info.lastModifiedMs)
            return "$kind $sizeStr  $ts  ${info.name}$suffix"
        }

        fun listDir(relPath: String, header: String?) {
            val entries = workspace.fs.listEntries(relPath, workspace.cwdRelative, includeHidden = showAll)
            if (header != null) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(header).append(":\n")
            }
            for (e in entries) {
                sb.append(formatEntry(e)).append('\n')
            }
            if (recursive) {
                for (e in entries) {
                    if (e.isDirectory) {
                        val sub = e.relativePath
                        listDir("/$sub", "/$sub")
                    }
                }
            }
        }

        for (t in effectiveTargets) {
            val resolved = workspace.fs.resolve(t, workspace.cwdRelative)
            if (!resolved.exists()) {
                if (effectiveTargets.size == 1 && (t == "." || t == "/") && !workspace.fs.rootDir.exists()) {
                    return ShellStepResult(stdout = "", exitCode = 0)
                }
                return errWithCode(CliErrorCode.NOT_FOUND, "ls: cannot access `$t`: No such file or directory.")
            }
            if (resolved.isFile) {
                sb.append(formatEntry(workspace.fs.stat(t, workspace.cwdRelative))).append('\n')
            } else {
                val rel = workspace.fs.toRelativePath(resolved)
                val hdr = if (multi) (if (rel.isEmpty()) "." else rel) else null
                listDir(t, hdr)
            }
        }
        return ShellStepResult(stdout = sb.toString(), exitCode = 0)
    }

    private fun execFind(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        var startPath = "."
        var namePattern: String? = null
        var ignoreCase = false
        var typeFilter: Char? = null
        var maxDepth = Int.MAX_VALUE

        var i = 0
        if (args.isNotEmpty() && !args[0].startsWith("-")) {
            startPath = args[0]
            i = 1
        }
        while (i < args.size) {
            when (val a = args[i]) {
                "-name" -> {
                    namePattern = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("find: -name requires a pattern.")
                    ignoreCase = false
                }
                "-iname" -> {
                    namePattern = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("find: -iname requires a pattern.")
                    ignoreCase = true
                }
                "-type" -> {
                    val v = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("find: -type requires `f` or `d`.")
                    if (v != "f" && v != "d") return VirtualShellBuiltins.err("find: -type supports `f` or `d`, got `$v`.")
                    typeFilter = v[0]
                }
                "-maxdepth" -> {
                    val v = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("find: -maxdepth requires an integer.")
                    maxDepth = v.toIntOrNull()?.coerceAtLeast(0)
                        ?: return VirtualShellBuiltins.err("find: invalid -maxdepth `$v`.")
                }
                else -> return VirtualShellBuiltins.err("find: unsupported argument `$a`.")
            }
            i++
        }

        val startFile = workspace.fs.resolve(startPath, workspace.cwdRelative)
        if (!startFile.exists()) {
            if ((startPath == "." || startPath == "/") && !workspace.fs.rootDir.exists()) {
                return ShellStepResult(stdout = "", exitCode = 0)
            }
            return errWithCode(CliErrorCode.NOT_FOUND, "find: `$startPath`: No such file or directory.")
        }

        val regex = namePattern?.let { globToRegex(it, ignoreCase) }
        val results = ArrayList<String>()

        fun walk(current: File, depth: Int) {
            val isDir = current.isDirectory
            val rel = workspace.fs.toRelativePath(current)
            val display = if (rel.isEmpty()) "." else rel
            val matchesType = when (typeFilter) {
                'f' -> !isDir
                'd' -> isDir
                else -> true
            }
            val matchesName = regex == null || regex.matches(if (rel.isEmpty()) "." else current.name)
            if (matchesType && matchesName && (depth > 0 || !isDir || namePattern == null)) {
                results.add(display)
            }
            if (isDir && depth < maxDepth) {
                val children = current.listFiles().orEmpty()
                    .filter { !it.name.startsWith(".") }
                    .sortedBy { it.name.lowercase() }
                for (child in children) {
                    walk(child, depth + 1)
                }
            }
        }

        walk(startFile, 0)
        val out = if (results.isEmpty()) "" else results.joinToString("\n") + "\n"
        return ShellStepResult(stdout = out, exitCode = 0)
    }

    private fun execStat(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        val paths = args.filterNot { it == "--" }
        if (paths.isEmpty()) return VirtualShellBuiltins.err("stat: missing file operand.")
        val sb = StringBuilder()
        for (p in paths) {
            val info = workspace.fs.stat(p, workspace.cwdRelative)
            sb.appendLine("Path: ${info.relativePath.ifEmpty { "/" }}")
            sb.appendLine("Type: ${if (info.isDirectory) "directory" else "file"}")
            sb.appendLine("MIME: ${info.mimeType}")
            sb.appendLine("Size: ${info.sizeBytes} bytes (${WorkspaceFs.formatHumanSize(info.sizeBytes)})")
            sb.appendLine("Modified: ${formatTimestamp(info.lastModifiedMs)}")
            if (paths.size > 1) sb.appendLine()
        }
        return ShellStepResult(stdout = sb.toString(), exitCode = 0)
    }

    private fun execFile(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        val paths = args.filterNot { it.startsWith("-") }
        if (paths.isEmpty()) return VirtualShellBuiltins.err("file: missing file operand.")
        val out = StringBuilder()
        for (p in paths) {
            val target = workspace.fs.resolve(p, workspace.cwdRelative)
            if (!target.exists()) {
                return errWithCode(CliErrorCode.NOT_FOUND, "file: cannot open `$p`: No such file or directory.")
            }
            val rel = workspace.fs.toRelativePath(target).ifEmpty { "/" }
            if (target.isDirectory) {
                val count = target.listFiles()?.count { !it.name.startsWith(".") } ?: 0
                out.appendLine("$rel: directory ($count entries)")
                continue
            }
            val mime = WorkspaceFs.sniffMime(target)
            val sizeStr = WorkspaceFs.formatHumanSize(target.length())
            val extras = ArrayList<String>()
            extras.add(mime)
            extras.add(sizeStr)

            if (mime == "application/pdf") {
                runCatching { workspace.pdfDriver?.getInfo(target) }.getOrNull()?.let { pdf ->
                    extras.add("${pdf.pageCount} pages")
                }
            } else if (mime.startsWith("image/")) {
                readImageDimensions(target)?.let { (w, h) ->
                    extras.add("${w}x${h}")
                }
            } else if (target.length() <= 5L * 1024L * 1024L && isTextLikeMime(mime)) {
                runCatching {
                    val bytes = target.readBytes()
                    if (!WorkspaceFs.isLikelyBinary(bytes)) {
                        val lines = countLines(bytes)
                        extras.add("UTF-8 text")
                        extras.add("$lines lines")
                    }
                }
            }
            out.appendLine("$rel: ${extras.joinToString(", ")}")
        }
        return ShellStepResult(stdout = out.toString(), exitCode = 0)
    }

    private fun execDu(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        var human = false
        var summary = false
        val paths = ArrayList<String>()
        for (a in args) {
            if (a.startsWith("-") && a.length > 1) {
                for (c in a.drop(1)) {
                    when (c) {
                        'h' -> human = true
                        's' -> summary = true
                        else -> return VirtualShellBuiltins.err("du: unsupported flag `-$c`.")
                    }
                }
            } else {
                paths.add(a)
            }
        }
        val effective = if (paths.isEmpty()) listOf(".") else paths
        val sb = StringBuilder()
        fun sizeOf(f: File): Long {
            if (!f.exists()) return 0L
            if (f.isFile) return f.length()
            var total = 0L
            f.walkTopDown().forEach { if (it.isFile && !it.name.startsWith(".")) total += it.length() }
            return total
        }
        fun fmt(bytes: Long): String = if (human) WorkspaceFs.formatHumanSize(bytes) else "${(bytes + 1023) / 1024}K"
        for (p in effective) {
            val target = workspace.fs.resolve(p, workspace.cwdRelative)
            if (!target.exists()) {
                if ((p == "." || p == "/") && !workspace.fs.rootDir.exists()) {
                    sb.appendLine("${fmt(0L)}\t.")
                    continue
                }
                return errWithCode(CliErrorCode.NOT_FOUND, "du: cannot access `$p`: No such file or directory.")
            }
            if (summary || target.isFile) {
                val rel = workspace.fs.toRelativePath(target).ifEmpty { "." }
                sb.appendLine("${fmt(sizeOf(target))}\t$rel")
            } else {
                val children = target.listFiles().orEmpty()
                    .filter { !it.name.startsWith(".") }
                    .sortedBy { it.name.lowercase() }
                for (child in children) {
                    sb.appendLine("${fmt(sizeOf(child))}\t${workspace.fs.toRelativePath(child)}")
                }
                val rel = workspace.fs.toRelativePath(target).ifEmpty { "." }
                sb.appendLine("${fmt(sizeOf(target))}\t$rel")
            }
        }
        return ShellStepResult(stdout = sb.toString(), exitCode = 0)
    }

    private fun execMkdir(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        var parents = false
        val paths = ArrayList<String>()
        for (a in args) {
            when {
                a == "-p" || a == "--parents" -> parents = true
                a.startsWith("-") && a != "--" -> return VirtualShellBuiltins.err("mkdir: unsupported flag `$a`.")
                a != "--" -> paths.add(a)
            }
        }
        if (paths.isEmpty()) return VirtualShellBuiltins.err("mkdir: missing directory operand.")
        for (p in paths) {
            workspace.fs.mkdir(p, workspace.cwdRelative, parents = parents)
        }
        return ShellStepResult(stdout = "", exitCode = 0)
    }

    private fun execTouch(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        val paths = args.filterNot { it == "--" || it.startsWith("-") }
        if (paths.isEmpty()) return VirtualShellBuiltins.err("touch: missing file operand.")
        val now = System.currentTimeMillis()
        for (p in paths) {
            val target = workspace.fs.resolve(p, workspace.cwdRelative)
            if (target.exists()) {
                target.setLastModified(now)
            } else {
                workspace.fs.writeBytes(p, ByteArray(0), workspace.cwdRelative)
            }
        }
        return ShellStepResult(stdout = "", exitCode = 0)
    }

    private fun execCp(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        var recursive = false
        val paths = ArrayList<String>()
        for (a in args) {
            if (a.startsWith("-") && a.length > 1 && a != "--") {
                for (c in a.drop(1)) {
                    when (c) {
                        'r', 'R', 'a' -> recursive = true
                        'f', 'p' -> Unit
                        else -> return VirtualShellBuiltins.err("cp: unsupported flag `-$c`.")
                    }
                }
            } else if (a != "--") {
                paths.add(a)
            }
        }
        if (paths.size < 2) return VirtualShellBuiltins.err("cp: requires source and destination.")
        val dst = paths.last()
        val sources = paths.dropLast(1)
        if (sources.size > 1) {
            val dstFile = workspace.fs.resolve(dst, workspace.cwdRelative)
            if (!dstFile.isDirectory) return VirtualShellBuiltins.err("cp: target `$dst` is not a directory.")
        }
        for (src in sources) {
            workspace.fs.copy(src, dst, workspace.cwdRelative, recursive = recursive)
        }
        return ShellStepResult(stdout = "", exitCode = 0)
    }

    private fun execMv(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        val paths = ArrayList<String>()
        for (a in args) {
            if (a.startsWith("-") && a.length > 1 && a != "--") {
                for (c in a.drop(1)) {
                    if (c != 'f' && c != 'n') return VirtualShellBuiltins.err("mv: unsupported flag `-$c`.")
                }
            } else if (a != "--") {
                paths.add(a)
            }
        }
        if (paths.size < 2) return VirtualShellBuiltins.err("mv: requires source and destination.")
        val dst = paths.last()
        val sources = paths.dropLast(1)
        if (sources.size > 1) {
            val dstFile = workspace.fs.resolve(dst, workspace.cwdRelative)
            if (!dstFile.isDirectory) return VirtualShellBuiltins.err("mv: target `$dst` is not a directory.")
        }
        for (src in sources) {
            workspace.fs.move(src, dst, workspace.cwdRelative)
        }
        return ShellStepResult(stdout = "", exitCode = 0)
    }

    private fun execRm(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        var recursive = false
        var force = false
        val paths = ArrayList<String>()
        var endOpts = false
        for (a in args) {
            if (!endOpts && a == "--") {
                endOpts = true
            } else if (!endOpts && a.startsWith("-") && a.length > 1) {
                for (c in a.drop(1)) {
                    when (c) {
                        'r', 'R' -> recursive = true
                        'f' -> force = true
                        else -> return VirtualShellBuiltins.err("rm: unsupported flag `-$c`.")
                    }
                }
            } else {
                paths.add(a)
            }
        }
        if (paths.isEmpty()) {
            return if (force) ShellStepResult(stdout = "", exitCode = 0)
            else VirtualShellBuiltins.err("rm: missing operand.")
        }
        for (p in paths) {
            workspace.fs.delete(p, workspace.cwdRelative, recursive = recursive, force = force)
        }
        return ShellStepResult(stdout = "", exitCode = 0)
    }

    private fun execTee(args: List<String>, stdin: String, workspace: ShellWorkspaceContext): ShellStepResult {
        var append = false
        val files = ArrayList<String>()
        for (a in args) {
            when {
                a == "-a" || a == "--append" -> append = true
                a.startsWith("-") && a != "--" -> return VirtualShellBuiltins.err("tee: unsupported flag `$a`.")
                a != "--" -> files.add(a)
            }
        }
        for (f in files) {
            workspace.fs.writeText(f, stdin, workspace.cwdRelative, append = append)
        }
        return ShellStepResult(stdout = stdin, exitCode = 0)
    }

    private fun execBase64(args: List<String>, stdin: String, workspace: ShellWorkspaceContext): ShellStepResult {
        var decode = false
        var wrapCols = 76
        var outputFile: String? = null
        val operands = ArrayList<String>()
        var i = 0
        var endOpts = false
        while (i < args.size) {
            val a = args[i]
            when {
                !endOpts && a == "--" -> endOpts = true
                !endOpts && (a == "-d" || a == "--decode" || a == "-D") -> decode = true
                !endOpts && (a == "-w" || a == "--wrap") -> {
                    val v = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("base64: -w requires an integer.")
                    wrapCols = v.toIntOrNull()?.coerceAtLeast(0)
                        ?: return VirtualShellBuiltins.err("base64: invalid -w value `$v`.")
                }
                !endOpts && a.startsWith("-w") && a.length > 2 -> {
                    val v = a.substring(2)
                    wrapCols = v.toIntOrNull()?.coerceAtLeast(0)
                        ?: return VirtualShellBuiltins.err("base64: invalid -w value `$v`.")
                }
                !endOpts && a.startsWith("--wrap=") -> {
                    val v = a.substringAfter('=')
                    wrapCols = v.toIntOrNull()?.coerceAtLeast(0)
                        ?: return VirtualShellBuiltins.err("base64: invalid --wrap value `$v`.")
                }
                !endOpts && (a == "-o" || a == "--output") -> {
                    outputFile = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("base64: -o requires a path.")
                }
                !endOpts && a.startsWith("-") && a != "-" -> return VirtualShellBuiltins.err("base64: unsupported flag `$a`.")
                else -> operands.add(a)
            }
            i++
        }
        if (operands.size > 1) return VirtualShellBuiltins.err("base64: at most one input file is supported.")
        val operand = operands.firstOrNull()
        val inputBytes = if (operand == null || operand == "-") {
            stdin.toByteArray(Charsets.UTF_8)
        } else {
            workspace.fs.readBytes(operand, workspace.cwdRelative, maxBytes = MAX_BASE64_INPUT_BYTES)
        }

        if (decode) {
            val cleaned = String(inputBytes, Charsets.UTF_8).filterNot { it.isWhitespace() }
            val decoded = try {
                Base64.getDecoder().decode(cleaned)
            } catch (_: IllegalArgumentException) {
                return VirtualShellBuiltins.err("base64: invalid base64 input.")
            }
            if (outputFile != null) {
                val written = workspace.fs.writeBytes(outputFile, decoded, workspace.cwdRelative)
                val rel = workspace.fs.toRelativePath(written)
                return ShellStepResult(
                    stdout = "Decoded ${decoded.size} bytes to $rel\n",
                    exitCode = 0,
                )
            }
            val text = WorkspaceFs.decodeUtf8OrThrow(decoded, "base64-decoded")
            return ShellStepResult(stdout = text, exitCode = 0)
        }

        val encodedRaw = Base64.getEncoder().encodeToString(inputBytes)
        val formatted = if (wrapCols > 0 && encodedRaw.length > wrapCols) {
            val sb = StringBuilder(encodedRaw.length + encodedRaw.length / wrapCols + 2)
            var offset = 0
            while (offset < encodedRaw.length) {
                val end = minOf(offset + wrapCols, encodedRaw.length)
                sb.append(encodedRaw, offset, end).append('\n')
                offset = end
            }
            sb.toString()
        } else {
            encodedRaw + "\n"
        }

        if (outputFile != null) {
            val written = workspace.fs.writeText(outputFile, formatted, workspace.cwdRelative)
            val rel = workspace.fs.toRelativePath(written)
            return ShellStepResult(stdout = "Encoded ${inputBytes.size} bytes to $rel\n", exitCode = 0)
        }
        return ShellStepResult(stdout = formatted, exitCode = 0)
    }

    private fun execHash(
        cmdName: String,
        algorithm: String,
        args: List<String>,
        stdin: String,
        workspace: ShellWorkspaceContext,
    ): ShellStepResult {
        val paths = args.filterNot { it == "--" || (it.startsWith("-") && it != "-") }
        val sb = StringBuilder()
        if (paths.isEmpty()) {
            sb.appendLine("${digestHex(algorithm, stdin.toByteArray(Charsets.UTF_8))}  -")
        } else {
            for (p in paths) {
                val bytes = if (p == "-") stdin.toByteArray(Charsets.UTF_8) else workspace.fs.readBytes(p, workspace.cwdRelative)
                sb.appendLine("${digestHex(algorithm, bytes)}  $p")
            }
        }
        return ShellStepResult(stdout = sb.toString(), exitCode = 0)
    }

    private fun digestHex(algorithm: String, bytes: ByteArray): String {
        val digest = MessageDigest.getInstance(algorithm).digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun formatTimestamp(ms: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return fmt.format(Date(ms))
    }

    private fun globToRegex(glob: String, ignoreCase: Boolean): Regex {
        val sb = StringBuilder("^")
        for (ch in glob) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '.', '(', ')', '[', ']', '{', '}', '+', '^', '$', '|', '\\' -> sb.append('\\').append(ch)
                else -> sb.append(ch)
            }
        }
        sb.append('$')
        val opts = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
        return Regex(sb.toString(), opts)
    }

    private fun isTextLikeMime(mime: String): Boolean =
        mime.startsWith("text/") || mime in setOf(
            "application/json", "application/xml", "application/yaml",
            "application/javascript", "application/typescript",
        )

    private fun countLines(bytes: ByteArray): Int {
        if (bytes.isEmpty()) return 0
        var lines = 0
        for (b in bytes) {
            if (b == '\n'.code.toByte()) lines++
        }
        if (bytes.last() != '\n'.code.toByte()) lines++
        return lines
    }

    /** Lightweight header-only PNG/GIF/JPEG/WebP dimension reader (no Android Bitmap needed). */
    internal fun readImageDimensions(file: File): Pair<Int, Int>? {
        val bytes = runCatching {
            val cap = minOf(file.length(), 65_536L).toInt()
            if (cap < 12) return null
            val buf = ByteArray(cap)
            file.inputStream().use { it.read(buf) }
            buf
        }.getOrNull() ?: return null

        // PNG: bytes 16..23 contain big-endian width and height in IHDR.
        if (bytes.size >= 24 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) {
            val w = readBe32(bytes, 16)
            val h = readBe32(bytes, 20)
            if (w > 0 && h > 0) return w to h
        }
        // GIF: bytes 6..9 little-endian width/height.
        if (bytes.size >= 10 &&
            bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()
        ) {
            val w = (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8)
            val h = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
            if (w > 0 && h > 0) return w to h
        }
        // JPEG: scan SOF0..SOF3 markers.
        if (bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
            var pos = 2
            while (pos + 9 < bytes.size) {
                if (bytes[pos] != 0xFF.toByte()) break
                while (pos < bytes.size && bytes[pos] == 0xFF.toByte()) pos++
                if (pos >= bytes.size) break
                val marker = bytes[pos].toInt() and 0xFF
                pos++
                if (marker == 0xD9 || marker == 0xDA) break
                if (pos + 2 > bytes.size) break
                val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
                if (segLen < 2 || pos + segLen > bytes.size) break
                if (marker in listOf(0xC0, 0xC1, 0xC2, 0xC3) && pos + 7 < bytes.size) {
                    val h = ((bytes[pos + 3].toInt() and 0xFF) shl 8) or (bytes[pos + 4].toInt() and 0xFF)
                    val w = ((bytes[pos + 5].toInt() and 0xFF) shl 8) or (bytes[pos + 6].toInt() and 0xFF)
                    if (w > 0 && h > 0) return w to h
                }
                pos += segLen
            }
        }
        return null
    }

    private fun readBe32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private const val MAX_BASE64_INPUT_BYTES: Long = 20L * 1024L * 1024L
}
