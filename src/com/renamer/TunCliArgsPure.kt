package com.renamer

/**
 * v1.16 (item 3 — the :tun fdsan crash) — the final tun2proxy
 * CLI args, built pure so the JVM suite pins them.
 *
 * THE BUG: Tun2proxyHostService's KDoc claimed tun2proxy
 * "always runs with `--close-fd-on-drop false`", but neither
 * the caller (PsiphonVpnService's bridge args) nor the host
 * ever added the flag — the CLI default closes the fd on
 * shutdown, so native code closed the TUN fd while the host's
 * ParcelFileDescriptor still owned it, and fdsan aborted the
 * :tun process (SIGABRT: "attempted to close file descriptor
 * 127, expected to be unowned, actually owned by
 * ParcelFileDescriptor"). The host's ParcelFileDescriptor is
 * the single owner of the host-side duplicate: it is closed
 * by stopTun2proxy AFTER the worker exits, so native must
 * NEVER close it.
 *
 * [build] is the single choke point: it strips any stale
 * --close-fd-on-drop / --tun-fd / --verbosity the caller
 * passed and appends the canonical tail — verbosity off
 * (tun2proxy 0.7.21's log callback panics on a line holding
 * a NUL byte), --close-fd-on-drop false (native never closes
 * a descriptor it does not own), --tun-fd <fd> (the
 * process-local number, filled in by the host).
 */
object TunCliArgsPure {

    /** The flag whose absence crashed the :tun process. */
    const val CLOSE_FD_ON_DROP_FALSE = "--close-fd-on-drop false"

    fun build(baseArgs: String, tunFd: Int): String {
        var args = baseArgs.trim()
        args = Regex("--close-fd-on-drop\\s+\\S+").replace(args, "")
        args = Regex("--tun-fd\\s+\\S+").replace(args, "")
        args = Regex("--verbosity\\s+\\S+").replace(args, "")
        args = args.trim().replace(Regex("\\s+"), " ")
        val tail = "--verbosity off $CLOSE_FD_ON_DROP_FALSE --tun-fd $tunFd"
        return if (args.isEmpty()) tail else "$args $tail"
    }

    /** True when the built args forbid native from closing the fd. */
    fun neverClosesFd(args: String): Boolean =
        CLOSE_FD_ON_DROP_FALSE in args && "--close-fd-on-drop true" !in args
}
