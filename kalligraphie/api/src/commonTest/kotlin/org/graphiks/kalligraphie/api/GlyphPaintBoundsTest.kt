package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GlyphPaintBoundsTest {
    private val red = GlyphColor(255, 0, 0)

    /** Empty outline with the given bounds: the traversal reads its bounds only. */
    private fun outline(minX: Int, minY: Int, maxX: Int, maxY: Int) = GlyphOutlineIR(
        glyphId = 1, unitsPerEm = 1000, bounds = DesignBounds(minX, minY, maxX, maxY), contours = emptyList(), pointCount = 0,
        limits = GlyphOutlineLimits(maxBytes = 1_024, maxContours = 8, maxPoints = 64, maxCompositeDepth = 4, maxCompositeComponents = 8),
    )

    private fun path(minX: Int, minY: Int, maxX: Int, maxY: Int) = GlyphPaintPath(
        listOf(
            GlyphPaintPathCommand.MoveTo(minX.toDouble(), minY.toDouble()),
            GlyphPaintPathCommand.LineTo(maxX.toDouble(), maxY.toDouble()),
            GlyphPaintPathCommand.Close,
        ),
    )

    private fun graph(vararg nodes: GlyphPaintNode, clipBounds: DesignBounds? = null) =
        GlyphPaintIR(3, nodes.lastIndex, nodes.toList(), clipBounds)

    @Test
    fun declaredClipBoxIsReturnedAsStored() {
        val declared = graph(GlyphPaintNode.Solid(red, 1.0), clipBounds = DesignBounds(5, 6, 7, 8))
        assertEquals(GlyphPaintBounds(5.0, 6.0, 7.0, 8.0), declared.designBounds())
        val inverted = graph(GlyphPaintNode.Solid(red, 1.0), clipBounds = DesignBounds(7, 6, 5, 8))
        assertEquals(GlyphPaintBounds(7.0, 6.0, 5.0, 8.0), inverted.designBounds())
    }

    @Test
    fun unionOfSolidOutlines() {
        val stacked = graph(
            GlyphPaintNode.SolidOutline(outline(0, 0, 10, 10), red),
            GlyphPaintNode.SolidOutline(outline(20, 30, 25, 35), red),
            GlyphPaintNode.Group(listOf(0, 1)),
        )
        assertEquals(GlyphPaintBounds(0.0, 0.0, 25.0, 35.0), stacked.designBounds())
    }

    @Test
    fun transformedOutlineIsBoundedByItsCorners() {
        val scaled = graph(
            GlyphPaintNode.SolidOutline(outline(0, 0, 10, 10), red),
            GlyphPaintNode.Transform(0, GlyphAffineTransform(xx = 2.0, xy = 0.0, yx = 0.0, yy = 2.0, dx = 100.0, dy = 50.0)),
        )
        assertEquals(GlyphPaintBounds(100.0, 50.0, 120.0, 70.0), scaled.designBounds())
    }

    @Test
    fun rotatedOutlineIsBoundedByItsFourCorners() {
        // Quarter turn: (0,0) to (0,0), (10,0) to (0,10), (0,10) to (-10,0), (10,10) to (-10,10).
        val rotated = graph(
            GlyphPaintNode.SolidOutline(outline(0, 0, 10, 10), red),
            GlyphPaintNode.Transform(0, GlyphAffineTransform(xx = 0.0, xy = -1.0, yx = 1.0, yy = 0.0, dx = 0.0, dy = 0.0)),
        )
        assertEquals(GlyphPaintBounds(-10.0, 0.0, 0.0, 10.0), rotated.designBounds())
    }

    @Test
    fun boundsAreComputedInSinglePrecisionAndReturnedUnrounded() {
        // The single-precision product 0.1f * 3f is the float nearest to 0.3: 0.30000001192092896 as a
        // double. In double precision it is 0.30000000000000004; rounded to design units, 0.0 or 1.0.
        val squeezed = graph(
            GlyphPaintNode.SolidOutline(outline(0, 0, 3, 1), red),
            GlyphPaintNode.Transform(0, GlyphAffineTransform(xx = 0.1, xy = 0.0, yx = 0.0, yy = 1.0, dx = 0.0, dy = 0.0)),
        )
        assertEquals(GlyphPaintBounds(0.0, 0.0, 0.30000001192092896, 1.0), squeezed.designBounds())
    }

    @Test
    fun fillWithoutClipIsUnbounded() {
        assertNull(graph(GlyphPaintNode.Solid(red, 1.0)).designBounds())
        val identity = GlyphAffineTransform(xx = 1.0, xy = 0.0, yx = 0.0, yy = 1.0, dx = 0.0, dy = 0.0)
        assertNull(graph(GlyphPaintNode.Solid(red, 1.0), GlyphPaintNode.Transform(0, identity)).designBounds())
    }

    @Test
    fun brushUnderAClipPaintsTheClipBox() {
        val underClip = graph(GlyphPaintNode.Solid(red, 1.0), GlyphPaintNode.GlyphClip(outline(0, 0, 50, 40), 0))
        assertEquals(GlyphPaintBounds(0.0, 0.0, 50.0, 40.0), underClip.designBounds())
    }

    @Test
    fun brushTransformUnderAClipDoesNotMoveTheBox() {
        val transformedBrush = graph(
            GlyphPaintNode.Solid(red, 1.0),
            GlyphPaintNode.Transform(0, GlyphAffineTransform(xx = 3.0, xy = 0.0, yx = 0.0, yy = 3.0, dx = 500.0, dy = 500.0)),
            GlyphPaintNode.GlyphClip(outline(0, 0, 50, 40), 1),
        )
        assertEquals(GlyphPaintBounds(0.0, 0.0, 50.0, 40.0), transformedBrush.designBounds())
    }

    @Test
    fun transformsUnderAClipAreAccumulatedInPaintOrder() {
        val underClip = graph(
            GlyphPaintNode.SolidOutline(outline(0, 0, 10, 10), red),
            GlyphPaintNode.Transform(0, GlyphAffineTransform(xx = 1.0, xy = 0.0, yx = 0.0, yy = 1.0, dx = 100.0, dy = 50.0)),
            GlyphPaintNode.Transform(1, GlyphAffineTransform(xx = 2.0, xy = 0.0, yx = 0.0, yy = 2.0, dx = 0.0, dy = 0.0)),
            GlyphPaintNode.GlyphClip(outline(0, 0, 50, 40), 2),
        )
        // The clip box itself is not united: an outline under a clip paints its own box, uncut. Moved by
        // (100, 50) then scaled by 2, the outline spans (200, 100) to (220, 120). The transforms reversed
        // would give (100, 50) to (120, 70); not accumulated at all, (0, 0) to (10, 10).
        assertEquals(GlyphPaintBounds(200.0, 100.0, 220.0, 120.0), underClip.designBounds())
    }

    @Test
    fun nestedClipsIntersect() {
        val nested = graph(
            GlyphPaintNode.Solid(red, 1.0),
            GlyphPaintNode.Group(listOf(0)),
            GlyphPaintNode.PathClip(path(10, 10, 60, 20), 1),
            GlyphPaintNode.GlyphClip(outline(0, 0, 50, 40), 2),
        )
        assertEquals(GlyphPaintBounds(10.0, 10.0, 50.0, 20.0), nested.designBounds())
    }

    @Test
    fun emptyIntersectionOfStackedClipsLeavesNoBox() {
        // Rule of the reference renderer, kept as is: an empty intersection leaves the graph unbounded.
        val disjoint = graph(
            GlyphPaintNode.Solid(red, 1.0),
            GlyphPaintNode.Group(listOf(0)),
            GlyphPaintNode.PathClip(path(60, 60, 70, 70), 1),
            GlyphPaintNode.GlyphClip(outline(0, 0, 50, 40), 2),
        )
        assertNull(disjoint.designBounds())
    }

    @Test
    fun compositeUnionsBothSides() {
        val composed = graph(
            GlyphPaintNode.Solid(red, 1.0),
            GlyphPaintNode.GlyphClip(outline(0, 0, 10, 10), 0),
            GlyphPaintNode.SolidOutline(outline(20, 20, 30, 30), red),
            GlyphPaintNode.Composite(source = 1, backdrop = 2, mode = GlyphPaintCompositionMode.SOURCE_OVER),
        )
        assertEquals(GlyphPaintBounds(0.0, 0.0, 30.0, 30.0), composed.designBounds())
    }

    @Test
    fun nothingPaintedHasNoBounds() {
        assertNull(graph(GlyphPaintNode.Group(emptyList())).designBounds())
    }
}
