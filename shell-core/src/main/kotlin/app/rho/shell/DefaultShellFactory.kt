package app.rho.shell

import app.rho.shell.commands.agentFileCommands
import app.rho.shell.commands.archiveCommands
import app.rho.shell.commands.awkCommand
import app.rho.shell.commands.editCommands
import app.rho.shell.commands.encodingCommands
import app.rho.shell.commands.fileCommands
import app.rho.shell.commands.glueCommands
import app.rho.shell.commands.htmlqCommand
import app.rho.shell.commands.jqCommand
import app.rho.shell.commands.navCommands
import app.rho.shell.commands.searchCommands
import app.rho.shell.commands.textFilterCommands
import app.rho.shell.commands.timeoutCommand
import app.rho.shell.commands.xargsCommand
import app.rho.shell.commands.xhCommand
import app.rho.shell.commands.yqCommand
import app.rho.shell.core.CommandRegistry
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.HttpPolicy
import app.rho.shell.core.HttpTransport
import app.rho.shell.core.OkHttpTransport
import app.rho.shell.core.ShellConfig
import app.rho.shell.core.ShellExecutor
import app.rho.shell.core.ShellSession
import app.rho.shell.core.VirtualFs
import java.io.File

/**
 * Factory assembling the modern virtual CLI shell engine.
 * Zero Android dependencies — can be reused directly in JVM tests, Android apps, or `rho`.
 */
object DefaultShellFactory {

    /** Stdin-capable filter, data, encoding, and shell glue commands usable even without a workspace. */
    fun pipeFilterCommands(): List<CommandSpec> = buildList {
        val stdinFileTools = setOf("cat", "head", "tail")
        addAll(fileCommands().filter { it.name in stdinFileTools })
        addAll(editCommands().filter { it.name == "sd" })
        addAll(searchCommands().filter { it.name == "rg" })
        addAll(textFilterCommands())
        add(xargsCommand())
        add(awkCommand())
        add(jqCommand())
        add(yqCommand())
        add(htmlqCommand())
        addAll(encodingCommands())
        add(timeoutCommand())
        addAll(glueCommands().filter { it.name !in setOf("clear", "history") })
    }

    /** Full workspace filesystem, navigation, editing, search, and archive commands. */
    fun workspaceCommands(): List<CommandSpec> = buildList {
        addAll(navCommands())
        addAll(agentFileCommands())
        addAll(fileCommands())
        addAll(editCommands())
        addAll(searchCommands())
        addAll(textFilterCommands())
        add(xargsCommand())
        add(awkCommand())
        add(jqCommand())
        add(yqCommand())
        add(htmlqCommand())
        addAll(encodingCommands())
        addAll(archiveCommands())
        add(timeoutCommand())
        addAll(glueCommands().filter { it.name !in setOf("clear", "history") })
    }

    /** Modern HTTP client command (`xh`). */
    fun httpCommand(): CommandSpec = xhCommand()

    fun createRegistry(
        includeWorkspace: Boolean = true,
        includeHttp: Boolean = true,
        includeInteractiveGlue: Boolean = true,
        extraCommands: List<CommandSpec> = emptyList(),
    ): CommandRegistry = CommandRegistry(
        buildList {
            if (includeWorkspace) {
                addAll(workspaceCommands())
            } else {
                addAll(pipeFilterCommands())
            }
            if (includeInteractiveGlue) {
                addAll(glueCommands().filter { it.name in setOf("clear", "history") })
            }
            if (includeHttp) {
                add(xhCommand())
            }
            addAll(extraCommands)
        },
    )

    fun create(
        workspaceDir: File,
        config: ShellConfig = ShellConfig(),
        httpPolicy: HttpPolicy = HttpPolicy(),
        httpTransport: HttpTransport = OkHttpTransport(),
        registry: CommandRegistry = createRegistry(),
    ): ShellExecutor {
        val fs = VirtualFs(rootDir = workspaceDir, maxFileBytes = config.maxFileBytes)
        val session = ShellSession(fs = fs, maxHistorySize = config.maxHistorySize)
        return ShellExecutor(
            registry = registry,
            session = session,
            httpTransport = httpTransport,
            httpPolicy = httpPolicy,
            config = config,
        )
    }
}
