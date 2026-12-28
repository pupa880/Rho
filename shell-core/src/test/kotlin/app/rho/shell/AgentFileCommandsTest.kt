package app.rho.shell

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.ShellConfig
import app.rho.shell.core.ShellExecutor
import app.rho.shell.core.ShellSession
import app.rho.shell.core.VirtualFs
import app.rho.shell.core.commandSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentFileCommandsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun readWriteAndReplaceInlineAndBlocks() = runTest {
        val sh = DefaultShellFactory.create(tmp.newFolder("ws"))

        // write via heredoc (auto-creates parent dirs)
        val w1 = sh.execute(
            """
            write docs/note.txt <<'EOF'
            alpha
            beta
            gamma
            beta
            EOF
            """.trimIndent(),
        )
        assertTrue(w1.isSuccess)
        assertTrue(w1.stdout.contains("wrote /docs/note.txt"))

        // write -x refuses overwrite
        val wNoClobber = sh.execute("write -x docs/note.txt 'nope'")
        assertFalse(wNoClobber.isSuccess)

        // write -a appends
        val wAppend = sh.execute("write -a docs/note.txt 'delta\n'")
        assertTrue(wAppend.isSuccess)
        assertTrue(wAppend.stdout.contains("appended /docs/note.txt"))

        // read with range & pagination
        val rRange = sh.execute("read -r 2:4 docs/note.txt")
        assertTrue(rRange.isSuccess)
        assertTrue(rRange.stdout.contains("# /docs/note.txt (lines 2-4 of 5)"))
        assertTrue(rRange.stdout.contains("2 | beta"))
        assertTrue(rRange.stdout.contains("4 | beta"))
        assertTrue(rRange.stdout.contains("[more: lines 5-5"))

        // replace uniqueness guard rejects ambiguous target
        val repAmb = sh.execute("replace docs/note.txt beta BETA")
        assertFalse(repAmb.isSuccess)
        assertEquals(CliErrorCode.INVALID_ARGS, repAmb.errorCode)
        assertTrue(repAmb.stderr.contains("matched 2 times"))

        // replace --all replaces all matches
        val repAll = sh.execute("replace --all docs/note.txt beta BETA")
        assertTrue(repAll.isSuccess)
        assertTrue(repAll.stdout.contains("2 replacement(s)"))

        // replace --dry-run does not modify file
        val dry = sh.execute("replace --dry-run docs/note.txt alpha ALPHA")
        assertTrue(dry.isSuccess)
        assertTrue(dry.stdout.contains("[dry-run]"))
        assertTrue(sh.execute("read -p docs/note.txt").stdout.startsWith("alpha\n"))

        // replace via heredoc multi-block (atomic)
        val multi = sh.execute(
            """
            replace docs/note.txt <<'EOF'
            <<<<<<< OLD
            alpha
            BETA
            =======
            first
            second
            >>>>>>> NEW

            <<<<<<< OLD
            delta
            =======
            last
            >>>>>>> NEW
            EOF
            """.trimIndent(),
        )
        assertTrue("multi failed: ${multi.stderr}", multi.isSuccess)
        val after = sh.execute("read -p docs/note.txt").stdout
        assertEquals("first\nsecond\ngamma\nBETA\nlast\n", after)

        // atomic failure: 2nd block missing -> 1st block must NOT be persisted
        val atomicFail = sh.execute(
            """
            replace docs/note.txt <<'EOF'
            <<<<<<< OLD
            first
            =======
            CHANGED
            >>>>>>> NEW

            <<<<<<< OLD
            DOES_NOT_EXIST
            =======
            NOOP
            >>>>>>> NEW
            EOF
            """.trimIndent(),
        )
        assertFalse(atomicFail.isSuccess)
        assertEquals(CliErrorCode.NOT_FOUND, atomicFail.errorCode)
        assertTrue(sh.execute("read -p docs/note.txt").stdout.startsWith("first\n"))
    }

    @Test
    fun readLargeFileDoesNotDuplicateToTmp() = runTest {
        val dir = tmp.newFolder("ws_big")
        val sh = DefaultShellFactory.create(dir, config = ShellConfig(maxOutputChars = 400))
        val big = (1..200).joinToString("\n") { "line-$it-0123456789abcdef" } + "\n"
        sh.session.fs.writeText("big.log", big, "")

        val res = sh.execute("read --limit 200 big.log")
        assertTrue(res.isSuccess)
        assertTrue(res.truncated)
        assertNull(res.spilledPath)
        assertTrue(res.stdout.contains("Source file: /big.log"))
    }

    @Test
    fun handlesOwnHelpAllowsSubcommandHelp() = runTest {
        val sub = commandSpec(
            name = "mycli",
            category = CommandCategory.CONNECTOR,
            summary = "Test multi-level CLI",
            usage = "Usage: mycli <subcmd>",
            handlesOwnHelp = true,
        ) { ctx ->
            CommandResult.ok("handled:${ctx.args.joinToString(",")}\n")
        }
        val reg = DefaultShellFactory.createRegistry(extraCommands = listOf(sub))
        val sh = DefaultShellFactory.create(tmp.newFolder("ws_help"), registry = reg)

        val res = sh.execute("mycli sub -h")
        assertTrue(res.isSuccess)
        assertEquals("handled:sub,-h\n", res.stdout)
    }

    @Test
    fun disabledWorkspaceAllowsPipesButBlocksFileAccess() = runTest {
        val dir = tmp.newFolder("ws_off")
        val fs = VirtualFs(rootDir = dir, enabled = false)
        val reg = DefaultShellFactory.createRegistry(includeWorkspace = false, includeHttp = false)
        val sh = ShellExecutor(registry = reg, session = ShellSession(fs))

        val pipeRes = sh.execute("""printf '{"a":1,"b":2}\n' | jq -r '.b'""")
        assertTrue(pipeRes.isSuccess)
        assertEquals("2\n", pipeRes.stdout)

        val writeRes = sh.execute("echo hi > out.txt")
        assertFalse(writeRes.isSuccess)
        assertEquals(CliErrorCode.IO_ERROR, writeRes.errorCode)
    }

    @Test
    fun virtualFsEnforcesQuotaLimits() = runTest {
        val dir = tmp.newFolder("ws_quota")
        val fs = VirtualFs(rootDir = dir, maxFileBytes = 100L, maxTotalBytes = 120L, maxFileCount = 2)
        fs.writeText("a.txt", "a".repeat(60), "")
        fs.writeText("b.txt", "b".repeat(50), "")

        // Exceeds maxFileCount
        val countErr = runCatching { fs.writeText("c.txt", "x", "") }.exceptionOrNull()
        assertTrue(countErr is IllegalStateException)

        // Exceeds maxTotalBytes when expanding existing file
        val totalErr = runCatching { fs.writeText("b.txt", "b".repeat(80), "") }.exceptionOrNull()
        assertTrue(totalErr is IllegalStateException)
    }
}
