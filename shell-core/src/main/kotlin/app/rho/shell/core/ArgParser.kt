package app.rho.shell.core

/**
 * Parsed POSIX-style command-line flags and positional arguments.
 */
data class ParsedArgs(
    val positionals: List<String>,
    val values: Map<String, List<String>>,
    val flags: Set<String>,
) {
    fun has(vararg names: String): Boolean = names.any { it in flags || it in values }
    fun string(vararg names: String): String? = names.firstNotNullOfOrNull { values[it]?.lastOrNull() }
    fun all(vararg names: String): List<String> = names.flatMap { values[it].orEmpty() }

    fun int(
        vararg names: String,
        default: Int,
        min: Int = Int.MIN_VALUE,
        max: Int = Int.MAX_VALUE,
    ): Result<Int> {
        val raw = string(*names) ?: return Result.success(default)
        val parsed = raw.toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("Flag --${names.first()} expects integer, got '$raw'"))
        return Result.success(parsed.coerceIn(min, max))
    }

    companion object {
        fun parse(
            args: List<String>,
            booleanFlags: Set<String> = setOf("h", "help"),
            valueFlags: Set<String> = emptySet(),
            shortAliases: Map<String, String> = emptyMap(),
            stopAtFirstPositional: Boolean = false,
        ): Result<ParsedArgs> {
            val positionals = ArrayList<String>()
            val values = LinkedHashMap<String, MutableList<String>>()
            val bools = LinkedHashSet<String>()
            var endOpts = false
            var i = 0

            fun addValue(key: String, value: String) {
                values.getOrPut(key) { ArrayList() }.add(value)
            }

            while (i < args.size) {
                val token = args[i]
                if (endOpts || !token.startsWith("-") || token == "-") {
                    positionals.add(token)
                    if (stopAtFirstPositional) endOpts = true
                    i++
                    continue
                }
                if (token == "--") {
                    endOpts = true
                    i++
                    continue
                }
                if (token.startsWith("--")) {
                    val body = token.substring(2)
                    val eqIdx = body.indexOf('=')
                    val rawKey = if (eqIdx >= 0) body.substring(0, eqIdx) else body
                    val canonical = shortAliases[rawKey] ?: rawKey
                    when {
                        eqIdx >= 0 -> {
                            val v = body.substring(eqIdx + 1)
                            when (canonical) {
                                in valueFlags -> addValue(canonical, v)
                                in booleanFlags -> if (v.equals("false", true) || v == "0") bools.remove(canonical) else bools.add(canonical)
                                else -> return Result.failure(IllegalArgumentException("Unknown flag: --$rawKey"))
                            }
                        }
                        canonical in booleanFlags -> bools.add(canonical)
                        canonical in valueFlags -> {
                            val next = args.getOrNull(++i)
                                ?: return Result.failure(IllegalArgumentException("Flag --$rawKey requires a value"))
                            addValue(canonical, next)
                        }
                        else -> return Result.failure(IllegalArgumentException("Unknown flag: --$rawKey"))
                    }
                    i++
                    continue
                }

                // Short flags: supports clustering (-la), inline value (-n5 or -efoo), and separated (-n 5)
                var j = 1
                while (j < token.length) {
                    val shortKey = token[j].toString()
                    val canonical = shortAliases[shortKey] ?: shortKey
                    when {
                        canonical in booleanFlags -> {
                            bools.add(canonical)
                            j++
                        }
                        canonical in valueFlags -> {
                            val rest = if (j + 1 < token.length) token.substring(j + 1) else null
                            val value = when {
                                rest == null -> args.getOrNull(++i)
                                    ?: return Result.failure(IllegalArgumentException("Flag -$shortKey requires a value"))
                                rest.startsWith("=") -> rest.substring(1)
                                else -> rest
                            }
                            addValue(canonical, value)
                            break
                        }
                        else -> return Result.failure(IllegalArgumentException("Unknown flag: -$shortKey"))
                    }
                }
                i++
            }
            return Result.success(ParsedArgs(positionals, values, bools))
        }
    }
}
