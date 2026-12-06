package com.renamer

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator

/**
 * فری‌نت ساده — the home background, drawn (v1.4).
 *
 * ONE design only (Theme 2 deleted, user order): the EXACT
 * purple photo (design-night-exact.jpg) — a deep dark-purple
 * diagonal gradient + a geometric mesh (plexus) texture in
 * two patches (top-left + bottom-right). Day is the SAME
 * texture — only the background is light.
 *
 * v1.4: the two long light-wave ribbons are DELETED (the
 * user: two long ugly lines) — the background is gradient +
 * mesh ONLY. Home + settings share this drawable (it is the
 * root's background), so the settings pane's mesh breathes
 * with the button exactly like the home page's.
 *
 * The node list comes from the pure design file (fixed
 * coordinates, so the device render and the verification
 * render match).
 *
 * STATE-AWARE: the mesh colour eases toward the state's
 * softer colour over 600 ms ([setState]) — the whole page
 * breathes with the button (purple / AMBER / GREEN), never
 * a hard jump. The activity calls [setState] on EVERY state
 * change (not only onResume) — v1.3 eased it only inside
 * applyTheme, so while the app stayed open the mesh kept
 * the disconnected colour through a whole connect.
 */
class HomeBackgroundDrawable(
    ctx: Context,
    private val dark: Boolean,
    initialState: String
) : Drawable() {

    private val density = ctx.resources.displayMetrics.density

    // The mesh colour (the only colour slot left — the waves
    // are deleted).
    private var colorHex = SimpleHomeBackground.meshColorHex(initialState, dark)
    private var colorTarget = colorHex
    private var animator: ValueAnimator? = null

    // Cached geometry for the current bounds.
    private var cacheW = 0
    private var cacheH = 0
    private var cacheTlNodes: List<Pair<Float, Float>> = emptyList()
    private var cacheBrNodes: List<Pair<Float, Float>> = emptyList()
    private var cacheTlEdges: List<Pair<Int, Int>> = emptyList()
    private var cacheBrEdges: List<Pair<Int, Int>> = emptyList()

    private fun dp(v: Float): Float = v * density

    /** Move the mesh colour to a new state, easing over
     *  600 ms (no hard jump). */
    fun setState(state: String) {
        val target = SimpleHomeBackground.meshColorHex(state, dark)
        if (target == colorTarget) return
        colorTarget = target
        val from = colorHex
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 600
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                colorHex = SimpleHalo.blendHex(from, colorTarget, a.animatedValue as Float)
                invalidateSelf()
            }
            start()
        }
    }

    private fun ensureCache(w: Int, h: Int) {
        if (w == cacheW && h == cacheH) return
        cacheW = w
        cacheH = h
        val wf = w.toFloat()
        val hf = h.toFloat()
        cacheTlNodes = SimpleHomeBackground.MESH_NODES_TL.map { (x, y) -> x * wf to y * hf }
        cacheBrNodes = SimpleHomeBackground.MESH_NODES_BR.map { (x, y) -> x * wf to y * hf }
        cacheTlEdges = SimpleHomeBackground.meshEdges(SimpleHomeBackground.MESH_NODES_TL)
        cacheBrEdges = SimpleHomeBackground.meshEdges(SimpleHomeBackground.MESH_NODES_BR)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        // 1. Diagonal gradient (top-left → bottom-right).
        val bgPaint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    Color.parseColor(SimpleHomeBackground.bgTopHex(dark)),
                    Color.parseColor(SimpleHomeBackground.bgMidHex(dark)),
                    Color.parseColor(SimpleHomeBackground.bgBottomHex(dark))),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), bgPaint)
        ensureCache(b.width(), b.height())
        // 2. Mesh: thin lines + small dots.
        val meshPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor(colorHex)
            alpha = if (dark) 50 else 75
            strokeWidth = dp(1f)
        }
        val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor(colorHex)
            alpha = if (dark) 100 else 140
        }
        fun drawPatch(nodes: List<Pair<Float, Float>>, edges: List<Pair<Int, Int>>) {
            for ((i, j) in edges) {
                val a = nodes[i]
                val c = nodes[j]
                canvas.drawLine(a.first, a.second, c.first, c.second, meshPaint)
            }
            for ((x, y) in nodes) canvas.drawCircle(x, y, dp(1.5f), nodePaint)
        }
        drawPatch(cacheTlNodes, cacheTlEdges)
        drawPatch(cacheBrNodes, cacheBrEdges)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
