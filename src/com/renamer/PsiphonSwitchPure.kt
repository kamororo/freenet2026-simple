package com.renamer

/**
 * v1.19 (user item 6 — «وقتی کاربر از طریق وارپ و سایفون به یک
 * لوکیشن وصله … اگر روی لیست انتخاب خروجی زد و یک کشوری رو انتخاب
 * کرد بدون قطع کردن فیلترشکن باید سوئیچ بکنه») — the live exit
 * switch decision, pure so the JVM suite pins it.
 *
 * RULES (the user order, in code):
 *  - picking the SAME country as the live exit is a no-op;
 *  - picking while DISCONNECTED only saves the pick;
 *  - picking while a connect is IN PROGRESS refuses (never a
 *    second connect);
 *  - a switch keeps the VPN up (button stays green, a brief
 *    «switching» state is fine, never «disconnected»);
 *  - a failed switch KEEPS the old session (revert-dial the old
 *    exit); only when the revert also fails does the app give up
 *    and report disconnected — honestly, never silently.
 *  - a pick outside the method's dialable regions is refused up
 *    front (zero-candidate regions never dial — the cNBB wedge).
 *
 * The switch itself is a new in-service mode (MSG_SWITCH_EXIT):
 * the old controller stops, the TUN + tun2proxy bridge stay up,
 * the new region dials through the same WARP leg, onConnected
 * takes its bridged-reuse branch. Traffic IS interrupted while
 * the old controller is down and the new region dials (10–60 s);
 * only button-stays-green and TUN-stays-up are achievable — the
 * "no interruption" reading is false and must never be promised.
 */
object PsiphonSwitchPure {

    /** What a pick does. */
    enum class PickAction { NOOP_SAME_COUNTRY, SAVE_ONLY, REFUSE_CONNECTING, SWITCH, REFUSE_NO_SERVERS }

    /**
     * Decide what picking [pickedCode] does. [liveExitCode] is the
     * live session's exit country ("" when the live session is
     * auto / unstamped); [connected] is whether a session is live;
     * [connecting] is whether a connect is in progress;
     * [dialableRegions] is the method's dialable set (empty =
     * unknown — do not refuse on an unknown set).
     */
    fun decidePick(
        pickedCode: String,
        liveExitCode: String,
        connected: Boolean,
        connecting: Boolean,
        dialableRegions: Set<String>,
    ): PickAction {
        if (connecting) return PickAction.REFUSE_CONNECTING
        if (!connected) return PickAction.SAVE_ONLY
        val pick = pickedCode.trim().uppercase()
        val live = liveExitCode.trim().uppercase()
        if (pick == live) return PickAction.NOOP_SAME_COUNTRY
        if (pick.isNotEmpty() && pick != "AUTO" && dialableRegions.isNotEmpty() && pick !in dialableRegions) {
            return PickAction.REFUSE_NO_SERVERS
        }
        return PickAction.SWITCH
    }

    /** The switch's outcome, for the caller to act on. */
    enum class SwitchOutcome { SWITCHED, REVERTED, FAILED_GAVE_UP }

    /**
     * After a switch attempt: [newDialOk] is whether the new exit
     * verified; [revertOk] is whether the old-exit revert dial
     * verified (only consulted when the new dial failed).
     * A failed new dial + a good revert = REVERTED (stay on the
     * old location, never disconnected). Both failed = FAILED_GAVE_UP
     * (tear down honestly — the old session is gone).
     */
    fun decideOutcome(newDialOk: Boolean, revertOk: Boolean): SwitchOutcome = when {
        newDialOk -> SwitchOutcome.SWITCHED
        revertOk -> SwitchOutcome.REVERTED
        else -> SwitchOutcome.FAILED_GAVE_UP
    }
}
