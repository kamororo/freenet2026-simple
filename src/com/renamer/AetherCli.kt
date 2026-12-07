package com.renamer

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 1.55 — EXACT COPY of Asha's driving of the aether engine.
 *  Source: Asha Scanner, app/src/main/java/com/ahoura/
 *  asha_scanner_ip/core/aether/AetherCliProcessManager.kt
 *  + AetherCliConfig.kt, driving CluvexStudio/Aether v2.4.0
 *  (tag v2.4.0, commit d58f9d5 — the rebuild is checked
 *  out AT the tag; AGPL-3.0, see assets/agpl-3.0.txt).
 *
 *  Asha's scanner runs the engine as a STANDALONE PROCESS
 *  (the same exec-pattern as libxray): the CLI's session
 *  loop (lib.rs run_with → run_masque) owns hunt / verify /
 *  establish / reconnect, and the app only watches the
 *  SOCKS port and the log lines. Our 1.50–1.54 driving
 *  called the FFI tunnel_start ONCE per attempt (no
 *  session, no hunt, no reconnect) — that is what this
 *  file replaces. The FFI path is gone; the engine is
 *  driven ONLY through this process manager now.
 *
 *  What is copied verbatim (adapted only for package,
 *  ports and our identity paths):
 *  - binary from nativeLibraryDir ("libaether_v24.so"),
 *    stdin closed immediately so the CLI never blocks
 *    on an interactive prompt (select_masque_transport
 *    also returns at once because --peer sets
 *    AETHER_PEER and --h2/--h3 sets AETHER_MASQUE_HTTP2);
 *  - env HOME / TMPDIR / AETHER_CONFIG /
 *    AETHER_MASQUE_CONFIG / AETHER_WG_CONFIG / SSL_CERT_DIR;
 *  - args: --bind 127.0.0.1:<port> --protocol masque
 *    --log-level info [--peer <ip>:<port>] [--masque-sni
 *    www.cloudflare.com] [--h2], plus "-4" when no
 *    IP-version flag (1.56: exactly Asha's scanner
 *    invocation — see buildMasqueArgs);
 *  - wait up to 35s for the SOCKS port to actually
 *    SERVE (a SOCKS5 handshake + CONNECT through it —
 *    a bare TCP connect is NOT enough: the CLI binds
 *    its listener at startup, before any tunnel
 *    exists); on exit, fail with the last 12 output
 *    lines.
 *  - the "selected MASQUE gateway <ip>:<port>" log
 *    matcher (2.4.0 public line: "[+] selected MASQUE
 *    gateway <ip>:<port> (rtt …)").
 *
 *  What differs from Asha, and why:
 *  - SOCKS ports are ours (session 1819, probes 1820+)
 *    because the TUN→SOCKS Xray config already points
 *    at 1819 (VpnConfigBuilder.buildAetherTun).
 *  - identity paths are ours (filesDir/aether/…): the
 *    CLI reads the SAME aether-masque.toml that
 *    AetherBridge.ensureIdentityFile writes, via
 *    AETHER_MASQUE_CONFIG (lib.rs masque_config_path
 *    uses the env var directly when set).
 *  - the Asha env block (startup/validate secs,
 *    fragments, camo, large windows, socket tuning,
 *    speed pick, QUIC tuned) is set in the CHILD env,
 *    not process-globally — the FFI path needed it
 *    global, the CLI child does not.
 *  - AETHER_API_ADDRESS=<enrollIp>:443 is the safety
 *    net for the engine's own API calls (2.4.0 reads
 *    AETHER_API_ADDRESS, account.rs:441) — our Kotlin
 *    registration already ran, so the engine should
 *    never call the API; if it ever does, it goes to
 *    a clean IP, never to DNS of the API hostname.
 *  - binary fallback: if the .so in nativeLibraryDir
 *    is not executable on this device, it is copied to
 *    filesDir/aether-bin/ and chmod +x there (Asha
 *    fails in that case; the copy keeps the same
 *    binary and the same behaviour).
 *
 *  CORRECTION (research report §3.10): there is NO
 *  automatic H3→H2 fallback inside the core in either
 *  version — the carrier is fixed per run by the --h2/
 *  --h3 flag. The ladder (H2 first, then H3 — 1.5)
 *  lives in the Kotlin callers, exactly like Asha's
 *  app level.
 *
 *  Threading: start() blocks (up to socksWaitMs).
 *  Call ONLY from worker threads — never the UI thread. */
object AetherCli {

    private const val TAG = "AetherCli"
    const val BINARY_NAME = "libaether_v24.so"
    /** The engine version this binary was built from. */
    const val CLI_VERSION = "2.4.0"
    /** Asha's SOCKS wait (AetherCliProcessManager). */
    const val SOCKS_WAIT_MS = 35_000L
    /** SOCKS wait for a probe attempt (the probe's own
     *  real-traffic check follows, so a shorter wait
     *  keeps the round-robin moving). */
    const val PROBE_SOCKS_WAIT_MS = 20_000L
    /** SOCKS wait for an H3 probe attempt (1.5): H3
     *  either answers fast on this network or never —
     *  the 2026-12-04 log burned exactly 15.0s on an
     *  H3 data-plane validation that never came, before
     *  H2 won the same gateway in ~6s. 8s; H2 keeps
     *  the 20s wait above. (The binary's own inner
     *  validation budget, AETHER_MASQUE_VALIDATE_SECS
     *  = 15 in childEnvFor, is NOT changed — this cap
     *  is our wait for SOCKS to serve, and it is what
     *  stops us paying the full 15s.) */
    const val H3_PROBE_SOCKS_WAIT_MS = 8_000L
    /** 1.5 — the binary's internal retry cap: abort
     *  the SOCKS wait once the engine has printed its
     *  "retrying last known-good gateway" line this
     *  many times without SOCKS serving (see the wait
     *  loop in start()). */
    const val MAX_KNOWN_GOOD_RETRIES = 2
    /** SOCKS wait for a GOOL probe attempt (1.61): the
     *  engine's inner WireGuard validation takes 15s
     *  per attempt and retries once internally, so the
     *  20s probe wait expired mid-second-attempt on
     *  device ("verify timeout" at 15s, attempt 2
     *  started, our wait gone). 45s lets the second
     *  inner attempt finish; the GOOL rung deadline
     *  still bounds the rung (20% of Stage B). */
    const val GOOL_PROBE_SOCKS_WAIT_MS = 45_000L
    /** v1.12 — the wait loop's per-poll SOCKS probe
     *  timeout. The loop calls socksReady() once per
     *  iteration and only re-checks the deterministic-
     *  failure flags (400, TLS certificate-unknown)
     *  after it returns — with the old 1500ms probe
     *  the loop could sit inside socksReady for 1.5s
     *  after the engine had already printed its
     *  refusal, then pay the 500ms sleep and the 800ms
     *  log-thread join before destroying the process
     *  (jhS4: ~2.7–2.9s from a 400 line to the
     *  attempt's failure line). 500ms is plenty for a
     *  localhost greeting; a slow-but-serving SOCKS is
     *  simply caught on the next poll, well inside the
     *  wait. The other socksReady callers (the
     *  session/verify checks) keep their own timeouts. */
    const val WAIT_LOOP_SOCKS_PROBE_TIMEOUT_MS = 500

    private val running = AtomicBoolean(false)

    @Volatile
    private var process: Process? = null

    /** 2.17 (Item B) — which identity the running CLI belongs to
     *  ("main" for the WG section's free WARP, "reviver" for the
     *  reviver engine, "scanner" for the scanner probe): the ONE
     *  CLI process is shared, so the free-warp row must know
     *  WHOSE session is alive, not just that one is. Set at the
     *  start() claim, cleared wherever the process is dropped
     *  (takeProcess / stopIfGeneration / the stale-claim branch). */
    @Volatile
    private var identityTagClaimed: String? = null

    /** Whose CLI is running, if any — the identity the claim
     *  recorded, not a guess from ports or files. Null when no
     *  CLI is claimed. */
    val currentIdentityTag: String?
        get() = identityTagClaimed

    /** 2.19 (ITEM 7) — which SOCKS port the claimed CLI
     *  serves on (1819 = the session port, 1820+ = probe
     *  ports). The reviver must never mistake a warm probe
     *  session for the user's live WARP: the user's live
     *  session is exactly "main" on the session port
     *  (see WarpSeparationPure.ownWarpSessionAlive). */
    @Volatile
    private var currentSocksPortClaimed: Int? = null

    /** The SOCKS port the running CLI serves on, if any. */
    val currentSocksPort: Int?
        get() = currentSocksPortClaimed

    @Volatile
    private var logThread: Thread? = null

    /** 2.01 — the start/stop race fix. The old code held
     *  @Synchronized on start() through the whole SOCKS
     *  wait loop (up to 35s) AND on stop(): a main-
     *  thread stopAll -> stop() blocked behind a
     *  start() in flight, and a stale probe's start()
     *  could kill a newer session (or a stop could kill
     *  a newer start). Now the wait loop holds NO lock:
     *  [cliLock] guards ONLY the short process-field
     *  snapshot/assign, [generation] (bumped by every
     *  start() and stop()) tells every in-flight wait
     *  and log thread whether it still owns the
     *  process, and the destroy (up to 3s waitFor)
     *  always runs OUTSIDE the lock. stop() can never
     *  block on a start, and a start can never destroy
     *  a newer process.
     *  2.25 (W2-M2 / S2-L1) — [spawnLock] guards the
     *  spawn SEQUENCE (guard → generation bump →
     *  destroy the old process → port check → binary
     *  → spawn → claim) as one unit, so two concurrent
     *  starts can never interleave a destroy / bind /
     *  claim and steal each other's SOCKS verdicts.
     *  The SOCKS wait stays OUTSIDE it, and stop()
     *  never takes it — so a stop can never block
     *  behind a spawn, and a spawn can never destroy
     *  a newer process (the generation check at claim
     *  still applies). */
    private val cliLock = Any()
    private val spawnLock = Any()
    private val generation = AtomicInteger(0)

    /** The current generation, read-only: [start] claims
     *  generation+1, [stop] bumps it, [stopOwned] bumps it
     *  only for its own generation. Owners (AetherBridge)
     *  snapshot this to scope their stops — a stop scoped to
     *  a stale generation is a no-op instead of killing a
     *  newer session's SOCKS wait. */
    val currentGeneration: Int get() = generation.get()

    /** Snapshot + clear the current process under the
     *  short lock. The caller destroys the snapshot
     *  OUTSIDE the lock. */
    private fun takeProcess(): Process? = synchronized(cliLock) {
        val p = process
        process = null
        running.set(false)
        logThread = null
        identityTagClaimed = null
        currentSocksPortClaimed = null
        p
    }

    /** Destroy a snapshotted process (up to 3s for a
     *  clean exit, then forcible). Never call while
     *  holding [cliLock]. */
    private fun destroyProc(p: Process?) {
        p?.let { proc ->
            try {
                proc.destroy()
                if (!proc.waitFor(3, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                    // 2.25 (W2-L3) — a forcibly-destroyed
                    // process may still hold its SOCKS port
                    // for a moment: give it up to 2s to
                    // actually exit before the caller runs its
                    // pre-bind occupancy check, or the check
                    // sees the dying process's listener and
                    // fails fast on a port that was about to
                    // free.
                    runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
                }
            } catch (_: Exception) {
            }
        }
    }

    /** Stop the process ONLY when it still belongs to
     *  [gen] (a newer start/stop already owns it
     *  otherwise). The check-and-snapshot is atomic
     *  under [cliLock], so a newer process can never
     *  be destroyed here. No generation bump: the
     *  caller is cleaning up its OWN failed start. */
    private fun stopIfGeneration(gen: Int) {
        val p = synchronized(cliLock) {
            if (generation.get() != gen) null else {
                val cur = process
                process = null
                running.set(false)
                logThread = null
                identityTagClaimed = null
                currentSocksPortClaimed = null
                cur
            }
        }
        destroyProc(p)
    }

    @Volatile
    var lastError: String = ""
        private set

    /** The gateway the session loop actually selected,
     *  "ip:port" — from the engine's own log line
     *  "[+] selected MASQUE gateway <ip>:<port> …".
     *  Empty when the loop has not selected one yet
     *  (e.g. still hunting). Cleared on every start(). */
    @Volatile
    var lastSelectedEndpoint: String = ""
        private set

    /** 1.61 — a gateway answering "connect-ip status:
     *  400" refuses MASQUE outright, yet the engine's
     *  session loop retries the SAME dead gateway ~8
     *  times (~2.5s each, ~25s total) before start()
     *  gives up — the 1.60 run covered only 7 of 16
     *  gateways before the deadline. The log thread
     *  sets this flag on the first 400 line; start()'s
     *  wait loop aborts early on it, so a 400 gateway
     *  costs ~2–3s. Reset on every start(), like
     *  lastError. */
    @Volatile
    var sawConnectIp400: Boolean = false
        private set

    /** 1.61 — the 400 detector, pure (JVM-testable):
     *  true only for the engine's own "connect-ip
     *  status: 400" line. A 200/204 line, a scan line
     *  or any other line is not a 400. */
    internal fun isConnectIp400(line: String): Boolean =
        line.contains("connect-ip status: 400")

    /** v1.12 — a gateway answering
     *  "SSLV3_ALERT_CERTIFICATE_UNKNOWN" rejects the
     *  TLS handshake deterministically: the edge's
     *  certificate is unknown to the engine for THIS
     *  gateway, and retrying the same gateway cannot
     *  change that. jhS4: H2 on 162.159.197.250 failed
     *  on it THREE times in one attempt (16:02:19.81,
     *  16:02:22.82, 16:02:25.81 — the engine's own
     *  last-known-good retries, 2s apart), ~6.4s for
     *  the leg, aborted only by the
     *  MAX_KNOWN_GOOD_RETRIES cap. The log thread sets
     *  this flag on the first such line; start()'s wait
     *  loop aborts on it exactly like the 400 flag.
     *  Reset on every start(), like sawConnectIp400.
     *  (AetherBridge records a 400 refusal for the rest
     *  of the connect off sawConnectIp400; the same
     *  treatment for this flag — skip the gateway for
     *  the rest of the connect — is a one-line change
     *  there, see the v1.12 handoff.) */
    @Volatile
    var sawTlsCertUnknown: Boolean = false
        private set

    /** v1.12 — the TLS-rejection detector, pure
     *  (JVM-testable): true only for the engine's own
     *  SSLV3 alert line. A 400 line, a 200 line or any
     *  other line is not one. */
    internal fun isTlsCertUnknown(line: String): Boolean =
        line.contains("SSLV3_ALERT_CERTIFICATE_UNKNOWN")

    /** 1.5 — how many "retrying last known-good
     *  gateway" lines THIS start has printed (reset
     *  on every start(), like sawConnectIp400). A
     *  dedicated counter, NOT a count over
     *  recentOutput: recentOutput keeps only the last
     *  12 lines, and one retry cycle prints ~11 lines
     *  (retrying / obfuscation / forced peer / edge /
     *  transport / tcp / tls / flow control /
     *  connect-ip / tunnel ended), so a count over it
     *  would slide away and the cap might never fire.
     *  The log thread increments it; start()'s wait
     *  loop reads it. */
    @Volatile
    var knownGoodRetryCount: Int = 0
        private set

    /** 1.5 — the engine's internal-retry line, pure
     *  (JVM-testable): true only for "retrying last
     *  known-good gateway". */
    internal fun isKnownGoodRetry(line: String): Boolean =
        line.contains("retrying last known-good gateway")

    /** IP part of [lastSelectedEndpoint], or "". */
    val lastSelectedGatewayIp: String
        get() = lastSelectedEndpoint.substringBefore(":").trim()

    /** Last log lines the CLI printed — the reason it
     *  refused a flag/config, or died. */
    private val recentOutput = ArrayDeque<String>()

    private val masqueGatewayRegex = Regex("""selected MASQUE gateway (\S+)""")

    /** The gateway the engine selected, from one log
     *  line ("[+] selected MASQUE gateway <ip>:<port>
     *  (rtt …)"), or null. Internal for the JVM test. */
    internal fun parseSelectedGateway(line: String): String? =
        masqueGatewayRegex.find(line)?.groupValues?.getOrNull(1)

    private val goolReadyRegex = Regex("""gool ready: masque (\S+) carries wireguard""")

    /** 1.58 — the outer gateway of a GOOL (WOM)
     *  tunnel, from the engine's own line ("[+]
     *  gool ready: masque <ip>:<port> carries
     *  wireguard <inner>"), or null. Internal for
     *  the JVM test. */
    internal fun parseGoolReady(line: String): String? =
        goolReadyRegex.find(line)?.groupValues?.getOrNull(1)

    /** 1.59 — the edge the engine is dialling, from
     *  its own line ("[+] using cloudflare edge
     *  <ip>:<port>"). In a --scan run this is the
     *  gateway the hunt is currently trying; the
     *  "selected MASQUE gateway" line (above) is the
     *  final selection and wins over it. Cleared on
     *  every start(). */
    @Volatile
    var lastScanEdge: String = ""
        private set

    private val scanEdgeRegex = Regex("""using cloudflare edge (\S+)""")

    /** The edge IP from one log line, or null.
     *  Internal for the JVM test. */
    internal fun parseScanEdge(line: String): String? =
        scanEdgeRegex.find(line)?.groupValues?.getOrNull(1)?.substringBefore(":")?.trim()

    private fun noteOutput(line: String) {
        synchronized(recentOutput) {
            recentOutput.addLast(line)
            while (recentOutput.size > 12) recentOutput.removeFirst()
        }
    }

    private fun recentOutputText(): String =
        synchronized(recentOutput) { recentOutput.joinToString(" | ").take(400) }

    val isRunning: Boolean
        get() = running.get() && process?.isAlive == true

    /** 2.16 — the two halves of [isRunning], separately, for the
     *  per-input [warp-diag] fields (cliFlag / cliProc). The row never
     *  reads these directly; they exist so the next device log names
     *  which half lied when the combined value disagrees with the
     *  serving SOCKS port. [isFlagSet] is the claim flag (set at the
     *  start() claim, cleared by takeProcess / stopIfGeneration / the
     *  stale-claim branch); [isProcessAlive] is the tracked Process
     *  object itself. */
    val isFlagSet: Boolean
        get() = running.get()

    val isProcessAlive: Boolean
        get() = process?.isAlive == true

    /** The CLI binary: nativeLibraryDir first (Asha),
     *  filesDir/aether-bin/ copy as fallback when the
     *  extracted .so is not executable. Returns null
     *  when neither works, with [lastError] set. */
    private fun binary(ctx: Context): File? {
        val libDir = File(ctx.applicationInfo.nativeLibraryDir, BINARY_NAME)
        if (libDir.exists() && libDir.canExecute()) return libDir
        if (libDir.exists()) {
            // Not executable where the installer put it —
            // copy to our own dir and chmod +x (same bytes).
            try {
                val dir = File(ctx.filesDir, "aether-bin").apply { mkdirs() }
                val copy = File(dir, BINARY_NAME)
                if (!copy.exists() || copy.length() != libDir.length()) {
                    libDir.copyTo(copy, overwrite = true)
                }
                copy.setExecutable(true, true)
                if (copy.canExecute()) {
                    Log.i(TAG, "using copied binary at ${copy.absolutePath}")
                    return copy
                }
            } catch (e: Exception) {
                lastError = "Aether v2.4 binary copy failed: ${e.message}"
                Log.e(TAG, lastError, e)
                return null
            }
            lastError = "Aether v2.4 binary is not executable"
            Log.e(TAG, lastError)
            return null
        }
        lastError = "Aether v2.4 binary missing at ${libDir.absolutePath}"
        Log.e(TAG, lastError)
        return null
    }

    /** Build the MASQUE CLI arguments — EXACTLY Asha's
     *  scanner invocation (AetherCliConfig.buildArgs,
     *  masque only, with a forced peer; AshaVpnService
     *  .kt:489):
     *  --bind 127.0.0.1:<socksPort> --protocol masque
     *  --log-level info --peer <ip>:<port>
     *  --masque-sni www.cloudflare.com [--h2].
     *  1.56 — three 1.55 divergences removed, each
     *  verified against the clone + the 2.4.0 source:
     *  - NO --quick-reconnect: Asha passes it ONLY
     *    with --scan, never with a forced peer
     *    (buildArgs adds it inside the scan branch
     *    only); and in the core it is a no-op with a
     *    forced peer anyway (lib.rs
     *    want_quick_reconnect is consulted only when
     *    forced.is_none(); the "retrying last
     *    known-good" line is the loop's own
     *    last_good_peer retry, independent of the
     *    flag).
     *  - NO --h3: Asha passes no carrier flag for H3
     *    (the default); --h3 only sets
     *    AETHER_MASQUE_HTTP2=0, which is the default
     *    already. H2 is the only carrier flag.
     *  - NO --ech: AetherCliConfig has no ech field
     *    and Asha's scanner passes none (the PoW's
     *    ECH is the Guard/FFI path, not the scanner;
     *    our 1.55 device run had ECH off too — the
     *    Kotlin DoH fetch never returned a key — so
     *    this changes no observed device behaviour
     *    and removes a divergence). P2 if H2 still
     *    fails on device: --ech auto on H2 runs
     *    (the core's own lookup), for PoW parity. */
    /** v1.6 — an IPv6 gateway must be bracketed in `--peer`
     *  (`[2606:4700:d1::a29f:c101]:443`): passed bare, the CLI
     *  reads the trailing `:443` as part of the address and dies
     *  with `bad peer address 2606:4700:d1::a29f:c101:443`
     *  (device log bHNk — the exit path's WARP leg wasted a
     *  gateway on it). IPv4 is unchanged. */
    fun peerHostPort(ip: String, port: Int): String =
        if (ip.contains(":")) "[$ip]:$port" else "$ip:$port"

    /** v1.32 — the MASQUE TLS server name every dial sends (H2 AND H3:
     *  aether's --masque-sni covers both ClientHellos; the CONNECT
     *  :authority stays cloudflareaccess.com). Set per network by
     *  WarpDial (the remembered or freshly scanned pair) before a connect
     *  or a build; the default is aether's own. Log TJsa: every dial sent
     *  www.cloudflare.com and IPv4 gateways answered connect-ip 400. */
    @Volatile var dialSni: String = WarpSniPure.DEFAULT_SNI

    /** v1.32 — an IPv6 peer needs "-6" (aether: "scan/connect over IPv6
     *  only"); start() appends "-4" whenever no IP-version flag is given,
     *  which made every IPv6 gateway undialable before. */
    fun ipVersionArgs(gatewayIp: String): List<String> =
        if (gatewayIp.contains(":")) listOf("-6") else emptyList()

    fun buildMasqueArgs(
        socksPort: Int,
        gatewayIp: String,
        gatewayPort: Int,
        h2: Boolean,
        sni: String = dialSni
    ): List<String> {
        require(socksPort in 1024..65535) { "SOCKS port out of range" }
        val useSni = if (WarpSniPure.isValidSni(sni)) sni.trim().lowercase() else WarpSniPure.DEFAULT_SNI
        val args = mutableListOf(
            "--bind", "127.0.0.1:$socksPort",
            "--protocol", "masque",
            "--log-level", "info",
            "--peer", peerHostPort(gatewayIp, gatewayPort),
            "--masque-sni", useSni
        )
        if (h2) args += "--h2"
        args += ipVersionArgs(gatewayIp)
        return args
    }

    /** 1.59 — the --scan CLI arguments (SharedScanner's
     *  background sweep): drive the engine's OWN scan
     *  instead of forcing a peer — EXACTLY Asha's
     *  scanner invocation (AetherCliConfig.buildArgs,
     *  scan branch; AshaVpnService.kt:489):
     *  --bind 127.0.0.1:<socksPort> --protocol masque
     *  --log-level info --scan <mode> [--quick-reconnect]
     *  --masque-sni www.cloudflare.com.
     *  --quick-reconnect is passed ONLY here (Asha
     *  passes it only with --scan, never with a forced
     *  peer — 1.56). The mode is one of the CLI's own
     *  (cli.rs:101): turbo | balanced | thorough |
     *  verified | ironclad; "balanced" is Asha's
     *  auto-scan default, "turbo" stops at the first
     *  candidate that answers (cli.rs:102). */
    fun buildScanArgs(
        socksPort: Int,
        scanMode: String,
        quickReconnect: Boolean
    ): List<String> {
        require(socksPort in 1024..65535) { "SOCKS port out of range" }
        require(scanMode in setOf("turbo", "balanced", "thorough", "verified", "ironclad")) {
            "Unknown scan mode: $scanMode"
        }
        val args = mutableListOf(
            "--bind", "127.0.0.1:$socksPort",
            "--protocol", "masque",
            "--log-level", "info",
            "--scan", scanMode
        )
        if (quickReconnect) args += "--quick-reconnect"
        args += "--masque-sni"
        args += if (WarpSniPure.isValidSni(dialSni)) dialSni.trim().lowercase() else WarpSniPure.DEFAULT_SNI
        return args
    }

    /** 1.58 — the GOOL (WOM: WireGuard-in-MASQUE)
     *  CLI arguments — Asha's WOM, NOT Asha's
     *  scanner "gool": the scanner's --gool-classic
     *  is WG-in-WG (UDP both hops, dead on MCI like
     *  H3 and direct WG); the non-classic --protocol
     *  gool carries the inner WireGuard inside the
     *  outer MASQUE stream, so no raw UDP ever
     *  touches the user network (lib.rs
     *  needs_udp_to_warp=false for WarpInWarp
     *  non-classic). Args mirror buildMasqueArgs:
     *  --bind 127.0.0.1:<socksPort> --protocol gool
     *  --log-level info --peer <ip>:<port>
     *  --masque-sni www.cloudflare.com [--h2]
     *  [--gool-peer <innerIp>:2408].
     *  H2-only on MCI (the outer that is proven on
     *  this network); H3 is the caller's fallback,
     *  never first. NO --gool-classic, NO --scan,
     *  NO --quick-reconnect. The inner peer is the
     *  gool identity's assigned endpoint (or
     *  engage.cloudflareclient.com:2408); the engine
     *  derives the inner identity file itself as the
     *  sibling of AETHER_MASQUE_CONFIG
     *  (aether-masque-gool.toml, lib.rs:955-958). */
    fun buildGoolArgs(
        socksPort: Int,
        gatewayIp: String,
        gatewayPort: Int,
        h2: Boolean,
        goolPeer: String?,
        sni: String = dialSni
    ): List<String> {
        require(socksPort in 1024..65535) { "SOCKS port out of range" }
        val useSni = if (WarpSniPure.isValidSni(sni)) sni.trim().lowercase() else WarpSniPure.DEFAULT_SNI
        val args = mutableListOf(
            "--bind", "127.0.0.1:$socksPort",
            "--protocol", "gool",
            "--log-level", "info",
            "--peer", peerHostPort(gatewayIp, gatewayPort),
            "--masque-sni", useSni
        )
        if (h2) args += "--h2"
        args += ipVersionArgs(gatewayIp)
        val inner = goolPeer?.trim().orEmpty()
        if (inner.isNotBlank()) {
            args += "--gool-peer"
            args += inner
        }
        return args
    }

    /** Child-process environment (Asha's manager +
     *  the Asha env block, in child-env form). The
     *  carrier flags (--h2/--h3, --peer) are args, not
     *  env — AETHER_MASQUE_HTTP2 / AETHER_PEER are
     *  explicitly removed from the inherited env so a
     *  stale value from our process can never leak in.
     *  1.57 — the two fragment envs are gated on
     *  [fragmentOn] (AshaCarrier, ported from Asha):
     *  "1" only for a determined non-MCI carrier;
     *  null (unset — the core default, OFF) on MCI or
     *  an undetermined carrier. Asha's scanner unsets
     *  both on MCI because its H2 ClientHello must go
     *  out unfragmented there; our 1.56 build set both
     *  to "1" unconditionally, and the 1.56 device log
     *  proves ours fragmented (size=8..16
     *  delay=2..10ms) while the H2 TLS handshake then
     *  never completed. Pure (takes explicit dirs +
     *  enroll IP + the gate) so the JVM test can check
     *  it without an Android Context. */
    fun childEnvFor(filesDir: File, cacheDir: File, enrollIp: String, fragmentOn: Boolean, masqueConfigFile: String = "aether-masque.toml"): Map<String, String?> {
        val aetherDir = File(filesDir, "aether")
        val certDirs = listOf(
            "/apex/com.android.conscrypt/cacerts",
            "/system/etc/security/cacerts"
        ).filter { File(it).isDirectory }
        return mapOf(
            "HOME" to filesDir.absolutePath,
            "TMPDIR" to cacheDir.absolutePath,
            "AETHER_CONFIG" to File(aetherDir, "aether.toml").absolutePath,
            // 2.00: which identity file the engine reads.
            // Default is the visible free-WARP file; a
            // reviver run passes its own file (see
            // AetherIdentityToml.REVIVER_MASQUE_FILE_NAME)
            // so the reviver's CLI runs never read (or
            // overwrite) the visible identity — and the
            // GOOL sibling is derived from THIS path by
            // the engine (lib.rs:955-958), so the reviver
            // GOOL file follows automatically.
            "AETHER_MASQUE_CONFIG" to File(aetherDir, masqueConfigFile).absolutePath,
            "AETHER_WG_CONFIG" to File(aetherDir, "aether.toml").absolutePath,
            "SSL_CERT_DIR" to if (certDirs.isNotEmpty()) certDirs.joinToString(":") else null,
            // Safety net for the engine's own API calls
            // (2.4.0 account.rs:441 reads this): a clean
            // IP, never the API hostname's DNS.
            "AETHER_API_ADDRESS" to "$enrollIp:443",
            // Asha's env block (Guard, per run):
            "AETHER_MASQUE_STARTUP_SECS" to "35",
            "AETHER_MASQUE_VALIDATE_SECS" to "15",
            "AETHER_WG_VALIDATE_SECS" to "15",
            // v1.8 (Freeport item 10, stock form): the WG
            // stale timeout is 10 s in stock aether 2.4.0
            // and Freeport's patch raised the default to
            // 30 — but the stock binary already reads this
            // env var, so no patch is needed: set it to 30
            // for every CLI child. A longer stale window
            // keeps an idle WG leg alive instead of
            // tearing it down mid-session.
            "AETHER_WG_STALE_SECS" to FreeportPure.AETHER_WG_STALE_SECS,
            // 1.57 — MCI-gated (see the header): null
            // means start() removes the key, exactly
            // Asha's unsetenv.
            "AETHER_MASQUE_H2_FRAGMENT" to if (fragmentOn) "1" else null,
            "AETHER_API_FRAGMENT" to if (fragmentOn) "1" else null,
            "AETHER_API_CAMO" to "1",
            "AETHER_MASQUE_H2_LARGE_WINDOWS" to "1",
            "AETHER_MASQUE_H2_SOCKET_TUNING" to "1",
            "AETHER_MASQUE_H2_SPEED_PICK" to "1",
            "AETHER_QUIC_TUNED" to "1",
            // Carrier is carried by flags, never env:
            "AETHER_MASQUE_HTTP2" to null,
            "AETHER_PEER" to null
        )
    }

    fun childEnv(ctx: Context, enrollIp: String, masqueConfigFile: String = "aether-masque.toml"): Map<String, String?> {
        // 1.57 — the carrier is read here, once per
        // session start; an undetermined carrier falls
        // back to "unknown", which keeps the fragment
        // envs UNSET (AshaCarrier.fragmentOnForCarrier).
        val carrier = runCatching { AshaCarrier.carrierClass(ctx) }.getOrDefault("unknown")
        return childEnvFor(ctx.filesDir, ctx.cacheDir, enrollIp,
            AshaCarrier.fragmentOnForCarrier(carrier), masqueConfigFile)
    }

    /** Start the CLI session loop and wait until its
     *  SOCKS listener answers (or the process dies, or
     *  [socksWaitMs] passes). Any previous session is
     *  stopped first. Returns true when the SOCKS port
     *  answers — a bound port means the tunnel is
     *  ready (Asha). [onOutput] gets every stdout
     *  line (the [warp] log writer in our app).
     *
     *  2.01 — this function holds NO lock while waiting:
     *  the old @Synchronized start() blocked every
     *  stop() behind its up-to-35s SOCKS wait. A stop
     *  (or a newer start) during the wait only bumps
     *  the generation, and this wait aborts at once
     *  instead of destroying the newer process. */
    fun start(
        ctx: Context,
        args: List<String>,
        socksPort: Int,
        socksWaitMs: Long = SOCKS_WAIT_MS,
        enrollIp: String = "162.159.192.1",
        onOutput: ((String) -> Unit)? = null,
        // 2.00: which identity TOML the engine reads
        // (AETHER_MASQUE_CONFIG). Default is the visible
        // free-WARP file; the reviver passes its own file
        // so its CLI runs use the reviver identity only.
        masqueConfigFile: String = "aether-masque.toml",
        // 2.17 (Item B): which identity this CLI run belongs
        // to ("main" / "reviver" / "scanner") — recorded at
        // the claim so the free-warp row can tell whose
        // session is alive. The TOML file already selects
        // the identity's keys; this names it for readers.
        identityTag: String = "main",
        // 2.25 (W2-M2 / S2-L1) — an optional pre-spawn guard,
        // evaluated INSIDE the spawn lock before the generation
        // bump: a fetch probe (or scanner) that starts while a
        // session start is in flight refuses here instead of
        // racing it to the same SOCKS port and producing the
        // "stale generation" failure. A session start passes no
        // guard (it IS the session). Connect wins over fetch:
        // the session starts, the probe retries later.
        spawnGuard: (() -> Boolean)? = null
    ): Boolean {
        // 2.25 (W2-M2 / S2-L1) — the spawn sequence (guard →
        // generation bump → destroy the old process → port
        // check → binary → spawn → claim) runs under ONE lock,
        // so two concurrent starts can never interleave a
        // destroy / bind / claim and steal each other's SOCKS
        // verdicts. The SOCKS wait below stays OUTSIDE the
        // lock. Every early return inside is a non-local return
        // from start() (synchronized is inline), so the failure
        // paths read unchanged; the block hands the claimed
        // generation + process to the wait below.
        val (myGen, proc) = synchronized(spawnLock) {
            if (spawnGuard?.invoke() == false) {
                lastError = "Aether v2.4 start refused: a session start is already in flight"
                return false
            }
            // 2.01 — claim this generation FIRST: any
            // stop() or newer start() bumps the counter,
            // and every step below checks it.
            val myGen = generation.incrementAndGet()
        // 2.26 (W3-L3) — the previous session is stopped
        // BEFORE the new process is built (the port must be
        // free), INSIDE the spawn lock: holding it while the
        // old process dies means no concurrent start can
        // interleave and steal the port. (The old "OUTSIDE
        // any lock" note was stale — this block closes at the
        // `myGen to spawned` below.) Only the SOCKS wait
        // below runs outside the lock.
        destroyProc(takeProcess())
        lastError = ""
        sawConnectIp400 = false
        sawTlsCertUnknown = false
        knownGoodRetryCount = 0
        // 2.24 — PRE-BIND occupancy check: the old
        // process is dead, so NOTHING may listen on
        // our SOCKS port now. If something still does
        // (a stale warm session another path adopted,
        // a leaked lane process, a foreign listener),
        // fail FAST instead of starting a process
        // whose SOCKS verdicts could be STOLEN: the
        // 2026-12-02 device log proved a GOOL "win"
        // in 537ms whose 204 went through the warm
        // AETHER session still listening on 1820
        // while the GOOL process itself had died on
        // the bind error — the inner WG never ran.
        // A bare TCP connect is enough here (any
        // listener at all is already wrong); the
        // real SOCKS verdict still happens below.
        if (portOccupied(socksPort)) {
            lastError = "Aether v2.4 cannot bind SOCKS port $socksPort: already in use by another process"
            return false
        }
        // The binary copy (when the .so is not
        // executable where the installer put it) is
        // guarded by the short lock so two concurrent
        // starts can never copy over each other.
        val bin = synchronized(cliLock) { binary(ctx) } ?: return false
        synchronized(recentOutput) { recentOutput.clear() }
        lastSelectedEndpoint = ""
        lastScanEdge = ""

        val effectiveArgs = if (args.none { it == "-4" || it == "-6" || it == "--ip" }) {
            args + "-4"
        } else {
            args
        }

        val builder = ProcessBuilder(listOf(bin.absolutePath) + effectiveArgs)
        builder.directory(ctx.filesDir)
        builder.redirectErrorStream(true)
        val env = builder.environment()
        for ((k, v) in childEnv(ctx, enrollIp, masqueConfigFile)) {
            if (v == null) env.remove(k) else env[k] = v
        }

        val spawned = try {
            builder.start().apply {
                // Immediately close stdin so the CLI NEVER
                // blocks on an interactive prompt (Asha).
                runCatching { outputStream.close() }
            }
        } catch (e: Exception) {
            if (generation.get() == myGen) {
                lastError = "Could not start Aether v2.4: ${e.message}"
                Log.e(TAG, lastError, e)
            }
            return false
        }

        // Claim the process — but ONLY if no stop (or
        // newer start) landed while it was being built.
        // A superseded start destroys the process it
        // just built instead of stealing the newer's.
        synchronized(cliLock) {
            if (generation.get() != myGen) {
                process = null
                running.set(false)
                identityTagClaimed = null
                currentSocksPortClaimed = null
            } else {
                process = spawned
                running.set(true)
                identityTagClaimed = identityTag
                currentSocksPortClaimed = socksPort
            }
        }
        if (generation.get() != myGen) {
            // 2.02 (ITEM H-D) — the stale-generation
            // return after claiming the process never
            // set lastError, so the caller logged a blank
            // reason. A newer start already reset it to
            // "" at its own entry and sets it again on
            // its own failure paths, so naming the
            // supersede here cannot clobber a live error.
            lastError = "Aether v2.4 stopped/superseded while waiting for SOCKS (stale generation)"
            destroyProc(spawned)
            return false
        }
            myGen to spawned
        }

        logThread = Thread({
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).forEachLine { line ->
                    // 2.01 — a stale generation's lines
                    // must never touch the new session's
                    // state (gateway, 400 flag, log).
                    if (generation.get() != myGen) return@forEachLine
                    if (line.isNotBlank()) {
                        Log.d(TAG, line)
                        noteOutput(line)
                        try { onOutput?.invoke(line) } catch (_: Exception) {}
                        if (isConnectIp400(line)) sawConnectIp400 = true
                        // v1.30: connect-ip answer counters (MasqueRekeyPure).
                        try { ConnectIpStats.onLine(line) } catch (_: Exception) {}
                        if (isTlsCertUnknown(line)) sawTlsCertUnknown = true
                        if (isKnownGoodRetry(line)) knownGoodRetryCount++
                        parseSelectedGateway(line)?.let {
                            lastSelectedEndpoint = it
                        } ?: parseGoolReady(line)?.let {
                            lastSelectedEndpoint = it
                        }
                        // 1.59: the edge the hunt is
                        // currently trying (the --scan
                        // run's fallback signal when no
                        // selection line arrived yet).
                        parseScanEdge(line)?.let {
                            lastScanEdge = it
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }, "aether24-log").apply { isDaemon = true }.also { it.start() }

        // Wait for the SOCKS listener to actually SERVE
        // (see socksReady: a bound port means nothing —
        // the CLI binds it at startup, before any tunnel
        // exists). A serving SOCKS means the tunnel is up.
        // 2.01 — this loop holds NO lock: stop() only
        // snapshots under cliLock, so it can never block
        // behind this wait, and the loop aborts the
        // moment its generation goes stale.
        val deadline = System.currentTimeMillis() + socksWaitMs
        var accepts = false
        while (System.currentTimeMillis() < deadline) {
            if (generation.get() != myGen) {
                // Stopped (or superseded) mid-wait: the
                // newer owner already owns the process
                // (or none) — never touch it here.
                // 2.02 (ITEM H-D) — same blank-reason
                // fix as the claim-time return above.
                lastError = "Aether v2.4 stopped/superseded while waiting for SOCKS (stale generation)"
                return false
            }
            if (!proc.isAlive) {
                runCatching { logThread?.join(800) }
                if (generation.get() == myGen) {
                    lastError = "Aether v2.4 exited: ${recentOutputText()}"
                }
                stopIfGeneration(myGen)
                return false
            }
            if (sawConnectIp400) {
                // 1.61 — the gateway refused MASQUE
                // (connect-ip 400): the engine would
                // retry it ~8 times (~25s). Abort now
                // (~1s after the fix below) so the rung
                // moves on to the next gateway instead.
                // v1.12 — NO join of the log thread
                // before the destroy: the thread reads
                // the process's stdout and can only end
                // AFTER the process dies, so waiting for
                // it here burned up to 800ms on every
                // abort while adding nothing — the
                // refusal line is already in recentOutput
                // (that is how this flag got set). The
                // thread is a daemon and the generation
                // check keeps its later lines out of a
                // newer session's state.
                if (generation.get() == myGen) {
                    lastError = "Aether v2.4 connect-ip status 400 (gateway refused MASQUE): ${recentOutputText()}"
                }
                stopIfGeneration(myGen)
                return false
            }
            if (sawTlsCertUnknown) {
                // v1.12 — the gateway rejected the TLS
                // handshake outright
                // (SSLV3_ALERT_CERTIFICATE_UNKNOWN):
                // deterministic, not transient — the
                // engine's internal retries of the same
                // gateway cannot change it (jhS4 burned
                // ~6.4s on three of them on 197.250).
                // Abort now, exactly like the 400 abort
                // above, and for the same reason: the
                // rung moves on to the next gateway
                // instead of re-dialling a dead one.
                // No log-thread wait first, for the same
                // reason as the 400 branch (the refusal
                // line is already in recentOutput).
                if (generation.get() == myGen) {
                    lastError = "Aether v2.4 TLS certificate unknown (gateway rejected the TLS handshake): ${recentOutputText()}"
                }
                stopIfGeneration(myGen)
                return false
            }
            if (socksReady(socksPort, WAIT_LOOP_SOCKS_PROBE_TIMEOUT_MS)) {
                accepts = true
                break
            }
            if (knownGoodRetryCount >= MAX_KNOWN_GOOD_RETRIES) {
                // 1.5 — the binary's session loop retries a
                // dead gateway internally ("retrying last
                // known-good gateway …") — the 2026-12-04
                // log burned 21.5s on 7 such retries on
                // 204.2 while our code only waited for
                // SOCKS. Abort once the SECOND retry line
                // has appeared and SOCKS still is not
                // serving, so the rung moves on. The cap
                // is 2, not 1, on purpose: ONE retry line
                // before success is normal — the loop
                // quick-verifies the last-good peer once
                // on a healthy start — and must still be
                // tolerated (this check runs only AFTER
                // the socksReady check above, so a retry
                // line followed by a serving SOCKS still
                // wins). A stale generation never reaches
                // here (checked at the loop top), so the
                // count can only be this start's.
                // v1.12 — no log-thread wait before the
                // destroy here either (see the 400 branch):
                // the retry lines are already in
                // recentOutput, and the thread can only
                // end after the process dies.
                if (generation.get() == myGen) {
                    lastError = "Aether v2.4 gave up after $MAX_KNOWN_GOOD_RETRIES internal retries of the last known-good gateway: ${recentOutputText()}"
                }
                stopIfGeneration(myGen)
                return false
            }
            try { Thread.sleep(500) } catch (_: Exception) { break }
        }

        if (!accepts) {
            runCatching { logThread?.join(800) }
            if (generation.get() == myGen) {
                lastError = "Aether v2.4 SOCKS port $socksPort failed to respond: ${recentOutputText()}"
            }
            stopIfGeneration(myGen)
            return false
        }

        return true
    }

    /** 2.24 — is anything at all listening on
     *  [port] right now (bare TCP connect, 250ms
     *  bound)? Used by start() BEFORE the new
     *  process is built: after the old process was
     *  destroyed, a listener can only be foreign —
     *  and a foreign listener would serve the
     *  verdicts our new process is supposed to
     *  earn (see the pre-bind check in start()).
     *  Internal for the JVM test. */
    internal fun portOccupied(port: Int, timeoutMs: Int = 250): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /** Is the SOCKS port actually SERVING (not just
     *  bound)? The CLI binds its listener at startup
     *  (lib.rs run_with binds Listeners before
     *  run_masque), so a bare TCP connect succeeds
     *  minutes before the tunnel exists — a bare TCP
     *  connect wait is NOT enough for our flow (the old
     *  portAccepts helper was deleted in 2.22, S-L2:
     *  zero callers). This does a real SOCKS5 handshake
     *  + CONNECT to 1.1.1.1:443 through the port:
     *  success means the tunnel carries TCP to the
     *  internet right now. Internal for the JVM test. */
    internal fun socksReady(port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
                socket.soTimeout = timeoutMs
                val out = socket.getOutputStream()
                val inp = socket.getInputStream()
                // SOCKS5 greeting: version 5, 1 method, no-auth.
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val greet = ByteArray(2)
                if (readExact(inp, greet) != 2) return false
                if (greet[0] != 0x05.toByte() || greet[1] != 0x00.toByte()) return false
                // CONNECT 1.1.1.1:443 (raw IP — no DNS).
                out.write(byteArrayOf(
                    0x05, 0x01, 0x00, 0x01,
                    0x01, 0x01, 0x01, 0x01,
                    0x01, 0xBB.toByte()))
                out.flush()
                val reply = ByteArray(10)
                if (readExact(inp, reply) != 10) return false
                reply[0] == 0x05.toByte() && reply[1] == 0x00.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun readExact(inp: java.io.InputStream, buf: ByteArray): Int {
        var got = 0
        while (got < buf.size) {
            val n = try { inp.read(buf, got, buf.size - got) } catch (_: Exception) { -1 }
            if (n <= 0) break
            got += n
        }
        return got
    }

    /** Stop the CLI process, if any. 2.01 — bumps the
     *  generation FIRST (every in-flight start wait
     *  and log thread aborts at once), snapshots the
     *  process under the short lock, and destroys it
     *  OUTSIDE the lock: this never blocks on a
     *  start()'s SOCKS wait, and never kills a process
     *  a newer start() claimed after the snapshot. */
    fun stop() {
        generation.incrementAndGet()
        destroyProc(takeProcess())
    }

    /** v1.9 fix (SBSt, stale-generation kills) — an OWNED
     *  stop: bump the generation and destroy the process
     *  ONLY when the generation is still [gen], i.e. the
     *  caller still owns the live session. A stale caller
     *  (a warm-session TTL that fired after a new session
     *  started, a fetch cleanup, a delayed service
     *  teardown) passes an older generation and gets false
     *  with NOTHING bumped and NOTHING destroyed — a live
     *  connect's SOCKS wait is untouched. The check and
     *  the bump are atomic under [spawnLock] (the same lock
     *  [start] claims under), so a start can never slip in
     *  between the check and the bump and lose its process
     *  to this stop. The destroy itself stays outside the
     *  lock, like [stop]. Returns true when this call
     *  owned — and stopped — the generation. */
    fun stopOwned(gen: Int): Boolean {
        val owned = synchronized(spawnLock) {
            if (generation.get() != gen) false
            else {
                generation.incrementAndGet()
                true
            }
        }
        if (!owned) return false
        destroyProc(takeProcess())
        return true
    }

    /** v1.9 — OWNED STOP (SBSt, fix D). A probe or a scan owns
     *  only ITS OWN CLI (its own SOCKS port); the global stop()
     *  bumps the generation and kills a concurrent user
     *  connect's SOCKS wait ("stale generation" in 507 ms in
     *  the log). This destroys the process ONLY when the
     *  claimed port is exactly [port] — and WITHOUT bumping
     *  the generation, so a live session's wait is untouched.
     *  The check and the take happen under [cliLock] together
     *  (like stopIfGeneration), so a newer start can never be
     *  destroyed by a stale probe's cleanup. Returns true when
     *  a process was actually destroyed. */
    fun stopIfPort(port: Int): Boolean {
        val p = synchronized(cliLock) {
            if (!shouldStopOwned(currentSocksPortClaimed, port)) null
            else {
                val cur = process
                process = null
                running.set(false)
                logThread = null
                identityTagClaimed = null
                currentSocksPortClaimed = null
                cur
            }
        }
        if (p == null) return false
        destroyProc(p)
        return true
    }

    /** Pure rule for [stopIfPort] (JVM-pinned): stop only when
     *  the CLI's claimed port is exactly our port. A null claim
     *  (nothing running) never stops anything. */
    fun shouldStopOwned(claimedPort: Int?, ownPort: Int): Boolean =
        claimedPort != null && claimedPort == ownPort
}
