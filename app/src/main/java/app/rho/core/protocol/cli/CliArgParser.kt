package app.rho.core.protocol.cli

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

/** Formats large Chinese social counts (`1.2万`, `3.4亿`). */
internal fun formatCompactCount(count: Long): String = when {
    count >= 100_000_000L -> String.format(java.util.Locale.US, "%.1f亿", count / 100_000_000.0)
    count >= 10_000L -> String.format(java.util.Locale.US, "%.1f万", count / 10_000.0)
    else -> count.toString()
}
