package com.renamer

/**
 * فری‌نت ساده — the home background, pure (v1.4, Theme 1 only).
 *
 * The EXACT night photo (design-night-exact.jpg, 458×936 for
 * a 360dp screen): a deep dark-purple diagonal gradient and
 * a geometric network/mesh (plexus) texture in two patches
 * (top-left + bottom-right). Day is the SAME texture — only
 * the background is light.
 *
 * v1.4: the two long light-wave ribbons are DELETED (the
 * user: two long ugly lines) — the background is gradient +
 * mesh ONLY, in both modes and both panes (home + settings
 * share this drawable). Theme 2 is deleted with its waves.
 *
 * The mesh nodes are FIXED coordinates, not random: the
 * device render and the JVM/PIL verification render use the
 * same list, so the two are comparable node for node. Edges
 * join each node to its two nearest neighbours (deduplicated).
 *
 * The mesh colour is STATE-AWARE, like the halo: always a
 * SOFTER, more muted version of the button's colour in that
 * state (purple / AMBER / GREEN), so the whole page — ring,
 * glow, mesh — breathes with the button.
 *
 * Pure JVM (no Android imports): the JVM harness compiles
 * this file for real and pins the node lists, the edges and
 * the state → colour table.
 */
object SimpleHomeBackground {

    /** Background gradient stops (top-left → mid →
     *  bottom-right), per theme. Night measured from the
     *  photo: #331F52 top-left, #14172A bottom. Day: the
     *  same design, only light. */
    fun bgTopHex(dark: Boolean): String = if (dark) "#331F52" else "#F2F0FA"
    fun bgMidHex(dark: Boolean): String = if (dark) "#1E1B3A" else "#EDEFF5"
    fun bgBottomHex(dark: Boolean): String = if (dark) "#12142A" else "#E3E5EE"

    /** Mesh nodes (x, y as fractions of the view) in the
     *  TOP patch (photo: the mesh spans the whole top,
     *  densest at the top-left, roughly x 0–0.8, y 0–0.38):
     *  a loose triangulated grid, 28 nodes. */
    val MESH_NODES_TL: List<Pair<Float, Float>> = listOf(
        0.03f to 0.02f, 0.12f to 0.06f, 0.22f to 0.03f,
        0.32f to 0.08f, 0.42f to 0.04f, 0.50f to 0.10f,
        0.58f to 0.05f, 0.66f to 0.10f, 0.74f to 0.06f,
        0.06f to 0.12f, 0.16f to 0.14f, 0.28f to 0.12f,
        0.38f to 0.16f, 0.48f to 0.14f, 0.58f to 0.18f,
        0.68f to 0.16f, 0.78f to 0.20f, 0.02f to 0.22f,
        0.12f to 0.24f, 0.24f to 0.22f, 0.34f to 0.26f,
        0.46f to 0.24f, 0.56f to 0.28f, 0.66f to 0.26f,
        0.08f to 0.32f, 0.20f to 0.34f, 0.32f to 0.32f,
        0.44f to 0.36f
    )

    /** Mesh nodes in the BOTTOM patch (photo: the mesh
     *  spans the whole bottom, densest at the bottom-right,
     *  roughly x 0.2–1.0, y 0.66–1.0): 22 nodes. */
    val MESH_NODES_BR: List<Pair<Float, Float>> = listOf(
        0.24f to 0.68f, 0.34f to 0.72f, 0.44f to 0.68f,
        0.58f to 0.68f, 0.68f to 0.70f, 0.78f to 0.67f,
        0.88f to 0.70f, 0.96f to 0.68f, 0.28f to 0.80f,
        0.40f to 0.78f, 0.52f to 0.82f, 0.62f to 0.78f,
        0.72f to 0.80f, 0.84f to 0.78f, 0.94f to 0.82f,
        0.24f to 0.90f, 0.36f to 0.92f, 0.48f to 0.90f,
        0.60f to 0.90f, 0.72f to 0.92f, 0.84f to 0.90f,
        0.95f to 0.93f
    )

    /** Mesh edges: each node joins its two nearest
     *  neighbours (deduplicated, lower index first). */
    fun meshEdges(nodes: List<Pair<Float, Float>>): List<Pair<Int, Int>> {
        val out = mutableSetOf<Pair<Int, Int>>()
        for (i in nodes.indices) {
            val near = nodes.indices
                .filter { it != i }
                .sortedBy { j ->
                    val dx = nodes[j].first - nodes[i].first
                    val dy = nodes[j].second - nodes[i].second
                    dx * dx + dy * dy
                }
                .take(2)
            for (j in near) {
                out += if (i < j) i to j else j to i
            }
        }
        return out.sortedWith(compareBy({ it.first }, { it.second }))
    }

    /** The mesh colour for a state: a softer, muted version
     *  of the button's colour — purple / AMBER / GREEN.
     *  [state] is "disconnected" / "connecting" / "connected".
     *  v1.4: the mesh recolors LIVE with the state (the
     *  activity eases the background on every state change,
     *  not only on the next onResume) — in BOTH panes, since
     *  home + settings share this drawable. */
    fun meshColorHex(state: String, dark: Boolean): String = when (state) {
        "connecting" -> if (dark) "#C79A4B" else "#D9B36A"
        "connected" -> if (dark) "#4CAF7D" else "#7CC9A0"
        else -> if (dark) "#8E7CC3" else "#B9A8E0"
    }
}
