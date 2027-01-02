package app.rho.core.protocol

import app.rho.core.data.BackupArchiveSupport
import app.rho.core.data.SessionWorkspaceStorage
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.RhoBackupData
import app.rho.core.model.WorkspaceConfig
import app.rho.ui.components.ResolvedMarkdownMedia
import app.rho.ui.components.resolveSafeMarkdownMedia
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import app.rho.core.protocol.cli.CliExecutionEnv
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.llm.LlmChatRequest
import app.rho.core.protocol.llm.ProtocolJson
import app.rho.core.protocol.tools.ImageReader
import app.rho.core.protocol.tools.PdfInfoResult
import app.rho.core.protocol.tools.PdfRenderedPage
import app.rho.core.protocol.tools.PdfToolDriver
import app.rho.core.protocol.tools.QuickJsBridgeContext
import app.rho.core.protocol.tools.QuickJsRunner
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.core.protocol.workspace.WorkspaceSizeLimitException

class SessionWorkspaceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // Minimal valid 1x1 PNG bytes.
    private val samplePngBytes: ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2dIAAAAASUVORK5CYII="
    )

    private fun testProvider(): ProviderConfig = ProviderConfig(
        id = "p1",
        name = "Test",
        protocol = LlmProtocolType.OPENAI_CHAT,
        baseUrl = "https://example.com/v1",
    )

    private fun testModel(vision: Boolean = true): ModelConfig = ModelConfig(
        id = "test-model",
        capabilities = ModelCapabilities(
            inputModalities = if (vision) setOf(Modality.TEXT, Modality.IMAGE) else setOf(Modality.TEXT),
            supportsTools = true,
        ),
    )

    @Test
    fun `workspace fs blocks path traversal and external schemes and enforces quotas`() {
        val ws = WorkspaceFs(
            rootDir = tempFolder.newFolder("ws_sec"),
            maxTotalBytes = 1024L,
            maxFileCount = 2,
        )
        ws.writeText("notes/a.txt", "hello")
        assertEquals("hello", ws.readText("notes/a.txt"))
        assertEquals("hello", ws.readText("/notes/a.txt"))

        val badPaths = listOf("../outside.txt", "notes/../../outside.txt", "file:///etc/passwd", "content://media/1")
        for (p in badPaths) {
            val failed = runCatching { ws.resolve(p) }.exceptionOrNull()
            assertTrue("Expected SecurityException for $p, got $failed", failed is SecurityException)
        }

        ws.writeText("b.txt", "world")
        val countErr = runCatching { ws.writeText("c.txt", "exceeds") }.exceptionOrNull()
        assertTrue("Expected file count quota error, got $countErr", countErr is IllegalStateException)

        val sizeErr = runCatching { ws.writeBytes("b.txt", ByteArray(2000)) }.exceptionOrNull()
        assertTrue("Expected byte quota error, got $sizeErr", sizeErr is IllegalStateException)
    }

    @Test
    fun `virtual shell supports workspace file ops redirections heredoc and filters`() = runTest {
        val ws = WorkspaceFs(tempFolder.newFolder("ws_shell"))
        val router = VirtualCliRouter(connectors = emptyList())

        val writeRes = router.execute(
            rawCommand = """
                mkdir -p data && cat << 'EOF' > data/items.jsonl
                {"name":"beta","score":20}
                {"name":"alpha","score":10}
                {"name":"gamma","score":30}
                EOF
            """.trimIndent(),
            enabledConnectors = emptySet(),
            contextFor = { error("no connector") },
            workspaceFs = ws,
        )
        assertFalse(writeRes.output, writeRes.isError)

        val jqRes = router.execute(
            rawCommand = "jq -r '.name' data/items.jsonl | sort > data/names.txt && cat data/names.txt",
            enabledConnectors = emptySet(),
            contextFor = { error("no connector") },
            workspaceFs = ws,
        )
        assertFalse(jqRes.output, jqRes.isError)
        assertEquals("alpha\nbeta\ngamma\n", jqRes.output)

        val grepRes = router.execute(
            rawCommand = "cd data && pwd && rg -n beta names.txt && wc -l names.txt",
            enabledConnectors = emptySet(),
            contextFor = { error("no connector") },
            workspaceFs = ws,
        )
        assertFalse(grepRes.output, grepRes.isError)
        assertTrue(grepRes.output.contains("/data"))
        assertTrue(grepRes.output.contains("2:beta"))
        assertTrue(grepRes.output.contains("3"))

        // Binary file protection on cat + base64 roundtrip
        ws.writeBytes("uploads/pixel.png", samplePngBytes)
        val catBin = router.execute(
            rawCommand = "cat uploads/pixel.png",
            enabledConnectors = emptySet(),
            contextFor = { error("no connector") },
            workspaceFs = ws,
        )
        assertTrue(catBin.isError)
        assertTrue(catBin.output.contains("binary file", ignoreCase = true))

        val fileRes = router.execute(
            rawCommand = "file uploads/pixel.png",
            enabledConnectors = emptySet(),
            contextFor = { error("no connector") },
            workspaceFs = ws,
        )
        assertFalse(fileRes.output, fileRes.isError)
        assertTrue(fileRes.output.contains("image/png"))

        val b64Res = router.execute(
            rawCommand = "base64 -w 0 uploads/pixel.png > pixel.b64 && base64 -d -o copy.png pixel.b64",
            enabledConnectors = emptySet(),
            contextFor = { error("no connector") },
            workspaceFs = ws,
        )
        assertFalse(b64Res.output, b64Res.isError)
        assertTrue(ws.readBytes("copy.png").contentEquals(samplePngBytes))
    }

    @Test
    fun `virtual shell supports pdfinfo pdftotext slicing pdf2img and unzip`() = runTest {
        val ws = WorkspaceFs(tempFolder.newFolder("ws_docs"))
        ws.writeBytes("uploads/doc.pdf", "%PDF-1.4\nfake".toByteArray())

        val fakePdfDriver = object : PdfToolDriver {
            override fun getInfo(pdfFile: File): PdfInfoResult = PdfInfoResult(
                pageCount = 3,
                title = "Sample Report",
                author = "Rho",
                fileSizeBytes = pdfFile.length(),
            )

            override fun extractText(pdfFile: File, startPage: Int, endPage: Int): List<Pair<Int, String>> =
                (startPage..endPage).map { p -> p to ("Page $p content: " + "A".repeat(2500)) }

            override fun renderPagesToImages(
                pdfFile: File,
                pages: List<Int>,
                dpi: Int,
                workspaceFs: WorkspaceFs,
                outputDirRelative: String,
                filePrefix: String,
            ): List<PdfRenderedPage> {
                workspaceFs.mkdir(outputDirRelative, parents = true)
                return pages.map { p ->
                    val rel = "$outputDirRelative/${filePrefix}_p$p.png"
                    workspaceFs.writeBytes(rel, samplePngBytes)
                    PdfRenderedPage(p, rel, 1, 1, samplePngBytes.size.toLong())
                }
            }
        }

        val router = VirtualCliRouter(connectors = emptyList(), pdfDriver = fakePdfDriver)

        val info = router.execute("pdfinfo uploads/doc.pdf", emptySet(), ws) { error("none") }
        assertFalse(info.output, info.isError)
        assertTrue(info.output.contains("Pages: 3"))
        assertTrue(info.output.contains("Sample Report"))

        val textPage1 = router.execute("pdftotext uploads/doc.pdf --pages 1-3 --limit 4000", emptySet(), ws) { error("none") }
        assertFalse(textPage1.output, textPage1.isError)
        assertTrue(textPage1.output.contains("Truncated at offset=0..4000"))
        assertTrue(textPage1.output.contains("--offset 4000"))

        val textPage2 = router.execute("pdftotext uploads/doc.pdf --pages 1-3 --offset 4000 --limit 4000", emptySet(), ws) { error("none") }
        assertFalse(textPage2.output, textPage2.isError)
        assertTrue(textPage2.output.contains("Page 3 content"))

        val rendered = router.execute("pdf2img uploads/doc.pdf --pages 1-2", emptySet(), ws) { error("none") }
        assertFalse(rendered.output, rendered.isError)
        assertTrue(rendered.output.contains("pdf_pages/doc_p1.png"))
        assertTrue(ws.resolve("pdf_pages/doc_p2.png").isFile)

        // Create a zip archive and test unzip -l / -p / -d
        val zipBytes = ByteArrayOutputStream().use { bos ->
            ZipOutputStream(bos).use { zos ->
                zos.putNextEntry(ZipEntry("hello.txt"))
                zos.write("zip-hello".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("../evil.txt"))
                zos.write("bad".toByteArray())
                zos.closeEntry()
            }
            bos.toByteArray()
        }
        ws.writeBytes("uploads/bundle.zip", zipBytes)

        val zipList = router.execute("unzip -l uploads/bundle.zip", emptySet(), ws) { error("none") }
        assertFalse(zipList.output, zipList.isError)
        assertTrue(zipList.output.contains("hello.txt"))

        val zipPipe = router.execute("unzip -p uploads/bundle.zip hello.txt", emptySet(), ws) { error("none") }
        assertFalse(zipPipe.output, zipPipe.isError)
        assertEquals("zip-hello", zipPipe.output)

        val zipExtract = router.execute("unzip uploads/bundle.zip -d extracted", emptySet(), ws) { error("none") }
        assertFalse(zipExtract.output, zipExtract.isError)
        assertEquals("zip-hello", ws.readText("extracted/hello.txt"))
        assertFalse(File(ws.rootDir.parentFile, "evil.txt").exists())
    }

    @Test
    fun `protocol json delivers workspace attachments on demand and falls back cleanly`() {
        val imgAtt = Attachment(
            modality = Modality.IMAGE,
            displayName = "shot.jpg",
            mimeType = "image/jpeg",
            uri = "/tmp/shot.jpg",
            sizeBytes = 204_800L,
            workspacePath = "uploads/shot.jpg",
            width = 1080,
            height = 1920,
        )
        val logAtt = Attachment(
            modality = Modality.FILE,
            displayName = "server.log",
            mimeType = "text/plain",
            uri = "/tmp/server.log",
            sizeBytes = 2_000_000L,
            workspacePath = "uploads/server.log",
            lineCount = 12_345,
        )
        val msg = ChatMessage.user("Check these", attachments = listOf(imgAtt, logAtt))

        // 1) Workspace + read_image ON -> pure metadata, no inline image or text dump
        val onDemand = ProtocolJson.resolveUserMessageParts(
            message = msg,
            request = LlmChatRequest(
                provider = testProvider(),
                model = testModel(vision = true),
                messages = listOf(msg),
                attachmentDataUrlResolver = { "data:image/jpeg;base64,AAA" },
                attachmentTextResolver = { "HUGE_TEXT_CONTENT" },
                workspaceEnabled = true,
                readImageEnabled = true,
            ),
        )
        assertTrue(onDemand.imageDataUrls.isEmpty())
        assertTrue(onDemand.combinedText.contains("[Workspace attachments]"))
        assertTrue(onDemand.combinedText.contains("uploads/shot.jpg (image/jpeg, 1080x1920, 200.0 KB)"))
        assertTrue(onDemand.combinedText.contains("uploads/server.log (text/plain, 12345 lines, 1.9 MB)"))
        assertFalse(onDemand.combinedText.contains("HUGE_TEXT_CONTENT"))

        // 2) Workspace ON + read_image manually OFF on vision model -> image inline fallback + path metadata
        val readImgOff = ProtocolJson.resolveUserMessageParts(
            message = msg,
            request = LlmChatRequest(
                provider = testProvider(),
                model = testModel(vision = true),
                messages = listOf(msg),
                attachmentDataUrlResolver = { "data:image/jpeg;base64,AAA" },
                attachmentTextResolver = { "HUGE_TEXT_CONTENT" },
                workspaceEnabled = true,
                readImageEnabled = false,
            ),
        )
        assertEquals(listOf("data:image/jpeg;base64,AAA"), readImgOff.imageDataUrls)
        assertTrue(readImgOff.combinedText.contains("uploads/shot.jpg"))
        assertFalse(readImgOff.combinedText.contains("HUGE_TEXT_CONTENT"))

        // 3) Workspace OFF -> legacy inline image + inline text fallback
        val fallback = ProtocolJson.resolveUserMessageParts(
            message = msg,
            request = LlmChatRequest(
                provider = testProvider(),
                model = testModel(vision = true),
                messages = listOf(msg),
                attachmentDataUrlResolver = { "data:image/jpeg;base64,AAA" },
                attachmentTextResolver = { "SMALL_TEXT" },
                workspaceEnabled = false,
                readImageEnabled = false,
            ),
        )
        assertEquals(listOf("data:image/jpeg;base64,AAA"), fallback.imageDataUrls)
        assertTrue(fallback.combinedText.contains("<attachment name=\"server.log\">\nSMALL_TEXT\n</attachment>"))
    }

    @Test
    fun `image reader and quickjs fs bridge operate on workspace files`() = runTest {
        val ws = WorkspaceFs(tempFolder.newFolder("ws_tools"))
        ws.writeBytes("uploads/dot.png", samplePngBytes)

        val reader = ImageReader(OkHttpClient())
        val loaded = reader.read(
            rawSource = "uploads/dot.png",
            defaultUserAgent = "TestUA",
            workspaceFs = ws,
        ).getOrThrow()
        assertEquals("image/png", loaded.image.mimeType)
        assertEquals("uploads/dot.png", loaded.image.sourceLabel)
        assertTrue(loaded.image.dataUrl.startsWith("data:image/png;base64,"))

        val router = VirtualCliRouter(connectors = emptyList())
        val runner = QuickJsRunner()
        val jsResult = runner.execute(
            code = """
                await fs_write("out/hello.txt", "abcdef012345");
                const slice = await fs_read("out/hello.txt", { offset: 2, limit: 4 });
                const b64 = await fs_read("uploads/dot.png", { encoding: "base64" });
                const ls = await cli("ls out");
                return { slice: slice.content, hasMore: slice.hasMore, b64Ok: b64.content.startsWith("iVBOR"), ls: ls.output.trim() };
            """.trimIndent(),
            bridge = QuickJsBridgeContext(
                cliExecutor = { cmd -> router.execute(cmd, emptySet(), ws) { error("none") } },
                workspaceFs = ws,
            ),
        )
        assertFalse(jsResult.output, jsResult.isError)
        assertTrue(jsResult.output.contains("\"slice\": \"cdef\""))
        assertTrue(jsResult.output.contains("\"hasMore\": true"))
        assertTrue(jsResult.output.contains("\"b64Ok\": true"))
        assertTrue(jsResult.output.contains("\"ls\": \"hello.txt\""))
    }

    @Test
    fun `xh blocks workspace file flags when workspace is inactive`() = runTest {
        val router = VirtualCliRouter(connectors = emptyList())
        val blocked = router.execute(
            rawCommand = "xh -o out.bin --offline https://example.com/a.bin",
            env = CliExecutionEnv(workspaceFs = null, httpEnabled = true),
        )
        assertFalse(blocked.output, blocked.isError) // --offline doesn't write
        val blockedRead = router.execute(
            rawCommand = "xh --offline https://example.com/upload file@uploads/pic.png",
            env = CliExecutionEnv(workspaceFs = null, httpEnabled = true),
        )
        assertTrue(blockedRead.isError)
    }

    @Test
    fun `markdown media resolver allows only current workspace images and videos`() {
        val wsRoot = tempFolder.newFolder("ws_md")
        val ws = WorkspaceFs(wsRoot)
        ws.writeBytes("uploads/photo.png", samplePngBytes)
        ws.writeBytes("clips/demo.mp4", byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte()))
        ws.writeText("notes.txt", "hello")

        assertTrue(resolveSafeMarkdownMedia("uploads/photo.png", wsRoot) is ResolvedMarkdownMedia.LocalImage)
        assertTrue(resolveSafeMarkdownMedia("./clips/demo.mp4", wsRoot) is ResolvedMarkdownMedia.LocalVideo)
        assertTrue(resolveSafeMarkdownMedia("workspace://uploads/photo.png", wsRoot) is ResolvedMarkdownMedia.LocalImage)
        assertNull(resolveSafeMarkdownMedia("notes.txt", wsRoot))
        assertNull(resolveSafeMarkdownMedia("../secret.png", wsRoot))
        assertNull(resolveSafeMarkdownMedia("file:///data/local/tmp/a.png", wsRoot))
        assertNull(resolveSafeMarkdownMedia("content://media/external/images/1", wsRoot))
        assertNull(resolveSafeMarkdownMedia("uploads/photo.png", workspaceRoot = null))
    }

    @Test
    fun `backup archive exports and restores workspace attachments and generated files`() {
        val srcWorkspaces = tempFolder.newFolder("src_ws")
        val storage = SessionWorkspaceStorage(srcWorkspaces)
        val convId = "conv-ws-1"
        val att = storage.saveUploadBytes(
            scopeId = convId,
            bytes = samplePngBytes,
            modality = Modality.IMAGE,
            displayName = "photo.png",
            mimeType = "image/png",
            metadata = app.rho.core.model.WorkspaceUploadMetadata(width = 1, height = 1),
        )
        assertNotNull(att)
        storage.workspaceFsFor(convId).writeText("generated/report.md", "# Summary")

        val conv = Conversation.fromLinear(
            id = convId,
            messages = listOf(ChatMessage.user("hi", attachments = listOf(att!!))),
        )
        val snapshot = RhoBackupData(conversations = listOf(conv))

        val archiveBytes = ByteArrayOutputStream().use { bos ->
            val stats = BackupArchiveSupport.exportArchive(snapshot, bos, workspacesRoot = srcWorkspaces)
            assertEquals(2, stats.mediaFileCount)
            bos.toByteArray()
        }

        val stageDir = tempFolder.newFolder("stage")
        val staged = BackupArchiveSupport.stageImport(
            inputStream = ByteArrayInputStream(archiveBytes),
            stageDir = stageDir,
            parseJson = { raw -> runCatching { app.rho.core.data.JsonStore.PrettyJson.decodeFromString(RhoBackupData.serializer(), raw) } },
        ).getOrThrow()
        assertEquals(2, staged.mediaFileCount)

        val dstAttachments = tempFolder.newFolder("dst_att")
        val dstToolImages = tempFolder.newFolder("dst_tool")
        val dstWorkspaces = tempFolder.newFolder("dst_ws")
        val (restoredData, restoredCount) = BackupArchiveSupport.commitStagedMedia(
            backup = staged.data,
            stageDir = staged.stageDir,
            attachmentsRoot = dstAttachments,
            toolImagesRoot = dstToolImages,
            workspacesRoot = dstWorkspaces,
        )
        assertEquals(2, restoredCount)
        val restoredAtt = restoredData.conversations.first().activeMessages().first().attachments.first()
        assertTrue(File(restoredAtt.uri).isFile)
        assertEquals("uploads/photo.png", restoredAtt.workspacePath)
        assertEquals("# Summary", SessionWorkspaceStorage(dstWorkspaces).workspaceFsFor(convId).readText("generated/report.md"))
    }

    @Test
    fun `ls find stat and cd work at workspace root and writeStream enforces limit`() = runTest {
        val root = tempFolder.newFolder("ws_root_ops")
        val ws = WorkspaceFs(rootDir = root, maxTotalBytes = 1024L, maxSingleWriteBytes = 10L)
        ws.writeText("alpha.txt", "12345")
        ws.mkdir("sub", parents = true)
        ws.writeText("sub/beta.txt", "678")

        val router = VirtualCliRouter(connectors = emptyList())
        for (cmd in listOf("ls", "ls .", "ls /", "ls -la", "fd", "fd -d 1 -t f", "stat /", "cd / && pwd")) {
            val res = router.execute(cmd, emptySet(), ws) { error("no connector") }
            assertFalse("Command `$cmd` failed: ${res.output}", res.isError)
        }

        val lsRoot = router.execute("ls", emptySet(), ws) { error("no connector") }
        assertTrue(lsRoot.output.contains("alpha.txt"))
        assertTrue(lsRoot.output.contains("sub/"))

        val findRoot = router.execute("fd -d 1 -t f", emptySet(), ws) { error("no connector") }
        assertTrue(findRoot.output.contains("alpha.txt"))
        assertFalse(findRoot.output.contains("sub/beta.txt"))

        val (saved, written) = ws.writeStream("streamed.bin", ByteArrayInputStream("0123456789".toByteArray()), expectedContentLength = 10L)
        assertEquals(10L, written)
        assertTrue(saved.isFile)

        val tooBig = runCatching {
            ws.writeStream("too_big.bin", ByteArrayInputStream("0123456789X".toByteArray()))
        }.exceptionOrNull()
        assertTrue("Expected WorkspaceSizeLimitException, got $tooBig", tooBig is WorkspaceSizeLimitException)
        assertFalse(ws.resolve("too_big.bin").exists())
        val strayTmp = root.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
        assertTrue("Expected no leftover temp files, found $strayTmp", strayTmp.isEmpty())
    }

    @Test
    fun `workspace config normalizes bounds and storage applies dynamic config`() {
        val clampedLow = WorkspaceConfig(maxSingleFileMb = 0, maxTotalMb = 1, maxFileCount = 2).normalized()
        assertEquals(WorkspaceConfig.MIN_SINGLE_FILE_MB, clampedLow.maxSingleFileMb)
        assertEquals(WorkspaceConfig.MIN_TOTAL_MB, clampedLow.maxTotalMb)
        assertEquals(WorkspaceConfig.MIN_FILE_COUNT, clampedLow.maxFileCount)

        val bumpedTotal = WorkspaceConfig(maxSingleFileMb = 300, maxTotalMb = 100, maxFileCount = 99999).normalized()
        assertEquals(300, bumpedTotal.maxSingleFileMb)
        assertEquals(300, bumpedTotal.maxTotalMb)
        assertEquals(WorkspaceConfig.MAX_FILE_COUNT, bumpedTotal.maxFileCount)

        var current = WorkspaceConfig(maxSingleFileMb = 80, maxTotalMb = 400, maxFileCount = 120)
        val storage = SessionWorkspaceStorage(
            rootDir = tempFolder.newFolder("ws_cfg"),
            configProvider = { current },
        )
        val fs1 = storage.workspaceFsFor("c1")
        assertEquals(80L * 1024L * 1024L, fs1.maxSingleWriteBytes)
        assertEquals(400L * 1024L * 1024L, fs1.maxTotalBytes)
        assertEquals(120, fs1.maxFileCount)

        current = WorkspaceConfig(maxSingleFileMb = 150, maxTotalMb = 600, maxFileCount = 250)
        val fs2 = storage.workspaceFsFor("c1")
        assertEquals(150L * 1024L * 1024L, fs2.maxSingleWriteBytes)
        assertEquals(600L * 1024L * 1024L, fs2.maxTotalBytes)
        assertEquals(250, fs2.maxFileCount)
    }
}
