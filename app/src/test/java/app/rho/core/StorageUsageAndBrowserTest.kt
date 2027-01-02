package app.rho.core

import app.rho.core.data.RhoRepository
import app.rho.core.data.StorageUsageScanner
import app.rho.core.model.WorkspaceBrowserEntry
import app.rho.core.model.WorkspaceBrowserSort
import app.rho.core.model.WorkspaceBrowserSupport
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.WorkspaceFileInfo
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageUsageAndBrowserTest {

    @Test
    fun scannerMeasuresConversationsAgentOrphansAndCachesWithoutDoubleCounting() {
        val tempRoot = Files.createTempDirectory("rho-storage-test").toFile()
        try {
            val dataDir = File(tempRoot, "rho").apply { mkdirs() }
            val appCacheDir = File(tempRoot, "cache").apply { mkdirs() }
            val connectorCacheDir = File(appCacheDir, "connector_cache").apply { mkdirs() }

            // Create two conversations + let rho agent exist via workspace only
            val conv1 = Conversation(
                id = "conv-alpha",
                title = "Alpha Chat",
                updatedAt = 2_000L,
                nodes = mapOf(
                    "m1" to ChatMessage(
                        id = "m1",
                        role = MessageRole.USER,
                        blocks = listOf(ContentBlock.TextBlock(text = "Hello world")),
                    ),
                ),
            )
            val conv2 = Conversation(
                id = "conv-beta",
                title = "Beta Chat",
                updatedAt = 3_000L,
                nodes = mapOf(
                    "m2" to ChatMessage(
                        id = "m2",
                        role = MessageRole.USER,
                        blocks = listOf(ContentBlock.TextBlock(text = "Short")),
                    ),
                ),
            )

            // Workspace files for conv1
            File(dataDir, "workspaces/conv-alpha/uploads").mkdirs()
            File(dataDir, "workspaces/conv-alpha/uploads/pic.jpg").writeBytes(ByteArray(4096))
            File(dataDir, "workspaces/conv-alpha/notes.md").writeBytes(ByteArray(1024))
            // Hidden file inside workspace should be skipped consistently with WorkspaceFs.computeUsage()
            File(dataDir, "workspaces/conv-alpha/.hidden").writeBytes(ByteArray(500))

            // Legacy attachment and tool image for conv1
            File(dataDir, "attachments/conv-alpha").mkdirs()
            File(dataDir, "attachments/conv-alpha/legacy.txt").writeBytes(ByteArray(512))
            File(dataDir, "tool_images/conv-alpha").mkdirs()
            File(dataDir, "tool_images/conv-alpha/tool.jpg").writeBytes(ByteArray(2048))

            // rho agent memory file (even though rho_agent is not in conversations list yet)
            File(dataDir, "workspaces/${Conversation.RHO_AGENT_ID}/memory").mkdirs()
            File(dataDir, "workspaces/${Conversation.RHO_AGENT_ID}/memory/MEMORY.md").writeBytes(ByteArray(768))

            // Orphan directory from a deleted conversation
            File(dataDir, "workspaces/deleted-conv-99").mkdirs()
            File(dataDir, "workspaces/deleted-conv-99/stale.bin").writeBytes(ByteArray(3000))

            // Reserved _draft directory (not counted as cleanable orphan)
            File(dataDir, "workspaces/_draft").mkdirs()
            File(dataDir, "workspaces/_draft/temp.png").writeBytes(ByteArray(1234))

            // Other app data file
            File(dataDir, "settings.json").writeBytes(ByteArray(333))
            // conversations.json should NOT be double-counted into appDataBytes
            File(dataDir, "conversations.json").writeBytes(ByteArray(9999))

            // Caches
            File(appCacheDir, "image_cache").mkdirs()
            File(appCacheDir, "image_cache/img1").writeBytes(ByteArray(5000))
            File(appCacheDir, "widget_snapshots").mkdirs()
            File(appCacheDir, "widget_snapshots/snap1.webp").writeBytes(ByteArray(1500))
            File(connectorCacheDir, "entries").mkdirs()
            File(connectorCacheDir, "entries/c1.json").writeBytes(ByteArray(2500))
            File(appCacheDir, "camera").mkdirs()
            File(appCacheDir, "camera/photo.jpg").writeBytes(ByteArray(800))

            val snapshot = StorageUsageScanner.scan(
                dataDir = dataDir,
                appCacheDir = appCacheDir,
                connectorCacheDir = connectorCacheDir,
                conversations = listOf(conv1, conv2),
                nowMs = 10_000L,
            )

            // 3 conversations: conv1, conv2, and always-included rho agent
            assertEquals(3, snapshot.conversations.size)
            assertEquals("conv-alpha", snapshot.conversations[0].conversationId)

            val alpha = snapshot.conversations.first { it.conversationId == "conv-alpha" }
            assertEquals(5120L, alpha.workspaceBytes)
            assertEquals(2, alpha.workspaceFileCount)
            assertEquals(512L, alpha.legacyAttachmentsBytes)
            assertEquals(1, alpha.legacyAttachmentsFileCount)
            assertEquals(2048L, alpha.toolImagesBytes)
            assertEquals(1, alpha.toolImagesFileCount)
            assertTrue(alpha.messagesBytes > 0L)
            assertEquals(
                alpha.messagesBytes + 5120L + 512L + 2048L,
                alpha.totalBytes,
            )

            val agent = snapshot.conversations.first { it.isRhoAgent }
            assertEquals(Conversation.RHO_AGENT_ID, agent.conversationId)
            assertEquals(Conversation.RHO_AGENT_TITLE, agent.title)
            assertEquals(768L, agent.workspaceBytes)
            assertEquals(1, agent.workspaceFileCount)

            assertEquals(3000L, snapshot.orphanBytes)
            assertEquals(1, snapshot.orphanFileCount)
            assertEquals(1234L, snapshot.draftAndTempBytes)
            assertEquals(333L, snapshot.appDataBytes)

            assertEquals(5000L, snapshot.imageCacheBytes)
            assertEquals(1500L, snapshot.widgetSnapshotCacheBytes)
            assertEquals(2500L, snapshot.connectorCacheBytes)
            assertEquals(800L, snapshot.otherCacheBytes)
            assertEquals(9800L, snapshot.cacheBytes)

            // Pruning orphans deletes deleted-conv-99 while keeping active conversations, rho_agent, and _draft
            val pruned = StorageUsageScanner.pruneOrphanStorageDirs(
                dataDir = dataDir,
                activeConversationIds = setOf("conv-alpha", "conv-beta"),
            )
            assertEquals(1, pruned.deletedDirCount)
            assertEquals(1, pruned.deletedFileCount)
            assertEquals(3000L, pruned.freedBytes)
            assertFalse(File(dataDir, "workspaces/deleted-conv-99").exists())
            assertTrue(File(dataDir, "workspaces/_draft/temp.png").exists())
            assertTrue(File(dataDir, "workspaces/${Conversation.RHO_AGENT_ID}/memory/MEMORY.md").exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun repositoryAlwaysListsRhoAgentAndClearsWorkspaceCleanly() {
        val tempRoot = Files.createTempDirectory("rho-repo-storage").toFile()
        try {
            val dataDir = File(tempRoot, "rho")
            val repo = RhoRepository(dataDir = dataDir)

            val initial = repo.conversationStore.scanStorageUsage()
            assertEquals(1, initial.conversations.size)
            assertTrue(initial.conversations[0].isRhoAgent)

            repo.conversationStore.workspaceFsFor(Conversation.RHO_AGENT_ID).apply {
                mkdir("memory", parents = true)
                writeText("memory/USER.md", "Prefers concise replies")
            }
            val afterWrite = repo.conversationStore.scanConversationStorage(Conversation.RHO_AGENT_ID)
            assertEquals(1, afterWrite.workspaceFileCount)
            assertTrue(afterWrite.workspaceBytes > 0L)

            val cleared = repo.conversationStore.clearConversationWorkspace(Conversation.RHO_AGENT_ID)
            assertEquals(1, cleared)
            val afterClear = repo.conversationStore.scanConversationStorage(Conversation.RHO_AGENT_ID)
            assertEquals(0, afterClear.workspaceFileCount)
            assertEquals(0L, afterClear.workspaceBytes)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun workspaceBrowserBuildsHierarchicalDirectoriesWithAggregatedStats() {
        val files = listOf(
            WorkspaceFileInfo("readme.md", "readme.md", false, 200L, 100L, "text/markdown"),
            WorkspaceFileInfo("uploads/a.png", "a.png", false, 3_000L, 200L, "image/png"),
            WorkspaceFileInfo("uploads/sub/b.jpg", "b.jpg", false, 5_000L, 500L, "image/jpeg"),
            WorkspaceFileInfo("memory/USER.md", "USER.md", false, 400L, 300L, "text/markdown"),
            WorkspaceFileInfo("memory/daily/2026-12-29.md", "2026-12-29.md", false, 600L, 600L, "text/markdown"),
        )

        // Root view sorted by size descending: directories first (uploads=8000, memory=1000), then readme.md=200
        val rootView = WorkspaceBrowserSupport.buildDirectoryView(
            allFiles = files,
            requestedDir = "",
            sort = WorkspaceBrowserSort.SIZE_DESC,
        )
        assertEquals("", rootView.currentDir)
        assertEquals(5, rootView.totalFileCount)
        assertEquals(9_200L, rootView.totalBytes)
        assertEquals(3, rootView.entries.size)

        val uploadsDir = rootView.entries[0] as WorkspaceBrowserEntry.Directory
        assertEquals("uploads", uploadsDir.name)
        assertEquals("uploads", uploadsDir.relativePath)
        assertEquals(2, uploadsDir.fileCount)
        assertEquals(8_000L, uploadsDir.sizeBytes)
        assertEquals(500L, uploadsDir.lastModifiedMs)

        val memoryDir = rootView.entries[1] as WorkspaceBrowserEntry.Directory
        assertEquals("memory", memoryDir.name)
        assertEquals(2, memoryDir.fileCount)
        assertEquals(1_000L, memoryDir.sizeBytes)

        val rootFile = rootView.entries[2] as WorkspaceBrowserEntry.FileItem
        assertEquals("readme.md", rootFile.name)

        // Entering "uploads" shows subdir "sub" first, then "a.png"
        val uploadsView = WorkspaceBrowserSupport.buildDirectoryView(
            allFiles = files,
            requestedDir = "uploads",
            sort = WorkspaceBrowserSort.NAME_ASC,
        )
        assertEquals("uploads", uploadsView.currentDir)
        assertEquals(2, uploadsView.entries.size)
        val subDir = uploadsView.entries[0] as WorkspaceBrowserEntry.Directory
        assertEquals("sub", subDir.name)
        assertEquals("uploads/sub", subDir.relativePath)
        assertEquals(1, subDir.fileCount)
        assertEquals(5_000L, subDir.sizeBytes)
        assertEquals("a.png", (uploadsView.entries[1] as WorkspaceBrowserEntry.FileItem).name)

        // Breadcrumbs for nested dir
        val crumbs = WorkspaceBrowserSupport.breadcrumbsFor("uploads/sub")
        assertEquals(listOf("根目录" to "", "uploads" to "uploads", "sub" to "uploads/sub"), crumbs.map { it.label to it.relativeDir })

        // Deleting last file in nested dir automatically steps up to nearest existing ancestor
        val remaining = files.filterNot { it.relativePath == "uploads/sub/b.jpg" }
        val steppedUp = WorkspaceBrowserSupport.buildDirectoryView(remaining, "uploads/sub")
        assertEquals("uploads", steppedUp.currentDir)
        assertEquals(1, steppedUp.entries.size)
        assertEquals("a.png", steppedUp.entries[0].name)
    }
}
