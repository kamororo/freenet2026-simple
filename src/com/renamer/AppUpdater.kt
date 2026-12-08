package com.renamer

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import android.provider.MediaStore
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * v1.26 (item 1) — the GitHub in-app updater, Android part.
 *
 * Process-wide state (an `object`), so the download keeps
 * running and its progress survives an activity recreate /
 * back / rotation: the UI only (un)registers a [Listener] and
 * re-reads [state]. All network + disk I/O runs on [io]
 * (single thread); listeners are called on the main thread.
 * Nothing here holds an Activity.
 *
 * Download: filesDir/update/FreeNet2026-simple-<ver>.apk.part,
 * resumed with HTTP Range after any interruption (automatic
 * retry with backoff up to [UpdateCheckPure.MAX_AUTO_RESUMES],
 * then FAILED with the partial kept, so a tap resumes it);
 * renamed to .apk only when the size equals the asset size and
 * the archive parses as this package. A complete file for the
 * version is never re-downloaded; other versions' files are
 * deleted.
 */
object AppUpdater {

    enum class Phase { IDLE, DOWNLOADING, DONE, FAILED }

    data class State(
        val phase: Phase = Phase.IDLE,
        val version: String = "",
        val done: Long = 0L,
        val total: Long = 0L,
        val error: String = "",
    ) {
        val percent: Int get() = UpdateCheckPure.percent(done, total)
    }

    interface Listener { fun onUpdateState(state: State) }

    sealed class CheckResult {
        data class Available(val release: UpdateCheckPure.Release) : CheckResult()
        data class Latest(val latestTag: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    private val io: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "app-updater").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile var state: State = State()
        private set
    /** The last release a check found to be newer (null = none / unknown). */
    @Volatile var lastAvailable: UpdateCheckPure.Release? = null
        private set
    /** A launch-check result waiting for a live activity to show
     *  the «نسخه X منتشر شد» dialog (survives a recreate that
     *  lands while the check is in flight). Taken once. */
    @Volatile var pendingLaunchOffer: UpdateCheckPure.Release? = null
    @Volatile private var cancelRequested = false
    /** v1.28 (item 3): where an install blocked by a signing-key
     *  mismatch is reported when the caller passed no callback
     *  (the resume-after-grant path) — set by the home activity. */
    @Volatile var blockedSink: ((String) -> Unit)? = null
    /** v1.28 (items 1+2): process-wide dialog memory — the user
     *  closed the progress dialog with its own button; a download
     *  finished in THIS process (only that re-attaches as DONE). */
    @Volatile var dialogUserClosed = false
    @Volatile var finishedThisProcess = false
    @Volatile private var pendingInstallVersion: String = ""

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }

    private fun publish(s: State) {
        state = s
        main.post { for (l in listeners) try { l.onUpdateState(s) } catch (_: Exception) {} }
    }

    fun installedVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    } catch (_: Exception) { "" }

    fun updateDir(ctx: Context): File = File(ctx.filesDir, UpdateCheckPure.UPDATE_DIR_NAME)

    fun apkFile(ctx: Context, version: String): File =
        File(updateDir(ctx), UpdateCheckPure.apkFileName(version))

    /** The downloaded, verified APK of a version NEWER than the
     *  installed one, or null. Main-thread safe (one stat, no read). */
    fun downloadedNewerVersion(ctx: Context): String? {
        val s = state
        // State only (no disk stat on the main thread): DONE is
        // published only after the size + archive verification.
        if (s.phase == Phase.DONE && s.version.isNotBlank() &&
            UpdateCheckPure.isNewer(installedVersion(ctx), s.version)) return s.version
        return null
    }

    // ---------- check ----------

    /** Fetch releases/latest on the IO thread; [onResult] on main. */
    fun check(ctx: Context, onResult: (CheckResult) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val r = try { fetchLatest(app) } catch (t: Throwable) {
                CheckResult.Error(t.javaClass.simpleName + (t.message?.let { ": $it" } ?: ""))
            }
            if (r is CheckResult.Available) {
                lastAvailable = r.release
                // A complete verified file for this version already
                // here: report DONE at once (never re-download).
                try { adoptExistingFile(app, r.release) } catch (_: Exception) {}
            } else if (r is CheckResult.Latest) {
                lastAvailable = null
                try { cleanStale(app, "") } catch (_: Exception) {}
            }
            try { AppLog.append(app, "simple",
                "بررسی بروزرسانی: " + describe(r), "Update check: " + describe(r)) } catch (_: Exception) {}
            main.post { try { onResult(r) } catch (_: Exception) {} }
        }
    }

    private fun describe(r: CheckResult): String = when (r) {
        is CheckResult.Available -> "${r.release.tag} available (${r.release.apk?.name}, ${r.release.apk?.size} B)"
        is CheckResult.Latest -> "latest (${r.latestTag})"
        is CheckResult.Error -> "error ${r.message}"
    }

    private fun fetchLatest(ctx: Context): CheckResult {
        val conn = (URL(UpdateCheckPure.latestReleaseApiUrl()).openConnection() as HttpURLConnection).apply {
            connectTimeout = UpdateCheckPure.CHECK_TIMEOUT_MS
            readTimeout = UpdateCheckPure.CHECK_TIMEOUT_MS
            setRequestProperty("Accept", UpdateCheckPure.GITHUB_API_ACCEPT)
            // v1.43 (B18): a versioned User-Agent + the API version header.
            setRequestProperty("User-Agent", UpdateFallbackPure.userAgent(installedVersion(ctx)))
            setRequestProperty(UpdateFallbackPure.API_VERSION_HEADER, UpdateFallbackPure.API_VERSION)
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            if (code == 404) return CheckResult.Error("no release published (404)")
            // v1.43 (B18, log SEQb 17:13:18 "HTTP 403"): the unauthenticated
            // GitHub API is limited to 60 requests/h PER IP — shared / CGNAT
            // IPs hit it constantly. A 403 / 429 now falls back to the plain
            // releases page (no API, no rate limit): the latest-release
            // redirect names the tag, the expanded-assets page lists the
            // APK + its .sha256.
            if (UpdateFallbackPure.apiRefused(code)) {
                val remaining = try { conn.getHeaderField("X-RateLimit-Remaining") } catch (_: Exception) { null }
                try {
                    AppLog.append(ctx, "simple",
                        "بررسی بروزرسانی: GitHub API کد $code داد — از صفحهٔ انتشارها استفاده می‌شود.",
                        "Update check: GitHub API HTTP $code (${if (UpdateFallbackPure.isRateLimited(code, remaining)) "rate limit, 60/h per IP" else "refused"}) — falling back to the releases page")
                } catch (_: Exception) {}
                return fetchLatestViaReleasesPage(ctx, code)
            }
            if (code != 200) return CheckResult.Error("HTTP $code")
            val body = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            if (tag.isBlank()) return CheckResult.Error("release has no tag")
            val assets = ArrayList<UpdateCheckPure.Asset>()
            val arr = json.optJSONArray("assets")
            if (arr != null) for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                assets += UpdateCheckPure.Asset(
                    a.optString("name", ""), a.optString("browser_download_url", ""), a.optLong("size", 0L))
            }
            val apk = UpdateCheckPure.pickApk(assets)
            // v1.27 (item 0): the expected SHA-256 — the release
            // body line "SHA-256: <hex>" first, else the
            // "<apk>.sha256" asset (a few bytes). None = the full
            // ZIP CRC check is the integrity gate.
            val sha = UpdateCheckPure.sha256FromReleaseBody(json.optString("body", ""), apk?.name)
                ?: UpdateCheckPure.pickSha256Asset(assets, apk?.name)?.let { a ->
                    try { UpdateCheckPure.sha256FromChecksumFile(fetchSmallText(a.url)) } catch (_: Exception) { null }
                }
            val release = UpdateCheckPure.Release(
                tag, json.optString("name", tag),
                json.optString("html_url", "").ifBlank { UpdateCheckPure.releasesPageUrl() },
                apk, sha,
                // v1.47 (item 4): mandatory comes from the release
                // body line `FORCE-UPDATE: true`; absent = optional.
                UpdateCheckPure.mandatoryFromReleaseBody(json.optString("body", "")))
            return if (UpdateCheckPure.shouldOffer(installedVersion(ctx), release))
                CheckResult.Available(release) else CheckResult.Latest(tag)
        } finally {
            try { conn.disconnect() } catch (_: Exception) {}
        }
    }

    /** v1.43 (B18): the release check WITHOUT the GitHub API. */
    private fun fetchLatestViaReleasesPage(ctx: Context, apiCode: Int): CheckResult {
        val repo = UpdateCheckPure.UPDATE_REPO
        val ua = UpdateFallbackPure.userAgent(installedVersion(ctx))
        val c1 = (URL(UpdateCheckPure.releasesPageUrl()).openConnection() as HttpURLConnection).apply {
            connectTimeout = UpdateCheckPure.CHECK_TIMEOUT_MS
            readTimeout = UpdateCheckPure.CHECK_TIMEOUT_MS
            setRequestProperty("User-Agent", ua)
            instanceFollowRedirects = false
        }
        val tag = try {
            c1.responseCode
            UpdateFallbackPure.tagFromLatestRedirect(c1.getHeaderField("Location"))
        } catch (_: Exception) { null } finally { try { c1.disconnect() } catch (_: Exception) {} }
            ?: return CheckResult.Error("HTTP $apiCode (API) and no latest-release redirect")
        val c2 = (URL(UpdateFallbackPure.expandedAssetsUrl(repo, tag)).openConnection() as HttpURLConnection).apply {
            connectTimeout = UpdateCheckPure.CHECK_TIMEOUT_MS
            readTimeout = UpdateCheckPure.CHECK_TIMEOUT_MS
            setRequestProperty("User-Agent", ua)
            instanceFollowRedirects = true
        }
        val html = try {
            if (c2.responseCode != 200) "" else c2.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (out.size() < 512 * 1024) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.toString("UTF-8")
            }
        } catch (_: Exception) { "" } finally { try { c2.disconnect() } catch (_: Exception) {} }
        val assets = UpdateFallbackPure.assetNamesFromHtml(html, repo, tag).map { name ->
            UpdateCheckPure.Asset(name, UpdateFallbackPure.downloadUrl(repo, tag, name), 0L)
        }
        val apk = UpdateCheckPure.pickApk(assets)
        val sha = UpdateCheckPure.pickSha256Asset(assets, apk?.name)?.let { a ->
            try { UpdateCheckPure.sha256FromChecksumFile(fetchSmallText(a.url)) } catch (_: Exception) { null }
        }
        // v1.47 (item 4): the fallback has no release body
        // (the releases page carries no body text), so there is
        // no marker to read — mandatory stays false (absent
        // marker = optional), exactly as the API path decides
        // when the body has no marker line.
        val release = UpdateCheckPure.Release(tag, tag, UpdateCheckPure.releaseTagPageUrl(repo, tag), apk, sha)
        return if (UpdateCheckPure.shouldOffer(installedVersion(ctx), release))
            CheckResult.Available(release) else CheckResult.Latest(tag)
    }

    /** v1.27: a small text asset (the ".sha256" file), redirects
     *  followed, capped at 4 KiB. */
    private fun fetchSmallText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = UpdateCheckPure.CHECK_TIMEOUT_MS
            readTimeout = UpdateCheckPure.CHECK_TIMEOUT_MS
            setRequestProperty("User-Agent", UpdateCheckPure.USER_AGENT)
            instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode != 200) return ""
            return conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(1024)
                while (out.size() < 4096) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.toString("UTF-8")
            }
        } finally {
            try { conn.disconnect() } catch (_: Exception) {}
        }
    }

    /** v1.27 (item 0): the integrity gate for a file on disk —
     *  SHA-256 when the release published one, else the full ZIP
     *  CRC check; logged either way. IO thread only. */
    private fun integrityOk(ctx: Context, f: File, version: String, sha: String?): Boolean {
        val v = try { UpdateCheckPure.verifyIntegrity(f, sha) } catch (_: Exception) { UpdateCheckPure.Integrity.BAD_ZIP }
        val ok = UpdateCheckPure.integrityOk(v)
        try {
            AppLog.append(ctx, "simple",
                "بروزرسانی $version: بررسی سلامت فایل — ${if (ok) "سالم" else "خراب"} ($v)",
                "Update $version: integrity check — ${if (ok) "OK" else "CORRUPT"} ($v)")
        } catch (_: Exception) {}
        return ok
    }

    /** The expected hash for [version] from the last check (null = none). */
    private fun expectedShaFor(version: String): String? =
        lastAvailable?.takeIf { it.version == version }?.sha256 ?: currentSha.takeIf { currentShaVersion == version }

    @Volatile private var currentSha: String? = null
    @Volatile private var currentShaVersion: String = ""

    /** IO thread: delete other versions' files; when the complete
     *  verified APK for [release] is already on disk, mark DONE. */
    private fun adoptExistingFile(ctx: Context, release: UpdateCheckPure.Release) {
        cleanStale(ctx, release.version)
        val f = apkFile(ctx, release.version)
        val size = release.apk?.size ?: 0L
        if (f.isFile && UpdateCheckPure.sizeVerified(f.length(), size) &&
            integrityOk(ctx, f, release.version, release.sha256) && apkParses(ctx, f)) {
            if (state.phase != Phase.DOWNLOADING) publish(State(Phase.DONE, release.version, f.length(), f.length()))
        } else if (f.isFile) {
            f.delete()
        }
    }

    private fun cleanStale(ctx: Context, keepVersion: String) {
        val dir = updateDir(ctx)
        val names = dir.list()?.toList() ?: return
        for (n in UpdateCheckPure.staleFiles(names, keepVersion)) {
            try { File(dir, n).delete() } catch (_: Exception) {}
        }
    }

    /** Once per launch (IO thread): delete downloaded APKs / partials
     *  whose version is not newer than the installed one (left over
     *  from an update that has since been installed). */
    fun cleanupOnLaunch(ctx: Context) {
        val app = ctx.applicationContext
        io.execute {
            try {
                val installed = installedVersion(app)
                val dir = updateDir(app)
                for (n in dir.list()?.toList() ?: emptyList()) {
                    val v = UpdateCheckPure.versionOfFileName(n)
                    if (v == null || !UpdateCheckPure.isNewer(installed, v)) {
                        try { File(dir, n).delete() } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {}
        }
    }

    // ---------- download ----------

    /** Start (or resume) the download of [release]. Idempotent: a
     *  running download of the same version is left alone; a DONE
     *  file is never fetched again. */
    fun startDownload(ctx: Context, release: UpdateCheckPure.Release) {
        val asset = release.apk ?: run {
            publish(State(Phase.FAILED, release.version, error = "no apk asset")); return
        }
        val s = state
        if (s.phase == Phase.DOWNLOADING && s.version == release.version) return
        if (s.phase == Phase.DONE && s.version == release.version) {
            publish(s); return
        }
        val app = ctx.applicationContext
        cancelRequested = false
        currentSha = release.sha256
        currentShaVersion = release.version
        publish(State(Phase.DOWNLOADING, release.version, 0L, asset.size))
        // v1.28 (item 2): the foreground keeper — the download
        // continues while the app is minimized (see
        // AppUpdateService for the root cause).
        AppUpdateService.start(app)
        io.execute { runDownload(app, release.version, asset, release.sha256) }
    }

    fun cancelDownload() { cancelRequested = true }

    private fun runDownload(ctx: Context, version: String, asset: UpdateCheckPure.Asset, sha: String?) {
        val dir = updateDir(ctx)
        dir.mkdirs()
        cleanStale(ctx, version)
        val finalFile = apkFile(ctx, version)
        val part = File(dir, finalFile.name + UpdateCheckPure.PART_SUFFIX)
        if (finalFile.isFile && UpdateCheckPure.sizeVerified(finalFile.length(), asset.size) &&
            integrityOk(ctx, finalFile, version, sha) && apkParses(ctx, finalFile)) {
            publish(State(Phase.DONE, version, finalFile.length(), finalFile.length())); return
        }
        if (finalFile.isFile) finalFile.delete()
        var corruptRedownloads = 0
        var attempt = 0
        var lastError = ""
        while (attempt <= UpdateCheckPure.MAX_AUTO_RESUMES) {
            if (cancelRequested) { publish(State(Phase.FAILED, version, part.length(), asset.size, "cancelled")); return }
            try {
                val total = downloadOnce(asset, part, version)
                if (!UpdateCheckPure.sizeVerified(part.length(), if (asset.size > 0) asset.size else total)) {
                    // Size mismatch: the partial is corrupt — restart clean.
                    lastError = "size mismatch (${part.length()} != ${asset.size})"
                    part.delete()
                    attempt++
                    continue
                }
                // v1.27 (item 0): INTEGRITY before the rename — the
                // same-size zero-filled file of the user's report is
                // caught here, deleted, and downloaded again from
                // scratch (never resumed onto, never offered).
                if (!integrityOk(ctx, part, version, sha)) {
                    part.delete()
                    corruptRedownloads++
                    if (corruptRedownloads > UpdateCheckPure.MAX_CORRUPT_REDOWNLOADS) {
                        publish(State(Phase.FAILED, version, 0L, asset.size,
                            "downloaded file was corrupt ${corruptRedownloads} times (SHA-256/CRC mismatch) — deleted"))
                        return
                    }
                    lastError = "corrupt download (SHA-256/CRC mismatch) — downloading again"
                    try { AppLog.append(ctx, "simple",
                        "بروزرسانی $version: فایل دانلودشده خراب بود — پاک شد و دوباره دانلود می‌شود ($corruptRedownloads/${UpdateCheckPure.MAX_CORRUPT_REDOWNLOADS}).",
                        "Update $version: downloaded file was corrupt — deleted, downloading again ($corruptRedownloads/${UpdateCheckPure.MAX_CORRUPT_REDOWNLOADS}).") } catch (_: Exception) {}
                    publish(State(Phase.DOWNLOADING, version, 0L, asset.size, "corrupt — re-downloading"))
                    continue
                }
                if (finalFile.exists()) finalFile.delete()
                if (!part.renameTo(finalFile)) throw IOException("rename failed")
                if (!apkParses(ctx, finalFile)) {
                    finalFile.delete()
                    publish(State(Phase.FAILED, version, 0L, asset.size, "downloaded file is not a valid APK of this app"))
                    return
                }
                try { AppLog.append(ctx, "simple", "بروزرسانی $version دانلود و تأیید شد (${finalFile.length()} بایت).",
                    "Update $version downloaded and verified (${finalFile.length()} B).") } catch (_: Exception) {}
                // v1.28 (item 4): the verified file is also saved to
                // the phone's public Downloads (visible in Files).
                try { publishToDownloads(ctx, finalFile, version) } catch (_: Throwable) {}
                finishedThisProcess = true
                publish(State(Phase.DONE, version, finalFile.length(), finalFile.length()))
                return
            } catch (e: CancelledException) {
                publish(State(Phase.FAILED, version, part.length(), asset.size, "cancelled")); return
            } catch (e: FatalHttpException) {
                publish(State(Phase.FAILED, version, part.length(), asset.size, e.message ?: "HTTP error")); return
            } catch (t: Throwable) {
                // Network loss / timeout: keep the partial, wait, resume.
                lastError = t.javaClass.simpleName + (t.message?.let { ": $it" } ?: "")
                attempt++
                publish(State(Phase.DOWNLOADING, version, part.length(), asset.size, "retry $attempt"))
                val waitMs = minOf(30_000L, 2_000L * attempt)
                val until = System.currentTimeMillis() + waitMs
                while (System.currentTimeMillis() < until) {
                    if (cancelRequested) break
                    try { Thread.sleep(250) } catch (_: InterruptedException) {}
                }
            }
        }
        publish(State(Phase.FAILED, version, part.length(), asset.size, lastError.ifBlank { "download failed" }))
    }

    private class CancelledException : IOException("cancelled")
    private class FatalHttpException(msg: String) : IOException(msg)

    /** One HTTP pass (manual redirect loop so the Range header
     *  survives the GitHub -> objects.githubusercontent redirect).
     *  Appends to [part]; returns the expected total size. */
    private fun downloadOnce(asset: UpdateCheckPure.Asset, part: File, version: String): Long {
        var url = asset.url
        var redirects = 0
        while (true) {
            val have = if (part.isFile) part.length() else 0L
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = UpdateCheckPure.DOWNLOAD_CONNECT_TIMEOUT_MS
                readTimeout = UpdateCheckPure.DOWNLOAD_READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", UpdateCheckPure.USER_AGENT)
                setRequestProperty("Accept", "application/octet-stream")
                UpdateCheckPure.rangeHeader(have)?.let { setRequestProperty("Range", it) }
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: throw FatalHttpException("redirect without Location")
                    url = URL(URL(url), loc).toString()
                    if (++redirects > 6) throw FatalHttpException("too many redirects")
                    continue
                }
                when (UpdateCheckPure.resumeAction(code, have, asset.size)) {
                    UpdateCheckPure.Resume.ALREADY_COMPLETE -> return have
                    UpdateCheckPure.Resume.FAIL -> {
                        if (code in 500..599) throw IOException("HTTP $code")
                        throw FatalHttpException("HTTP $code")
                    }
                    UpdateCheckPure.Resume.RESTART -> {
                        if (code == 416) { part.delete(); continue }
                        // 200: the body is the whole file — start over.
                        FileOutputStream(part, false).use { }
                    }
                    UpdateCheckPure.Resume.APPEND -> {}
                }
                val start = if (part.isFile) part.length() else 0L
                val len = conn.contentLengthLong
                val total = when {
                    asset.size > 0 -> asset.size
                    len > 0 -> start + len
                    else -> 0L
                }
                RandomAccessFile(part, "rw").use { raf ->
                    raf.seek(start)
                    conn.inputStream.use { input ->
                        val buf = ByteArray(64 * 1024)
                        var done = start
                        var lastPublish = 0L
                        while (true) {
                            if (cancelRequested) throw CancelledException()
                            val n = input.read(buf)
                            if (n < 0) break
                            raf.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - lastPublish > 250) {
                                lastPublish = now
                                publish(State(Phase.DOWNLOADING, version, done, total))
                            }
                        }
                        publish(State(Phase.DOWNLOADING, version, done, total))
                    }
                }
                return total
            } finally {
                try { conn.disconnect() } catch (_: Exception) {}
            }
        }
    }

    /** The archive parses and is THIS package (a truncated or
     *  foreign file is never offered for install). */
    private fun apkParses(ctx: Context, f: File): Boolean = try {
        val info = ctx.packageManager.getPackageArchiveInfo(f.absolutePath, 0)
        info != null && info.packageName == ctx.packageName
    } catch (_: Exception) { false }

    // ---------- install ----------

    /** True when the system lets this app install packages (always
     *  true below Android 8). */
    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /** Launch the installer for [version]'s APK. On Android 8+
     *  without the "install unknown apps" grant, opens that
     *  settings page instead and remembers the version — call
     *  [resumePendingInstall] from onResume to continue. Returns
     *  false when there is no file to install. */
    fun install(ctx: Context, version: String, onBlocked: ((String) -> Unit)? = null): Boolean {
        if (version.isBlank()) return false
        val app = ctx.applicationContext
        if (!canInstall(app)) {
            pendingInstallVersion = version
            try {
                app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + app.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
                try { app.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
            return true
        }
        pendingInstallVersion = ""
        // The file check runs on the IO thread; the installer is
        // launched from the main thread afterwards.
        io.execute {
            val f = apkFile(app, version)
            if (!f.isFile) {
                publish(State(Phase.FAILED, version, 0L, 0L, "downloaded file is missing — download again"))
                return@execute
            }
            // v1.27 (item 0): never hand a corrupt file to the
            // installer — re-verify right before the install.
            if (!integrityOk(app, f, version, expectedShaFor(version))) {
                try { f.delete() } catch (_: Exception) {}
                publish(State(Phase.FAILED, version, 0L, 0L, "downloaded file is corrupt — deleted, download again"))
                return@execute
            }
            // v1.28 (item 3): the signing certificate of the
            // downloaded APK must be the installed app's — a
            // mismatch is the Android "package conflicts" error
            // (the user's 1.26-DEBUG install vs the 1.27 release
            // key). Say it plainly instead of launching an
            // installer that can only fail.
            val verdict = try { signatureVerdict(app, f) } catch (_: Throwable) { UpdateSignPure.Verdict.UNKNOWN }
            try { AppLog.append(app, "simple",
                "بروزرسانی $version: مقایسهٔ امضا — $verdict",
                "Update $version: signing-certificate compare — $verdict") } catch (_: Exception) {}
            if (verdict == UpdateSignPure.Verdict.MISMATCH) {
                val cb = onBlocked ?: blockedSink
                main.post { try { cb?.invoke(UpdateSignPure.ERROR_SIGNATURE_MISMATCH) } catch (_: Exception) {} }
                return@execute
            }
            // v1.28 (item 4): install from the public Downloads copy
            // (content URI) when it is byte-identical to the verified
            // file; the private copy (ApkProvider) is the fallback.
            val publicUri = try { verifiedPublicUri(app, f, version) } catch (_: Throwable) { null }
            try { AppLog.append(app, "simple",
                "بروزرسانی $version: نصب از ${if (publicUri != null) "پوشهٔ Download (${PublicDownloadPure.visiblePath(version)})" else "حافظهٔ داخلی برنامه"}",
                "Update $version: installing from ${if (publicUri != null) "the Download folder (${PublicDownloadPure.visiblePath(version)})" else "the app's private copy"}") } catch (_: Exception) {}
            val uri = publicUri ?: ApkProvider.uriFor(app, f)
            main.post {
                if (uri == null) return@post
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, UpdateCheckPure.APK_MIME_TYPE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try { app.startActivity(intent) } catch (_: Exception) {
                    try {
                        @Suppress("DEPRECATION")
                        app.startActivity(Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                            data = uri
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                    } catch (_: Exception) {}
                }
            }
        }
        return true
    }

    // ---------- v1.28: signature compare (item 3) ----------

    @Suppress("DEPRECATION")
    private fun certHashesOf(sigs: Array<android.content.pm.Signature>?): List<String> =
        sigs?.map { sig ->
            UpdateSignPure.hex(java.security.MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()))
        } ?: emptyList()

    @Suppress("DEPRECATION")
    fun archiveCertHashes(ctx: Context, f: File): List<String> {
        val pm = ctx.packageManager
        return if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageArchiveInfo(f.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            val si = info?.signingInfo ?: return emptyList()
            certHashesOf(if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory)
        } else {
            certHashesOf(pm.getPackageArchiveInfo(f.absolutePath, PackageManager.GET_SIGNATURES)?.signatures)
        }
    }

    @Suppress("DEPRECATION")
    fun installedCertHashes(ctx: Context): List<String> {
        val pm = ctx.packageManager
        return if (Build.VERSION.SDK_INT >= 28) {
            val si = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                ?: return emptyList()
            val out = ArrayList<String>()
            out += certHashesOf(si.apkContentsSigners)
            if (!si.hasMultipleSigners()) out += certHashesOf(si.signingCertificateHistory)
            out
        } else {
            certHashesOf(pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures)
        }
    }

    fun signatureVerdict(ctx: Context, f: File): UpdateSignPure.Verdict {
        val a = archiveCertHashes(ctx, f)
        val i = installedCertHashes(ctx)
        val v = UpdateSignPure.verdict(a, i)
        if (v == UpdateSignPure.Verdict.MISMATCH) {
            try { AppLog.append(ctx, "simple",
                "بروزرسانی: امضای فایل (${a.joinToString { UpdateSignPure.shortCert(it) }}…) با امضای برنامهٔ نصب‌شده (${i.joinToString { UpdateSignPure.shortCert(it) }}…) فرق دارد — نصب ممکن نیست.",
                "Update: the file's signer (${a.joinToString { UpdateSignPure.shortCert(it) }}…) differs from the installed app's (${i.joinToString { UpdateSignPure.shortCert(it) }}…) — cannot install over it.") } catch (_: Exception) {}
        }
        return v
    }

    // ---------- v1.28: the public Downloads copy (item 4) ----------

    private const val PREF_FILE = "renamer_updater"
    private const val PREF_PUBLIC_URI = "public_uri"
    private const val PREF_PUBLIC_VER = "public_ver"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

    /** Copy the verified APK to Download/FreeNet2026-simple-<ver>.apk
     *  (MediaStore.Downloads on API 29+, no permission; the legacy
     *  public directory below, which needs the storage grant).
     *  Returns the content URI (29+) or file URI string, or null. */
    fun publishToDownloads(ctx: Context, f: File, version: String): String? {
        val name = PublicDownloadPure.displayName(version)
        val result: String? = if (PublicDownloadPure.useMediaStore(Build.VERSION.SDK_INT)) {
            val resolver = ctx.contentResolver
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            // Our own older copies with the same name (re-download).
            try {
                resolver.query(collection, arrayOf(MediaStore.Downloads._ID),
                    MediaStore.Downloads.DISPLAY_NAME + "=?", arrayOf(name), null)?.use { c ->
                    while (c.moveToNext()) {
                        try { resolver.delete(ContentUris.withAppendedId(collection, c.getLong(0)), null, null) } catch (_: Throwable) {}
                    }
                }
            } catch (_: Throwable) {}
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, PublicDownloadPure.MIME)
                put(MediaStore.Downloads.RELATIVE_PATH, PublicDownloadPure.RELATIVE_PATH)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values) ?: throw IOException("MediaStore insert returned null")
            try {
                (resolver.openOutputStream(uri, "w") ?: throw IOException("no output stream")).use { out ->
                    f.inputStream().use { it.copyTo(out, 64 * 1024) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (t: Throwable) {
                try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
                throw t
            }
            uri.toString()
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            val out = File(dir, name)
            f.inputStream().use { input -> FileOutputStream(out, false).use { input.copyTo(it, 64 * 1024) } }
            Uri.fromFile(out).toString()
        }
        prefs(ctx).edit().putString(PREF_PUBLIC_URI, result).putString(PREF_PUBLIC_VER, version).apply()
        try { AppLog.append(ctx, "simple",
            "بروزرسانی $version در پوشهٔ دانلود گوشی ذخیره شد: ${PublicDownloadPure.visiblePath(version)}",
            "Update $version saved to the phone's Download folder: ${PublicDownloadPure.visiblePath(version)}") } catch (_: Exception) {}
        return result
    }

    private fun sha256OfStream(input: java.io.InputStream): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return UpdateSignPure.hex(md.digest())
    }

    /** The public copy's content URI — only when its bytes hash to
     *  exactly the verified private file (re-published once when
     *  missing or different). API 29+ only: a legacy file:// URI
     *  cannot be handed to the installer, so below 29 the private
     *  copy installs (the public copy is still saved for the user). */
    private fun verifiedPublicUri(ctx: Context, f: File, version: String): Uri? {
        if (!PublicDownloadPure.useMediaStore(Build.VERSION.SDK_INT)) return null
        val want = f.inputStream().use { sha256OfStream(it) }
        for (attempt in 0..1) {
            val p = prefs(ctx)
            val raw = if (p.getString(PREF_PUBLIC_VER, "") == version) p.getString(PREF_PUBLIC_URI, null) else null
            val uri = raw?.let { Uri.parse(it) }
            if (uri != null) {
                val got = try {
                    ctx.contentResolver.openInputStream(uri)?.use { sha256OfStream(it) }
                } catch (_: Throwable) { null }
                if (got != null && got.equals(want, ignoreCase = true)) return uri
            }
            if (attempt == 0) {
                try { publishToDownloads(ctx, f, version) } catch (_: Throwable) { return null }
            }
        }
        return null
    }

    /** onResume: the user came back from the "install unknown apps"
     *  page — if the grant is now on, continue the install once. */
    fun resumePendingInstall(ctx: Context) {
        val v = pendingInstallVersion
        if (v.isBlank()) return
        if (canInstall(ctx)) {
            pendingInstallVersion = ""
            install(ctx, v)
        } else {
            pendingInstallVersion = ""
        }
    }
}
