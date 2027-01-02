package app.rho.core.model

import kotlinx.serialization.Serializable

/**
 * Semantic version representation supporting `vX.Y.Z`, optional pre-release identifiers,
 * and ignored `+build` metadata according to SemVer 2.0 precedence rules.
 */
data class AppVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<String> = emptyList(),
) : Comparable<AppVersion> {

    val isPrerelease: Boolean
        get() = preRelease.isNotEmpty()

    override fun compareTo(other: AppVersion): Int {
        major.compareTo(other.major).let { if (it != 0) return it }
        minor.compareTo(other.minor).let { if (it != 0) return it }
        patch.compareTo(other.patch).let { if (it != 0) return it }

        val thisPre = preRelease
        val otherPre = other.preRelease
        if (thisPre.isEmpty() && otherPre.isEmpty()) return 0
        if (thisPre.isEmpty()) return 1
        if (otherPre.isEmpty()) return -1

        val count = minOf(thisPre.size, otherPre.size)
        for (i in 0 until count) {
            val a = thisPre[i]
            val b = otherPre[i]
            if (a == b) continue
            val aNum = a.toLongOrNull()
            val bNum = b.toLongOrNull()
            val cmp = when {
                aNum != null && bNum != null -> aNum.compareTo(bNum)
                aNum != null -> -1
                bNum != null -> 1
                else -> a.compareTo(b)
            }
            if (cmp != 0) return cmp
        }
        return thisPre.size.compareTo(otherPre.size)
    }

    override fun toString(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        if (preRelease.isNotEmpty()) {
            append('-').append(preRelease.joinToString("."))
        }
    }

    companion object {
        private val CORE_REGEX = Regex("""^(\d+)\.(\d+)(?:\.(\d+))?$""")

        fun parse(raw: String): AppVersion? {
            val cleaned = raw.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore('+')
                .trim()
            if (cleaned.isEmpty()) return null

            val dashIdx = cleaned.indexOf('-')
            val corePart = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
            val prePart = if (dashIdx >= 0) cleaned.substring(dashIdx + 1) else ""

            val match = CORE_REGEX.matchEntire(corePart) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].ifEmpty { "0" }.toIntOrNull() ?: return null

            val preIdentifiers = if (dashIdx < 0) {
                emptyList()
            } else {
                if (prePart.isEmpty()) return null
                val parts = prePart.split('.')
                if (parts.any { it.isEmpty() }) return null
                parts
            }
            return AppVersion(major, minor, patch, preIdentifiers)
        }

        fun isNewer(candidate: String, current: String): Boolean {
            val candidateVer = parse(candidate) ?: return false
            val currentVer = parse(current) ?: return false
            return candidateVer > currentVer
        }
    }
}

/**
 * Snapshot of a published GitHub Release returned by the update checker and cached locally.
 */
@Serializable
data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val body: String = "",
    val htmlUrl: String,
    val apkDownloadUrl: String? = null,
    val apkAssetName: String? = null,
    val apkSizeBytes: Long? = null,
    val publishedAt: String? = null,
    val isPrerelease: Boolean = false,
) {
    fun isNewerThan(currentVersion: String): Boolean =
        !isPrerelease && AppVersion.isNewer(versionName, currentVersion)
}

fun AppSettings.pendingUpdatePrompt(currentVersion: String): AppReleaseInfo? {
    if (!autoCheckUpdatesEnabled) return null
    return cachedLatestRelease?.takeIf { release ->
        release.isNewerThan(currentVersion) &&
            (lastPromptedUpdateVersion == null || release.isNewerThan(lastPromptedUpdateVersion))
    }
}

data class AppUpdateCheckResult(
    val currentVersion: String,
    val latestRelease: AppReleaseInfo,
    val hasUpdate: Boolean,
    val checkedAt: Long,
)

const val APP_RELEASES_PAGE_URL: String = "https://github.com/pupa880/Rho/releases"
