package app.rho.shell

import app.rho.shell.commands.parseTimeoutDurationMs
import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.HttpPolicy
import app.rho.shell.core.OkHttpTransport
import app.rho.shell.core.commandSpec
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TimeoutCommandTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun shellWithSlowCommand(onCancelled: () -> Unit = {}): app.rho.shell.core.ShellExecutor {
        val slow = commandSpec(
            name = "slow",
            category = CommandCategory.UTIL,
            summary = "Test helper command that delays",
            usage = "Usage: slow MS [TEXT]",
        ) { ctx ->
            val ms = ctx.args.firstOrNull()?.toLongOrNull() ?: 5_000L
            val text = ctx.args.drop(1).joinToString(" ").ifEmpty { "done" }
            try {
                delay(ms)
                CommandResult.ok("$text\n")
            } catch (ce: kotlinx.coroutines.CancellationException) {
                onCancelled()
                throw ce
            }
        }
        val registry = DefaultShellFactory.createRegistry(
            includeWorkspace = true,
            includeHttp = true,
            includeInteractiveGlue = false,
            extraCommands = listOf(slow),
        )
        return DefaultShellFactory.create(
            workspaceDir = tempFolder.newFolder(),
            registry = registry,
            httpPolicy = HttpPolicy(blockPrivateNetworks = false),
            httpTransport = OkHttpTransport(OkHttpClient()),
        )
    }

    @Test
    fun parsesDurationsAndRejectsInvalidValues() {
        assertEquals(0L, parseTimeoutDurationMs("0").getOrThrow())
        assertEquals(0L, parseTimeoutDurationMs("0s").getOrThrow())
        assertEquals(5_000L, parseTimeoutDurationMs("5").getOrThrow())
        assertEquals(1_500L, parseTimeoutDurationMs("1.5s").getOrThrow())
        assertEquals(250L, parseTimeoutDurationMs(".25").getOrThrow())
        assertEquals(250L, parseTimeoutDurationMs("250ms").getOrThrow())
        assertEquals(120_000L, parseTimeoutDurationMs("2m").getOrThrow())
        assertEquals(1_800_000L, parseTimeoutDurationMs("0.5h").getOrThrow())
        assertEquals(86_400_000L, parseTimeoutDurationMs("1d").getOrThrow())
        assertEquals(1L, parseTimeoutDurationMs("0.0001s").getOrThrow())

        assertTrue(parseTimeoutDurationMs("").isFailure)
        assertTrue(parseTimeoutDurationMs("-1s").isFailure)
        assertTrue(parseTimeoutDurationMs("abc").isFailure)
        assertTrue(parseTimeoutDurationMs("5w").isFailure)
    }

    @Test
    fun passesThroughSuccessFailureBinaryPipesAndChildHelp() = runTest {
        val sh = shellWithSlowCommand()

        // Fast completion preserves stdout & exit code
        val ok = sh.execute("timeout 5 echo hello world")
        assertTrue(ok.isSuccess)
        assertEquals("hello world\n", ok.stdout)

        // Non-zero child exit code preserved
        val fail = sh.execute("timeout 5 false")
        assertEquals(1, fail.exitCode)

        // Unknown child command returns 127
        val unknown = sh.execute("timeout 5 no_such_cmd")
        assertEquals(127, unknown.exitCode)
        assertEquals(CliErrorCode.UNKNOWN_COMMAND, unknown.errorCode)

        // timeout -h shows timeout help, while child -h is NOT intercepted
        val ownHelp = sh.execute("timeout -h")
        assertTrue(ownHelp.isSuccess)
        assertTrue(ownHelp.stdout.contains("Usage: timeout"))

        val childHelp = sh.execute("timeout 5 cat -h")
        assertTrue(childHelp.isSuccess)
        assertTrue(childHelp.stdout.contains("Usage: cat"))
        assertFalse(childHelp.stdout.contains("Usage: timeout"))

        // Binary stdin/stdout preserved across pipes
        val gz = sh.execute("printf 'binary-pipe-ok\\n' | timeout 5 gzip | timeout 5 gunzip")
        assertTrue(gz.stderr, gz.isSuccess)
        assertEquals("binary-pipe-ok\n", gz.stdout)
    }

    @Test
    fun validatesOptionsAndOperandsWithExitCode125() = runTest {
        val sh = shellWithSlowCommand()

        val missing = sh.execute("timeout")
        assertEquals(125, missing.exitCode)

        val missingCmd = sh.execute("timeout 5")
        assertEquals(125, missingCmd.exitCode)

        val badDur = sh.execute("timeout -5 echo hi")
        assertEquals(125, badDur.exitCode)

        val badSig = sh.execute("timeout -s BOGUS 5 echo hi")
        assertEquals(125, badSig.exitCode)

        val badKillAfter = sh.execute("timeout -k nope 5 echo hi")
        assertEquals(125, badKillAfter.exitCode)
    }

    @Test
    fun enforcesTimeoutCancelsChildSupportsPreserveStatusNestedAndFallback() = runTest {
        var cancelledCount = 0
        val sh = shellWithSlowCommand(onCancelled = { cancelledCount++ })

        // Standard timeout returns 124 and cancels child coroutine
        val timedOut = sh.execute("timeout 50ms slow 5000")
        assertEquals(124, timedOut.exitCode)
        assertEquals(CliErrorCode.LIMIT_EXCEEDED, timedOut.errorCode)
        assertTrue(timedOut.stderr.contains("timed out"))
        assertEquals(1, cancelledCount)

        // --preserve-status returns 128 + signal
        val preserveTerm = sh.execute("timeout --preserve-status 50ms slow 5000")
        assertEquals(143, preserveTerm.exitCode)

        val preserveKill = sh.execute("timeout --preserve-status -s KILL 50ms slow 5000")
        assertEquals(137, preserveKill.exitCode)

        // Compatible flags (-v, -k, --foreground) accepted
        val compat = sh.execute("timeout -v --foreground -k 1s 50ms slow 5000")
        assertEquals(124, compat.exitCode)

        // Nested timeout respects outer shorter limit
        val nested = sh.execute("timeout 50ms timeout 5s slow 5000")
        assertEquals(124, nested.exitCode)

        // `||` recovers from timeout
        val fallback = sh.execute("timeout 50ms slow 5000 || echo recovered")
        assertTrue(fallback.isSuccess)
        assertEquals("recovered\n", fallback.stdout)

        // Duration 0 disables timeout
        val unlimited = sh.execute("timeout 0 slow 100 completed")
        assertTrue(unlimited.isSuccess)
        assertEquals("completed\n", unlimited.stdout)
    }

    @Test
    fun timeoutCancelsBlockedOkHttpRequestPromptly() = runBlocking {
        val releaseServer = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/hang") { ex ->
            // Block without sending headers until test finishes (or max 5s)
            releaseServer.await(5, TimeUnit.SECONDS)
            try {
                val body = "late".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } catch (_: Exception) {
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val sh = shellWithSlowCommand()
            val start = System.nanoTime()
            val res = sh.execute("timeout 150ms xh $base/hang")
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            assertEquals(124, res.exitCode)
            assertTrue("Expected prompt cancellation (<2000ms), took ${elapsedMs}ms", elapsedMs < 2_000L)
        } finally {
            releaseServer.countDown()
            server.stop(0)
        }
    }
}
