package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OpenTypeFontDataTest {
    private val faceA = FontFaceId(FontSourceId.Opaque("provider", "generation", "a"), 0)
    private val faceB = FontFaceId(FontSourceId.Opaque("provider", "generation", "b"), 1)

    @Test
    fun constructorCapturesItsInputAndReturnsOwnedCopies() {
        val source = byteArrayOf(1, 2, 3)
        val data = OpenTypeFontData(faceA, source)
        source[0] = 9
        assertEquals(faceA, data.face)
        assertEquals(3, data.sizeInBytes)
        assertContentEquals(byteArrayOf(1, 2, 3), data.copyBytes())
        data.copyBytes()[1] = 8
        assertContentEquals(byteArrayOf(1, 2, 3), data.copyBytes(), "a returned copy never changes the container")
    }

    @Test
    fun withFaceSharesTheCapturedBytesUnderAnotherIdentity() {
        val data = OpenTypeFontData(faceA, byteArrayOf(1, 2, 3))
        val renamed = data.withFace(faceB)
        assertEquals(faceB, renamed.face)
        assertEquals(faceA, data.face, "the original keeps its identity")
        assertEquals(data.sizeInBytes, renamed.sizeInBytes)
        assertContentEquals(data.copyBytes(), renamed.copyBytes())
        renamed.copyBytes()[0] = 7
        assertContentEquals(byteArrayOf(1, 2, 3), data.copyBytes(), "copies stay caller-owned")
    }

    @Test
    fun rejectsEmptyBytes() {
        assertFailsWith<IllegalArgumentException> { OpenTypeFontData(faceA, ByteArray(0)) }
    }
}
