package com.renamer

import android.content.Context
import java.io.File

/** 1.55 — session facade over Asha's aether 2.4.0 engine.
 *  The engine is driven ONLY through the CLI session loop
 *  now (AetherCli — an exact copy of Asha's
 *  AetherCliProcessManager). The FFI tunnel_start path
 *  (1.50–1.54) is GONE: one tunnel_start per attempt, no
 *  session, no hunt, no reconnect, was not Asha's
 *  driving and is not what the user ordered. Nothing in
 *  this file loads a .so or calls native code any more.
 *
 *  What this object still owns:
 *  - the identity handoff: ensureIdentityFile writes OUR
 *    registered WARP identity into filesDir/aether/
 *    aether-masque.toml, which the CLI reads via
 *    AETHER_MASQUE_CONFIG (lib.rs masque_config_path).
 *    The file is written BEFORE every CLI start, so the
 *    engine NEVER provisions over the network (1.50:
 *    every probe died in aether's own 90s provisioning
 *    timeout). Same file, same atomic writeIfChanged,
 *    same 0600, same identity lock as 1.51–1.54.
 *  - the session contract the callers already use:
 *    startSessionTunnel(ctx, gatewayIp, log): Boolean
 *    (SOCKS on 127.0.0.1:1819), stopSessionTunnel(),
 *    lastSessionError / lastTunnelError /
 *    lastIdentityError, SESSION_SOCKS_PORT / PROBE_SOCKS_BASE.
 *  - the [warp] log plumbing: logListener (set by
 *    WarpFree) + the recent-logs ring (diagnostics).
 *
 *  Source: CluvexStudio/Aether v2.4.0 (tag v2.4.0,
 *  commit d58f9d5 — the rebuilt binary is checked out
 *  AT the tag), AGPL-3.0 (assets/agpl-3.0.txt).
 *  The MASQUE SNI default in 2.4.0 is
 *  "www.cloudflare.com" (consts.rs DEFAULT_MASQUE_SNI)
 *  — the single most important MASQUE change vs the
 *  2.3.0 core, which dialled with SNI
 *  consumer-masque.cloudflareclient.com and got no
 *  answer without a VPN on this network.
 *
 *  Threading: startSessionTunnel blocks (up to 40s per
 *  attempt). Call ONLY from worker threads — never the
 *  UI thread. */
object AetherBridge {
    // SIMPLE APP: restart-budget constants, inlined from FreeNet's
    // RelayChain (deleted with the chain engine) — 30 s budget, at
    // most 2 restarts inside it, bounding a mid-connect CLI restart.
    private const val SESSION_RESTART_BUDGET_MS = 30_000L
    private const val SESSION_RESTART_MAX_ATTEMPTS = 2

    /** SOCKS port of the long-lived session tunnel (Asha's convention). */
    const val SESSION_SOCKS_PORT = 1819
    /** Probe tunnels listen on their own ports: 1820 + probe index. */
    const val PROBE_SOCKS_BASE = 1820
    const val AETHER_VERSION = "2.4.0"

    /** 1.52 — the identity handoff is guarded by ONE lock:
     *  ensureIdentityFile runs exactly once, before any
     *  CLI start, and never while a probe is running. */
    private val identityLock = Any()

    /** 1.52 — the clean IP the engine's own API calls
     *  go to (AETHER_API_ADDRESS in the CLI child env).
     *  Default is Asha's default (162.159.192.1);
     *  WarpFree replaces it with the freshest scanned
     *  clean IP each fetch. */
    @Volatile var enrollIp: String = "162.159.192.1"
        private set

    fun setEnrollAddress(ip: String) {
        val t = ip.trim()
        if (t.isNotEmpty()) enrollIp = t
    }

    /** 1.60 — the SNI the enroll probe VERIFIED for
     *  the enroll IP (WarpReg.REG_HOST, or
     *  WarpReg.DEVICES_HOST when only that answered).
     *  ensureIdentityFile passes it to
     *  WarpIdentity.ensure: the 1.59 second
     *  registration paid the slow legs (REG_HOST
     *  fails → direct 15s timeout → devices) on
     *  every API call because it used the default
     *  SNI instead of the verified one. */
    @Volatile var enrollSni: String = WarpReg.REG_HOST
        private set

    fun setEnrollSni(sni: String) {
        val t = sni.trim()
        if (t.isNotEmpty()) enrollSni = t
    }

    /** Last native/CLI log lines (ring, newest last) for diagnostics. */
    private val logRing = java.util.Collections.synchronizedList(mutableListOf<String>())
    /** Optional live listener (the [warp] log writer). Set by WarpFree. */
    @Volatile var logListener: ((String) -> Unit)? = null

    /** A CLI log line for the diagnostics ring ONLY
     *  (the [warp] writer is fed by the callers' own
     *  emit lambdas — never double-forward here). */
    fun noteCliLine(line: String) {
        try {
            synchronized(logRing) {
                logRing.add(line)
                while (logRing.size > 200) logRing.removeAt(0)
            }
        } catch (_: Exception) {}
    }

    /** 1.51 — write OUR registered WARP identity into the TOML file
     *  the CLI reads (filesDir/aether/aether-masque.toml).
     *  The identity comes from WarpIdentity.ensure (which registers via
     *  the Kotlin path — direct, then the active tunnel's SOCKS —
     *  when absent, and re-enrols the MASQUE key when it is under 7
     *  days to expiry). Returns false when no usable identity exists
     *  or the TOML cannot be built — the caller must then fail
     *  WITHOUT letting the engine provision. The file is rewritten
     *  only when the bytes would change (writeIfChanged), mode 0600
     *  like aether's own writer. */
    fun ensureIdentityFile(ctx: Context): Boolean =
        ensureIdentityFileForTag(ctx, "main", AetherIdentityToml.MASQUE_FILE_NAME)

    /** 2.00 — the same handoff for ANY identity tag: the
     *  tag's identity is ensured (registered/renewed via
     *  the Kotlin path, never provisioned by the engine)
     *  and written into the tag's OWN TOML file, which
     *  the CLI reads only when AETHER_MASQUE_CONFIG
     *  points at it (see AetherCli.start's
     *  masqueConfigFile). The reviver passes tag
     *  "reviver" + REVIVER_MASQUE_FILE_NAME, so its CLI
     *  runs use the reviver identity only and never
     *  touch aether-masque.toml. Same lock, same atomic
     *  writeIfChanged, same 0600 as the main file. */
    fun ensureIdentityFileForTag(ctx: Context, tag: String, fileName: String): Boolean {
        synchronized(identityLock) {
            return try {
                // 1.60 — the verified enroll SNI goes
                // along (see enrollSni): a renewal here
                // must not pay the slow default-SNI legs.
                val idn = try { WarpIdentity.ensure(ctx, tag, -1, enrollIp, enrollSni) } catch (_: Exception) { null }
                    ?: return false
                if (idn.masquePrivateKeyB64.isBlank() || idn.masquePublicSpkiB64.isBlank()) return false
                val input = AetherIdentityToml.Input(
                    deviceId = idn.deviceId,
                    accessToken = idn.token,
                    wgPrivateKeyB64 = idn.wgPrivateKeyB64,
                    wgPeerPublicKeyB64 = idn.wgPeerPublicKeyB64,
                    clientIdB64 = idn.clientId,
                    wgPeerEndpointV4 = idn.wgPeerEndpointV4,
                    ipv4 = idn.ipv4,
                    ipv6 = idn.ipv6,
                    masquePrivateKeyB64 = idn.masquePrivateKeyB64,
                    masquePublicSpkiB64 = idn.masquePublicSpkiB64
                )
                val toml = AetherIdentityToml.buildToml(input) ?: return false
                val dir = File(ctx.filesDir, "aether").apply { mkdirs() }
                val dst = File(dir, fileName)
                // 1.52 RACE FIX: write ONLY when the bytes
                // would change. A concurrent reader can never
                // see the file deleted or half-written.
                val wrote = AetherRungPlan.writeIfChanged(dst, toml)
                if (wrote) {
                    try {
                        dst.setReadable(false, false)
                        dst.setWritable(false, false)
                        dst.setExecutable(false, false)
                        dst.setReadable(true, true)
                        dst.setWritable(true, true)
                    } catch (_: Exception) {}
                }
                true
            } catch (_: Exception) { false }
        }
    }

    /** 1.58 — write the GOOL (WOM) inner identity
     *  into filesDir/aether/aether-masque-gool.toml,
     *  the sibling the engine derives itself from
     *  AETHER_MASQUE_CONFIG (lib.rs:955-958
     *  gool_identity_path). Same lock, same atomic
     *  writeIfChanged, same 0600 as the masque file.
     *  The identity is the already-registered "gool"
     *  identity (its MASQUE keys come from the same
     *  registration as the main one). Returns false
     *  when no usable gool identity exists — the
     *  caller then lets the engine provision the
     *  inner identity in-tunnel (lib.rs
     *  gool_inner_identity), never over the direct
     *  network. */
    fun ensureGoolIdentityFile(ctx: Context): Boolean =
        ensureGoolIdentityFileForTag(ctx, "gool", AetherIdentityToml.GOOL_FILE_NAME, WarpFree.goolIdentity)

    /** 2.00 — the GOOL inner identity file for ANY tag
     *  (same logic as [ensureIdentityFileForTag], applied
     *  to the second identity). The engine derives this
     *  file itself as the sibling of AETHER_MASQUE_CONFIG
     *  (lib.rs:955-958), so [fileName] must be the sibling
     *  of the tag's masque file: for the reviver that is
     *  REVIVER_GOOL_FILE_NAME. [known] is the already-
     *  loaded second identity when the caller has it
     *  (WarpFree.goolIdentity / the reviver-gool load);
     *  null falls back to loading the tag's file. */
    fun ensureGoolIdentityFileForTag(ctx: Context, goolTag: String, fileName: String, known: WarpIdentity.Identity? = null): Boolean {
        synchronized(identityLock) {
            return try {
                val gidn = try { known ?: WarpIdentity.load(ctx, goolTag) } catch (_: Exception) { null }
                    ?: return false
                if (gidn.masquePrivateKeyB64.isBlank() || gidn.masquePublicSpkiB64.isBlank()) return false
                val input = AetherIdentityToml.Input(
                    deviceId = gidn.deviceId,
                    accessToken = gidn.token,
                    wgPrivateKeyB64 = gidn.wgPrivateKeyB64,
                    wgPeerPublicKeyB64 = gidn.wgPeerPublicKeyB64,
                    clientIdB64 = gidn.clientId,
                    wgPeerEndpointV4 = gidn.wgPeerEndpointV4,
                    ipv4 = gidn.ipv4,
                    ipv6 = gidn.ipv6,
                    masquePrivateKeyB64 = gidn.masquePrivateKeyB64,
                    masquePublicSpkiB64 = gidn.masquePublicSpkiB64
                )
                val toml = AetherIdentityToml.buildToml(input) ?: return false
                val dir = File(ctx.filesDir, "aether").apply { mkdirs() }
                val dst = File(dir, fileName)
                val wrote = AetherRungPlan.writeIfChanged(dst, toml)
                if (wrote) {
                    try {
                        dst.setReadable(false, false)
                        dst.setWritable(false, false)
                        dst.setExecutable(false, false)
                        dst.setReadable(true, true)
                        dst.setWritable(true, true)
                    } catch (_: Exception) {}
                }
                true
            } catch (_: Exception) { false }
        }
    }

    /** The CLI binary is present and runnable (the
     *  .so is in nativeLibraryDir and executable, or
     *  copyable to filesDir/aether-bin/). False when
     *  the engine cannot start at all. */
    fun cliAvailable(ctx: Context): Boolean {
        return try {
            val libDir = File(ctx.applicationInfo.nativeLibraryDir, AetherCli.BINARY_NAME)
            if (libDir.exists() && libDir.canExecute()) return true
            if (libDir.exists()) return true // copy fallback in AetherCli.binary()
            false
        } catch (_: Exception) { false }
    }

    fun version(): String = AETHER_VERSION

    // ---- the long-lived session tunnel (CLI) ----

    /** 1.54 — the session connect's accumulated failure
     *  (all attempts, with timings), so the caller can
     *  show WHY instead of only the last leg's error. */
    @Volatile var lastSessionError: String? = null
        private set

    @Volatile var lastTunnelError: String? = null
        private set

    @Volatile var lastIdentityError: String? = null
        private set

    /** 2.02 (ITEM H) — the ENGLISH twins of
     *  [lastSessionError] / [lastIdentityError]: the
     *  Persian forms are UI text (shown to the user
     *  as-is); log lines and other English slots read
     *  these instead, so a Persian reason never leaks
     *  into the English log. [lastTunnelError] needs
     *  no twin — it is AetherCli.lastError, already
     *  English. */
    @Volatile var lastSessionErrorEn: String? = null
        private set

    @Volatile var lastIdentityErrorEn: String? = null
        private set

    /** The gateway the session loop ACTUALLY selected,
     *  when it differs from the requested one (the loop
     *  hunts when the forced peer is dead — the SOCKS
     *  port is the contract, not the requested IP).
     *  Null when the requested gateway was used. Read
     *  right after startSessionTunnel returns true. */
    @Volatile var lastSessionGateway: String? = null
        private set

    /** 1.58 (Part B) — WARM SESSION (instant connect). The
     *  fetch's validated CLI session stays alive as a
     *  standby instead of being torn down, so the
     *  connect attaches to it with only a ~1–2s health
     *  probe instead of a fresh handshake+validation.
     *  ONE warm session at most (the CLI is a single
     *  process — AetherCli.start() stops whatever runs,
     *  so a later probe kills an earlier warm session;
     *  in practice the warm one is the LAST CLI-probed
     *  winner, and the fast path's single probe is the
     *  common case). The holder is a RECORD only — the
     *  process is owned by AetherCli; taking it hands
     *  ownership to the connect, stopping it kills the
     *  process. A warm session is usable ONLY for the
     *  record it was validated for, while fresh (TTL);
     *  the connect still health-probes it with real
     *  traffic and still runs the post-TUN verify — the
     *  gate is never weakened for speed. */
    data class WarmSession(val port: Int, val gatewayIp: String, val carrier: String, val rung: String, val validatedAtMs: Long)
    const val WARM_TTL_MS = 120_000L
    private val warmLock = Any()
    /** 2.24 (d-ii) — SINGLE-FLIGHT claim for a CLI
     *  session start: at most ONE startSessionTunnel
     *  call runs at a time, process-wide. The 2026-12-02
     *  device log proved two concurrent session starts
     *  leapfrogging each other: every new AetherCli.start
     *  bumps the generation and destroys the previous
     *  process, so each attempt died ~2.3s in with
     *  "stopped/superseded while waiting for SOCKS
     *  (stale generation)" while the next attempt was
     *  already starting. The Activity-level
     *  warpConnecting flag cannot stop this — a second
     *  attempt can start from any path that does not
     *  see that flag (second activity instance, Smart
     *  Connect service, reviver resolve). The claim
     *  lives HERE, at the one funnel every session
     *  start passes through. A refused caller gets an
     *  honest "another start is in progress" error and
     *  retries — it never kills the in-flight attempt.
     *  2.25 — the retry is the CALLER's job now
     *  ([lastSessionStartRefused]): Smart Connect, the
     *  WG page loop and the reviver sleep and retry the
     *  SAME attempt instead of burning a replacement
     *  on a refusal. The swap loop INSIDE one call is
     *  sequential, so one call still tries every
     *  gateway in turn. */
    private val sessionStartClaim = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var warmSession: WarmSession? = null

    /** v1.9 fix (SBSt, stale-generation kills) — the
     *  generation the warm session's CLI process was
     *  claimed under, snapshotted at hold time. The TTL
     *  thread and [stopWarmSession] stop ONLY that
     *  generation ([AetherCli.stopOwned]): if a newer
     *  session started since, the generation moved on and
     *  the stop is a no-op instead of killing the live
     *  connect's SOCKS wait. Null when no warm session
     *  is held. Guarded by [warmLock] with the record. */
    @Volatile private var warmGeneration: Int? = null

    /** v1.9 fix (SBSt) — gateways that answered MASQUE
     *  connect-ip 400 in THIS connect. A 400 is a refusal:
     *  the gateway will refuse again immediately, so the
     *  rotation order ([FreeportPure.rankedGateways]) and
     *  the session attempt order skip them until the next
     *  connect. Recorded in [startSessionTunnelBody] when
     *  an attempt fails with [AetherCli.sawConnectIp400];
     *  cleared by the connect wrapper ([SimpleConnect])
     *  at the start of a new connect. Guarded by
     *  [warmLock] (the same short lock as the warm
     *  record — no new lock for a per-connect set). */
    private val refusedMasque = mutableSetOf<String>()

    /** Snapshot of the 400-refused gateways for this connect. */
    fun refusedMasqueIps(): Set<String> = synchronized(warmLock) { refusedMasque.toSet() }

    /** Clear the 400-refusal set for a new connect. */
    fun clearRefusedMasque() {
        synchronized(warmLock) { refusedMasque.clear() }
    }

    /** v1.9 fix (SBSt) — the generation of the LIVE session
     *  tunnel: the generation [startSessionTunnelBody]'s
     *  first [AetherCli.start] is about to claim, set at
     *  body entry (current generation + 1 — the session
     *  claim blocks every other starter during the body,
     *  so the body's first claim IS that number).
     *  [stopSessionTunnel] stops ONLY this generation:
     *  an explicit stop of the live session still works
     *  (including a cancel mid-wait — the generation is
     *  already claimed by the in-flight start), while a
     *  stop with no live session bumps nothing. Null when
     *  no session start has run (yet). */
    @Volatile private var liveSessionGeneration: Int? = null

    /** 2.25 (S2-M1 / W2-L2) — the last session-start attempt
     *  was refused by the single-flight claim (another start
     *  already in flight). Callers that can wait (Smart Connect,
     *  the WG page loop, the reviver) read this instead of
     *  burning a replacement / a gateway / a retry on a refusal
     *  that is not a failure of the IP they were trying: they
     *  sleep and retry the SAME attempt. Set in the refusal
     *  branch below, cleared when a claim is acquired. */
    @Volatile
    var lastSessionStartRefused: Boolean = false
        private set

    /** 2.26 (W3-M1 / S3-L1) — WHICH IP the refusal above was
     *  for. The bare boolean is ownerless: a reader could
     *  mistake another IP's refusal for its own and retry a
     *  healthy IP (or burn a replacement for a refusal that
     *  was never its own). Readers retry the SAME attempt
     *  only when this equals the IP they just tried. Set in
     *  the refusal branch below, cleared when a claim is
     *  acquired. */
    @Volatile
    var lastSessionStartRefusedIp: String? = null
        private set

    /** 2.25 (W2-M2 / S2-L1) — is a session start in flight
     *  right now? Fetch probes and the scanner pass this as
     *  the spawn guard to AetherCli.start, so they refuse
     *  instead of racing the session start to the same SOCKS
     *  port. */
    fun isSessionStartInFlight(): Boolean = sessionStartClaim.get()

    /** Pure match rule (JVM-testable): the warm session
     *  is usable only for the record it was validated
     *  for, while fresh. */
    fun isWarmUsable(warm: WarmSession?, gatewayIp: String, carrier: String, rung: String, nowMs: Long): Boolean {
        if (warm == null) return false
        if (warm.gatewayIp != gatewayIp.trim()) return false
        if (warm.carrier != carrier.trim().lowercase()) return false
        if (warm.rung != rung) return false
        val age = nowMs - warm.validatedAtMs
        if (age < 0 || age > WARM_TTL_MS) return false
        return true
    }

    /** Hold the fetch's validated CLI session as a warm
     *  standby. A daemon thread stops it after the TTL
     *  if nobody consumes it — a warm session must
     *  never leak past its freshness window.
     *
     *  v1.9 fix (SBSt): the TTL stop is generation-scoped
     *  ([AetherCli.stopOwned]): the thread stops ONLY the
     *  generation held here. A global stop() fired 120 s
     *  after a hold while a user connect was mid-SOCKS-wait
     *  would bump the generation and kill the live connect
     *  ("stale generation") — the held process is long gone
     *  by then anyway (a new start destroys it first). */
    fun holdWarmSession(port: Int, gatewayIp: String, carrier: String, rung: String) {
        val s = WarmSession(port, gatewayIp.trim(), carrier.trim().lowercase(), rung, System.currentTimeMillis())
        val gen = AetherCli.currentGeneration
        synchronized(warmLock) {
            warmSession = s
            warmGeneration = gen
        }
        Thread({
            try { Thread.sleep(WARM_TTL_MS) } catch (_: Exception) {}
            synchronized(warmLock) {
                if (warmSession === s) {
                    warmSession = null
                    warmGeneration = null
                    try { AetherCli.stopOwned(gen) } catch (_: Exception) {}
                }
            }
        }, "aether-warm-ttl").apply { isDaemon = true }.also { it.start() }
    }

    /** v1.19 (audit BUG-13/S-03): peek the warm session's
     *  gateway WITHOUT consuming it — the speed scan's
     *  candidate order wants the fresh warm gateway FIRST
     *  (a warm session already proved its gateway healthy),
     *  and the connect itself consumes it later via
     *  takeWarmSession. Null when no warm session is held
     *  or it is stale. Read-only; never stops anything. */
    fun peekWarmGateway(): String? {
        val s = synchronized(warmLock) { warmSession } ?: return null
        val age = System.currentTimeMillis() - s.validatedAtMs
        return if (age < 0 || age > WARM_TTL_MS) null else s.gatewayIp
    }

    /** Take the warm session for a connect (consumes
     *  it — the process now belongs to the connect,
     *  and stopSessionTunnel kills it on disconnect).
     *  Returns null when there is no usable warm
     *  session for this record. Does NOT stop the
     *  process. */
    fun takeWarmSession(gatewayIp: String, carrier: String, rung: String): WarmSession? {
        synchronized(warmLock) {
            val s = warmSession
            if (!isWarmUsable(s, gatewayIp, carrier, rung, System.currentTimeMillis())) return null
            warmSession = null
            return s
        }
    }

    /** Drop the warm record WITHOUT stopping the
     *  process (a new CLI session is about to start
     *  anyway — AetherCli.start stops the old process
     *  first). */
    fun clearWarmSession() {
        synchronized(warmLock) { warmSession = null; warmGeneration = null }
    }

    /** Drop the warm record AND stop the CLI process
     *  (disconnect, new fetch, stale session). Safe
     *  any time.
     *
     *  v1.9 fix (SBSt): the old body called the GLOBAL
     *  [AetherCli.stop] unconditionally — even when NO
     *  warm session was held at all. A fetch starting
     *  (WarpFree.runFetch entry) or a lost AETHER race
     *  (WarpFree lane cleanup) bumped the generation and
     *  killed any in-flight session start's SOCKS wait.
     *  Now: nothing held → NOTHING happens (no bump, no
     *  kill); something held → only its generation is
     *  stopped ([AetherCli.stopOwned]). */
    fun stopWarmSession() {
        val gen: Int?
        synchronized(warmLock) {
            gen = warmGeneration
            warmSession = null
            warmGeneration = null
        }
        if (gen != null) {
            try { AetherCli.stopOwned(gen) } catch (_: Exception) {}
        }
    }

    /** Start the session tunnel (fixed port 1819) via the
     *  CLI session loop and remember the process. Returns
     *  true when the SOCKS port answers. Any previous
     *  session tunnel is stopped first.
     *
     *  1.55 — REWRITTEN on the CLI loop (Asha's scanner
     *  MASQUE surface): the loop quick-verifies the
     *  forced peer, establishes, and reconnects by
     *  itself (hunt with the avoid-set, GatewayStrikes)
     *  for as long as the process runs. 1.5 — H2 first:
     *  H2/TCP:443 on the record gateway (20s), then
     *  H3/:1701 on the record gateway (8s), then H3 on
     *  the saved-clean gateways (8s each, max 3) — the
     *  H2→H3 order is at APP level (the core has no
     *  in-run carrier fallback in either version; see
     *  AetherRungPlan.sessionAttemptOrder).
     *  A gateway that answers connect-ip 400 refuses
     *  MASQUE outright; AetherCli aborts that attempt
     *  in ~2–3s (sawConnectIp400, 1.61), so a 400 leg
     *  never burns its full wait. Every attempt (carrier,
     *  gateway, ms, outcome) is logged through [log]
     *  (or the log listener when null) so the next
     *  failure is diagnosable from the [warp] log
     *  alone — including the VPN state at connect
     *  time. Errors accumulate in [lastSessionError].
     *  1.58 — the attempt order comes from the saved
     *  winner's transport ([preferCarrier]): an H2
     *  winner tries H2 directly, NO H3 attempt at
     *  all (the 14:09 device connect wasted ~41s on
     *  H3 first); a legacy/unknown carrier is H2-first
     *  too (1.5 — see above). GOOL records ([rung] =
     *  "gool") run --protocol gool with the same
     *  winning-transport-first order. */
    fun startSessionTunnel(
        ctx: Context,
        gatewayIp: String,
        log: ((String) -> Unit)? = null,
        // 1.58 — the transport that won the fetch
        // ("h2" / "h3" / null for legacy records).
        // The winning transport is tried FIRST.
        preferCarrier: String? = null,
        // 1.58 — the record's rung ("aether-masque" /
        // "gool"): GOOL sessions run --protocol gool
        // instead of --protocol masque.
        rung: String = "aether-masque",
        // 1.58 — the inner WireGuard endpoint for
        // GOOL ("<ip>:2408"), null for masque.
        goolPeer: String? = null,
        // 1.59 — cap the attempt list (PART 3: a
        // connect-time IP replacement tries ONE leg —
        // the current network's winning transport on
        // the replacement IP — instead of the whole
        // order, so a replacement costs at most one
        // 20s/40s leg). The default keeps the full
        // order, so every existing caller is unchanged.
        maxAttempts: Int = Int.MAX_VALUE,
        // v1.20 (item 6): the GOOL SOCKS wait for THIS start —
        // the rung fallback passes GOOL_FALLBACK_WAIT_MS (one
        // inner-WG validation, then fail fast); every other
        // caller keeps the full GOOL_SESSION_WAIT_MS.
        goolWaitMs: Long = AetherRungPlan.GOOL_SESSION_WAIT_MS,
        // 2.00 — whose identity this session rides.
        // Default is the visible free-WARP identity
        // ("main" + aether-masque.toml); the reviver
        // passes "reviver" + its own TOML file, so a
        // reviver session carries the reviver identity
        // only — and the GOOL sibling follows from the
        // file (see ensureGoolIdentityFileForTag).
        identityTag: String = "main",
        tomlFileName: String = AetherIdentityToml.MASQUE_FILE_NAME,
        goolTag: String = "gool"
    ): Boolean {
        // 2.24 (d-ii) — single flight (see
        // sessionStartClaim): a second session start
        // while one is in flight is REFUSED, never
        // queued and never run — running it would bump
        // the generation and kill the in-flight
        // attempt's SOCKS wait (the stale-generation
        // leapfrog). The refused caller reads
        // lastSessionError/En and retries.
        if (!sessionStartClaim.compareAndSet(false, true)) {
            lastSessionError = "شروع جلسهٔ دیگری در جریان است؛ کمی صبر کن و دوباره امتحان کن"
            lastSessionErrorEn = "Another session start is already in progress; wait a moment and try again"
            // 2.25 (S2-M1 / W2-L2) — mark the refusal so
            // callers that can wait retry the SAME attempt
            // instead of burning a replacement on it.
            // 2.26 (W3-M1 / S3-L1) — stamp the refused IP too
            // (see lastSessionStartRefusedIp).
            lastSessionStartRefused = true
            lastSessionStartRefusedIp = gatewayIp
            // NOTE: lastTunnelError is deliberately NOT
            // touched here — the in-flight call owns it
            // and writes its own failure into it at the
            // end; lastSessionError alone carries the
            // refusal reason to this caller.
            try { (log ?: logListener)?.invoke("Connection failed: $lastSessionErrorEn.") } catch (_: Exception) {}
            return false
        }
        // 2.25 — a claim acquired: any earlier refusal is
        // stale now (callers retry on the flag, so a stale
        // true would make them sleep once more for nothing).
        lastSessionStartRefused = false
        lastSessionStartRefusedIp = null
        try {
            return startSessionTunnelBody(ctx, gatewayIp, log, preferCarrier, rung, goolPeer,
                maxAttempts, identityTag, tomlFileName, goolTag, goolWaitMs)
        } finally {
            sessionStartClaim.set(false)
        }
    }

    /** The claimed body of [startSessionTunnel] (see
     *  the single-flight wrapper above). All the
     *  original logic lives here, unchanged. */
    private fun startSessionTunnelBody(
        ctx: Context,
        gatewayIp: String,
        log: ((String) -> Unit)? = null,
        preferCarrier: String? = null,
        rung: String = "aether-masque",
        goolPeer: String? = null,
        maxAttempts: Int = Int.MAX_VALUE,
        identityTag: String = "main",
        tomlFileName: String = AetherIdentityToml.MASQUE_FILE_NAME,
        goolTag: String = "gool",
        goolWaitMs: Long = AetherRungPlan.GOOL_SESSION_WAIT_MS
    ): Boolean {
        stopSessionTunnel()
        // v1.9 fix (SBSt): the live session's generation is
        // the one this body's first start() is about to
        // claim (current + 1 — the session claim blocks
        // every other starter during the body). Recorded
        // here and refreshed before every attempt below,
        // so [stopSessionTunnel] can stop exactly this
        // session (including a cancel mid-wait) and nothing
        // newer.
        synchronized(warmLock) { liveSessionGeneration = AetherCli.currentGeneration + 1 }
        lastSessionError = null
        lastSessionErrorEn = null
        lastTunnelError = null
        lastIdentityError = null
        lastIdentityErrorEn = null
        lastSessionGateway = null
        val emit: (String) -> Unit = { s ->
            try { log?.invoke(s) ?: logListener?.invoke(s) } catch (_: Exception) {}
        }
        val t0 = System.currentTimeMillis()
        val vpnOn = try { WarpIdentity.isAnyVpnOn(ctx) } catch (_: Exception) { false }
        // 1.58 — the attempt order comes from the saved
        // winner's transport (AetherRungPlan): an H2
        // winner tries H2 directly, NO H3 attempt at
        // all; a legacy/unknown carrier is H2-first
        // too (1.5: H2 on the record gateway, then H3
        // on the record gateway, then H3 on extras).
        val extra = try { WarpFree.loadCleanList(ctx) } catch (_: Exception) { emptyList() }
        // v1.9 fix (SBSt): never hunt to a gateway this
        // connect already saw refuse MASQUE (400) — the
        // extras are the rotation's next candidates too.
        val refusedNow = refusedMasqueIps()
        val extraUsable = if (refusedNow.isEmpty()) extra
            else extra.filter { it.trim() !in refusedNow }
        val fullOrder = AetherRungPlan.sessionAttemptOrder(rung, preferCarrier, gatewayIp, extraUsable, goolWaitMs)
        // 1.59 — a replacement attempt runs ONE leg
        // only (see maxAttempts above); the default
        // keeps the full order.
        val order = if (maxAttempts >= fullOrder.size) fullOrder else fullOrder.take(maxAttempts.coerceAtLeast(0))
        val first = order.firstOrNull()
        val firstLabel = if (first == null) "H3"
            else (if (first.protocol == "gool") "GOOL " else "") + first.carrier.uppercase()
        // 2.02 (ITEM H) — these emits are engine
        // diagnostics: English-only now. Every caller
        // passes them through as fa == en (ReviverChain,
        // WireGuardActivity, SmartConnectService, WarpFree
        // logListener), so an English emit is the fix for
        // all four at once; LogLang blesses English-only
        // engine text.
        emit("Connect: gateway $gatewayIp; VPN ${if (vpnOn) "on" else "off"}; first $firstLabel (verify + tunnel).")
        // Identity files FIRST (the CLI loads them from
        // disk; never let it provision over the network).
        if (!ensureIdentityFileForTag(ctx, identityTag, tomlFileName)) {
            lastIdentityError = "هویت وارپ برای aether آماده نشد (ثبت‌نام وارپ ناموفق بود یا کلید MASQUE ندارد)"
            lastIdentityErrorEn = "WARP identity for aether was not prepared (WARP registration failed or no MASQUE key)"
            lastSessionError = lastIdentityError
            lastSessionErrorEn = lastIdentityErrorEn
            emit("Connection failed: $lastSessionErrorEn.")
            return false
        }
        if (rung == "gool" && !ensureGoolIdentityFileForTag(ctx, goolTag,
                if (identityTag == "reviver") AetherIdentityToml.REVIVER_GOOL_FILE_NAME
                else AetherIdentityToml.GOOL_FILE_NAME,
                if (goolTag == "gool") WarpFree.goolIdentity else WarpFree.reviverGoolIdentity)) {
            // 1.58 — no gool inner identity file: the
            // engine provisions the inner identity
            // in-tunnel (lib.rs gool_inner_identity),
            // never over the direct network — a
            // warning, not a failure.
            emit("Connect: GOOL inner identity file was not prepared; the engine builds it inside the tunnel.")
        }
        val errors = mutableListOf<String>()
        val errorsEn = mutableListOf<String>()
        for (attempt in order) {
            val tt0 = System.currentTimeMillis()
            val isGool = attempt.protocol == "gool"
            val port = if (attempt.carrier == "h3") AetherRungPlan.H3_PORT else AetherRungPlan.H2_PORT
            val args = if (isGool) {
                AetherCli.buildGoolArgs(SESSION_SOCKS_PORT, attempt.ip, port, attempt.carrier == "h2", goolPeer)
            } else {
                AetherCli.buildMasqueArgs(SESSION_SOCKS_PORT, attempt.ip, port, attempt.carrier == "h2")
            }
            // v1.9 fix (SBSt): refresh the live generation
            // before every attempt — the generation this
            // start() is about to claim — so a stop during
            // ANY attempt's SOCKS wait still owns it.
            synchronized(warmLock) { liveSessionGeneration = AetherCli.currentGeneration + 1 }
            val ok = AetherCli.start(ctx, args, SESSION_SOCKS_PORT, attempt.waitMs, enrollIp, { line ->
                noteCliLine(line)
                emit(line)
            }, tomlFileName, identityTag = identityTag)
            val tms = System.currentTimeMillis() - tt0
            if (ok) {
                val sel = AetherCli.lastSelectedGatewayIp
                if (sel.isNotBlank() && sel != attempt.ip) {
                    lastSessionGateway = sel
                    emit("Connect: the engine selected a different gateway: $sel (instead of ${attempt.ip}).")
                }
                val protoLabel = if (isGool) "GOOL " else ""
                emit("Connect: ${protoLabel}${attempt.carrier.uppercase()} tunnel on ${sel.ifBlank { attempt.ip }} is up (${tms}ms); SOCKS $SESSION_SOCKS_PORT.")
                return true
            }
            // 2.02 (ITEM H-D) — the blank-failure fix:
            // AetherCli.lastError is blank on the stale-
            // generation returns, so a bare interpolation
            // wrote "…:  (6231ms)". The fallback names the
            // engine's silence instead of leaving a blank.
            // v1.9 fix (SBSt): a 400 refusal is recorded
            // for the rest of this connect — the gateway
            // refused MASQUE outright, so neither the
            // attempt order above nor the rotation order
            // may offer it again until the next connect.
            // v1.12 (jhS4 fold-in): same for a TLS
            // rejection (SSLV3_ALERT_CERTIFICATE_UNKNOWN —
            // jhS4: 197.250 ×3): a gateway the TLS layer
            // refuses must not be re-offered by rotations
            // or extras in the same connect either.
            if (AetherCli.sawConnectIp400 || AetherCli.sawTlsCertUnknown) {
                synchronized(warmLock) { refusedMasque += attempt.ip.trim() }
            }
            // v1.20 (item 5): a TLS refusal is also recorded
            // PERSISTENTLY (per network, 24 h window) — the
            // in-connect set is cleared at every connect start,
            // so a gateway that refuses TLS on every tap (204.2
            // in the 4t4i log) was re-dialled once per tap.
            // Two failures in 24 h exclude it from rotation
            // candidates until the refusals age out
            // (WarpTlsRefusalPure, via WarpSpeedMemory).
            if (AetherCli.sawTlsCertUnknown) {
                try { WarpSpeedMemory.recordTlsRefusal(ctx, attempt.ip.trim()) } catch (_: Exception) {}
            }
            val cliErr = AetherCli.lastError.ifBlank { "no error reported by the engine" }
            val eFa = "${if (isGool) "GOOL " else ""}${attempt.carrier.uppercase()} تونل ${attempt.ip}: $cliErr (${tms}ms)"
            val e = "${if (isGool) "GOOL " else ""}${attempt.carrier.uppercase()} tunnel ${attempt.ip}: $cliErr (${tms}ms)"
            errors += eFa
            errorsEn += e
            emit("Connect: $e.")
        }
        lastTunnelError = AetherCli.lastError
        lastSessionError =
            "اتصال ناموفق (${System.currentTimeMillis() - t0}ms): " + errors.joinToString("; ")
        lastSessionErrorEn =
            "Connection failed (${System.currentTimeMillis() - t0}ms): " + errorsEn.joinToString("; ")
        emit("Connect: $lastSessionErrorEn.")
        return false
    }

    /** Stop the session tunnel, if any (kills the CLI
     *  process). Also drops any warm record — the
     *  process it pointed at is gone. Safe to call
     *  any time.
     *
     *  v1.9 fix (SBSt, stale-generation kills): the old
     *  body called the GLOBAL [AetherCli.stop] — every
     *  call bumped the generation, whatever was running.
     *  A stop that landed after a newer session started
     *  (a delayed service teardown, a second fetch's
     *  cleanup) killed the NEW session's SOCKS wait.
     *  Now the stop is owned: it stops ONLY the live
     *  session's generation ([liveSessionGeneration]),
     *  or the warm session's ([warmGeneration]) when no
     *  live session owns the process — and bumps nothing
     *  when neither owns anything. An explicit stop of
     *  the live session (disconnect, cancel, rotation)
     *  still works exactly as before.
     *
     *  KNOWN LIMIT (not fixable here — see the build
     *  record): a caller that does NOT go through this
     *  function still bumps globally. VpnClientService
     *  .onDestroy calls stopSessionTunnel UNGATED — but
     *  that is cleanup, not the stale-kill path: a dying
     *  service takes its session (and its TUN) with it,
     *  so its tunnel must go too. v1.10 correction: the
     *  wrap once suggested here (`if (sessionGen ==
     *  destroyGen)`) is a NO-OP — destroyGen is
     *  snapshotted from sessionGen on the main thread
     *  and sessionGen only bumps in onStartCommand, so
     *  the check is always true. The real stale-kill
     *  path is a late STOP intent (judge rotation /
     *  notification disconnect, sent for an old
     *  generation and processed after a newer session
     *  started) — closed in v1.10 by the STOP branch
     *  validating stop_gen before any teardown. */
    fun stopSessionTunnel() {
        val liveGen: Int?
        val warmGen: Int?
        synchronized(warmLock) {
            warmSession = null
            liveGen = liveSessionGeneration
            warmGen = warmGeneration
            warmGeneration = null
            liveSessionGeneration = null
        }
        if (liveGen != null) {
            try { AetherCli.stopOwned(liveGen) } catch (_: Exception) {}
        }
        if (warmGen != null && warmGen != liveGen) {
            try { AetherCli.stopOwned(warmGen) } catch (_: Exception) {}
        }
    }

    /** Is a session tunnel process running? */
    val isSessionRunning: Boolean
        get() = AetherCli.isRunning

    /** 2.16 — the two halves of [isSessionRunning], separately, for the
     *  per-input [warp-diag] fields (cliFlag / cliProc). Read-only
     *  pass-throughs; [isSessionRunning] itself is unchanged. */
    val cliFlagSet: Boolean
        get() = AetherCli.isFlagSet

    val cliProcessAlive: Boolean
        get() = AetherCli.isProcessAlive

    /** 2.17 (Item B) — whose CLI session is running, if any
     *  ("main" / "reviver" / "scanner" / null): the free-warp
     *  row reads this so a reviver session can never light it.
     *  Read-only pass-through; [isSessionRunning] is unchanged. */
    val sessionIdentityTag: String?
        get() = AetherCli.currentIdentityTag

    // ---- 1.70 (D): the mid-tap restart policy (pure) ----
    // A MASQUE session that dies mid-tap is restarted,
    // bounded twice: each restart gets at most
    // RelayChain.SESSION_RESTART_BUDGET_MS (30s), and it
    // never runs past the tap deadline minus a 5s reserve
    // — so a restart can never push the tap past its
    // budget (the restart runs on the relay thread while a
    // watchdog stops the CLI at this deadline; AetherCli's
    // wait loop notices the dead process within ~500ms).
    // At most RelayChain.SESSION_RESTART_MAX_ATTEMPTS
    // restarts happen in one tap. Both rules are pure so
    // the JVM test can drive them (see
    // relay-fix-tests.txt). The reserve leaves room for at
    // least a chain test after a restart: a restart that
    // would finish inside the reserve is refused, and the
    // tap fails honestly at the session stage instead.

    /** The deadline for one mid-tap restart: the earlier
     *  of (now + the restart cap) and (tap deadline −
     *  reserve). */
    fun restartDeadlineMs(nowMs: Long, tapDeadlineMs: Long, reserveMs: Long = 5_000L): Long =
        minOf(nowMs + SESSION_RESTART_BUDGET_MS, tapDeadlineMs - reserveMs)

    /** May a mid-tap restart start now? Only while restarts
     *  are left AND the restart deadline is still in the
     *  future. */
    fun restartAllowed(nowMs: Long, tapDeadlineMs: Long, restartsUsed: Int): Boolean =
        restartsUsed < SESSION_RESTART_MAX_ATTEMPTS &&
            restartDeadlineMs(nowMs, tapDeadlineMs) > nowMs
}
