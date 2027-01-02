package app.rho.core.protocol.tools

import app.rho.shell.core.CliErrorCode as ShellErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ImageHeaderSniffer
import app.rho.shell.core.commandSpec
import java.io.File
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import app.rho.core.protocol.workspace.WorkspaceFs

private const val MAX_CLI_OUTPUT_TILES = 40
private const val DEFAULT_MAGICK_QUALITY = 88

private const val SUPPORTED_MAGICK_OPS =
    "-crop (WxH+X+Y | WxH | CxR@), +repage, -resize (WxH | W | xH | WxH> | WxH! | N%), -rotate DEG, -flip, -flop, -quality 1..100, -strip, identify"

/**
 * ImageMagick-compatible subset (`identify`, `magick`, `convert`) backed by [ImageToolDriver]
 * (Android-native BitmapRegionDecoder / Bitmap on device) for workspace image inspection,
 * cropping, tiling, resizing, rotation, and format conversion.
 */
internal fun imageCliCommands(
    imageDriver: ImageToolDriver?,
    workspaceFs: WorkspaceFs,
): List<CommandSpec> = listOf(
    commandSpec(
        name = "identify",
        category = CommandCategory.DOC,
        summary = "Show image format, dimensions, and file size",
        usage = "Usage: identify [-format FMT] FILE...\n" +
            "Placeholders for -format: %w (width), %h (height), %m (format), %b (bytes), %f (filename), %i (path), \\n, \\t",
    ) { ctx ->
        execIdentify(ctx.args, ctx.cwd, ctx.fs, imageDriver)
    },
    commandSpec(
        name = "magick",
        category = CommandCategory.DOC,
        summary = "Crop, tile, resize, rotate, or convert workspace images (ImageMagick subset)",
        usage = buildMagickUsage("magick"),
        handlesOwnHelp = true,
    ) { ctx ->
        execMagick("magick", ctx.args, ctx.cwd, ctx.fs, workspaceFs, imageDriver)
    },
    commandSpec(
        name = "convert",
        category = CommandCategory.DOC,
        summary = "Alias for `magick` (ImageMagick subset)",
        usage = buildMagickUsage("convert"),
        handlesOwnHelp = true,
    ) { ctx ->
        execMagick("convert", ctx.args, ctx.cwd, ctx.fs, workspaceFs, imageDriver)
    },
)

private fun buildMagickUsage(cmdName: String): String =
    "Usage: $cmdName <input> [options...] <output>\n" +
        (if (cmdName == "magick") "       magick identify [-format FMT] FILE...\n" else "") +
        "Supported options: $SUPPORTED_MAGICK_OPS\n" +
        "Examples:\n" +
        "  $cmdName sched.jpg -crop 750x1200+0+1000 +repage part.jpg\n" +
        "  $cmdName sched.jpg -crop 750x1200 +repage slices/p_%02d.jpg\n" +
        "  $cmdName sched.jpg -crop 1x8@ +repage slices/p_%02d.jpg\n" +
        "  $cmdName photo.png -resize 1280x1280\\> -quality 85 photo.jpg"

private fun execIdentify(
    args: List<String>,
    cwd: String,
    shellFs: app.rho.shell.core.VirtualFs,
    imageDriver: ImageToolDriver?,
): CommandResult {
    var formatSpec: String? = null
    var verbose = false
    val files = ArrayList<String>()
    var i = 0
    while (i < args.size) {
        val tok = args[i]
        when (tok) {
            "-h", "--help" -> return CommandResult.ok(
                "Usage: identify [-format FMT] FILE...\n" +
                    "Placeholders: %w (width), %h (height), %m (format), %b (bytes), %f (filename), %i (path), \\n, \\t\n",
            )
            "-format" -> {
                val next = args.getOrNull(i + 1)
                    ?: return CommandResult.err("identify: missing value for -format.")
                formatSpec = next
                i += 2
            }
            "-ping" -> i++
            "-verbose" -> {
                verbose = true
                i++
            }
            else -> {
                if (tok.startsWith("-")) {
                    return CommandResult.err(
                        "identify: unsupported option '$tok'. Supported: -format, -ping, -verbose.",
                        ShellErrorCode.UNSUPPORTED,
                        1,
                    )
                }
                files.add(tok)
                i++
            }
        }
    }
    if (files.isEmpty()) {
        return CommandResult.err("identify: missing image file operand.")
    }

    val sb = StringBuilder()
    for (rawPath in files) {
        val file = shellFs.resolve(rawPath, cwd)
        if (!file.isFile) {
            return CommandResult.err("identify: file not found: '$rawPath'", ShellErrorCode.NOT_FOUND, 1)
        }
        val bounds = probeBoundsAny(file, imageDriver)
            ?: return CommandResult.err("identify: unrecognized or unreadable image: '$rawPath'", ShellErrorCode.INVALID_ARGS, 1)
        val rel = shellFs.toRelativePath(file)
        val humanSize = WorkspaceFs.formatHumanSize(file.length())
        when {
            formatSpec != null -> {
                sb.append(formatIdentifyString(formatSpec, bounds, rel, file))
            }
            verbose -> {
                sb.appendLine("Image: $rel")
                sb.appendLine("  Format: ${bounds.formatName} (${bounds.mimeType})")
                sb.appendLine("  Geometry: ${bounds.width}x${bounds.height}")
                sb.appendLine("  Filesize: $humanSize (${file.length()} bytes)")
            }
            else -> {
                sb.appendLine("$rel ${bounds.formatName} ${bounds.width}x${bounds.height} $humanSize")
            }
        }
    }
    return CommandResult.ok(sb.toString())
}

private fun formatIdentifyString(
    fmt: String,
    bounds: ImageBounds,
    relPath: String,
    file: File,
): String {
    val out = StringBuilder(fmt.length + 16)
    var i = 0
    while (i < fmt.length) {
        val ch = fmt[i]
        if (ch == '\\' && i + 1 < fmt.length) {
            when (fmt[i + 1]) {
                'n' -> { out.append('\n'); i += 2; continue }
                't' -> { out.append('\t'); i += 2; continue }
                '\\' -> { out.append('\\'); i += 2; continue }
            }
        }
        if (ch == '%' && i + 1 < fmt.length) {
            when (fmt[i + 1]) {
                'w' -> { out.append(bounds.width); i += 2; continue }
                'h' -> { out.append(bounds.height); i += 2; continue }
                'm' -> { out.append(bounds.formatName); i += 2; continue }
                'b' -> { out.append("${file.length()}B"); i += 2; continue }
                'f' -> { out.append(file.name); i += 2; continue }
                'i' -> { out.append(relPath); i += 2; continue }
                '%' -> { out.append('%'); i += 2; continue }
            }
        }
        out.append(ch)
        i++
    }
    return out.toString()
}

private data class ParsedMagickArgs(
    val inputPath: String,
    val outputPath: String,
    val cropSpec: String? = null,
    val resizeSpec: String? = null,
    val rotateDegrees: Float = 0f,
    val flipVertical: Boolean = false,
    val flopHorizontal: Boolean = false,
    val quality: Int = DEFAULT_MAGICK_QUALITY,
)

private fun execMagick(
    cmdName: String,
    args: List<String>,
    cwd: String,
    shellFs: app.rho.shell.core.VirtualFs,
    workspaceFs: WorkspaceFs,
    imageDriver: ImageToolDriver?,
): CommandResult {
    if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first().equals("help", ignoreCase = true)) {
        return CommandResult.ok(buildMagickUsage(cmdName) + "\n")
    }
    if (cmdName == "magick" && args.first().equals("identify", ignoreCase = true)) {
        return execIdentify(args.drop(1), cwd, shellFs, imageDriver)
    }

    val driver = imageDriver
        ?: return CommandResult.err("$cmdName: image processing runtime is not available.", ShellErrorCode.IO_ERROR, 1)

    val parsed = parseMagickArgs(cmdName, args).getOrElse { err ->
        val code = if (err is UnsupportedOperationException) ShellErrorCode.UNSUPPORTED else ShellErrorCode.INVALID_ARGS
        return CommandResult.err("$cmdName: ${err.message}", code, 1)
    }

    val inFile = shellFs.resolve(parsed.inputPath, cwd)
    if (!inFile.isFile) {
        return CommandResult.err("$cmdName: input file not found: '${parsed.inputPath}'", ShellErrorCode.NOT_FOUND, 1)
    }
    val bounds = probeBoundsAny(inFile, driver)
        ?: return CommandResult.err("$cmdName: unrecognized or unreadable image: '${parsed.inputPath}'", ShellErrorCode.INVALID_ARGS, 1)

    val outFormat = ImageOutputFormat.fromExtensionOrMime(parsed.outputPath, bounds.mimeType)

    val cropRects: List<ImageRect>? = if (parsed.cropSpec != null) {
        parseCropGeometry(parsed.cropSpec, bounds.width, bounds.height).getOrElse { err ->
            return CommandResult.err("$cmdName: ${err.message}", ShellErrorCode.INVALID_ARGS, 1)
        }
    } else {
        null
    }

    if (cropRects != null && cropRects.size > MAX_CLI_OUTPUT_TILES) {
        return CommandResult.err(
            "$cmdName: crop produces ${cropRects.size} tiles, exceeding limit of $MAX_CLI_OUTPUT_TILES tiles per call.",
            ShellErrorCode.INVALID_ARGS,
            1,
        )
    }

    val regionsToRender: List<ImageRect?> = cropRects ?: listOf(null)
    val isMultiTile = regionsToRender.size > 1
    val outBaseFile = shellFs.resolve(parsed.outputPath, cwd)
    val outBaseRel = shellFs.toRelativePath(outBaseFile)
    val inRel = shellFs.toRelativePath(inFile)

    val writtenLines = ArrayList<String>(regionsToRender.size)
    for ((idx, rect) in regionsToRender.withIndex()) {
        val srcW = rect?.width ?: bounds.width
        val srcH = rect?.height ?: bounds.height
        val resized = if (parsed.resizeSpec != null) {
            resolveResizeGeometry(parsed.resizeSpec, srcW, srcH).getOrElse { err ->
                return CommandResult.err("$cmdName: ${err.message}", ShellErrorCode.INVALID_ARGS, 1)
            }
        } else {
            null
        }

        val encoded = driver.transformFile(
            file = inFile,
            request = ImageTransformRequest(
                crop = rect,
                targetWidth = resized?.first,
                targetHeight = resized?.second,
                rotateDegrees = parsed.rotateDegrees,
                flipVertical = parsed.flipVertical,
                flopHorizontal = parsed.flopHorizontal,
                outputFormat = outFormat,
                quality = parsed.quality,
            ),
        ) ?: return CommandResult.err("$cmdName: failed to process image '$inRel'.", ShellErrorCode.IO_ERROR, 1)

        val targetRel = formatTileOutputPath(outBaseRel, idx, isMultiTile)
        try {
            workspaceFs.writeBytes(targetRel, encoded.bytes)
        } catch (e: Exception) {
            return CommandResult.err("$cmdName: ${e.message ?: "failed to write '$targetRel'"}", ShellErrorCode.IO_ERROR, 1)
        }

        val sizeText = WorkspaceFs.formatHumanSize(encoded.bytes.size.toLong())
        if (isMultiTile && rect != null) {
            val coord = if (rect.width == bounds.width) {
                "y=${rect.y}..${rect.y + rect.height}"
            } else if (rect.height == bounds.height) {
                "x=${rect.x}..${rect.x + rect.width}"
            } else {
                "${rect.width}x${rect.height}+${rect.x}+${rect.y}"
            }
            writtenLines.add("- $targetRel (${encoded.width}x${encoded.height}, $coord, $sizeText)")
        } else {
            writtenLines.add("Wrote $targetRel (${encoded.width}x${encoded.height}, ${outFormat.formatName}, $sizeText)")
        }
    }

    val output = if (isMultiTile) {
        buildString {
            appendLine("Wrote ${writtenLines.size} tile(s) from $inRel (${bounds.width}x${bounds.height}):")
            for (line in writtenLines) appendLine(line)
        }
    } else {
        writtenLines.first() + "\n"
    }
    return CommandResult.ok(output)
}

private fun parseMagickArgs(cmdName: String, args: List<String>): Result<ParsedMagickArgs> = runCatching {
    var cropSpec: String? = null
    var resizeSpec: String? = null
    var rotateDeg = 0f
    var flip = false
    var flop = false
    var quality = DEFAULT_MAGICK_QUALITY
    val positionals = ArrayList<String>()

    var i = 0
    while (i < args.size) {
        val tok = args[i]
        when (tok) {
            "-crop" -> {
                cropSpec = args.getOrNull(i + 1) ?: throw IllegalArgumentException("missing value for -crop.")
                i += 2
            }
            "+repage" -> i++
            "-repage" -> {
                if (i + 1 >= args.size) throw IllegalArgumentException("missing value for -repage.")
                i += 2
            }
            "-resize", "-scale", "-thumbnail" -> {
                resizeSpec = args.getOrNull(i + 1) ?: throw IllegalArgumentException("missing value for $tok.")
                i += 2
            }
            "-rotate" -> {
                val raw = args.getOrNull(i + 1) ?: throw IllegalArgumentException("missing value for -rotate.")
                rotateDeg = raw.toFloatOrNull()
                    ?: throw IllegalArgumentException("invalid -rotate angle '$raw'.")
                i += 2
            }
            "-flip" -> {
                flip = true
                i++
            }
            "-flop" -> {
                flop = true
                i++
            }
            "-quality" -> {
                val raw = args.getOrNull(i + 1) ?: throw IllegalArgumentException("missing value for -quality.")
                quality = raw.toIntOrNull()?.coerceIn(1, 100)
                    ?: throw IllegalArgumentException("invalid -quality '$raw' (expected 1..100).")
                i += 2
            }
            "-strip" -> i++
            else -> {
                if (tok.startsWith("-") || tok.startsWith("+")) {
                    throw UnsupportedOperationException(
                        "unsupported option '$tok'. Supported: $SUPPORTED_MAGICK_OPS",
                    )
                }
                positionals.add(tok)
                i++
            }
        }
    }

    if (positionals.size < 2) {
        throw IllegalArgumentException("expected <input> and <output> paths (got ${positionals.size}).")
    }
    if (positionals.size > 2) {
        throw UnsupportedOperationException(
            "multiple input files are not supported (got ${positionals.size} paths). Pass a single <input> and <output>.",
        )
    }

    ParsedMagickArgs(
        inputPath = positionals[0],
        outputPath = positionals[1],
        cropSpec = cropSpec,
        resizeSpec = resizeSpec,
        rotateDegrees = rotateDeg,
        flipVertical = flip,
        flopHorizontal = flop,
        quality = quality,
    )
}

private val GRID_CROP_RE = Regex("""^(\d+)x(\d+)(?:\+(\d+)\+(\d+))?@$""")
private val REGION_CROP_RE = Regex("""^(\d+%?)?(?:x(\d+%?))?([+-]\d+)?([+-]\d+)?$""")

internal fun parseCropGeometry(spec: String, imgW: Int, imgH: Int): Result<List<ImageRect>> = runCatching {
    val clean = spec.trim()
    require(clean.isNotEmpty()) { "empty -crop geometry." }

    // 1) Equal grid tiling: CxR@ or CxR+ox+oy@
    GRID_CROP_RE.matchEntire(clean)?.let { m ->
        val cols = m.groupValues[1].toInt().coerceAtLeast(1)
        val rows = m.groupValues[2].toInt().coerceAtLeast(1)
        val overlapX = m.groupValues[3].toIntOrNull() ?: 0
        val overlapY = m.groupValues[4].toIntOrNull() ?: 0
        val total = cols.toLong() * rows.toLong()
        require(total <= MAX_CLI_OUTPUT_TILES) {
            "grid crop ${cols}x${rows}@ produces $total tiles (max $MAX_CLI_OUTPUT_TILES)."
        }
        val rects = ArrayList<ImageRect>(total.toInt())
        for (r in 0 until rows) {
            val baseY0 = (r.toLong() * imgH / rows).toInt()
            val baseY1 = ((r + 1L) * imgH / rows).toInt()
            val y0 = (baseY0 - if (r > 0) overlapY / 2 else 0).coerceIn(0, imgH - 1)
            val y1 = (baseY1 + if (r < rows - 1) (overlapY + 1) / 2 else 0).coerceIn(y0 + 1, imgH)
            for (c in 0 until cols) {
                val baseX0 = (c.toLong() * imgW / cols).toInt()
                val baseX1 = ((c + 1L) * imgW / cols).toInt()
                val x0 = (baseX0 - if (c > 0) overlapX / 2 else 0).coerceIn(0, imgW - 1)
                val x1 = (baseX1 + if (c < cols - 1) (overlapX + 1) / 2 else 0).coerceIn(x0 + 1, imgW)
                rects.add(ImageRect(x0, y0, x1 - x0, y1 - y0))
            }
        }
        return@runCatching rects
    }

    // 2) Standard WxH[+X+Y] (with optional % on W/H)
    val match = REGION_CROP_RE.matchEntire(clean)
        ?: throw IllegalArgumentException("invalid -crop geometry '$spec'. Expected WxH+X+Y, WxH, or CxR@.")

    val rawW = match.groupValues[1]
    val rawH = match.groupValues[2]
    val rawX = match.groupValues[3]
    val rawY = match.groupValues[4]
    require(rawW.isNotEmpty() || rawH.isNotEmpty()) {
        "invalid -crop geometry '$spec': width or height is required."
    }

    val tileW = resolveDimensionToken(rawW, imgW) ?: imgW
    val tileH = resolveDimensionToken(rawH, imgH) ?: imgH
    require(tileW > 0 && tileH > 0) { "crop dimensions must be positive (got ${tileW}x${tileH})." }

    val hasOffset = rawX.isNotEmpty() || rawY.isNotEmpty()
    if (hasOffset) {
        val x = (rawX.toIntOrNull() ?: 0).coerceIn(0, imgW - 1)
        val y = (rawY.toIntOrNull() ?: 0).coerceIn(0, imgH - 1)
        val w = min(tileW, imgW - x).coerceAtLeast(1)
        val h = min(tileH, imgH - y).coerceAtLeast(1)
        return@runCatching listOf(ImageRect(x, y, w, h))
    }

    // Auto-tile mode: no +X+Y offset -> slice entire image by tileW x tileH
    val cols = ceil(imgW.toDouble() / tileW.toDouble()).toInt().coerceAtLeast(1)
    val rows = ceil(imgH.toDouble() / tileH.toDouble()).toInt().coerceAtLeast(1)
    val total = cols.toLong() * rows.toLong()
    require(total <= MAX_CLI_OUTPUT_TILES) {
        "tile crop '$spec' on ${imgW}x${imgH} produces $total tiles (max $MAX_CLI_OUTPUT_TILES)."
    }

    val rects = ArrayList<ImageRect>(total.toInt())
    var y = 0
    while (y < imgH) {
        val h = min(tileH, imgH - y)
        var x = 0
        while (x < imgW) {
            val w = min(tileW, imgW - x)
            rects.add(ImageRect(x, y, w, h))
            x += tileW
        }
        y += tileH
    }
    rects
}

private val PERCENT_RESIZE_RE = Regex("""^(\d+(?:\.\d+)?)%$""")
private val BOX_RESIZE_RE = Regex("""^(\d+)?(?:x(\d+))?([!><])?$""")

internal fun resolveResizeGeometry(spec: String, srcW: Int, srcH: Int): Result<Pair<Int, Int>> = runCatching {
    val clean = spec.trim().replace("\\>", ">").replace("\\<", "<")
    require(clean.isNotEmpty()) { "empty -resize geometry." }

    PERCENT_RESIZE_RE.matchEntire(clean)?.let { m ->
        val pct = m.groupValues[1].toDouble()
        require(pct > 0.0 && pct <= 1000.0) { "invalid -resize percentage '$spec'." }
        val factor = pct / 100.0
        return@runCatching (srcW * factor).roundToInt().coerceAtLeast(1) to (srcH * factor).roundToInt().coerceAtLeast(1)
    }

    val m = BOX_RESIZE_RE.matchEntire(clean)
        ?: throw IllegalArgumentException("invalid -resize geometry '$spec'.")
    val reqW = m.groupValues[1].toIntOrNull()
    val reqH = m.groupValues[2].toIntOrNull()
    val flag = m.groupValues[3]
    require(reqW != null || reqH != null) { "invalid -resize geometry '$spec'." }

    if (flag == "!" && reqW != null && reqH != null) {
        return@runCatching reqW.coerceAtLeast(1) to reqH.coerceAtLeast(1)
    }

    val scaleW = reqW?.let { it.toDouble() / srcW.toDouble() }
    val scaleH = reqH?.let { it.toDouble() / srcH.toDouble() }
    val baseScale = when {
        scaleW != null && scaleH != null -> min(scaleW, scaleH)
        scaleW != null -> scaleW
        else -> scaleH!!
    }

    val effectiveScale = when (flag) {
        ">" -> min(baseScale, 1.0)
        "<" -> max(baseScale, 1.0)
        else -> baseScale
    }
    val outW = (srcW * effectiveScale).roundToInt().coerceAtLeast(1)
    val outH = (srcH * effectiveScale).roundToInt().coerceAtLeast(1)
    outW to outH
}

private fun resolveDimensionToken(token: String, fullSize: Int): Int? {
    if (token.isEmpty()) return null
    return if (token.endsWith("%")) {
        val pct = token.dropLast(1).toDoubleOrNull()
            ?: throw IllegalArgumentException("invalid percentage '$token'.")
        require(pct > 0.0) { "percentage must be positive: '$token'." }
        (fullSize * pct / 100.0).roundToInt().coerceAtLeast(1)
    } else {
        token.toIntOrNull() ?: throw IllegalArgumentException("invalid dimension '$token'.")
    }
}

private val PRINTF_INT_RE = Regex("""%0?(\d*)d""")

internal fun formatTileOutputPath(templatePath: String, index: Int, isMultiTile: Boolean): String {
    val match = PRINTF_INT_RE.find(templatePath)
    if (match != null) {
        val width = match.groupValues[1].toIntOrNull() ?: 0
        val numStr = if (width > 0) index.toString().padStart(width, '0') else index.toString()
        return templatePath.replaceRange(match.range, numStr)
    }
    if (!isMultiTile) return templatePath
    val slash = templatePath.lastIndexOf('/')
    val dot = templatePath.lastIndexOf('.')
    return if (dot > slash) {
        "${templatePath.substring(0, dot)}-$index${templatePath.substring(dot)}"
    } else {
        "$templatePath-$index"
    }
}

private fun probeBoundsAny(file: File, imageDriver: ImageToolDriver?): ImageBounds? {
    imageDriver?.probeFileBounds(file)?.let { return it }
    return ImageHeaderSniffer.probe(file)?.let {
        ImageBounds(it.width, it.height, it.mimeType, it.formatName)
    }
}
