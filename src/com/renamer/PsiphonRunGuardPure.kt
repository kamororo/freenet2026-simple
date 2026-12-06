package com.renamer

/**
 * v1.23 — the stale-run guard, pure form.
 *
 * WHY (device log https://pb.echo-333.workers.dev/Q7Hf,
 * 2026-12-06 16:14:53–16:18:04 Tehran, v1.22): the edge tap
 * at 16:16:46.60 loaded 11 entries (DE first) in the main
 * process, but the :psiphon service that started ran the OLD
 * Fastly run — "1 server entries loaded (provider filter:
 * 493 -> 1)", "CDN provider Fastly", "attempt 1/1: CA entry"
 * (Q7Hf L251-256) — and died at 16:16:46.94, the SAME SECOND
 * as its ConnectingServer, with "no verdict in 20s"
 * (L285). The real edge intent was delivered only afterwards
 * (its invocation line lands at 16:16:47.06, L318) and the
 * real edge run started at 16:16:47.56. Android redelivered
 * a STALE start intent first (the previous run's), and the
 * service had no way to tell it from the current run's —
 * it just ran what it got. The same redelivery shape also
 * fired at 16:15:39.25 / 16:15:39.53 (invocation=4 delivered
 * TWICE — the second delivery superseded the first run
 * mid-dial and re-ran the same config).
 *
 * THE GUARD (three parts, all pinned in TestV123Model):
 *  1. The main process writes the CURRENT run's descriptor
 *     ([RunDescriptor]) to filesDir BEFORE startService.
 *     The service accepts a start ONLY when its (gen,
 *     invocation) matches the descriptor — a redelivered
 *     stale intent never matches and is ignored, never
 *     dialling, never killing anything.
 *  2. A start whose (gen, invocation) equals the run the
 *     service already started is a DUPLICATE delivery and is
 *     ignored too — a redelivery must never supersede the
 *     live run and re-run the same config.
 *  3. Every attempt's deadline is anchored at THAT
 *     attempt's own start ([attemptDeadlineMs]) — never at a
 *     run-anchored value a stale run could have expired
 *     already. The failure line logs the ACTUAL elapsed
 *     seconds ([elapsedSeconds]), so a 0.1 s cut can never
 *     again masquerade as "no verdict in 20s".
 *
 * The descriptor also carries the run's entry set (provider
 * + entry count + first-entry prefix) so the service can
 * verify the start carries the CURRENT run's entries before
 * dialling — a start that passes the (gen, invocation)
 * check but carries another run's entries fails loudly
 * instead of dialling them.
 */
object PsiphonRunGuardPure {

    /** One connect run, as the main process describes it. */
    data class RunDescriptor(
        val gen: Int,
        val invocationId: Long,
        val method: String,
        val provider: String,
        val entryCount: Int,
        /** First 16 hex chars of the run's first candidate entry ("" when none). */
        val firstEntryPrefix: String,
        val startedAtMs: Long,
    )

    /** The descriptor file's name (filesDir). */
    const val CURRENT_RUN_FILE = "psiphon_current_run.txt"

    /** Encode a descriptor (one "key=value" line per field). */
    fun encode(d: RunDescriptor): String = listOf(
        "gen=${d.gen}",
        "invocation=${d.invocationId}",
        "method=${d.method}",
        "provider=${d.provider}",
        "entries=${d.entryCount}",
        "first=${d.firstEntryPrefix}",
        "startedAtMs=${d.startedAtMs}",
    ).joinToString("\n")

    /** Parse a descriptor file's text, or null when it is missing / malformed. */
    fun parse(raw: String?): RunDescriptor? {
        if (raw.isNullOrBlank()) return null
        val map = HashMap<String, String>()
        for (line in raw.split('\n')) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val eq = t.indexOf('=')
            if (eq <= 0) continue
            map[t.substring(0, eq).trim()] = t.substring(eq + 1).trim()
        }
        val gen = map["gen"]?.toIntOrNull() ?: return null
        val invocation = map["invocation"]?.toLongOrNull() ?: return null
        val method = map["method"]?.takeIf { it.isNotEmpty() } ?: return null
        val provider = map["provider"]?.takeIf { it.isNotEmpty() } ?: return null
        val entries = map["entries"]?.toIntOrNull() ?: return null
        val first = map["first"] ?: ""
        val startedAt = map["startedAtMs"]?.toLongOrNull() ?: return null
        return RunDescriptor(gen, invocation, method, provider, entries, first, startedAt)
    }

    /** True when this start IS the current run: the descriptor
     *  exists and its (gen, invocation) match the intent's.
     *  Anything else — a stale redelivery, a duplicate from
     *  another run, a missing descriptor — is NOT current
     *  and must be ignored. */
    fun isCurrentStart(descriptor: RunDescriptor?, gen: Int, invocationId: Long): Boolean =
        descriptor != null && descriptor.gen == gen && descriptor.invocationId == invocationId

    /** True when this start is a DUPLICATE delivery of the run
     *  the service already started ([lastGen]/[lastInvocation]
     *  are what the service last accepted; -1 / 0 = none yet).
     *  A duplicate must never supersede the live run. */
    fun isDuplicateStart(lastGen: Int, lastInvocationId: Long, gen: Int, invocationId: Long): Boolean =
        lastGen >= 0 && lastGen == gen && lastInvocationId == invocationId

    /** True when the start's entry set matches the current
     *  run's descriptor (same provider, same entry count,
     *  same first entry) — the tripwire that catches a start
     *  carrying another run's entries even if its (gen,
     *  invocation) somehow matched. */
    fun entrySetMatches(
        descriptor: RunDescriptor?,
        provider: String,
        entryCount: Int,
        firstEntryPrefix: String,
    ): Boolean {
        if (descriptor == null) return false
        return descriptor.provider == provider &&
            descriptor.entryCount == entryCount &&
            descriptor.firstEntryPrefix == firstEntryPrefix
    }

    /** An attempt's deadline, anchored at THAT attempt's own
     *  start — never at the run start. Two attempts started
     *  at different times get different deadlines; a stale
     *  run's deadline can never truncate a new attempt. */
    fun attemptDeadlineMs(attemptStartedAtMs: Long, budgetMs: Long): Long =
        attemptStartedAtMs + budgetMs

    /** Whole elapsed seconds between two timestamps (the
     *  failure line logs THIS, never the slice length). */
    fun elapsedSeconds(startedAtMs: Long, nowMs: Long): Long =
        ((nowMs - startedAtMs) / 1000L).coerceAtLeast(0L)
}
