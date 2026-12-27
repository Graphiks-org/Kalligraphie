package org.graphiks.kalligraphie.api

/**
 * Unrounded design bounds of what a paint graph paints, Y up.
 *
 * They are computed in single precision, as the reference renderer does, so that a consumer rounding them
 * to device pixels gets the same boxes as a renderer following the same rule. They are not checked: after
 * a single-precision overflow a coordinate may be infinite or not-a-number, so a consumer that rounds
 * them checks that first.
 */
public data class GlyphPaintBounds(
    public val minX: Double,
    public val minY: Double,
    public val maxX: Double,
    public val maxY: Double,
)

/**
 * Design bounds of the graph: its declared [GlyphPaintIR.clipBounds] when the table has one — returned as
 * stored, empty or inverted included, the caller decides — otherwise the envelope of what is painted.
 *
 * The envelope is the union, over the solid outlines, the paths and the clip boxes, of the four corners of
 * the outline or path bounds transformed by the accumulated matrix. A solid or a gradient paints the
 * intersection of the stacked clips: without any clip, or when that intersection is empty, the whole
 * graph is unbounded, even when another node paints a bounded region. A clip whose child, transforms
 * aside, is a solid or a gradient is a painted region under the current matrix: a brush transform does
 * not move it. A composition unions both of its members.
 *
 * Returns `null` when the graph is unbounded or when nothing is painted.
 */
public fun GlyphPaintIR.designBounds(): GlyphPaintBounds? {
    clipBounds?.let { declared ->
        return GlyphPaintBounds(declared.minX.toDouble(), declared.minY.toDouble(), declared.maxX.toDouble(), declared.maxY.toDouble())
    }
    val envelope = PaintEnvelope(nodes)
    envelope.visit(rootNode)
    return envelope.box?.let { union -> GlyphPaintBounds(union[0].toDouble(), union[1].toDouble(), union[2].toDouble(), union[3].toDouble()) }
}

/** Graph traversal: a stack of matrices, a stack of clips, the union of the painted regions. */
private class PaintEnvelope(private val nodes: List<GlyphPaintNode>) {
    /** Current matrix `[xx, xy, dx, yx, yy, dy]` in design units: `x' = xx·x + xy·y + dx`, `y' = yx·x + yy·y + dy`. */
    private var matrix = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
    private val clips = ArrayList<FloatArray>()
    private var union: FloatArray? = null
    private var unbounded = false

    /** `null`: no box (unbounded, or nothing painted). */
    val box: FloatArray?
        get() = if (unbounded) null else union

    fun visit(index: Int) {
        when (val n = nodes[index]) {
            is GlyphPaintNode.SolidOutline -> unite(transform(matrix, n.outline.bounds))
            is GlyphPaintNode.Path -> unite(transform(matrix, n.path.bounds))
            is GlyphPaintNode.StrokePath -> {
                // The stroke extends half the width on each side of the path, in local space.
                // Miter joins can reach further; the envelope stays conservative by rounding up.
                val b = n.path.bounds
                val half = kotlin.math.ceil(n.width / 2.0).toInt()
                unite(transform(matrix, DesignBounds(b.minX - half, b.minY - half, b.maxX + half, b.maxY + half)))
            }
            is GlyphPaintNode.Solid, is GlyphPaintNode.LinearGradient, is GlyphPaintNode.RadialGradient,
            is GlyphPaintNode.SweepGradient,
            -> {
                when (val painted = intersection()) {
                    null -> unbounded = true
                    else -> unite(painted)
                }
            }
            is GlyphPaintNode.Group -> for (child in n.children) visit(child)
            is GlyphPaintNode.Transform -> {
                val saved = matrix
                matrix = multiply(
                    matrix,
                    n.matrix.xx.toFloat(), n.matrix.xy.toFloat(), n.matrix.dx.toFloat(),
                    n.matrix.yx.toFloat(), n.matrix.yy.toFloat(), n.matrix.dy.toFloat(),
                )
                visit(n.paint)
                matrix = saved
            }
            is GlyphPaintNode.Composite -> {
                visit(n.backdrop)
                visit(n.source)
            }
            is GlyphPaintNode.GlyphClip -> clip(n.outline.bounds, n.paint)
            is GlyphPaintNode.PathClip -> clip(n.path.bounds, n.paint)
        }
    }

    /** Clip by a box, then paint: the same rules as the painter (merged glyph and brush). */
    private fun clip(pathBox: DesignBounds, paint: Int) {
        var child = paint
        var local: FloatArray? = null
        while (true) {
            val n = nodes[child]
            if (n !is GlyphPaintNode.Transform) break
            local = local?.let {
                multiply(
                    it,
                    n.matrix.xx.toFloat(), n.matrix.xy.toFloat(), n.matrix.dx.toFloat(),
                    n.matrix.yx.toFloat(), n.matrix.yy.toFloat(), n.matrix.dy.toFloat(),
                )
            } ?: floatArrayOf(
                n.matrix.xx.toFloat(), n.matrix.xy.toFloat(), n.matrix.dx.toFloat(),
                n.matrix.yx.toFloat(), n.matrix.yy.toFloat(), n.matrix.dy.toFloat(),
            )
            child = n.paint
        }
        val n = nodes[child]
        val brush = n is GlyphPaintNode.Solid || n is GlyphPaintNode.LinearGradient ||
            n is GlyphPaintNode.RadialGradient || n is GlyphPaintNode.SweepGradient
        // A glyph painted directly under the current matrix: the brush transform does not move it.
        if (brush) {
            unite(transform(matrix, pathBox))
            return
        }
        clips.add(transform(matrix, pathBox))
        val saved = matrix
        if (local != null) matrix = multiply(matrix, local[0], local[1], local[2], local[3], local[4], local[5])
        visit(child)
        matrix = saved
        clips.removeAt(clips.size - 1)
    }

    /** Intersection of the stacked clips, `[xMin, yMin, xMax, yMax]`; `null` when empty or when there is no clip. */
    private fun intersection(): FloatArray? {
        if (clips.isEmpty()) return null
        var x0 = Float.NEGATIVE_INFINITY
        var y0 = Float.NEGATIVE_INFINITY
        var x1 = Float.POSITIVE_INFINITY
        var y1 = Float.POSITIVE_INFINITY
        for (clip in clips) {
            x0 = maxOf(x0, clip[0]); y0 = maxOf(y0, clip[1]); x1 = minOf(x1, clip[2]); y1 = minOf(y1, clip[3])
        }
        return if (x1 > x0 && y1 > y0) floatArrayOf(x0, y0, x1, y1) else null
    }

    private fun unite(region: FloatArray) {
        val current = union
        union = if (current == null) {
            region
        } else {
            floatArrayOf(
                minOf(current[0], region[0]), minOf(current[1], region[1]),
                maxOf(current[2], region[2]), maxOf(current[3], region[3]),
            )
        }
    }

    /** The four corners of [bounds] by [m]. */
    private fun transform(m: FloatArray, bounds: DesignBounds): FloatArray {
        var x0 = Float.POSITIVE_INFINITY
        var y0 = Float.POSITIVE_INFINITY
        var x1 = Float.NEGATIVE_INFINITY
        var y1 = Float.NEGATIVE_INFINITY
        for (k in 0 until 4) {
            val x = (if (k and 1 == 0) bounds.minX else bounds.maxX).toFloat()
            val y = (if (k and 2 == 0) bounds.minY else bounds.maxY).toFloat()
            val px = m[0] * x + m[1] * y + m[2]
            val py = m[3] * x + m[4] * y + m[5]
            x0 = minOf(x0, px); y0 = minOf(y0, py); x1 = maxOf(x1, px); y1 = maxOf(y1, py)
        }
        return floatArrayOf(x0, y0, x1, y1)
    }

    /** Product `a · b` (b first) of two matrices `[xx, xy, dx, yx, yy, dy]`. */
    private fun multiply(a: FloatArray, bxx: Float, bxy: Float, bdx: Float, byx: Float, byy: Float, bdy: Float): FloatArray =
        floatArrayOf(
            a[0] * bxx + a[1] * byx, a[0] * bxy + a[1] * byy, a[0] * bdx + a[1] * bdy + a[2],
            a[3] * bxx + a[4] * byx, a[3] * bxy + a[4] * byy, a[3] * bdx + a[4] * bdy + a[5],
        )
}
