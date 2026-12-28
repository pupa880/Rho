package app.rho.shell.commands

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.commandSpec
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipInputStream

internal fun encodingCommands(): List<CommandSpec> = listOf(
    commandSpec("base64", CommandCategory.UTIL, "Encode or decode base64", "Usage: base64 [-d] [-w COLS] [FILE]") { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "d", "decode", "D"),
            valueFlags = setOf("w", "wrap", "o", "output"),
            shortAliases = mapOf("d" to "decode", "D" to "decode", "w" to "wrap", "o" to "output"),
        ).getOrElse { return@commandSpec CommandResult.err("base64: ${it.message}") }
        val file = parsed.positionals.firstOrNull()
        val inputBytes = if (file == null || file == "-") {
            ctx.inputBytes()
        } else {
            ctx.fs.readBytes(file, ctx.cwd)
        }
        val outFile = parsed.string("output")
        if (parsed.has("decode")) {
            val cleaned = String(inputBytes, Charsets.UTF_8).filterNot { it.isWhitespace() }
            val decoded = runCatching { Base64.getDecoder().decode(cleaned) }.getOrElse {
                return@commandSpec CommandResult.err("base64: invalid base64 input")
            }
            if (outFile != null) {
                ctx.fs.writeBytes(outFile, decoded, ctx.cwd)
                return@commandSpec CommandResult.ok("decoded ${decoded.size} bytes to $outFile\n")
            }
            return@commandSpec if (app.rho.shell.core.VirtualFs.isLikelyBinary(decoded)) {
                CommandResult(stdoutBytes = decoded, exitCode = 0)
            } else {
                CommandResult.ok(String(decoded, Charsets.UTF_8))
            }
        }
        val wrap = parsed.int("wrap", default = 76, min = 0, max = 10000).getOrElse { 76 }
        val encoded = Base64.getEncoder().encodeToString(inputBytes)
        val formatted = if (wrap > 0 && encoded.length > wrap) {
            encoded.chunked(wrap).joinToString("\n") + "\n"
        } else "$encoded\n"
        if (outFile != null) {
            ctx.fs.writeText(outFile, formatted, ctx.cwd)
            return@commandSpec CommandResult.ok("encoded ${inputBytes.size} bytes to $outFile\n")
        }
        CommandResult.ok(formatted)
    },
    commandSpec("sha256sum", CommandCategory.UTIL, "Compute SHA-256 digest", "Usage: sha256sum [FILE...]") { ctx ->
        hashCommand("SHA-256", ctx.args, ctx.stdin, ctx)
    },
    commandSpec("md5sum", CommandCategory.UTIL, "Compute MD5 digest", "Usage: md5sum [FILE...]") { ctx ->
        hashCommand("MD5", ctx.args, ctx.stdin, ctx)
    },
    commandSpec(
        name = "date",
        category = CommandCategory.UTIL,
        summary = "Print or convert date/time",
        usage = "Usage: date [-u] [-I] [-d @EPOCH] [+FORMAT]",
    ) { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "u", "utc", "I", "iso-8601"),
            valueFlags = setOf("d", "date"),
            shortAliases = mapOf("u" to "utc", "d" to "date", "I" to "iso-8601"),
        ).getOrElse { return@commandSpec CommandResult.err("date: ${it.message}") }
        val utc = parsed.has("utc")
        val dateArg = parsed.string("date")
        val instant = when {
            dateArg == null -> Instant.ofEpochMilli(ctx.nowProvider())
            dateArg.startsWith("@") -> {
                val secs = dateArg.substring(1).toLongOrNull()
                    ?: return@commandSpec CommandResult.err("date: invalid epoch '$dateArg'")
                Instant.ofEpochSecond(secs)
            }
            else -> runCatching { Instant.parse(dateArg) }.getOrElse {
                return@commandSpec CommandResult.unsupported("date", "natural language date '$dateArg' is not supported (use @EPOCH or ISO-8601)")
            }
        }
        val zone = if (utc) ZoneId.of("UTC") else ZoneId.systemDefault()
        val fmtArg = parsed.positionals.firstOrNull { it.startsWith("+") }?.substring(1)
        val out = when {
            fmtArg != null -> formatStrftime(fmtArg, instant, zone)
            parsed.has("iso-8601") -> DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(zone).format(instant)
            else -> {
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
                sdf.timeZone = TimeZone.getTimeZone(zone)
                sdf.format(Date.from(instant))
            }
        }
        CommandResult.ok("$out\n")
    },
    commandSpec("xxd", CommandCategory.UTIL, "Hex dump (compact, no color borders)", "Usage: xxd [-l LEN] [-p] [FILE]") { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "p", "plain"),
            valueFlags = setOf("l", "len"),
            shortAliases = mapOf("l" to "len", "p" to "plain"),
        ).getOrElse { return@commandSpec CommandResult.err("xxd: ${it.message}") }
        val f = parsed.positionals.firstOrNull()
        val bytes = if (f == null || f == "-") ctx.inputBytes() else ctx.fs.readBytes(f, ctx.cwd)
        val limit = parsed.int("len", default = minOf(bytes.size, 4096), min = 0, max = 65536).getOrElse { 4096 }
        val slice = bytes.copyOfRange(0, minOf(limit, bytes.size))
        if (parsed.has("plain")) {
            return@commandSpec CommandResult.ok(slice.joinToString("") { "%02x".format(it) } + "\n")
        }
        val sb = StringBuilder()
        var off = 0
        while (off < slice.size) {
            val end = minOf(off + 16, slice.size)
            sb.append("%08x: ".format(off))
            for (i in off until off + 16) {
                if (i < end) sb.append("%02x".format(slice[i])) else sb.append("  ")
                if ((i - off) % 2 == 1) sb.append(' ')
            }
            sb.append(' ')
            for (i in off until end) {
                val b = slice[i].toInt() and 0xFF
                sb.append(if (b in 0x20..0x7E) b.toChar() else '.')
            }
            sb.append('\n')
            off += 16
        }
        CommandResult.ok(sb.toString())
    },
)

private fun hashCommand(algo: String, args: List<String>, stdin: String, ctx: app.rho.shell.core.CommandContext): CommandResult {
    val paths = args.filterNot { it == "--" || (it.startsWith("-") && it != "-") }
    val sb = StringBuilder()
    fun hex(bytes: ByteArray) = MessageDigest.getInstance(algo).digest(bytes).joinToString("") { "%02x".format(it) }
    if (paths.isEmpty()) {
        sb.appendLine("${hex(ctx.inputBytes())}  -")
    } else {
        for (p in paths) {
            val b = if (p == "-") ctx.inputBytes() else ctx.fs.readBytes(p, ctx.cwd)
            sb.appendLine("${hex(b)}  $p")
        }
    }
    return CommandResult.ok(sb.toString())
}

private fun formatStrftime(fmt: String, instant: Instant, zone: ZoneId): String {
    val zdt = instant.atZone(zone)
    val sb = StringBuilder()
    var i = 0
    while (i < fmt.length) {
        if (fmt[i] == '%' && i + 1 < fmt.length) {
            val rep = when (fmt[i + 1]) {
                'Y' -> "%04d".format(zdt.year)
                'm' -> "%02d".format(zdt.monthValue)
                'd' -> "%02d".format(zdt.dayOfMonth)
                'H' -> "%02d".format(zdt.hour)
                'M' -> "%02d".format(zdt.minute)
                'S' -> "%02d".format(zdt.second)
                's' -> instant.epochSecond.toString()
                'F' -> "%04d-%02d-%02d".format(zdt.year, zdt.monthValue, zdt.dayOfMonth)
                'T' -> "%02d:%02d:%02d".format(zdt.hour, zdt.minute, zdt.second)
                'Z' -> zdt.zone.id
                'z' -> zdt.offset.id.replace(":", "").let { if (it == "Z") "+0000" else it }
                '%' -> "%"
                else -> "%${fmt[i + 1]}"
            }
            sb.append(rep); i += 2
        } else {
            sb.append(fmt[i++])
        }
    }
    return sb.toString()
}

internal fun archiveCommands(): List<CommandSpec> = listOf(
    commandSpec("unzip", CommandCategory.ARCHIVE, "List or extract ZIP archives", "Usage: unzip [-l] [-p ENTRY] [-d DIR] ARCHIVE") { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "l", "o"),
            valueFlags = setOf("d", "p"),
        ).getOrElse { return@commandSpec CommandResult.err("unzip: ${it.message}") }
        var archivePath = parsed.positionals.firstOrNull() ?: return@commandSpec CommandResult.err("unzip: missing archive path")
        var printEntry = parsed.string("p")
        if (printEntry != null) {
            val archExists = runCatching { ctx.fs.resolve(archivePath, ctx.cwd).isFile }.getOrDefault(false)
            val entryAsArchExists = runCatching { ctx.fs.resolve(printEntry, ctx.cwd).isFile }.getOrDefault(false)
            if (!archExists && entryAsArchExists) {
                val tmp = archivePath
                archivePath = printEntry
                printEntry = tmp
            }
        }
        val bytes = ctx.fs.readBytes(archivePath, ctx.cwd)
        val listOnly = parsed.has("l")
        val outDir = parsed.string("d") ?: "."

        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            val sb = StringBuilder()
            var extracted = 0
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                if (name.startsWith('/') || ".." in name.split('/')) {
                    zis.closeEntry()
                    continue
                }
                when {
                    printEntry != null -> if (name == printEntry) {
                        val content = readBounded(zis, ctx.config.maxFileBytes)
                        return@commandSpec CommandResult.ok(String(content, Charsets.UTF_8))
                    }
                    listOnly -> sb.appendLine("${entry.size.coerceAtLeast(0).toString().padStart(9)}  $name")
                    entry.isDirectory -> ctx.fs.mkdir("$outDir/$name", ctx.cwd, parents = true)
                    else -> {
                        val content = readBounded(zis, ctx.config.maxFileBytes)
                        ctx.fs.writeBytes("$outDir/$name", content, ctx.cwd)
                        extracted++
                    }
                }
                zis.closeEntry()
            }
            if (printEntry != null) return@commandSpec CommandResult.err("unzip: entry '$printEntry' not found", CliErrorCode.NOT_FOUND, 1)
            if (!listOnly) sb.appendLine("extracted $extracted files to $outDir")
            CommandResult.ok(sb.toString())
        }
    },
    commandSpec("tar", CommandCategory.ARCHIVE, "List, extract, or create tar/tar.gz archives", "Usage: tar -t|-x|-c [-z] [-f ARCHIVE] [-C DIR] [PATH...]") { ctx ->
        val normArgs = ctx.args.mapIndexed { idx, a ->
            if (idx == 0 && !a.startsWith("-") && a.all { it in "txczfvh" }) "-$a" else a
        }
        val parsed = ParsedArgs.parse(
            normArgs,
            booleanFlags = setOf("h", "help", "t", "x", "c", "z", "v"),
            valueFlags = setOf("f", "C"),
        ).getOrElse { return@commandSpec CommandResult.err("tar: ${it.message}") }
        val archivePath = parsed.string("f") ?: return@commandSpec CommandResult.err("tar: -f ARCHIVE is required")
        val targetDir = parsed.string("C") ?: "."
        val gzip = parsed.has("z") || archivePath.endsWith(".gz") || archivePath.endsWith(".tgz")
        val verbose = parsed.has("v")

        when {
            parsed.has("c") -> {
                if (parsed.positionals.isEmpty()) return@commandSpec CommandResult.err("tar: no input paths to archive")
                val rawTar = buildTarBytes(ctx, parsed.positionals)
                val finalBytes = if (gzip) gzipCompress(rawTar) else rawTar
                if (archivePath == "-") {
                    return@commandSpec CommandResult(stdoutBytes = finalBytes, exitCode = 0)
                }
                ctx.fs.writeBytes(archivePath, finalBytes, ctx.cwd)
                CommandResult.ok("created $archivePath (${finalBytes.size} bytes)\n")
            }
            parsed.has("t") || parsed.has("x") -> {
                val raw = if (archivePath == "-") ctx.inputBytes() else ctx.fs.readBytes(archivePath, ctx.cwd)
                val tarBytes = if (gzip || (raw.size >= 2 && raw[0] == 0x1F.toByte() && raw[1] == 0x8B.toByte())) {
                    gzipDecompress(raw, ctx.config.maxFileBytes)
                } else raw
                val sb = StringBuilder()
                val extract = parsed.has("x")
                parseTarEntries(tarBytes) { name, isDir, data ->
                    val clean = name.replace('\\', '/').removePrefix("./")
                    if (clean.isEmpty() || clean.startsWith('/') || ".." in clean.split('/')) return@parseTarEntries
                    if (parsed.has("t") || verbose) sb.appendLine(clean)
                    if (extract) {
                        if (isDir) ctx.fs.mkdir("$targetDir/$clean", ctx.cwd, parents = true)
                        else ctx.fs.writeBytes("$targetDir/$clean", data, ctx.cwd)
                    }
                }
                CommandResult.ok(sb.toString())
            }
            else -> CommandResult.err("tar: specify one of -t, -x, or -c")
        }
    },
    commandSpec("gzip", CommandCategory.ARCHIVE, "Compress file or stdin with gzip", "Usage: gzip [-c] [-d] [-k] [FILE]") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "c", "d", "k")).getOrElse {
            return@commandSpec CommandResult.err("gzip: ${it.message}")
        }
        if (parsed.has("d")) return@commandSpec runGunzip(parsed.positionals, parsed.has("c"), parsed.has("k"), ctx)
        val path = parsed.positionals.firstOrNull()
        val raw = if (path == null || path == "-") ctx.inputBytes() else ctx.fs.readBytes(path, ctx.cwd)
        val compressed = gzipCompress(raw)
        if (path == null || path == "-" || parsed.has("c")) {
            return@commandSpec CommandResult(stdoutBytes = compressed, exitCode = 0)
        }
        ctx.fs.writeBytes("$path.gz", compressed, ctx.cwd)
        if (!parsed.has("k")) ctx.fs.delete(path, ctx.cwd, recursive = false, force = true)
        CommandResult.ok()
    },
    commandSpec("gunzip", CommandCategory.ARCHIVE, "Decompress gzip file or binary stdin", "Usage: gunzip [-c] [-k] [FILE]") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "c", "k")).getOrElse {
            return@commandSpec CommandResult.err("gunzip: ${it.message}")
        }
        runGunzip(parsed.positionals, parsed.has("c"), parsed.has("k"), ctx)
    },
)

private fun runGunzip(files: List<String>, toStdout: Boolean, keep: Boolean, ctx: app.rho.shell.core.CommandContext): CommandResult {
    val path = files.firstOrNull()
    val raw = if (path == null || path == "-") {
        val direct = ctx.stdinBytes
        if (direct != null) direct
        else runCatching { Base64.getDecoder().decode(ctx.stdin.filterNot { it.isWhitespace() }) }
            .getOrElse { return CommandResult.err("gunzip: invalid gzip input") }
    } else ctx.fs.readBytes(path, ctx.cwd)
    val decompressed = gzipDecompress(raw, ctx.config.maxFileBytes)
    if (path == null || path == "-" || toStdout) {
        return if (app.rho.shell.core.VirtualFs.isLikelyBinary(decompressed)) {
            CommandResult(stdoutBytes = decompressed, exitCode = 0)
        } else {
            CommandResult.ok(String(decompressed, Charsets.UTF_8))
        }
    }
    val outPath = path.removeSuffix(".gz").let { if (it == path) "$path.out" else it }
    ctx.fs.writeBytes(outPath, decompressed, ctx.cwd)
    if (!keep) ctx.fs.delete(path, ctx.cwd, recursive = false, force = true)
    return CommandResult.ok()
}

private fun readBounded(ins: java.io.InputStream, maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (true) {
        val n = ins.read(buf)
        if (n <= 0) break
        if (out.size().toLong() + n > maxBytes) throw IllegalStateException("Archive entry exceeds size limit")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

private fun gzipCompress(data: ByteArray): ByteArray {
    val baos = ByteArrayOutputStream()
    GZIPOutputStream(baos).use { it.write(data) }
    return baos.toByteArray()
}

private fun gzipDecompress(data: ByteArray, maxBytes: Long): ByteArray =
    GZIPInputStream(ByteArrayInputStream(data)).use { readBounded(it, maxBytes) }

private fun buildTarBytes(ctx: app.rho.shell.core.CommandContext, paths: List<String>): ByteArray {
    val out = ByteArrayOutputStream()
    fun writeTarBlock(name: String, size: Long, typeFlag: Byte) {
        val hdr = ByteArray(512)
        val nameBytes = name.toByteArray(Charsets.UTF_8).take(100).toByteArray()
        System.arraycopy(nameBytes, 0, hdr, 0, nameBytes.size)
        val mode = if (typeFlag == '5'.code.toByte()) "0000755\u0000" else "0000644\u0000"
        System.arraycopy(mode.toByteArray(), 0, hdr, 100, 8)
        System.arraycopy("0000000\u0000".toByteArray(), 0, hdr, 108, 8)
        System.arraycopy("0000000\u0000".toByteArray(), 0, hdr, 116, 8)
        System.arraycopy("%011o\u0000".format(size).toByteArray(), 0, hdr, 124, 12)
        System.arraycopy("%011o\u0000".format(System.currentTimeMillis() / 1000).toByteArray(), 0, hdr, 136, 12)
        for (i in 148 until 156) hdr[i] = ' '.code.toByte()
        hdr[156] = typeFlag
        System.arraycopy("ustar\u000000".toByteArray(), 0, hdr, 257, 8)
        val cksum = hdr.sumOf { it.toInt() and 0xFF }
        System.arraycopy("%06o\u0000 ".format(cksum).toByteArray(), 0, hdr, 148, 8)
        out.write(hdr)
    }
    fun writeHeader(name: String, size: Long, isDir: Boolean) {
        val fullNameBytes = name.toByteArray(Charsets.UTF_8)
        if (fullNameBytes.size > 100) {
            // GNU LongLink header ('L') for paths exceeding 100 bytes.
            val payload = fullNameBytes + byteArrayOf(0)
            writeTarBlock("././@LongLink", payload.size.toLong(), 'L'.code.toByte())
            out.write(payload)
            val pad = (512 - (payload.size % 512)) % 512
            if (pad > 0) out.write(ByteArray(pad))
        }
        writeTarBlock(name, size, if (isDir) '5'.code.toByte() else '0'.code.toByte())
    }
    fun addFile(file: java.io.File) {
        val rel = ctx.fs.toRelativePath(file)
        if (file.isDirectory) {
            if (rel.isNotEmpty()) writeHeader("$rel/", 0L, true)
            file.listFiles().orEmpty().sortedBy { it.name }.forEach(::addFile)
        } else {
            val data = file.readBytes()
            writeHeader(rel, data.size.toLong(), false)
            out.write(data)
            val pad = (512 - (data.size % 512)) % 512
            if (pad > 0) out.write(ByteArray(pad))
        }
    }
    for (p in paths) addFile(ctx.fs.resolve(p, ctx.cwd))
    out.write(ByteArray(1024)) // EOF blocks
    return out.toByteArray()
}

private fun parseTarEntries(data: ByteArray, onEntry: (name: String, isDir: Boolean, body: ByteArray) -> Unit) {
    var pos = 0
    var pendingLongName: String? = null
    while (pos + 512 <= data.size) {
        val allZero = (pos until pos + 512).all { data[it] == 0.toByte() }
        if (allZero) break
        val nameEnd = (pos until pos + 100).firstOrNull { data[it] == 0.toByte() } ?: (pos + 100)
        val rawName = String(data, pos, nameEnd - pos, Charsets.UTF_8)
        val sizeStr = String(data, pos + 124, 12, Charsets.US_ASCII).trim('\u0000', ' ')
        val size = sizeStr.toLongOrNull(8) ?: 0L
        val typeFlag = data[pos + 156].toInt().toChar()
        pos += 512
        val end = (pos + size.toInt()).coerceAtMost(data.size)
        val body = if (size <= 0L) ByteArray(0) else data.copyOfRange(pos, end)
        pos += (((size.toInt() + 511) / 512) * 512)
        if (typeFlag == 'L') {
            pendingLongName = String(body, Charsets.UTF_8).trimEnd('\u0000')
            continue
        }
        val name = pendingLongName ?: rawName
        pendingLongName = null
        val isDir = typeFlag == '5' || name.endsWith('/')
        onEntry(name, isDir, if (isDir) ByteArray(0) else body)
    }
}
