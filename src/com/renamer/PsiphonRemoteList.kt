package com.renamer

import android.content.Context
import java.io.File

/**
 * v1.22 — the refreshed Psiphon server list, Android side.
 *
 * The bundled asset is a snapshot (493 entries, zero Bunny).
 * Psiphon's LIVE list carries the entries the snapshot lacks
 * (Bunny US, Fastly JP/US instead of CA-only — fetched
 * 2026-12-06, 475 entries). The library fetches the list
 * itself into its own datastore, but OUR candidate list
 * (TargetServerEntry needs the hex line) comes from the
 * file — and nothing ever wrote that file. This object is
 * the writer: S3 first, then the 3 fronted mirrors from
 * [PsiphonConfigPure.remoteServerListUrls], whole attempt
 * capped at [PsiphonRemoteListPure.REFRESH_BUDGET_MS].
 *
 * Integrity: the blob is parsed by
 * [PsiphonRemoteListPure.parseRemoteListBlob] (empty on any
 * malformed input — a partial list is never written), the
 * file is written atomically (temp file + rename), and each
 * entry carries its own signature, which the library
 * verifies on import (the same gate as the bundled asset).
 * Runs on the connect worker thread, never the UI thread.
 */
object PsiphonRemoteList {

    /** The list is stale (refresh it) when older than this. */
    fun isFresh(ctx: Context): Boolean {
        return try {
            val f = PsiphonConfig.remoteListFile(ctx)
            f.exists() && f.length() > 0 &&
                System.currentTimeMillis() - f.lastModified() < PsiphonRemoteListPure.REMOTE_LIST_MAX_AGE_MS
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Refresh the list when it is absent or stale (> 24 h).
     * Returns the new entry count when a refresh HAPPENED
     * (> 0 = written, 0 = every URL failed), or -1 when the
     * list was already fresh (no download attempted). The
     * caller reloads [PsiphonConfig.serverEntries] after a
     * non-negative return (the file changed, so the cache
     * key changed with it).
     */
    fun refreshIfStale(ctx: Context, log: (String) -> Unit): Int {
        if (isFresh(ctx)) return -1
        return refresh(ctx, log)
    }

    /**
     * Download + parse + atomically write the list. Returns
     * the entry count written, or 0 when every URL failed or
     * the blob was malformed (the old file, if any, is left
     * untouched — a failed refresh never deletes a good list).
     */
    fun refresh(ctx: Context, log: (String) -> Unit): Int = refreshVia(ctx, log, null)

    /**
     * v1.42 — the refresh THROUGH a live Psiphon tunnel: the app's
     * own sockets bypass the TUN (addDisallowedApplication), so the
     * fetch is sent explicitly to the tunnel's local SOCKS port (the
     * hostname is resolved by the proxy — OkHttp passes SOCKS
     * destinations unresolved). Called by :psiphon after traffic is
     * verified, on a daemon thread, never on the connect path.
     */
    fun refreshThroughTunnel(ctx: Context, log: (String) -> Unit, socksPort: Int): Int {
        if (isFresh(ctx)) return -1
        val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", socksPort))
        return refreshVia(ctx, log, proxy)
    }

    private fun refreshVia(ctx: Context, log: (String) -> Unit, proxy: java.net.Proxy?): Int {
        val startedAt = System.currentTimeMillis()
        val urls = try {
            PsiphonConfigPure.remoteServerListUrls()
        } catch (_: Exception) {
            emptyList()
        }
        // v1.44 (bug 8): RESUME — a short connection cannot
        // finish the 45 s refresh, and restarting from URL #1
        // on the next live connection re-ate the budget on the
        // same slow first URL. The next untried index is
        // persisted, so this run continues where the last one
        // stopped (wrapping around); a success resets to 0.
        val startIndex = try { PsiphonOptions.remoteListResumeIndex(ctx) } catch (_: Exception) { 0 }
        val order = RemoteListResumePure.orderedIndices(urls.size, startIndex)
        var tried = 0
        for (index in order) {
            val entry = urls[index]
            if (System.currentTimeMillis() - startedAt > PsiphonRemoteListPure.REFRESH_BUDGET_MS) {
                log("Psiphon remote list: refresh budget (${PsiphonRemoteListPure.REFRESH_BUDGET_MS / 1000}s) exhausted — stopping; the next live connection resumes at URL ${RemoteListResumePure.nextStartIndex(tried, urls.size, startIndex) + 1}/${urls.size}")
                try { PsiphonOptions.setRemoteListResumeIndex(ctx, RemoteListResumePure.nextStartIndex(tried, urls.size, startIndex)) } catch (_: Exception) {}
                return 0
            }
            tried++
            val bytes = try {
                fetchUrl(entry.url, proxy)
            } catch (t: Throwable) {
                log("Psiphon remote list: ${entry.url} failed (${t.javaClass.simpleName}: ${t.message}) — next URL")
                null
            } ?: continue
            val lines = try {
                PsiphonRemoteListPure.parseRemoteListBlob(bytes)
            } catch (_: Exception) {
                emptyList()
            }
            if (lines.isEmpty()) {
                log("Psiphon remote list: ${entry.url} returned a malformed blob (0 entries) — next URL")
                continue
            }
            if (!writeAtomically(ctx, lines)) {
                log("Psiphon remote list: could not write the list file — refresh failed")
                return 0
            }
            try { PsiphonOptions.setRemoteListResumeIndex(ctx, 0) } catch (_: Exception) {}
            log("Psiphon remote list: refreshed from ${entry.url} (${lines.size} entries)" +
                if (index > 0) " — S3/the earlier mirror(s) failed" else "")
            return lines.size
        }
        try { PsiphonOptions.setRemoteListResumeIndex(ctx, RemoteListResumePure.nextStartIndex(tried, urls.size, startIndex)) } catch (_: Exception) {}
        log("Psiphon remote list: all ${urls.size} URLs failed — list not refreshed")
        return 0
    }

    /** One URL fetch (plain HTTPS; the mirrors' certs verify normally). */
    private fun fetchUrl(url: String, proxy: java.net.Proxy? = null): ByteArray {
        val conn = (if (proxy != null) java.net.URL(url).openConnection(proxy) else java.net.URL(url).openConnection()) as javax.net.ssl.HttpsURLConnection
        conn.connectTimeout = PsiphonRemoteListPure.REFRESH_CONNECT_TIMEOUT_MS
        conn.readTimeout = PsiphonRemoteListPure.REFRESH_READ_TIMEOUT_MS
        conn.setRequestProperty("User-Agent", "Psiphon")
        conn.instanceFollowRedirects = true
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            try { conn.disconnect() } catch (_: Exception) {}
        }
    }

    /** Write the lines atomically (temp file + rename). */
    private fun writeAtomically(ctx: Context, lines: List<String>): Boolean {
        return try {
            val target = PsiphonConfig.remoteListFile(ctx)
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText(lines.joinToString("\n"))
            if (!tmp.renameTo(target)) {
                try { tmp.delete() } catch (_: Exception) {}
                false
            } else {
                // The in-memory cache is keyed by the file's
                // size ("remote:<length>") — a new file means a
                // new key, so the next serverEntries() reloads.
                true
            }
        } catch (_: Exception) {
            false
        }
    }
}
