package com.renamer

import android.content.Context
import android.content.Intent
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
            setRequestProperty("User-Agent", UpdateCheckPure.USER_AGENT)
            instanceFollowRedirects = true
        }
        try {
            val code = conn.responseCode
            if (code == 404) return CheckResult.Error("no release published (404)")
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
                apk, sha)
            return if (UpdateCheckPure.shouldOffer(installedVersion(ctx), release))
                CheckResult.Available(release) else CheckResult.Latest(tag)
        } finally {
            try { conn.disconnect() } catch (_: Exception) {}
        }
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
    fun install(ctx: Context, version: String): Boolean {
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
            val uri = ApkProvider.uriFor(app, f)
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
