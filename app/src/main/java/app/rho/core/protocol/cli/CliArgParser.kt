package app.rho.core.protocol.cli

/**
 * Pure Kotlin argv tokenizer supporting single/double quotes and backslash escapes.
 * Does NOT spawn or invoke any system shell.
 */
object CliArgvTokenizer {
    fun tokenize(command: String): Result<List<String>> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        var inSingleQuote = false
        var inDoubleQuote = false
        var escaping = false
        var tokenStarted = false

        for (ch in command) {
            if (escaping) {
                current.append(ch)
                escaping = false
                tokenStarted = true
                continue
            }
            when {
                inSingleQuote -> {
                    if (ch == '\'') {
                        inSingleQuote = false
                    } else {
                        current.append(ch)
                    }
                    tokenStarted = true
                }
                inDoubleQuote -> when (ch) {
                    '"' -> inDoubleQuote = false
                    '\\' -> escaping = true
                    else -> current.append(ch)
                }.also { tokenStarted = true }
                ch == '\\' -> {
                    escaping = true
                    tokenStarted = true
                }
                ch == '\'' -> {
                    inSingleQuote = true
                    tokenStarted = true
                }
                ch == '"' -> {
                    inDoubleQuote = true
                    tokenStarted = true
                }
                ch.isWhitespace() -> {
                    if (tokenStarted) {
                        tokens.add(current.toString())
                        current.setLength(0)
                        tokenStarted = false
                    }
                }
                else -> {
                    current.append(ch)
                    tokenStarted = true
                }
            }
        }

        if (escaping) {
            return Result.failure(IllegalArgumentException("Unclosed trailing backslash escape in command"))
        }
        if (inSingleQuote || inDoubleQuote) {
            return Result.failure(IllegalArgumentException("Unclosed quote in command"))
        }
        if (tokenStarted) {
            tokens.add(current.toString())
        }
        return Result.success(tokens)
    }
}

data class ParsedCliArgs(
    val positionals: List<String>,
    val flags: Map<String, String>,
    val booleanFlags: Set<String>,
) {
    val wantsHelp: Boolean
        get() = "help" in booleanFlags || "h" in booleanFlags

    val wantsJson: Boolean
        get() = "json" in booleanFlags

    fun stringFlag(vararg names: String): String? =
        names.firstNotNullOfOrNull { flags[it] }

    fun intFlag(vararg names: String, default: Int, min: Int = Int.MIN_VALUE, max: Int = Int.MAX_VALUE): Result<Int> {
        val raw = stringFlag(*names) ?: return Result.success(default)
        val parsed = raw.toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("Flag --${names.first()} expects an integer, got \"$raw\""))
        return Result.success(parsed.coerceIn(min, max))
    }

    fun hasFlag(vararg names: String): Boolean =
        names.any { it in booleanFlags || it in flags }

    companion object {
        fun parse(
            args: List<String>,
            valueFlags: Set<String>,
            shortAliases: Map<String, String> = emptyMap(),
            booleanFlags: Set<String> = setOf("help", "h", "json"),
        ): Result<ParsedCliArgs> {
            val positionals = ArrayList<String>()
            val values = LinkedHashMap<String, String>()
            val bools = LinkedHashSet<String>()
            var endOfOptions = false
            var i = 0

            while (i < args.size) {
                val token = args[i]
                if (endOfOptions || !token.startsWith("-") || token == "-") {
                    positionals.add(token)
                    i++
                    continue
                }
                if (token == "--") {
                    endOfOptions = true
                    i++
                    continue
                }
                if (token.startsWith("--")) {
                    val body = token.substring(2)
                    val eqIdx = body.indexOf('=')
                    if (eqIdx >= 0) {
                        val key = body.substring(0, eqIdx).lowercase()
                        val value = body.substring(eqIdx + 1)
                        if (key in valueFlags) {
                            values[key] = value
                        } else if (key in booleanFlags) {
                            if (value.equals("false", ignoreCase = true) || value == "0") {
                                bools.remove(key)
                            } else {
                                bools.add(key)
                            }
                        } else {
                            return Result.failure(IllegalArgumentException("Unknown flag: --$key"))
                        }
                    } else {
                        val key = body.lowercase()
                        when {
                            key in booleanFlags -> bools.add(key)
                            key in valueFlags -> {
                                val next = args.getOrNull(i + 1)
                                    ?: return Result.failure(IllegalArgumentException("Flag --$key is missing a value"))
                                values[key] = next
                                i++
                            }
                            else -> return Result.failure(IllegalArgumentException("Unknown flag: --$key"))
                        }
                    }
                    i++
                    continue
                }

                val body = token.substring(1)
                val eqIdx = body.indexOf('=')
                if (eqIdx >= 0) {
                    val shortKey = body.substring(0, eqIdx)
                    val canonical = shortAliases[shortKey] ?: shortKey
                    val value = body.substring(eqIdx + 1)
                    if (canonical in valueFlags) {
                        values[canonical] = value
                    } else if (canonical in booleanFlags) {
                        bools.add(canonical)
                    } else {
                        return Result.failure(IllegalArgumentException("Unknown short flag: -$shortKey"))
                    }
                    i++
                    continue
                }

                val mapped = shortAliases[body] ?: body
                when {
                    mapped in booleanFlags -> bools.add(mapped)
                    mapped in valueFlags -> {
                        val next = args.getOrNull(i + 1)
                            ?: return Result.failure(IllegalArgumentException("Flag -$body is missing a value"))
                        values[mapped] = next
                        i++
                    }
                    else -> return Result.failure(IllegalArgumentException("Unknown short flag: -$body"))
                }
                i++
            }
            return Result.success(ParsedCliArgs(positionals, values, bools))
        }
    }
}
