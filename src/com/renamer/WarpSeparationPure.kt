package com.renamer

/** 2.19 (ITEM 7) — FULL WARP SEPARATION, pure decisions.
 *  No Android imports, JVM-testable (TestMain219ov).
 *
 *  The fact that forces this file: the reviver engine and
 *  the WG/Amnezia section's own WARP share ONE AetherCli
 *  process and ONE SOCKS port (1819) — they can never run
 *  at the same time. The identities are already separate
 *  (aether-masque.toml vs aether-masque-reviver.toml, tags
 *  "main" vs "reviver", since 2.00/2.17), but the session
 *  itself is single: starting one kills the other, and a
 *  port probe cannot tell whose session is alive without
 *  the tag. So separation is a HANDOVER, decided here:
 *
 *  - FORWARD (own WARP tap while the engine is ON): the
 *    tap SILENTLY turns the engine OFF (flag + generation
 *    bump + ownership release, no dialog, no message) and
 *    the user's own WARP connects directly. This
 *    SUPERSEDES the 2.13 rule, which chained the user's
 *    WARP through the engine's live session instead.
 *    The engine stays off until the user re-activates it.
 *  - REVERSE (engine tap / engine resolve while the user's
 *    own WARP session is alive): the engine must NEVER
 *    steal it — a reviver session start is refused while
 *    a foreign session runs, the reviver's hop1 never
 *    rides another identity's session, the reviver's live
 *    port never reports the user's session port, and the
 *    engine's first-tap gate blocks while the user's
 *    session is alive (the user turns their WARP off
 *    first, exactly like the VPN-off ask).
 *
 *  "The user's own session is alive" means precisely:
 *  a CLI process is running AND its identity tag is
 *  "main" AND it serves on the session port (1819). A
 *  warm probe session on 1820+ is NOT the user's live
 *  WARP (it is a cached fetch shortcut) and never blocks
 *  the engine — killing it only loses the shortcut.
 *  The session port is tracked by AetherCli
 *  (currentSocksPort, set at the start() claim). */
object WarpSeparationPure {

    /** The WG/Amnezia section's free-WARP identity tag. */
    const val MAIN_TAG = "main"

    /** The reviver engine's identity tag. */
    const val REVIVER_TAG = "reviver"

    /** The session SOCKS port both identities share
     *  (AetherBridge.SESSION_SOCKS_PORT). */
    const val SESSION_SOCKS_PORT = 1819

    /** What a tap on the user's own WARP does. */
    enum class OwnWarpTapAction {
        /** Engine ON: turn it off silently, then connect
         *  the user's own WARP directly. */
        TURN_ENGINE_OFF_SILENTLY,
        /** Engine already OFF: connect directly. */
        CONNECT_DIRECTLY
    }

    /** The forward rule: engine ON -> silent engine-off
     *  first; engine OFF -> straight to the connect. */
    fun ownWarpTapAction(engineOn: Boolean): OwnWarpTapAction =
        if (engineOn) OwnWarpTapAction.TURN_ENGINE_OFF_SILENTLY
        else OwnWarpTapAction.CONNECT_DIRECTLY

    /** True when the user's own WARP session is alive:
     *  a CLI process is running, it belongs to the "main"
     *  identity, and it serves on the session port. A
     *  null tag (no CLI ever claimed) or a probe port
     *  (1820+) is never the user's live session. */
    fun ownWarpSessionAlive(
        sessionRunning: Boolean,
        sessionIdentityTag: String?,
        sessionPort: Int?
    ): Boolean =
        sessionRunning &&
            sessionIdentityTag == MAIN_TAG &&
            sessionPort == SESSION_SOCKS_PORT

    /** The reverse rule, engine first-tap gate: the tap is
     *  blocked (same VPN-off dialog as a live VPN) while
     *  the user's own session is alive OR any user VPN
     *  is on. A blocked tap starts nothing and steals
     *  nothing. */
    fun engineTapBlocked(ownSessionAlive: Boolean, userVpnOn: Boolean): Boolean =
        ownSessionAlive || userVpnOn

    /** The reverse rule, reviver session start: a reviver
     *  session may start only when NO foreign session is
     *  running. A running "reviver" session is the reuse
     *  case (the caller reuses it); a running session of
     *  any other identity — or an unclaimed one — refuses
     *  the start outright (never destroy another
     *  identity's process). Not running -> may start. */
    fun reviverSessionStartAllowed(
        sessionRunning: Boolean,
        sessionIdentityTag: String?
    ): Boolean =
        !sessionRunning || sessionIdentityTag == REVIVER_TAG

    /** The reverse rule, hop1 adoption: the reviver's hop1
     *  may ride a live aether session ONLY when that
     *  session is the reviver's own. A "main" session on
     *  the same port must never become the engine's hop1. */
    fun reviverHop1MayUseSession(sessionIdentityTag: String?): Boolean =
        sessionIdentityTag == REVIVER_TAG

    /** The reverse rule, live-port reporting: the reviver's
     *  live SOCKS port must never be the user's own
     *  session port. When the session on the session port
     *  belongs to "main", the session-port answer is
     *  ignored (a held probe port may still answer). */
    fun reviverSessionPortUp(
        sessionPortUp: Boolean,
        sessionIdentityTag: String?
    ): Boolean =
        sessionPortUp && sessionIdentityTag != MAIN_TAG
}
