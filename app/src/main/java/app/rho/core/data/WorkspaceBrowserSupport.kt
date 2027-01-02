package app.rho.core.data

import app.rho.core.protocol.workspace.WorkspaceFileInfo

enum class WorkspaceBrowserSort(val label: String) {
    SIZE_DESC("按大小"),
    TIME_DESC("按时间"),
    NAME_ASC("按名称"),
}

sealed interface WorkspaceBrowserEntry {
    val name: String
    val relativePath: String
    val sizeBytes: Long
    val lastModifiedMs: Long

    data class Directory(
        override val name: String,
        override val relativePath: String,
        val fileCount: Int,
        override val sizeBytes: Long,
        override val lastModifiedMs: Long,
    ) : WorkspaceBrowserEntry

    data class FileItem(
        val info: WorkspaceFileInfo,
    ) : WorkspaceBrowserEntry {
        override val name: String get() = info.name
        override val relativePath: String get() = info.relativePath
        override val sizeBytes: Long get() = info.sizeBytes
        override val lastModifiedMs: Long get() = info.lastModifiedMs
    }
}

data class WorkspaceDirectoryView(
    val currentDir: String,
    val entries: List<WorkspaceBrowserEntry>,
    val totalFileCount: Int,
    val totalBytes: Long,
)

data class BreadcrumbSegment(
    val label: String,
    val relativeDir: String,
)

/**
 * Pure-Kotlin hierarchical directory view built from a flat [WorkspaceFileInfo] snapshot so
 * browsing nested folders is instant (zero extra disk I/O) and consistent across sheets and screens.
 */
object WorkspaceBrowserSupport {

    fun normalizeDir(raw: String): String =
        raw.replace('\\', '/').trim().trim('/')

    fun parentDirOf(raw: String): String {
        val norm = normalizeDir(raw)
        if (norm.isEmpty()) return ""
        val idx = norm.lastIndexOf('/')
        return if (idx < 0) "" else norm.substring(0, idx)
    }

    fun breadcrumbsFor(currentDir: String): List<BreadcrumbSegment> {
        val norm = normalizeDir(currentDir)
        val out = ArrayList<BreadcrumbSegment>()
        out.add(BreadcrumbSegment(label = "根目录", relativeDir = ""))
        if (norm.isEmpty()) return out
        var acc = ""
        for (part in norm.split('/')) {
            if (part.isEmpty()) continue
            acc = if (acc.isEmpty()) part else "$acc/$part"
            out.add(BreadcrumbSegment(label = part, relativeDir = acc))
        }
        return out
    }

    /**
     * Resolves the nearest existing ancestor directory for [requestedDir] given [allFiles],
     * stepping up automatically if the user deleted the last file inside a nested directory.
     */
    fun resolveExistingDir(allFiles: List<WorkspaceFileInfo>, requestedDir: String): String {
        var dir = normalizeDir(requestedDir)
        while (dir.isNotEmpty()) {
            val prefix = "$dir/"
            if (allFiles.any { it.relativePath.startsWith(prefix) }) {
                return dir
            }
            dir = parentDirOf(dir)
        }
        return ""
    }

    fun buildDirectoryView(
        allFiles: List<WorkspaceFileInfo>,
        requestedDir: String,
        sort: WorkspaceBrowserSort = WorkspaceBrowserSort.NAME_ASC,
    ): WorkspaceDirectoryView {
        val currentDir = resolveExistingDir(allFiles, requestedDir)
        val prefix = if (currentDir.isEmpty()) "" else "$currentDir/"

        class DirAcc(
            var fileCount: Int = 0,
            var totalBytes: Long = 0L,
            var lastModifiedMs: Long = 0L,
        )

        val dirMap = LinkedHashMap<String, DirAcc>()
        val directFiles = ArrayList<WorkspaceBrowserEntry.FileItem>()
        var totalFilesHere = 0
        var totalBytesHere = 0L

        for (file in allFiles) {
            val rel = file.relativePath.trimStart('/')
            if (prefix.isNotEmpty() && !rel.startsWith(prefix)) continue
            val remainder = rel.removePrefix(prefix)
            if (remainder.isEmpty()) continue

            totalFilesHere++
            totalBytesHere += file.sizeBytes

            val slashIdx = remainder.indexOf('/')
            if (slashIdx < 0) {
                directFiles.add(WorkspaceBrowserEntry.FileItem(file))
            } else {
                val childDirName = remainder.substring(0, slashIdx)
                val acc = dirMap.getOrPut(childDirName) { DirAcc() }
                acc.fileCount++
                acc.totalBytes += file.sizeBytes
                if (file.lastModifiedMs > acc.lastModifiedMs) {
                    acc.lastModifiedMs = file.lastModifiedMs
                }
            }
        }

        val dirs = dirMap.map { (name, acc) ->
            val relPath = if (currentDir.isEmpty()) name else "$currentDir/$name"
            WorkspaceBrowserEntry.Directory(
                name = name,
                relativePath = relPath,
                fileCount = acc.fileCount,
                sizeBytes = acc.totalBytes,
                lastModifiedMs = acc.lastModifiedMs,
            )
        }

        val comparator = when (sort) {
            WorkspaceBrowserSort.SIZE_DESC -> compareByDescending<WorkspaceBrowserEntry> { it.sizeBytes }
                .thenBy { it.name.lowercase() }
            WorkspaceBrowserSort.TIME_DESC -> compareByDescending<WorkspaceBrowserEntry> { it.lastModifiedMs }
                .thenBy { it.name.lowercase() }
            WorkspaceBrowserSort.NAME_ASC -> compareBy<WorkspaceBrowserEntry> { it.name.lowercase() }
        }

        val sortedEntries = ArrayList<WorkspaceBrowserEntry>(dirs.size + directFiles.size).apply {
            addAll(dirs.sortedWith(comparator))
            addAll(directFiles.sortedWith(comparator))
        }

        return WorkspaceDirectoryView(
            currentDir = currentDir,
            entries = sortedEntries,
            totalFileCount = totalFilesHere,
            totalBytes = totalBytesHere,
        )
    }
}
