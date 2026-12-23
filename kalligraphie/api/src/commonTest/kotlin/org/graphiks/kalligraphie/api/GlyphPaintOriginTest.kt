package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class GlyphPaintOriginTest {
    private val node = GlyphPaintNode.Solid(GlyphColor(0, 0, 0), 1.0)

    @Test
    fun aGraphBuiltByHandDefaultsToTheVersion1Origin() {
        val graph = GlyphPaintIR(schemaVersion = 3, rootNode = 0, nodes = listOf(node))
        assertEquals(GlyphPaintOrigin.COLR_V1, graph.origin)
        val stated = GlyphPaintIR(schemaVersion = 3, rootNode = 0, nodes = listOf(node), origin = GlyphPaintOrigin.COLR_V1)
        assertEquals(graph, stated)
    }

    @Test
    fun graphsThatDifferOnlyByOriginAreNotEqual() {
        val version1 = GlyphPaintIR(schemaVersion = 3, rootNode = 0, nodes = listOf(node))
        val layerStack = GlyphPaintIR(schemaVersion = 3, rootNode = 0, nodes = listOf(node), origin = GlyphPaintOrigin.LEGACY_LAYERS)
        assertNotEquals(version1, layerStack)
        assertNotEquals(version1.hashCode(), layerStack.hashCode())
    }

    @Test
    fun theOriginAppearsInTheDescription() {
        val layerStack = GlyphPaintIR(schemaVersion = 3, rootNode = 0, nodes = listOf(node), origin = GlyphPaintOrigin.LEGACY_LAYERS)
        assertTrue(layerStack.toString().endsWith("clipBounds=null, origin=LEGACY_LAYERS)"), layerStack.toString())
    }
}
