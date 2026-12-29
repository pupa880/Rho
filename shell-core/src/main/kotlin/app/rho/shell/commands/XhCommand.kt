package app.rho.shell.commands

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ShellHttpRequest
import app.rho.shell.core.ShellMultipartPart
import app.rho.shell.core.VirtualFs
import app.rho.shell.core.commandSpec
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.net.URLEncoder
import java.util.Base64

private val HTTP_METHODS = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
private val XH_JSON = Json { ignoreUnknownKeys = true }

/**
 * Modern HTTPie/`xh`-style HTTP client command.
 *
 * Non-TTY default prints response body only (saving LLM tokens); pass `-h` for headers,
 * `-p hb` for headers + body, or `--all` for full exchange details.
 */
internal fun xhCommand(): CommandSpec = commandSpec(
    name = "xh",
    category = CommandCategory.NET,
    summary = "Modern HTTP client (alternative to curl)",
    handlesOwnHelp = true,
    usage = """
Usage: xh [FLAGS] [METHOD] URL [REQUEST_ITEM...]
Items:
  Header:Value   HTTP header
  Header;        Unset header
  key=val        JSON string (or form field with -f)
  key:=rawJson   Raw JSON value (number/bool/array/object)
  key==query     URL query parameter
  key=@file      String value from workspace file
  key:=@file     Raw JSON value from workspace file
  file@path      Multipart file upload from workspace
Flags:
  -j, --json           Send JSON body (default when items present)
  -f, --form           Send application/x-www-form-urlencoded (or multipart with file@path)
  -a, --auth USER:PASS Basic auth (or token with -A bearer)
  -A, --auth-type TYPE Auth type: basic (default) or bearer
  -b, --body           Print response body only (default non-TTY)
  -h, --headers        Print response headers only
  -p, --print SPEC     Output parts: H=req hdr, B=req body, h=resp hdr, b=resp body
  -F, --follow         Follow redirects
  -d, --download       Save response body to file (-o PATH or URL filename)
  -o, --output PATH    Write response body to workspace file ('-' for raw binary stdout)
  --ignore-stdin       Do not read request body from stdin
  --offline            Build and print request without sending
  --raw TEXT           Send raw request body string
  --timeout SEC        Request timeout in seconds
  --check-status       Exit non-zero on HTTP 4xx/5xx
""".trimIndent(),
) { ctx ->
    if (ctx.args.isEmpty() || ctx.args.contains("--help")) {
        return@commandSpec CommandResult.ok("${ctx.registry.resolve("xh")?.summary}\n${ctx.registry.resolve("xh")?.usage}\n")
    }
    var method: String? = null
    var rawUrl: String? = null
    var forceForm = false
    var follow = false
    var download = false
    var checkStatus = false
    var headersOnly = false
    var bodyOnly = false
    var printSpec: String? = null
    var outputFile: String? = null
    var rawBody: String? = null
    var auth: String? = null
    var authType = "basic"
    var ignoreStdin = false
    var offline = false
    var timeoutSec = ctx.httpPolicy.defaultTimeoutSeconds
    val items = ArrayList<String>()

    var i = 0
    while (i < ctx.args.size) {
        val a = ctx.args[i]
        when {
            a == "-j" || a == "--json" -> forceForm = false
            a == "-f" || a == "--form" -> forceForm = true
            a == "-F" || a == "--follow" -> follow = true
            a == "-d" || a == "--download" -> download = true
            a == "--check-status" -> checkStatus = true
            a == "--ignore-stdin" -> ignoreStdin = true
            a == "--offline" -> offline = true
            a == "-h" || a == "--headers" -> headersOnly = true
            a == "-b" || a == "--body" -> bodyOnly = true
            a == "--all" -> printSpec = "HBhb"
            a == "-a" || a == "--auth" -> auth = ctx.args.getOrNull(++i) ?: return@commandSpec CommandResult.err("xh: -a requires credentials")
            a.startsWith("--auth=") -> auth = a.substringAfter('=')
            a == "-A" || a == "--auth-type" -> authType = (ctx.args.getOrNull(++i) ?: return@commandSpec CommandResult.err("xh: -A requires basic|bearer")).lowercase()
            a.startsWith("--auth-type=") -> authType = a.substringAfter('=').lowercase()
            a == "-p" || a == "--print" -> printSpec = ctx.args.getOrNull(++i) ?: return@commandSpec CommandResult.err("xh: -p requires a spec")
            a.startsWith("--print=") -> printSpec = a.substringAfter('=')
            a == "-o" || a == "--output" -> outputFile = ctx.args.getOrNull(++i) ?: return@commandSpec CommandResult.err("xh: -o requires a path")
            a.startsWith("--output=") -> outputFile = a.substringAfter('=')
            a == "--raw" -> rawBody = ctx.args.getOrNull(++i) ?: return@commandSpec CommandResult.err("xh: --raw requires text")
            a.startsWith("--raw=") -> rawBody = a.substringAfter('=')
            a == "--timeout" -> timeoutSec = ctx.args.getOrNull(++i)?.toIntOrNull() ?: return@commandSpec CommandResult.err("xh: invalid --timeout")
            a.startsWith("--timeout=") -> timeoutSec = a.substringAfter('=').toIntOrNull() ?: return@commandSpec CommandResult.err("xh: invalid --timeout")
            a in setOf("--session", "--session-read-only", "--proxy", "--verify", "--cert", "--cert-key", "--ssl") ||
                listOf("--session=", "--session-read-only=", "--proxy=", "--verify=", "--cert=", "--cert-key=", "--ssl=").any { a.startsWith(it) } ->
                return@commandSpec CommandResult.unsupported("xh", "flag '${a.substringBefore('=')}' is not supported")
            a.startsWith("-") && a != "-" -> return@commandSpec CommandResult.err("xh: unknown flag '$a' (use --help for usage)")
            rawUrl == null && method == null && a.uppercase() in HTTP_METHODS -> method = a.uppercase()
            rawUrl == null -> rawUrl = a
            else -> items.add(a)
        }
        i++
    }

    val urlInput = rawUrl ?: return@commandSpec CommandResult.err("xh: missing URL")
    val headers = ArrayList<Pair<String, String>>()
    val removedHeaders = HashSet<String>()
    val queryParams = ArrayList<Pair<String, String>>()
    val jsonFields = LinkedHashMap<String, JsonElement>()
    val formFields = ArrayList<Pair<String, String>>()
    val fileParts = ArrayList<ShellMultipartPart>()

    for (item in items) {
        when {
            ":=@" in item -> {
                val (k, path) = item.split(":=@", limit = 2)
                val text = ctx.fs.readText(path, ctx.cwd)
                jsonFields[k] = XH_JSON.parseToJsonElement(text)
            }
            "=@" in item -> {
                val (k, path) = item.split("=@", limit = 2)
                val text = ctx.fs.readText(path, ctx.cwd)
                if (forceForm) formFields.add(k to text) else jsonFields[k] = JsonPrimitive(text)
            }
            "==" in item -> {
                val (k, v) = item.split("==", limit = 2)
                queryParams.add(k to v)
            }
            ":=" in item -> {
                val (k, v) = item.split(":=", limit = 2)
                val parsed = runCatching { XH_JSON.parseToJsonElement(v) }.getOrElse {
                    return@commandSpec CommandResult.err("xh: invalid JSON value for '$k:=$v'")
                }
                jsonFields[k] = parsed
            }
            "=" in item -> {
                val (k, v) = item.split("=", limit = 2)
                if (forceForm) formFields.add(k to v) else jsonFields[k] = JsonPrimitive(v)
            }
            "@" in item && !item.startsWith("http") -> {
                val (k, rawPath) = item.split("@", limit = 2)
                val filePath = rawPath.substringBefore(";type=")
                val explicitType = if (";type=" in rawPath) rawPath.substringAfter(";type=") else null
                val bytes = ctx.fs.readBytes(filePath, ctx.cwd)
                val f = ctx.fs.resolve(filePath, ctx.cwd)
                fileParts.add(
                    ShellMultipartPart(
                        fieldName = k,
                        fileName = f.name,
                        contentType = explicitType ?: VirtualFs.sniffMime(f),
                        content = bytes,
                    ),
                )
            }
            ":" in item && !item.startsWith("http") -> {
                val (k, v) = item.split(":", limit = 2)
                headers.add(k.trim() to v.trim())
            }
            item.endsWith(";") -> {
                removedHeaders.add(item.dropLast(1).trim().lowercase())
            }
            else -> return@commandSpec CommandResult.err("xh: invalid request item '$item'")
        }
    }

    if (auth != null) {
        val headerVal = if (authType == "bearer") {
            "Bearer $auth"
        } else {
            val encoded = Base64.getEncoder().encodeToString(auth.toByteArray(Charsets.UTF_8))
            "Basic $encoded"
        }
        headers.add("Authorization" to headerVal)
    }

    val normalizedUrl = normalizeXhUrl(urlInput, queryParams)
    val effectiveStdin = if (ignoreStdin) "" else ctx.stdin
    val hasData = rawBody != null || jsonFields.isNotEmpty() || formFields.isNotEmpty() || fileParts.isNotEmpty() ||
        (effectiveStdin.isNotEmpty() && !forceForm && method in setOf("POST", "PUT", "PATCH"))
    val finalMethod = method ?: if (hasData) "POST" else "GET"

    val filteredHeaders = headers.filterNot { it.first.lowercase() in removedHeaders }.toMutableList()
    val multipartParts = if (fileParts.isNotEmpty()) {
        buildList {
            formFields.forEach { (k, v) -> add(ShellMultipartPart(fieldName = k, content = v.toByteArray(Charsets.UTF_8))) }
            jsonFields.forEach { (k, v) -> add(ShellMultipartPart(fieldName = k, content = v.toString().toByteArray(Charsets.UTF_8))) }
            addAll(fileParts)
        }
    } else emptyList()

    var contentType: String? = filteredHeaders.firstOrNull { it.first.equals("Content-Type", true) }?.second
    val bodyBytes: ByteArray? = when {
        multipartParts.isNotEmpty() -> { contentType = "multipart/form-data"; null }
        rawBody != null -> {
            if (contentType == null) contentType = "text/plain; charset=utf-8"
            rawBody.toByteArray(Charsets.UTF_8)
        }
        forceForm && formFields.isNotEmpty() -> {
            if (contentType == null) contentType = "application/x-www-form-urlencoded; charset=utf-8"
            formFields.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }.toByteArray(Charsets.UTF_8)
        }
        jsonFields.isNotEmpty() -> {
            if (contentType == null) contentType = "application/json; charset=utf-8"
            buildJsonObject { jsonFields.forEach { (k, v) -> put(k, v) } }.toString().toByteArray(Charsets.UTF_8)
        }
        effectiveStdin.isNotEmpty() && finalMethod in setOf("POST", "PUT", "PATCH") -> {
            if (contentType == null) contentType = if (effectiveStdin.trimStart().startsWith("{") || effectiveStdin.trimStart().startsWith("[")) {
                "application/json; charset=utf-8"
            } else "text/plain; charset=utf-8"
            effectiveStdin.toByteArray(Charsets.UTF_8)
        }
        else -> null
    }

    if (offline) {
        val sb = StringBuilder()
        sb.appendLine("$finalMethod $normalizedUrl HTTP/1.1")
        filteredHeaders.forEach { (k, v) -> sb.appendLine("$k: $v") }
        if (contentType != null && filteredHeaders.none { it.first.equals("Content-Type", true) }) {
            sb.appendLine("Content-Type: $contentType")
        }
        if (bodyBytes != null) { sb.appendLine(); sb.appendLine(String(bodyBytes, Charsets.UTF_8)) }
        if (multipartParts.isNotEmpty()) {
            sb.appendLine()
            multipartParts.forEach { p -> sb.appendLine("[part ${p.fieldName}${p.fileName?.let { " filename=$it" }.orEmpty()} (${p.content.size} bytes)]") }
        }
        return@commandSpec CommandResult.ok(sb.toString())
    }

    val saveTarget = outputFile?.takeIf { it != "-" } ?: if (download) {
        normalizedUrl.substringBefore('?').substringAfterLast('/').ifBlank { "download.bin" }
    } else null
    val streamingDownload = saveTarget != null && ctx.fs.enabled
    val resolvedTarget = if (streamingDownload) {
        val f = ctx.fs.resolve(saveTarget, ctx.cwd)
        if (f.isDirectory) {
            return@commandSpec CommandResult.err("xh: Cannot write to directory: '$saveTarget'", CliErrorCode.INVALID_ARGS, 2)
        }
        f
    } else null
    val tempDownloadFile = if (resolvedTarget != null) {
        resolvedTarget.parentFile?.mkdirs()
        java.io.File(resolvedTarget.parentFile, ".rho_dl_${System.nanoTime()}.tmp")
    } else null
    val effectiveMaxBytes = if (streamingDownload) {
        minOf(ctx.httpPolicy.maxFileDownloadBytes, ctx.fs.maxFileBytes).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    } else {
        ctx.httpPolicy.maxResponseBytes
    }

    ctx.countHttpCall()
    val resp = try {
        ctx.httpTransport.execute(
            ShellHttpRequest(
                method = finalMethod,
                url = normalizedUrl,
                headers = filteredHeaders,
                body = bodyBytes,
                contentType = contentType,
                multipartParts = multipartParts,
                followRedirects = follow,
                timeoutSeconds = timeoutSec,
                maxResponseBytes = effectiveMaxBytes,
                saveToFile = streamingDownload,
                saveTargetFile = tempDownloadFile,
            ),
            ctx.httpPolicy,
        )
    } catch (e: CancellationException) {
        tempDownloadFile?.delete()
        throw e
    } catch (e: Exception) {
        tempDownloadFile?.delete()
        return@commandSpec CommandResult.err("xh: ${e.message ?: e.javaClass.simpleName}", CliErrorCode.NETWORK_ERROR, 1)
    }

    if (outputFile == "-") {
        return@commandSpec CommandResult(
            stdoutBytes = resp.body,
            exitCode = if (checkStatus && resp.statusCode >= 400) 4 else 0,
        )
    }
    if (resolvedTarget != null && tempDownloadFile != null) {
        if (resolvedTarget.exists()) resolvedTarget.delete()
        if (!tempDownloadFile.renameTo(resolvedTarget)) {
            tempDownloadFile.copyTo(resolvedTarget, overwrite = true)
            tempDownloadFile.delete()
        }
    } else if (saveTarget != null) {
        ctx.fs.writeBytes(saveTarget, resp.body, ctx.cwd)
    }

    val effectiveSpec = printSpec ?: when {
        headersOnly -> "h"
        bodyOnly -> "b"
        ctx.config.isInteractiveTty -> "hb"
        else -> "b"
    }

    val out = StringBuilder()
    if ('H' in effectiveSpec) {
        out.appendLine("$finalMethod $normalizedUrl HTTP/1.1")
        filteredHeaders.forEach { (k, v) -> out.appendLine("$k: $v") }
        if (contentType != null && filteredHeaders.none { it.first.equals("Content-Type", true) }) {
            out.appendLine("Content-Type: $contentType")
        }
        out.appendLine()
    }
    if ('B' in effectiveSpec && bodyBytes != null) {
        out.appendLine(String(bodyBytes, Charsets.UTF_8))
        out.appendLine()
    }
    if ('h' in effectiveSpec) {
        out.appendLine("${resp.protocol} ${resp.statusCode} ${resp.statusMessage}".trimEnd())
        resp.headers.forEach { (k, v) -> out.appendLine("$k: $v") }
        if ('b' in effectiveSpec) out.appendLine()
    }
    val respBinary = effectiveSpec == "b" && saveTarget == null && VirtualFs.isLikelyBinary(resp.body)
    if (respBinary) {
        return@commandSpec CommandResult(
            stdoutBytes = resp.body,
            exitCode = if (checkStatus && resp.statusCode >= 400) 4 else 0,
        )
    }
    if ('b' in effectiveSpec) {
        if (saveTarget != null) {
            out.appendLine("Saved ${resp.body.size} bytes to $saveTarget (HTTP ${resp.statusCode})")
        } else {
            val text = String(resp.body, Charsets.UTF_8)
            out.append(text)
            if (text.isNotEmpty() && !text.endsWith('\n')) out.append('\n')
            if (resp.truncated) out.appendLine("[Response truncated at ${resp.body.size} bytes]")
        }
    }

    val exitCode = if (checkStatus && resp.statusCode >= 400) 4 else 0
    CommandResult(stdout = out.toString(), exitCode = exitCode)
}

private fun normalizeXhUrl(raw: String, query: List<Pair<String, String>>): String {
    val withScheme = when {
        raw.startsWith("http://") || raw.startsWith("https://") -> raw
        raw.startsWith(":") -> "http://localhost$raw"
        else -> "https://$raw"
    }
    if (query.isEmpty()) return withScheme
    val sep = if ('?' in withScheme) "&" else "?"
    return withScheme + sep + query.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
}

private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
