package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class GlyphPaintTransformKindTest {
    private val matrix = GlyphAffineTransform(xx = 1.0, xy = 0.5, yx = 0.0, yy = 1.0, dx = 0.0, dy = 0.0)

    @Test
    fun aTransformBuiltByHandDefaultsToTheAffineKind() {
        assertEquals(GlyphPaintTransformKind.AFFINE, GlyphPaintNode.Transform(0, matrix).kind)
    }

    @Test
    fun theKindTakesPartInEqualityAndDescription() {
        val byHand = GlyphPaintNode.Transform(0, matrix)
        val skew = byHand.copy(kind = GlyphPaintTransformKind.SKEW)
        assertEquals(GlyphPaintTransformKind.SKEW, skew.kind)
        assertNotEquals(byHand, skew)
        assertTrue(byHand.toString().endsWith("kind=AFFINE)"), byHand.toString())
    }
}
