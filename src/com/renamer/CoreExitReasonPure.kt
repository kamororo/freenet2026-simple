package com.renamer

import java.io.File
import org.json.JSONObject

/**
 * 2.15 item 1 — the Xray core's REAL exit reason, PURE
 * (no Android imports: org.json + java.io only).
 *
 * WHY THIS FILE EXISTS
 * -------------------
 * The user's 2.14 log ([log link removed],
 * 03:03-03:05) shows the Xray core dying on EVERY start:
 *   "[03:03] [warp] Core failed (warp): core exited"
 *   "[03:05] [emergency] Core failed (emergency): core exited"
 * (three different vless configs, same line) — and "core
 * exited" is generic and useless: it says nothing about WHY.
 *
 * THE CONCRETE CAUSE (proven, not a theory)
 * -----------------------------------------
 * The core was NOT dying. `Libv2ray.startLoop` RETURNS once
 * the core is running — it does not block. Upstream
 * (2dust/AndroidLibXrayLite, libv2ray_main.go, the exact
 * library the shipped libgojni.so is built from):
 *   doStartLoop: LoadJSONConfig -> core.New ->
 *     coreInstance.Start() -> CallbackHandler.Startup() ->
 *     OnEmitStatus(0, "Started successfully, running") ->
 *     return nil
 * A nil return IS a running core; every real failure comes
 * back as a THROWN exception ("config error: ...",
 * "core init failed: ...", "startup failed: ...").
 * The shipped .so carries the same symbols (doStartLoop,
 * "Core is already running", "core shutdown error: %v").
 * In-tree proof: XraySpeedtest.measureDownloadMbps calls
 * startLoop, sleeps 1.2s, then downloads THROUGH the core's
 * SOCKS — impossible if startLoop blocked; ProxyOnlyService
 * (2.57) and ReviverChain.startProxyCore (2.01) both
 * document "startLoop RETURNS once the core is running".
 *
 * The 2.08 guard in VpnClientService.launchCore read the
 * return as a death:
 *   c.startLoop(config, pfd.fd)
 *   if (controller === c && sessionGen == myGen)
 *       coreFailed("core exited")
 * and coreFailed() every healthy session <1s after start.
 * Backup proof: the guard is ABSENT from the 2.07 tree
 * (~/workspace/backups/internet-azad-2026-2.08-v207) and
 * PRESENT from 2.08 on (2.09-v208) — 2.00-2.07 stayed
 * silent here ("2.6 semantics") and worked. The 2.14 log
 * fits the guard firing, not a dying core: the warp bridge
 * config (SOCKS -> 127.0.0.1:1819) is trivially valid, the
 * failure lands <0.5s after start, three unrelated vless
 * configs fail identically, and a config-parse failure
 * would THROW ("core failed: ...") instead of returning
 * cleanly. coreFailed() also never calls stopLoop(), so
 * the "dead" core leaked on serving SOCKS 10808 — which
 * is why the warp "[✓] connected; real traffic passed"
 * line (probed through the aether SOCKS 1819) still
 * passed after the TUN was closed, while Emergency —
 * which needs the TUN — failed outright.
 *
 * THE FIX (in VpnClientService, not here): the guard is
 * removed; a clean startLoop return means RUNNING. A real
 * death now arrives only as OnEmitStatus "Core stopped"
 * (StopLoop is its only sender upstream) or as a thrown
 * exception. There is deliberately NO polling monitor:
 * IsRunning flips only inside StopLoop, which this service
 * itself drives, so polling it could never detect a
 * spontaneous death — it could only re-introduce false
 * kills. And Shutdown() is NEVER called by this library
 * version (it appears only in the interface definition),
 * so no death detection may be wired to it either.
 *
 * THE CAPTURE (this file): the live session previously
 * wrote NO core log file at all — VpnConfigBuilder's
 * "log" section carried only a loglevel, no "error" file
 * — so there was nothing to read back at failure time.
 * withErrorLog() injects {"error": <file>} into the built
 * config just before startLoop (one place, every caller:
 * build / buildCustom / chained configs); describeExit()
 * then reads that file's tail, plus the core's status
 * lines, plus the init error / thrown exception / config
 * error, and composes a reason that is NEVER a bare
 * "core exited": the short form goes to lastError (so the
 * [warp-diag] line shows it) and the detail rides in the
 * AppLog "Core failed (<tag>): ..." line verbatim.
 *
 * OnEmitStatus carries only TWO strings in this library
 * version ("Started successfully, running", "Core
 * stopped") — it does NOT forward Xray log lines, so the
 * 1.48 comment's premise is wrong for this core and the
 * error-log FILE is the real capture channel; the status
 * ring is kept only as corroboration (a "Core stopped"
 * line proves the core was stopped, a missing file proves
 * the log section was not honoured).
 */
object CoreExitReasonPure {

    /** The live session's core error-log file, under
     *  filesDir. One file for the one live TUN session;
     *  prepareLogFile() deletes the stale run before
     *  startLoop so the tail belongs to this session. */
    const val LIVE_LOG_NAME = "xray_live_error.log"

    /** Lines kept from the log-file tail / status ring. */
    const val MAX_TAIL_LINES = 6

    /** A core-log line is truncated to its tail (the
     *  wrapped error chain's cause sits at the END). */
    const val MAX_LINE_CHARS = 400

    /** lastError stays concise for the [warp-diag] line. */
    const val MAX_SHORT_CHARS = 160

    /** The two status strings this library version ever
     *  sends through OnEmitStatus (upstream
     *  libv2ray_main.go). */
    const val STATUS_STARTED = "Started successfully, running"
    const val STATUS_STOPPED = "Core stopped"

    /** The short reason (lastError) + the optional detail
     *  appended to the AppLog "Core failed" line. */
    data class ExitReason(val short: String, val detail: String? = null)

    fun liveLogFile(filesDir: File): File = File(filesDir, LIVE_LOG_NAME)

    /** Delete the previous session's log file so the tail
     *  read at failure time cannot be stale. Best-effort:
     *  false only when the delete itself throws. */
    fun prepareLogFile(file: File): Boolean = try {
        if (file.exists()) file.delete()
        true
    } catch (_: Exception) {
        false
    }

    /** Inject {"error": logPath} into the config's "log"
     *  section, preserving an existing loglevel (default
     *  "warning") and NEVER overwriting an "error" path
     *  the config already carries. Returns the input
     *  unchanged on any parse problem — a start must
     *  never break on the logging injection. */
    fun withErrorLog(config: String, logPath: String): String {
        if (logPath.isBlank()) return config
        return try {
            val root = JSONObject(config)
            val log = root.optJSONObject("log") ?: JSONObject().also { root.put("log", it) }
            if (log.optString("error", "").isNotBlank()) return config
            if (log.optString("loglevel", "").isBlank()) log.put("loglevel", "warning")
            log.put("error", logPath)
            root.toString()
        } catch (_: Exception) {
            config
        }
    }

    /** Structural pre-check of the config about to be
     *  handed to startLoop: null when it looks usable,
     *  else the precise defect. This is only the cheap
     *  shape check — Xray's own deep validation still
     *  runs in startLoop and throws with its own message. */
    fun validateConfig(config: String): String? {
        if (config.isBlank()) return "empty config"
        return try {
            val root = JSONObject(config)
            val outbounds = root.optJSONArray("outbounds")
                ?: return "config has no outbounds"
            if (outbounds.length() == 0) return "config has no outbounds"
            if (root.optJSONArray("inbounds") == null) return "config has no inbounds"
            null
        } catch (t: Exception) {
            "config is not valid JSON: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    /** Substrings a dying core writes (same family as the
     *  probe path's generic dial-failure keywords in
     *  XraySpeedtest, plus the start-up failures:
     *  config load, listener bind, TUN setup). */
    private val REASON_KEYWORDS = listOf(
        "failed", "error", "panic", "fatal", "cannot", "unable",
        "invalid", "refused", "denied", "no such", "not found",
        "bind", "address already in use", "permission",
        "context deadline exceeded", "i/o timeout",
        "connection reset", "connection refused",
        "network is unreachable", "no such host",
        "TLS handshake", "certificate", "unexpected EOF",
    )

    /** Keep a line's tail when overlong (same 400-char
     *  convention as the warp probe log). */
    fun truncateLine(line: String): String =
        if (line.length > MAX_LINE_CHARS) "…" + line.takeLast(MAX_LINE_CHARS) else line

    /** The last [maxLines] non-empty lines of a file
     *  (the file is a warning-level error log, small by
     *  construction — readLines is fine). Empty when the
     *  file does not exist or cannot be read. */
    fun tailOfFile(file: File?, maxLines: Int = MAX_TAIL_LINES): List<String> {
        if (file == null) return emptyList()
        return try {
            if (!file.exists()) return emptyList()
            val kept = ArrayDeque<String>()
            for (raw in file.readLines()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                kept.addLast(truncateLine(line))
                while (kept.size > maxLines) kept.removeFirst()
            }
            kept.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Total non-empty line count of the file (0 when
     *  missing/unreadable) — so "empty" can be told
     *  apart from "filtered out" at failure time. */
    fun totalLinesOfFile(file: File?): Int {
        if (file == null) return 0
        return try {
            if (!file.exists()) return 0
            var n = 0
            for (raw in file.readLines()) if (raw.isNotBlank()) n++
            n
        } catch (_: Exception) {
            0
        }
    }

    /** The reason-bearing lines of a tail: lines carrying
     *  a failure keyword first (deduped, capped); when
     *  none match, the last two lines, so the tail still
     *  says something instead of vanishing. */
    fun pickReasonLines(lines: List<String>, max: Int = 3): List<String> {
        val picked = mutableListOf<String>()
        for (line in lines) {
            if (picked.size >= max) break
            val lower = line.lowercase()
            if (REASON_KEYWORDS.any { lower.contains(it) } && line !in picked) picked.add(line)
        }
        if (picked.isNotEmpty()) return picked
        return lines.takeLast(2)
    }

    private fun capShort(s: String): String {
        val t = s.trim()
        return if (t.length > MAX_SHORT_CHARS) t.take(MAX_SHORT_CHARS - 1) + "…" else t
    }

    private fun uptimeText(startedAtMs: Long, nowMs: Long): String {
        if (startedAtMs <= 0L || nowMs < startedAtMs) return ""
        val ms = nowMs - startedAtMs
        return if (ms < 1000L) "after ${ms}ms" else "after ${ms / 1000}s"
    }

    /** A "Core stopped" status (or shutdown callback) is a
     *  REAL death only when the signal belongs to the
     *  session still current: the controller is still the
     *  live one, its generation matches, and the stop was
     *  NOT one this service initiated (STOP / onDestroy /
     *  takeovers null the controller first; the launch
     *  thread's pre-stop marks its instance expected).
     *  Anything else is a stale or intentional stop and
     *  must never tear a live session down. */
    fun stoppedSignalIsRealDeath(
        controllerIsCurrent: Boolean,
        generationMatches: Boolean,
        stopWasExpected: Boolean,
    ): Boolean = controllerIsCurrent && generationMatches && !stopWasExpected

    /** Compose the exit reason. Priority: thrown exception
     *  (startLoop throws on any real failure) > config
     *  defect > CoreInit error > error lines from the core
     *  log file > "Core stopped" status > log-file state
     *  (missing / empty / lines-but-no-error). The short
     *  form NEVER comes back as a bare "core exited":
     *  when nothing else is known it still says what IS
     *  known (uptime, status lines, log-file state).
     *
     *  @param startedAtMs elapsedRealtime when startLoop
     *    returned nil (0 = the core never got that far).
     *  @param nowMs elapsedRealtime at failure time.
     *  @param logFileExists null when the log file was
     *    never set up (no prepare call) — distinct from
     *    "set up but the core never wrote it". */
    fun describeExit(
        thrown: Throwable? = null,
        initError: String? = null,
        configError: String? = null,
        logFile: File? = null,
        logFileExists: Boolean? = null,
        statusLines: List<String> = emptyList(),
        startedAtMs: Long = 0L,
        nowMs: Long = 0L,
    ): ExitReason {
        val uptime = uptimeText(startedAtMs, nowMs)
        val uptimeSuffix = if (uptime.isEmpty()) "" else " $uptime"
        val tail = tailOfFile(logFile)
        val total = totalLinesOfFile(logFile)
        val reasonLines = pickReasonLines(tail)
        val fileState = when {
            logFile == null -> "no log file set up"
            logFileExists == false -> "log file missing"
            total == 0 -> "core log empty (0 lines)"
            else -> "core log $total lines, no error line"
        }
        val detail = if (reasonLines.isNotEmpty()) reasonLines.joinToString(" | ") else null
        if (thrown != null) {
            val msg = (thrown.message ?: thrown.javaClass.simpleName).trim()
            return ExitReason(capShort("core failed: $msg"), detail)
        }
        if (!configError.isNullOrBlank()) {
            return ExitReason(capShort("config invalid: ${configError.trim()}"), detail)
        }
        if (!initError.isNullOrBlank()) {
            return ExitReason(capShort("core init failed: ${initError.trim()}"), detail)
        }
        if (reasonLines.isNotEmpty() && tail.any { line ->
                REASON_KEYWORDS.any { line.lowercase().contains(it) }
            }) {
            return ExitReason(
                capShort("core exited$uptimeSuffix: ${reasonLines.first()}"),
                if (reasonLines.size > 1) reasonLines.joinToString(" | ") else null,
            )
        }
        if (statusLines.any { it.contains(STATUS_STOPPED) }) {
            val d = detail ?: "status: Core stopped; $fileState"
            return ExitReason(capShort("core stopped$uptimeSuffix ($fileState)"), d)
        }
        if (statusLines.any { it.contains(STATUS_STARTED) }) {
            return ExitReason(
                capShort("core exited$uptimeSuffix (started OK; $fileState)"),
                detail,
            )
        }
        return ExitReason(capShort("core exited$uptimeSuffix ($fileState)"), detail)
    }

    /** True only for the bare, useless verdict — the one
     *  string this item exists to eliminate. */
    fun isBare(reason: String): Boolean = reason.trim() == "core exited"
}
