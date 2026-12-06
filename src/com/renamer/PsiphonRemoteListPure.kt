package com.renamer

/**
 * v1.22 — the refreshed Psiphon server list, pure form.
 *
 * WHY THIS EXISTS: the bundled asset (493 entries) is a
 * snapshot — it carries ZERO Bunny-fronted entries, while
 * Psiphon's LIVE list (fetched 2026-12-06, 475 entries)
 * carries one (US, b-cdn.net, provider 6B25149BBD58DBA0).
 * Nothing in the app ever downloaded the live list (no
 * downloader existed; [PsiphonConfig.serverEntries] only
 * reads the file when it is already there), so a Bunny pick
 * could never dial even though the mechanism exists. The
 * Android side ([PsiphonRemoteList]) fetches the blob; this
 * file parses it — pure, so the JVM suite pins the format
 * against a synthetic blob built from real asset lines.
 *
 * THE BLOB FORMAT (verified against the live fetch):
 * zlib-compressed JSON `{"data": "<hex>", "signature": ...,
 * "signingPublicKeyDigest": ...}`. `data` is ONE hex string
 * decoding to the server-entry records concatenated WITHOUT
 * separators: each record is `0 0 0 0 {"capabilities":...}`
 * (the same shape as one bundled asset line, minus the
 * hex encoding). [parseRemoteListBlob] returns the records
 * re-encoded as hex lines — EXACTLY the bundled asset's
 * line format — so the file the Android side writes is
 * interchangeable with assets/server_entries.txt and the
 * library verifies each entry's own signature on import
 * (the same gate as the bundled asset).
 */
object PsiphonRemoteListPure {

    /** A downloaded list older than this is stale (refresh it). */
    const val REMOTE_LIST_MAX_AGE_MS = 24L * 60 * 60 * 1000L

    /** The whole refresh attempt (all URLs together) is capped here. */
    const val REFRESH_BUDGET_MS = 45_000L

    /** One URL's connect / read budget. */
    const val REFRESH_CONNECT_TIMEOUT_MS = 10_000
    const val REFRESH_READ_TIMEOUT_MS = 20_000

    /**
     * Parse a downloaded server_list_compressed blob into
     * asset-format hex lines. Empty list on ANY malformed
     * input (not zlib, not JSON, no `data`, undecodable
     * records) — the caller treats empty as "refresh failed"
     * and never writes a partial list.
     */
    fun parseRemoteListBlob(compressed: ByteArray): List<String> {
        val json = try {
            val inflater = java.util.zip.InflaterInputStream(
                java.io.ByteArrayInputStream(compressed))
            inflater.readBytes().toString(Charsets.UTF_8)
        } catch (_: Exception) {
            return emptyList()
        }
        val dataHex = extractDataHex(json) ?: return emptyList()
        val text = try {
            val bytes = decodeHex(dataHex) ?: return emptyList()
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            return emptyList()
        }
        val records = splitServerEntryRecords(text)
        if (records.isEmpty()) return emptyList()
        val lines = ArrayList<String>(records.size)
        for (record in records) {
            // Every record must be a real signed entry (a JSON
            // object carrying a signature) — a record without
            // one is not a server entry and is dropped.
            if (!record.contains("\"signature\":")) continue
            lines += encodeHexLine(record)
        }
        return lines
    }

    /** The `"data"` hex string out of the blob's JSON, or null. */
    fun extractDataHex(json: String): String? {
        val keyAt = json.indexOf("\"data\"")
        if (keyAt < 0) return null
        val colon = json.indexOf(':', keyAt + 6)
        if (colon < 0) return null
        val open = json.indexOf('"', colon)
        if (open < 0) return null
        var close = open + 1
        while (true) {
            close = json.indexOf('"', close)
            if (close < 0) return null
            if (json[close - 1] != '\\') break
            close++
        }
        val value = json.substring(open + 1, close)
        return value.takeIf { it.isNotEmpty() }
    }

    /**
     * Split the hex-decoded `data` text into its server-entry
     * records. Records are concatenated with NO separator; each
     * starts with four space-separated numbers and a `{`
     * (`0 0 0 0 {"capabilities":...}`).
     */
    fun splitServerEntryRecords(text: String): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val marker = Regex("(?=\\d+ \\d+ \\d+ \\d+ \\{)")
        return marker.split(trimmed).map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** One record as an asset-format hex line (lowercase hex). */
    fun encodeHexLine(record: String): String {
        val bytes = record.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append("0123456789abcdef"[v shr 4])
            sb.append("0123456789abcdef"[v and 0x0F])
        }
        return sb.toString()
    }

    /** Hex-decode (both cases), or null on malformed input. */
    fun decodeHex(s: String): ByteArray? {
        val t = s.trim()
        if (t.isEmpty() || t.length % 2 != 0) return null
        if (!t.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
        val out = ByteArray(t.length / 2)
        for (i in out.indices) {
            val hi = t[i * 2].digitToIntOrNull(16) ?: return null
            val lo = t[i * 2 + 1].digitToIntOrNull(16) ?: return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
