package com.renamer

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/** 2.11 (Task D) — Log link client: creates one
 *  paste of the log text on the paste host and
 *  returns the VIEW url only.
 *
 *  Port of the paste-create mechanism only
 *  (multipart POST + JSON reply). No password
 *  field is sent. The reply carries a second,
 *  server-generated value beside the view url:
 *  that value is read only to confirm the
 *  create succeeded, kept in a method-local,
 *  and never stored, shown, logged or shared.
 *  There is no persistence here at all — every
 *  call creates fresh, nothing is kept between
 *  taps — and no other operation exists. */
object LogLinkClient {
    const val EXPIRATION = "7776000" // 90 days.
    const val HOST = "pb.echo-333.workers.dev"
    // Previous host, fallback only: a create
    // that fails on the main host is retried
    // here, nothing else.
    const val LEGACY_HOST = "shz.al"

    enum class Reason { EMPTY, NETWORK, HTTP, REJECTED }

    sealed class CreateResult {
        data class Ok(val viewUrl: String) : CreateResult()
        data class Fail(val reason: Reason, val httpCode: Int = -1) : CreateResult()
    }

    data class Result(val ok: Boolean, val body: String?, val code: Int)

    private fun randomSuffix(n: Int = 6): String {
        val chars = "abcdefghjkmnpqrstuvwxyz23456789"
        val r = java.util.Random()
        val sb = StringBuilder()
        repeat(n) { sb.append(chars[r.nextInt(chars.length)]) }
        return sb.toString()
    }

    /** The exact multipart body of one create
     *  request: the log as file part `c`, plain
     *  field `e` = expiration. Factored out so
     *  tests can assert the bytes without any
     *  network. */
    internal fun buildMultipartBody(content: String, boundary: String): ByteArray {
        val out = ByteArrayOutputStream()
        fun field(name: String, value: String) {
            out.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
            out.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray(Charsets.UTF_8))
            out.write(value.toByteArray(Charsets.UTF_8))
            out.write("\r\n".toByteArray(Charsets.UTF_8))
        }
        // Content part with a random file name
        // (the site's "file name" field).
        val fileName = "log-" + randomSuffix() + ".txt"
        out.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
        out.write("Content-Disposition: form-data; name=\"c\"; filename=\"$fileName\"\r\n".toByteArray(Charsets.UTF_8))
        out.write("Content-Type: text/plain; charset=UTF-8\r\n\r\n".toByteArray(Charsets.UTF_8))
        out.write(content.toByteArray(Charsets.UTF_8))
        out.write("\r\n".toByteArray(Charsets.UTF_8))
        field("e", EXPIRATION)
        out.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    private fun multipart(url: String, method: String, content: String): Result {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.doOutput = true
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
            val boundary = "----LogLink" + randomSuffix(12)
            conn.setRequestProperty(
                "Content-Type", "multipart/form-data; boundary=$boundary")
            val out = conn.outputStream
            out.write(buildMultipartBody(content, boundary))
            out.flush()
            out.close()
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let {
                val buf = ByteArrayOutputStream()
                val tmp = ByteArray(4096)
                var n2 = it.read(tmp)
                while (n2 >= 0) { buf.write(tmp, 0, n2); n2 = it.read(tmp) }
                buf.toString("UTF-8")
            }
            Result(code in 200..299, body, code)
        } catch (_: Exception) {
            Result(false, null, -1)
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /** Create on one host. Returns the view url
     *  ONLY when the reply carries both the view
     *  url and the server-generated second value
     *  non-blank (the legacy host excepted: a url
     *  alone suffices there, see U-L7); null
     *  otherwise. The second value lives in a
     *  method-local and is never returned, stored
     *  or logged. */
    private fun createOn(host: String, content: String): String? {
        return when (val r = createOnDetailed(host, content)) {
            is CreateResult.Ok -> r.viewUrl
            is CreateResult.Fail -> null
        }
    }

    /** Same as createOn, but keeps the failure
     *  kind (and the HTTP code) so the caller
     *  can tell the user what went wrong. */
    private fun createOnDetailed(host: String, content: String): CreateResult {
        val r = multipart("https://$host/", "POST", content)
        // Transport failure (exception, code -1).
        if (r.code == -1) return CreateResult.Fail(Reason.NETWORK)
        // Any non-2xx answer, code kept so the
        // UI can spot a too-large log (413).
        if (!r.ok) return CreateResult.Fail(Reason.HTTP, r.code)
        val body = r.body ?: return CreateResult.Fail(Reason.NETWORK)
        return try {
            val o = JSONObject(body)
            val url = o.optString("url", "")
            var serverCredential = o.optString("manageUrl", "")
            if (serverCredential.isBlank()) serverCredential = o.optString("admin", "")
            // 2.22 (U-L7): the legacy host's reply carries
            // a url alone (no second value) — that suffices
            // for Ok there; the main host still needs both.
            if (url.isBlank()) CreateResult.Fail(Reason.REJECTED)
            else if (host == LEGACY_HOST) CreateResult.Ok(url)
            else if (serverCredential.isBlank()) CreateResult.Fail(Reason.REJECTED)
            else CreateResult.Ok(url)
        } catch (_: Exception) {
            CreateResult.Fail(Reason.REJECTED)
        }
    }

    /** Create a paste. Tries the main host
     *  first; only on a transport failure or a 5xx
     *  does it fall back to the previous host. */
    fun create(content: String): CreateResult {
        if (content.isEmpty()) return CreateResult.Fail(Reason.EMPTY)
        return when (val first = createOnDetailed(HOST, content)) {
            is CreateResult.Ok -> first
            is CreateResult.Fail -> {
                // 2.22 (L7): a REJECTED payload (or a 4xx)
                // must never be re-sent to the legacy host —
                // the same payload would be refused there
                // too. Only a transport failure or a 5xx
                // (the host itself is down) is retried.
                if (first.reason == Reason.NETWORK ||
                    (first.reason == Reason.HTTP && first.httpCode >= 500)) {
                    createOnDetailed(LEGACY_HOST, content)
                } else first
            }
        }
    }
}
