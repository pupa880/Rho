package app.rho.shell.core

internal enum class ShellListOp { SEQ, AND, OR }

internal data class ShellScript(val entries: List<ShellListEntry>)

internal data class ShellListEntry(
    val pipeline: ShellPipeline,
    val nextOp: ShellListOp?,
)

internal data class ShellPipeline(
    val negated: Boolean = false,
    val commands: List<ShellSimpleCommand>,
)

internal data class ShellSimpleCommand(
    val assignments: List<ShellAssignment>,
    val words: List<ShellWord>,
    val redirects: List<ShellRedirect>,
)

internal data class ShellAssignment(val name: String, val value: ShellWord)

internal data class ShellWord(val parts: List<ShellWordPart>) {
    val hasUnquotedGlob: Boolean
        get() = parts.any {
            it is ShellWordPart.Literal && it.allowGlob &&
                (it.text.indexOf('*') >= 0 || it.text.indexOf('?') >= 0 || it.text.indexOf('[') >= 0)
        }
}

internal sealed interface ShellWordPart {
    data class Literal(val text: String, val allowGlob: Boolean = false) : ShellWordPart
    data class VarRef(
        val name: String,
        val quoted: Boolean,
        val defaultOnEmpty: Boolean = false,
        val defaultValue: ShellWord? = null,
        val lengthOnly: Boolean = false,
    ) : ShellWordPart
    data class CommandSubst(val script: String, val quoted: Boolean) : ShellWordPart
}

internal sealed interface ShellRedirect {
    data object MergeStderrToStdout : ShellRedirect
    data object MergeStdoutToStderr : ShellRedirect
    data object DiscardStdout : ShellRedirect
    data object DiscardStderr : ShellRedirect
    data object DiscardAll : ShellRedirect
    data class HereString(val word: ShellWord) : ShellRedirect
    data class HereDoc(val body: String, val expandVars: Boolean) : ShellRedirect
    data class ReadStdin(val target: ShellWord) : ShellRedirect
    data class WriteStdout(val target: ShellWord, val append: Boolean) : ShellRedirect
    data class WriteStderr(val target: ShellWord, val append: Boolean) : ShellRedirect
    data class WriteAll(val target: ShellWord, val append: Boolean) : ShellRedirect
}
