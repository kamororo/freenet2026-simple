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

    /** v1.43 (B18): the no-API fallback URLs (UpdateFallbackPure). */
    fun releaseTagPageUrl(repo: String, tag: String): String =
        "https://github.com/$repo/releases/tag/$tag"
    fun expandedAssetsUrl(repo: String, tag: String): String =
        "https://github.com/$repo/releases/expanded_assets/$tag"
    fun releaseDownloadUrl(repo: String, tag: String, name: String): String =
        "https://github.com/$repo/releases/download/$tag/$name"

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
        /** v1.27 (item 0): the expected SHA-256 of [apk] (lower-case
         *  hex) from the release body line "SHA-256: <hex>" or the
         *  "<apk>.sha256" asset; null when the release publishes none
         *  (the full ZIP CRC check is then the integrity gate). */
        val sha256: String? = null,
        /** v1.47 (item 4): this release is MANDATORY when its
         *  body carries a line exactly `FORCE-UPDATE: true`
         *  (see [mandatoryFromReleaseBody]). Absent = optional.
         *  The flag comes from the release body at check time —
         *  it is NEVER baked into the APK. */
        val mandatory: Boolean = false,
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

    // ---------- v1.27 (item 0): download INTEGRITY ----------
    //
    // The user's downloads in Iran arrived with the RIGHT size but
    // ZERO-FILLED content. v1.26 accepted a file when its size
    // matched and PackageManager.getPackageArchiveInfo parsed it —
    // the parser reads only the manifest (via the central
    // directory at the END of the file), so an APK whose body is
    // zeroed while the tail survives still "parses". Now a file is
    // accepted ONLY when its SHA-256 equals the published hash, or
    // (no hash published) when EVERY zip entry's data matches its
    // CRC-32. A corrupt file is deleted and downloaded again; it is
    // never offered for install.

    private val HEX64 = Regex("(?i)(?<![0-9a-f])([0-9a-f]{64})(?![0-9a-f])")

    /** Normalise a hex digest: lower-case, 64 hex chars, else null. */
    fun normalizeSha256(raw: String?): String? {
        val t = raw?.trim()?.lowercase() ?: return null
        return if (t.length == 64 && t.all { it in '0'..'9' || it in 'a'..'f' }) t else null
    }

    /** v1.47 (item 4): is this release body marked MANDATORY?
     *  True only when some line — trimmed, case-insensitive —
     *  is exactly `FORCE-UPDATE: true` (whitespace around the
     *  colon is tolerated; anything else on the line, e.g.
     *  `FORCE-UPDATE: false` or a longer sentence, is not a
     *  marker). Absent marker = optional (false). */
    private val FORCE_UPDATE_LINE = Regex("(?i)^force-update\\s*:\\s*true$")

    fun mandatoryFromReleaseBody(body: String?): Boolean {
        if (body.isNullOrBlank()) return false
        return body.split('\n').any { FORCE_UPDATE_LINE.matches(it.trim()) }
    }

    /**
     * The SHA-256 from a release body. Accepts lines like
     * "SHA-256: <hex>", "sha256: <hex>", "SHA256 (<apk>) = <hex>",
     * "- SHA-256 `<hex>`". When several are given, the one on a
     * line that names [apkName] wins; otherwise the first.
     */
    fun sha256FromReleaseBody(body: String?, apkName: String?): String? {
        if (body.isNullOrBlank()) return null
        val hits = ArrayList<Pair<String, String>>() // line, hex
        for (line in body.split('\n')) {
            val l = line.trim()
            if (!Regex("(?i)sha-?256").containsMatchIn(l)) continue
            val m = HEX64.find(l) ?: continue
            hits += l to m.groupValues[1].lowercase()
        }
        if (hits.isEmpty()) return null
        val name = apkName?.trim().orEmpty()
        if (name.isNotEmpty()) hits.firstOrNull { it.first.contains(name, ignoreCase = true) }?.let { return it.second }
        return hits.first().second
    }

    /** The "<apk>.sha256" asset (or, failing that, the only
     *  ".sha256" asset) for [apkName]; null when none. */
    fun pickSha256Asset(assets: List<Asset>, apkName: String?): Asset? {
        val shas = assets.filter { it.name.lowercase().endsWith(".sha256") && it.url.isNotBlank() }
        if (shas.isEmpty()) return null
        val name = apkName?.trim().orEmpty()
        if (name.isNotEmpty()) shas.firstOrNull { it.name.equals("$name.sha256", ignoreCase = true) }?.let { return it }
        return if (shas.size == 1) shas.first() else null
    }

    /** The digest inside a ".sha256" file ("<hex>  <name>" or bare hex). */
    fun sha256FromChecksumFile(text: String?): String? =
        text?.let { HEX64.find(it)?.groupValues?.get(1)?.lowercase() }

    /** SHA-256 of a file, lower-case hex (streamed, 64 KiB buffer). */
    fun sha256OfFile(f: java.io.File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        java.io.FileInputStream(f).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Full ZIP integrity: the archive opens (central directory
     * intact), has at least one entry, carries AndroidManifest.xml
     * and classes.dex, and EVERY entry's uncompressed data matches
     * its stored CRC-32 and size. A zero-filled body fails here
     * (the CRC of zeros never matches; a zeroed deflate stream
     * fails to inflate).
     */
    fun zipIntact(f: java.io.File): Boolean {
        if (!f.isFile || f.length() < 22) return false
        return try {
            java.util.zip.ZipFile(f).use { zip ->
                var count = 0
                var manifest = false
                var dex = false
                val buf = ByteArray(64 * 1024)
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    count++
                    if (e.name == "AndroidManifest.xml") manifest = true
                    if (e.name == "classes.dex") dex = true
                    if (e.isDirectory) continue
                    val crc = java.util.zip.CRC32()
                    var size = 0L
                    zip.getInputStream(e).use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            crc.update(buf, 0, n)
                            size += n
                        }
                    }
                    if (e.crc >= 0 && crc.value != e.crc) return false
                    if (e.size >= 0 && size != e.size) return false
                }
                count > 0 && manifest && dex
            }
        } catch (_: Exception) { false }
    }

    enum class Integrity { OK_SHA256, OK_ZIP_CRC, BAD_SHA256, BAD_ZIP, MISSING }

    /** The integrity verdict for a downloaded APK: with an expected
     *  hash the hash decides (and the ZIP must still be intact);
     *  without one, the full CRC check decides. */
    fun verifyIntegrity(f: java.io.File, expectedSha256: String?): Integrity {
        if (!f.isFile) return Integrity.MISSING
        val want = normalizeSha256(expectedSha256)
        if (want != null) {
            val got = try { sha256OfFile(f) } catch (_: Exception) { "" }
            if (got != want) return Integrity.BAD_SHA256
            return if (zipIntact(f)) Integrity.OK_SHA256 else Integrity.BAD_ZIP
        }
        return if (zipIntact(f)) Integrity.OK_ZIP_CRC else Integrity.BAD_ZIP
    }

    fun integrityOk(v: Integrity): Boolean = v == Integrity.OK_SHA256 || v == Integrity.OK_ZIP_CRC

    /** Whole re-downloads after a corrupt file before giving up. */
    const val MAX_CORRUPT_REDOWNLOADS = 3

    /** Percent 0..100 (0 when the total is unknown). */
    fun percent(done: Long, total: Long): Int =
        if (total <= 0) 0 else ((done.coerceAtLeast(0) * 100) / total).toInt().coerceIn(0, 100)
}
