package com.renamer

/**
 * v1.26 (item 1) — the GitHub in-app updater, PURE part (no
 * Android imports, JVM-testable). Modelled on FreeNet's
 * update-checker pure logic (semantic version compare, "an update is
 * offered only when the release HAS an .apk asset", a malformed
 * tag is never newer) with its known gaps closed:
 *  - ONE constant names the repo ([UPDATE_REPO]); every URL is
 *    derived from it, so moving the repo is a one-line change.
 *  - The APK asset is picked deterministically (prefer a name
 *    without "unsigned"/"debug"; then the largest .apk).
 *  - The download is RESUMABLE: the partial file is kept as
 *    "<name>.part"; the HTTP Range decision and the 200/206/416
 *    answers are decided here ([resumeAction]), and the final
 *    file is accepted only when its size equals the asset size.
 *  - Stale APKs of other versions are listed for deletion
 *    ([staleFiles]) — FreeNet kept every downloaded APK forever.
 */
object UpdateCheckPure {

    // ---------- the ONE repo constant ----------
    /** owner/name of the GitHub repo whose releases this app reads. */
    const val UPDATE_REPO = "kamororo/freenet2026-simple"

    fun latestReleaseApiUrl(repo: String = UPDATE_REPO): String =
        "https://api.github.com/repos/$repo/releases/latest"

    fun releasesPageUrl(repo: String = UPDATE_REPO): String =
        "https://github.com/$repo/releases/latest"

    const val GITHUB_API_ACCEPT = "application/vnd.github+json"
    const val USER_AGENT = "FreeNet2026-simple-updater"
    const val CHECK_TIMEOUT_MS = 15_000
    const val DOWNLOAD_CONNECT_TIMEOUT_MS = 20_000
    const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
    /** Automatic resume attempts after a network error before the
     *  download is reported as failed (the user can resume again —
     *  the partial file is kept). */
    const val MAX_AUTO_RESUMES = 12
    const val UPDATE_DIR_NAME = "update"
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    const val PART_SUFFIX = ".part"

    data class Asset(val name: String, val url: String, val size: Long)

    data class Release(
        val tag: String,
        val name: String,
        val htmlUrl: String,
        val apk: Asset?,
    ) {
        val version: String get() = displayVersion(tag)
        val hasApk: Boolean get() = apk != null && apk.url.isNotBlank()
    }

    /** "v1.27" -> "1.27"; "1.27" stays. */
    fun displayVersion(tag: String): String {
        val t = tag.trim()
        return if (t.startsWith("v", ignoreCase = true)) t.substring(1).trim() else t
    }

    /** "v1.27" / "1.27" / "1.27-beta" -> [1, 27]; null when malformed. */
    fun parseVersion(tag: String?): List<Int>? {
        val t = displayVersion(tag?.trim().orEmpty())
        if (t.isBlank()) return null
        val core = t.substringBefore('-').substringBefore('+').substringBefore(' ').trim()
        if (core.isBlank()) return null
        val out = ArrayList<Int>()
        for (p in core.split('.')) {
            if (p.isEmpty() || !p.all { it.isDigit() }) return null
            out += p.toIntOrNull() ?: return null
        }
        return out
    }

    /** -1 / 0 / 1; null when either side is malformed. "1.10" > "1.9". */
    fun compareVersions(a: String, b: String): Int? {
        val pa = parseVersion(a) ?: return null
        val pb = parseVersion(b) ?: return null
        for (k in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(k) { 0 }
            val y = pb.getOrElse(k) { 0 }
            if (x != y) return if (x < y) -1 else 1
        }
        return 0
    }

    /** True only when [latestTag] is strictly newer than [installed]. */
    fun isNewer(installed: String, latestTag: String): Boolean =
        compareVersions(latestTag, installed) == 1

    /** An update is OFFERED only for a strictly newer release WITH an .apk. */
    fun shouldOffer(installed: String, release: Release?): Boolean =
        release != null && release.hasApk && isNewer(installed, release.tag)

    /** Pick the .apk asset: names without "unsigned"/"debug" first,
     *  then the largest. Null when the release has no .apk. */
    fun pickApk(assets: List<Asset>): Asset? {
        val apks = assets.filter { it.name.lowercase().endsWith(".apk") && it.url.isNotBlank() }
        if (apks.isEmpty()) return null
        return apks.sortedWith(
            compareBy<Asset> {
                val n = it.name.lowercase()
                if (n.contains("unsigned") || n.contains("debug")) 1 else 0
            }.thenByDescending { it.size }
        ).first()
    }

    /** The local file name for a version's APK (sanitised). */
    fun apkFileName(version: String): String {
        val v = version.trim().replace(Regex("[^0-9A-Za-z._-]"), "_").ifBlank { "unknown" }
        return "FreeNet2026-simple-$v.apk"
    }

    /** The version encoded in a local file name made by [apkFileName]
     *  (with or without [PART_SUFFIX]); null for a foreign file. */
    fun versionOfFileName(name: String): String? {
        val base = name.removeSuffix(PART_SUFFIX)
        if (!base.startsWith("FreeNet2026-simple-") || !base.endsWith(".apk")) return null
        return base.removePrefix("FreeNet2026-simple-").removeSuffix(".apk").ifBlank { null }
    }

    /** Files in the update dir that must go: anything that is not the
     *  [keepVersion]'s APK / partial (older or foreign downloads). With
     *  a blank [keepVersion] every file goes. */
    fun staleFiles(names: List<String>, keepVersion: String): List<String> {
        val keepApk = if (keepVersion.isBlank()) null else apkFileName(keepVersion)
        return names.filter { n -> keepApk == null || (n != keepApk && n != keepApk + PART_SUFFIX) }
    }

    /** A completed download is accepted only when its size equals
     *  the asset size (unknown asset size <= 0: any non-empty file). */
    fun sizeVerified(fileSize: Long, assetSize: Long): Boolean =
        if (assetSize > 0) fileSize == assetSize else fileSize > 0

    /** The Range header for a resume from [partialBytes] (null = fresh). */
    fun rangeHeader(partialBytes: Long): String? =
        if (partialBytes > 0) "bytes=$partialBytes-" else null

    enum class Resume { APPEND, RESTART, ALREADY_COMPLETE, FAIL }

    /** What to do with the server's answer to a (possibly ranged) GET.
     *  206 on a ranged request appends; 200 means the server ignored
     *  the range — restart from 0; 416 with a partial already equal to
     *  the asset size means the file is complete, otherwise restart. */
    fun resumeAction(httpCode: Int, partialBytes: Long, assetSize: Long): Resume = when {
        httpCode == 206 && partialBytes > 0 -> Resume.APPEND
        httpCode == 200 -> Resume.RESTART
        httpCode == 416 -> if (assetSize > 0 && partialBytes == assetSize) Resume.ALREADY_COMPLETE else Resume.RESTART
        else -> Resume.FAIL
    }

    /** Percent 0..100 (0 when the total is unknown). */
    fun percent(done: Long, total: Long): Int =
        if (total <= 0) 0 else ((done.coerceAtLeast(0) * 100) / total).toInt().coerceIn(0, 100)
}
