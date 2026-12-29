package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class FontFaceStatContractTest {
    private open class TestFace : FontFace {
        override val id: FontFaceId = FontFaceId(FontSourceId.Opaque("test", "0", "face"), 0)
        override val metadata: FontFaceMetadata = FontFaceMetadata("Test", "Regular", 1000, 10)
        override fun instantiate(descriptor: FontInstanceDescriptor): FontOperationResult<FontInstance> =
            error("not used")
    }

    @Test
    fun defaultStatIsATypedUnsupportedFailure() {
        val result = TestFace().stat()

        val failure = assertIs<FontOperationResult.Failure>(result)
        val error = assertIs<FontError.UnsupportedRepresentationProfile>(failure.error)
        assertEquals("font.unsupported-representation-profile", error.code)
        assertEquals("This font face does not provide a STAT surface.", error.message)
        assertEquals("font.unsupported-representation-profile", failure.diagnostics.single().code)
    }

    @Test
    fun overrideMayReportSuccessNullWhenProvidedSurfaceHasNoUsableTable() {
        val face = object : TestFace() {
            override fun stat(): FontOperationResult<StatTable?> = FontOperationResult.Success(null)
        }

        val success = assertIs<FontOperationResult.Success<StatTable?>>(face.stat())
        assertNull(success.value)
    }

    @Test
    fun overrideStatTableRoundTrips() {
        val table = StatTable(
            axisValueTables = listOf(
                StatAxisValue(
                    axisTag = "wght",
                    format = 1,
                    values = listOf(400f),
                    flags = 0,
                    nameId = 256,
                ),
            ),
        )
        val face = object : TestFace() {
            override fun stat(): FontOperationResult<StatTable?> = FontOperationResult.Success(table)
        }

        val success = assertIs<FontOperationResult.Success<StatTable?>>(face.stat())
        assertEquals(table, success.value)
    }
}
