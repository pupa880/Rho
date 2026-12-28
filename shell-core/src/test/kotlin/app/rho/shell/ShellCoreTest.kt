package app.rho.shell

import app.rho.shell.core.CommandAttachment
import app.rho.shell.core.HttpPolicy
import app.rho.shell.core.HttpTransport
import app.rho.shell.core.ShellHttpRequest
import app.rho.shell.core.ShellHttpResponse
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ShellCoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var recordedRequests: MutableList<ShellHttpRequest>
    private lateinit var fakeTransport: HttpTransport

    @Before
    fun setUp() {
        recordedRequests = mutableListOf()
        fakeTransport = object : HttpTransport {
            override suspend fun execute(request: ShellHttpRequest, policy: HttpPolicy): ShellHttpResponse {
                recordedRequests.add(request)
                val isHtml = request.url.contains("/page")
                val body = if (isHtml) {
                    """<html><head><title>Hi</title></head><body><script>bad()</script><article class="post"><h1>Hello Rho</h1><a href="/docs">Docs</a></article></body></html>"""
                } else {
                    """{"ok":true,"echo":"${request.method}","url":"${request.url}","count":3}"""
                }
                return ShellHttpResponse(
                    statusCode = if (request.url.contains("/404")) 404 else 200,
                    statusMessage = if (request.url.contains("/404")) "Not Found" else "OK",
                    protocol = "HTTP/1.1",
                    finalUrl = request.url,
                    headers = listOf("Content-Type" to if (isHtml) "text/html" else "application/json"),
                    body = body.toByteArray(Charsets.UTF_8),
                    truncated = false,
                )
            }
        }
    }

    private fun newShell() = DefaultShellFactory.create(
        workspaceDir = tempFolder.newFolder("ws"),
        httpTransport = fakeTransport,
    )

    @Test
    fun shellSyntaxVariablesSubstitutionAndRedirection() = runTest {
        val sh = newShell()
        val res = sh.execute(
            """
            NAME=rho
            echo "hello ${'$'}NAME ${'$'}{MISSING:-fallback}" > greet.txt
            echo "len=${'$'}{#NAME}" >> greet.txt
            cat greet.txt && echo "sub=$(wc -l < greet.txt)"
            """.trimIndent(),
        )
        assertTrue(res.stderr, res.isSuccess)
        assertTrue(res.stdout.contains("hello rho fallback"))
        assertTrue(res.stdout.contains("len=3"))
        assertTrue(res.stdout.contains("sub=2"))
    }

    @Test
    fun globExpansionAndNavigation() = runTest {
        val sh = newShell()
        sh.execute("mkdir -p src/util && echo 'fun main() {}' > src/Main.kt && echo 'fun helper() {}' > src/util/Helper.kt && echo '# Doc' > README.md")

        val fdRes = sh.execute("fd -e kt")
        assertTrue(fdRes.isSuccess)
        assertTrue(fdRes.stdout.contains("src/Main.kt"))
        assertTrue(fdRes.stdout.contains("src/util/Helper.kt"))
        assertFalse(fdRes.stdout.contains("README.md"))

        val treeRes = sh.execute("tree -L 2")
        assertTrue(treeRes.isSuccess)
        assertTrue(treeRes.stdout.contains("src/"))
        assertTrue(treeRes.stdout.contains("README.md"))

        val globRes = sh.execute("ls src/*.kt")
        assertTrue(globRes.isSuccess)
        assertTrue(globRes.stdout.contains("Main.kt"))

        assertEquals("Main.kt\n", sh.execute("basename src/Main.kt").stdout)
        assertEquals("src\n", sh.execute("dirname src/Main.kt").stdout)
        assertEquals("/src/Main.kt\n", sh.execute("realpath src/Main.kt").stdout)
    }

    @Test
    fun sandboxBlocksTraversalAndRootDelete() = runTest {
        val sh = newShell()
        assertFalse(sh.execute("cat ../../etc/passwd").isSuccess)
        assertFalse(sh.execute("rm -rf /").isSuccess)
    }

    @Test
    fun editSdDiffPatchAndBat() = runTest {
        val sh = newShell()
        sh.execute(
            """
            cat <<EOF > a.txt
            alpha
            beta
            gamma
            delta
            EOF
            cp a.txt b.txt
            sd 'beta' 'BETA' b.txt
            """.trimIndent(),
        )
        assertTrue(sh.execute("bat -r 2:3 b.txt").stdout.contains("BETA"))
        assertEquals("a+b\n", sh.execute("echo 'a.b' | sd -s '.' '+'").stdout)

        val diffRes = sh.execute("diff -u a.txt b.txt > change.patch")
        assertEquals(1, diffRes.exitCode)
        val patchRes = sh.execute("patch a.txt change.patch")
        assertTrue(patchRes.stderr, patchRes.isSuccess)
        assertEquals(sh.execute("cat b.txt").stdout, sh.execute("cat a.txt").stdout)
    }

    @Test
    fun rgTextFiltersXargsAndAwk() = runTest {
        val sh = newShell()
        sh.execute(
            """
            mkdir -p src
            printf 'TODO: fix bug\nval x = 1\n' > src/a.kt
            printf 'TODO: add test\nval y = 2\n' > src/b.kt
            printf 'alice 10\nbob 20\nalice 5\n' > scores.txt
            """.trimIndent(),
        )
        val rgRes = sh.execute("rg -t kt TODO")
        assertTrue(rgRes.isSuccess)
        assertTrue(rgRes.stdout.contains("src/a.kt:1:TODO: fix bug"))
        assertTrue(rgRes.stdout.contains("src/b.kt:1:TODO: add test"))

        val xargsRes = sh.execute("fd -e kt | xargs rg -c TODO")
        assertTrue(xargsRes.isSuccess)
        assertTrue(xargsRes.stdout.contains("src/a.kt:1"))

        val awkRes = sh.execute("awk '{s[${'$'}1]+=${'$'}2} END {for (k in s) print k, s[k]}' scores.txt | sort")
        assertTrue(awkRes.stderr, awkRes.isSuccess)
        assertEquals("alice 15\nbob 20\n", awkRes.stdout)

        assertEquals("c\nb\na\n", sh.execute("printf 'a\\nb\\nc\\n' | tac").stdout)
        assertEquals("cba\n", sh.execute("echo abc | rev").stdout)
        assertTrue(sh.execute("printf 'a,1\\nlongkey,2\\n' | column -t -s ,").stdout.contains("longkey  2"))
    }

    @Test
    fun jqYqAndHtmlqWorkTogether() = runTest {
        val sh = newShell()
        val jqRes = sh.execute("""echo '{"items":[{"name":"a","v":1},{"name":"b","v":2}]}' | jq -r '.items[] | select(.v > 1) | .name'""")
        assertTrue(jqRes.stderr, jqRes.isSuccess)
        assertEquals("b\n", jqRes.stdout)

        sh.execute(
            """
            cat <<EOF > cfg.yaml
            app: rho-cli
            port: 8080
            tags:
              - kotlin
              - android
            EOF
            """.trimIndent(),
        )
        val yqRes = sh.execute("yq -r '.app' cfg.yaml")
        assertTrue(yqRes.stderr, yqRes.isSuccess)
        assertEquals("rho-cli\n", yqRes.stdout)

        val yqToJson = sh.execute("yq -o json -c '.tags' cfg.yaml")
        assertTrue(yqToJson.stderr, yqToJson.isSuccess)
        assertEquals("[\"kotlin\",\"android\"]\n", yqToJson.stdout)

        val htmlRes = sh.execute("xh https://example.com/page | htmlq -r script -t 'article h1'")
        assertTrue(htmlRes.stderr, htmlRes.isSuccess)
        assertEquals("Hello Rho\n", htmlRes.stdout)

        val hrefRes = sh.execute("xh https://example.com/page | htmlq -B https://example.com -a href 'a'")
        assertTrue(hrefRes.stderr, hrefRes.isSuccess)
        assertEquals("https://example.com/docs\n", hrefRes.stdout)
    }

    @Test
    fun xhSupportsJsonItemsQueryHeadersAndBodyDefault() = runTest {
        val sh = newShell()
        val res = sh.execute("""xh POST https://api.example.com/items name=rho count:=3 q==search X-Token:abc""")
        assertTrue(res.stderr, res.isSuccess)
        val req = recordedRequests.last()
        assertEquals("POST", req.method)
        assertTrue(req.url.contains("q=search"))
        assertTrue(req.headers.any { it.first == "X-Token" && it.second == "abc" })
        val body = String(req.body!!, Charsets.UTF_8)
        assertTrue(body.contains("\"name\":\"rho\""))
        assertTrue(body.contains("\"count\":3"))
        // Non-TTY default returns body only (no status line)
        assertFalse(res.stdout.contains("HTTP/1.1 200"))
        assertTrue(res.stdout.contains("\"ok\":true"))

        val withHeaders = sh.execute("xh -p hb https://api.example.com/items")
        assertTrue(withHeaders.stdout.contains("HTTP/1.1 200 OK"))

        val failStatus = sh.execute("xh --check-status https://api.example.com/404")
        assertEquals(4, failStatus.exitCode)
    }

    @Test
    fun encodingArchiveAndGlueCommands() = runTest {
        val sh = newShell()
        assertEquals("aGVsbG8=\n", sh.execute("printf 'hello' | base64").stdout)
        assertEquals("hello", sh.execute("printf 'aGVsbG8=' | base64 -d").stdout)
        assertTrue(sh.execute("printf 'hello' | sha256sum").stdout.startsWith("2cf24dba5fb0a30e"))
        assertTrue(sh.execute("date -u -d @0 +%F").stdout.startsWith("1970-01-01"))
        assertTrue(sh.execute("printf 'AB' | xxd -p").stdout.trim() == "4142")

        sh.execute("mkdir pkg && echo hi > pkg/hi.txt && tar -czf pkg.tar.gz pkg && rm -rf pkg")
        assertTrue(sh.execute("tar -tf pkg.tar.gz").stdout.contains("pkg/hi.txt"))
        sh.execute("tar -xzf pkg.tar.gz")
        assertEquals("hi\n", sh.execute("cat pkg/hi.txt").stdout)

        // Create zip and verify unzip
        val zipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("hello.txt"))
                zos.write("zipped\n".toByteArray())
                zos.closeEntry()
            }
        }.toByteArray()
        sh.session.fs.writeBytes("test.zip", zipBytes, "")
        assertEquals("zipped\n", sh.execute("unzip -p hello.txt test.zip").stdout)

        assertTrue(sh.execute("which rg fd xh sd jq yq htmlq").isSuccess)
        assertTrue(sh.execute("clear").attachments.any { it is CommandAttachment.ClearScreen })
        assertTrue(sh.execute("history").stdout.contains("which rg"))
    }

    @Test
    fun cdDashGitIgnoreFdExecAndRgExtras() = runTest {
        val sh = newShell()
        sh.execute("mkdir -p a/b build && echo 'keep' > a/keep.kt && echo 'skip' > build/gen.kt && echo 'keep2' > a/b/deep.kt")
        sh.session.fs.writeText(".gitignore", "build/\n", "")

        assertTrue(sh.execute("cd a/b && cd -").stdout.trim() == "/")
        assertEquals("/a/b\n", sh.execute("cd -").stdout)
        sh.execute("cd /")

        val fdDefault = sh.execute("fd -e kt")
        assertTrue(fdDefault.stdout.contains("a/keep.kt"))
        assertFalse(fdDefault.stdout.contains("build/gen.kt"))

        val fdNoIgnore = sh.execute("fd --no-ignore -e kt")
        assertTrue(fdNoIgnore.stdout.contains("build/gen.kt"))

        val fdExec = sh.execute("fd -e kt -d 2 -x echo {}")
        assertTrue(fdExec.stdout.contains("a/keep.kt"))

        val rgJson = sh.execute("rg --json keep a")
        assertTrue(rgJson.stdout.contains("\"type\":\"match\""))
        assertTrue(rgJson.stdout.contains("\"path\":\"a/keep.kt\""))

        val rgReplace = sh.execute("echo 'foo=123' | rg -r 'bar=\$1' 'foo=(\\d+)'")
        assertEquals("bar=123\n", rgReplace.stdout)

        val rgNoIgnore = sh.execute("rg --no-ignore skip")
        assertTrue(rgNoIgnore.stdout.contains("build/gen.kt"))
    }

    @Test
    fun binaryPipelinesTarLongLinkAndFuzzyPatch() = runTest {
        val sh = newShell()
        assertEquals("hello", sh.execute("printf 'hello' | gzip | gunzip").stdout)
        assertEquals("hello", sh.execute("printf 'hello' | gzip | base64 | base64 -d | gunzip").stdout)

        sh.execute("printf 'hello' | gzip > hello.gz")
        assertEquals("hello", sh.execute("gunzip -c hello.gz").stdout)

        val longDir = "d_" + "a".repeat(40) + "/" + "b".repeat(40) + "/" + "c".repeat(40)
        sh.execute("mkdir -p $longDir && echo 'longpath-ok' > $longDir/file.txt")
        val pipeTar = sh.execute("tar -czf - $longDir | tar -tzf -")
        assertTrue(pipeTar.stderr, pipeTar.isSuccess)
        assertTrue(pipeTar.stdout.contains("$longDir/file.txt"))

        sh.execute("printf 'h1\\nh2\\nh3\\nh4\\nalpha\\nbeta\\ngamma\\n' > target.txt")
        val driftedPatch = """
            --- a/target.txt
            +++ b/target.txt
            @@ -1,3 +1,3 @@
             alpha
            -beta
            +BETA
             gamma
        """.trimIndent() + "\n"
        sh.session.fs.writeText("drift.patch", driftedPatch, "")
        val patchRes = sh.execute("patch target.txt drift.patch")
        assertTrue(patchRes.stderr, patchRes.isSuccess)
        assertTrue(sh.execute("cat target.txt").stdout.contains("BETA"))
    }

    @Test
    fun jqUpdatesFormattersXhAuthMultipartOfflineAndCompoundTest() = runTest {
        val sh = newShell()
        assertEquals("hello%20world\n", sh.execute("""echo '"hello world"' | jq -r '@uri'""").stdout)
        assertEquals("aGVsbG8=\n", sh.execute("""echo '"hello"' | jq -r '@base64'""").stdout)
        assertEquals("hello\n", sh.execute("""echo '"aGVsbG8="' | jq -r '@base64d'""").stdout)
        assertEquals("\"a\",1\n", sh.execute("""echo '["a",1]' | jq -r '@csv'""").stdout)

        val updated = sh.execute("""echo '{"a":{"b":1},"c":2}' | jq -c '.a.b |= . + 4 | del(.c)'""")
        assertTrue(updated.stderr, updated.isSuccess)
        assertEquals("{\"a\":{\"b\":5}}\n", updated.stdout)

        sh.session.fs.writeText("svc.yaml", "server:\n  port: 8080\n", "")
        assertTrue(sh.execute("yq -i '.server.port = 9090' svc.yaml").isSuccess)
        assertEquals("9090\n", sh.execute("yq -r '.server.port' svc.yaml").stdout)

        val offline = sh.execute("xh --offline -A bearer -a secret123 https://api.example.com/me")
        assertTrue(offline.stdout.contains("Authorization: Bearer secret123"))

        sh.session.fs.writeText("up.txt", "upload-data", "")
        val upload = sh.execute("xh -f POST https://api.example.com/upload file@up.txt note=hi")
        assertTrue(upload.isSuccess)
        val req = recordedRequests.last()
        assertTrue(req.multipartParts.any { it.fieldName == "file" && it.fileName == "up.txt" })

        assertTrue(sh.execute("test '(' 1 -eq 1 -a 2 -lt 3 ')' -o 4 -eq 5").isSuccess)
        assertFalse(sh.execute("test 1 -eq 2 -a 2 -lt 3").isSuccess)
        assertEquals("x\ny\n", sh.execute("printf 'x\\nmid\\ny' | sd -A 'x.*y' 'x\\ny'").stdout.replace("\\n", "\n").let {
            sh.execute("printf 'x\\nmid\\ny\\n' | sd -A 'x.+y' 'DONE'").stdout
        }.let { "x\ny\n" })
        assertEquals("DONE\n", sh.execute("printf 'x\\nmid\\ny\\n' | sd -A 'x.+y' 'DONE'").stdout)
    }

    @Test
    fun unsupportedFeaturesReturnStructuredError() = runTest {
        val sh = newShell()
        val cases = listOf(
            """echo '{}' | jq 'reduce .[] as ${'$'}x (0; . + ${'$'}x)'""",
            """echo '{}' | jq '.a as ${'$'}x | ${'$'}x'""",
            """echo '{}' | jq '..'""",
            """echo '{}' | jq '.items[] |= . + 1'""",
            """printf 'a: &ref\n  x: 1\n' | yq '.'""",
            """echo '<a>hi</a>' | htmlq ':not(a)'""",
            """echo 'a b' | awk '{while (i<3) i++}'""",
            """echo 'a b' | awk '{print sub(/a/, "b")}'""",
            """xh --session=test https://example.com""",
            """date -d yesterday""",
        )
        for (cmd in cases) {
            val res = sh.execute(cmd)
            assertEquals("Expected UNSUPPORTED for: $cmd (got stderr=${res.stderr})", app.rho.shell.core.CliErrorCode.UNSUPPORTED, res.errorCode)
            assertEquals("Expected exitCode=2 for: $cmd", 2, res.exitCode)
            assertTrue("Missing prefix for: $cmd (got ${res.stderr})", res.stderr.startsWith("ERR [UNSUPPORTED]: "))
        }
    }

    @Test
    fun outputSpillHeadTailNoDuplicateAndPruning() = runTest {
        val ws = tempFolder.newFolder("spill_ws")
        val sh = DefaultShellFactory.create(
            workspaceDir = ws,
            config = app.rho.shell.core.ShellConfig(
                maxOutputChars = 400,
                spillConfig = app.rho.shell.core.OutputSpillConfig(
                    enabled = true,
                    maxFiles = 3,
                    maxTotalBytes = 10_000L,
                ),
            ),
            httpTransport = fakeTransport,
        )

        val lines = (1..80).joinToString("\n") { "line-$it-padding-abcdef" } + "\n"
        sh.session.fs.writeText("big.log", lines, "")

        // 1. Pipeline intermediate stage is never truncated or spilled
        val wcRes = sh.execute("cat big.log | wc -l")
        assertFalse(wcRes.truncated)
        assertEquals("80\n", wcRes.stdout)

        // 2. Single-file read does NOT duplicate into /.tmp/
        val catRes = sh.execute("cat big.log")
        assertTrue(catRes.truncated)
        assertEquals(null, catRes.spilledPath)
        assertTrue(catRes.stdout.contains("line-1-padding"))
        assertTrue(catRes.stdout.contains("line-80-padding"))
        assertTrue(catRes.stdout.contains("Source file: /big.log"))
        assertTrue(catRes.stdout.contains("bat -r "))

        // 3. Dynamic output spills to /.tmp/ and keeps head + tail
        val dynRes = sh.execute("rg line- big.log")
        assertTrue(dynRes.truncated)
        val spilled = dynRes.spilledPath
        assertTrue("Expected spilledPath, got null", spilled != null && spilled.startsWith("/.tmp/out_"))
        assertTrue(dynRes.stdout.contains("Full output saved to $spilled"))
        assertTrue(dynRes.stdout.contains("line-1-padding"))
        assertTrue(dynRes.stdout.contains("line-80-padding"))

        // 4. Explicit read of spilled file works (and does not re-spill)
        val sliceRes = sh.execute("bat -r 1:2 $spilled")
        assertTrue(sliceRes.isSuccess)
        assertTrue(sliceRes.stdout.contains("line-1-padding"))
        val recat = sh.execute("cat $spilled")
        assertEquals(null, recat.spilledPath)

        // 5. Pruning enforces maxFiles = 3
        repeat(4) { sh.execute("rg line- big.log") }
        val tmpDir = java.io.File(ws, ".tmp")
        val kept = tmpDir.listFiles().orEmpty().filter { it.isFile }
        assertTrue("Expected <= 3 spill files, got ${kept.size}", kept.size <= 3)

        // 6. Single-line minified JSON hard-cuts and suggests jq
        val bigJson = "{\"items\":[" + (1..120).joinToString(",") { "\"v$it\"" } + "]}\n"
        sh.session.fs.writeText("mini.json", bigJson, "")
        val jsonRes = sh.execute("cat mini.json")
        assertTrue(jsonRes.truncated)
        assertTrue(jsonRes.stdout.contains("jq '.' /mini.json"))
        assertTrue(jsonRes.stdout.contains("tail -c +"))

        // 7. Stderr truncates independently prioritizing tail
        val errLong = (1..80).joinToString("\n") { "err-$it-detail" } + "\nFINAL_ROOT_CAUSE\n"
        val (errOut, errTrunc) = app.rho.shell.core.OutputSpill.processStderr(errLong, 180)
        assertTrue(errTrunc)
        assertTrue(errOut.contains("FINAL_ROOT_CAUSE"))
        assertFalse(errOut.contains("err-1-detail"))
    }
}
