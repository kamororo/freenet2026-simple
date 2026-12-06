package com.renamer

/** 2.17 — pure free-WARP row logic (no Android imports, JVM-testable):
 *  the row's display name, its identity-scoped liveness predicate,
 *  its second line, and the vertical edge-label width. The Android
 *  side (WireGuardActivity.warpRow / isWarpSessionActive, WarpFree)
 *  only calls these; the wiring is source-checked in TestMain217.
 *
 *  Item A (user order 2026-11-30 ~16:09): the free-warp row looks
 *  EXACTLY like a personal WireGuard config row — vertical label on
 *  the left edge, name «free config», same box size and height.
 *  Item B (user order, «این دو بخش نباید روی هم تاثیر بزارن!»):
 *  the reviver engine ON must never light this row — liveness is
 *  scoped to the row's OWN identity ("main"), never the reviver's
 *  CLI, even though both share the one AetherCli singleton. */
object WarpRowPure {

    /** The WG section's free-WARP identity tag: the tag the
     *  section's own aether sessions start with (AetherBridge
     *  .startSessionTunnel default; the fetch's "main"/"gool"
     *  identities). The reviver's sessions carry "reviver"
     *  (WarpFree.REVIVER_TAG) and must never satisfy this. */
    const val MAIN_TAG = "main"

    /** The row's display name (2.17 Item A): the delivered card is
     *  «free config» now, not «free warp» — new records are minted
     *  with the new base (WarpFree.nextFreeWarpName), and records
     *  stored under the old base still display with the new name,
     *  so the row the user looks at always reads «free config».
     *  Anything that is not a free-warp card name is untouched. */
    fun displayRowName(name: String): String {
        if (name == "free warp") return "free config"
        if (name.startsWith("free warp ")) return "free config" + name.substring("free warp".length)
        return name
    }

    /** The free-warp row decision, identity-scoped (2.17 Item B):
     *  the 2.16 predicate (stamp AND (flag OR port1819 OR port1820))
     *  AND the running CLI belongs to THIS row's identity. The
     *  2.16 OR is unchanged for the row's own session — the flag is
     *  still truthful and the probes still lie on this device — it
     *  must simply never read another identity's session.
     *
     *  Device case (user's 16:16–16:17 log, 2026-11-30): the
     *  reviver's CLI is alive (flag true, ports lying false) while
     *  the row evaluated is «free warp» — with the stamp set, the
     *  2.16 OR lit the row from the reviver's session. Here the
     *  identity check ("reviver" != "main") keeps it OFF; a live
     *  "main" session still lights it. A null tag (no CLI ever
     *  started) is never a match. */
    fun freeWarpRowActive(
        stampMatches: Boolean,
        sessionRunning: Boolean,
        sessionPortUp: Boolean,
        probePortUp: Boolean,
        sessionIdentityTag: String?
    ): Boolean =
        stampMatches && sessionIdentityTag == MAIN_TAG &&
            (sessionRunning || sessionPortUp || probePortUp)

    /** The row's second line (2.17 Item A): the warp peer endpoint
     *  (the gateway IP), in the same 13sp grey as the WG row's
     *  endpoint line — this is what makes the heights match, since
     *  both rows already share padding 16/12, marginBottom 14dp,
     *  cornerRadius 18dp and elevation 2dp. A record with no
     *  gateway yet falls back to its rung label, never a blank
     *  line (a blank line would shrink the row again). */
    fun warpRowSecondLine(gatewayIp: String, rungLabel: String): String =
        gatewayIp.ifBlank { rungLabel }

    /** Width (dp) of the rotated vertical edge label, the same
     *  formula the WG row's engineEdgeLabel uses: the label text
     *  at 12sp, rotated -90°, in a 30dp-wide edge strip. «وارپ»
     *  is 52, «وایرگارد» is 84, «امنزیا» is 68. */
    fun edgeLabelWidth(label: String): Int = minOf(110, label.length * 8 + 20)
}
