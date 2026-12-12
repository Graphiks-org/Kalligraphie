package org.graphiks.kalligraphie

import org.graphiks.kalligraphie.api.FontCatalogSnapshot
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontSourceProvenance
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class EmbeddedCollectionCatalogTest {
    @Test
    fun loadsAllFacesFromAnEmbeddedCollectionPreservingFaceIndices() {
        for (v2 in listOf(false, true)) {
            val catalog = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
                Kalligraphie.embedded(collectionBytes(v2), FontSourceProvenance("liberation-amiri.ttc")),
            ).value

            assertEquals(listOf(0, 1), catalog.faces.map { it.id.faceIndex })
            assertEquals(listOf("Liberation Sans", "Amiri"), catalog.faces.map { it.metadata.familyName })
            assertAuditedA(catalog, "Liberation Sans")
            assertAuditedA(catalog, "Amiri")
        }
    }

    @Test
    fun loadsASingleSelectedFaceFromAnEmbeddedCollection() {
        val catalog = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
            Kalligraphie.embedded(collectionBytes(), faceIndex = 1, provenance = FontSourceProvenance("liberation-amiri.ttc")),
        ).value

        assertEquals(1, catalog.faces.size)
        assertEquals(1, catalog.faces.single().id.faceIndex)
        assertEquals("Amiri", catalog.faces.single().metadata.familyName)
        assertAuditedA(catalog, "Amiri")
    }

    @Test
    fun loadsFaceZeroFromAStandaloneSfntViaFaceIndexOverloadAndRejectsNonZero() {
        val ttf = collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf")

        val faceZero = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
            Kalligraphie.embedded(ttf, faceIndex = 0, provenance = FontSourceProvenance("liberation.ttf")),
        ).value
        assertEquals(1, faceZero.faces.size)
        assertEquals(0, faceZero.faces.single().id.faceIndex)
        assertEquals("Liberation Sans", faceZero.faces.single().metadata.familyName)

        val nonZero = assertIs<FontOperationResult.Failure>(
            Kalligraphie.embedded(ttf, faceIndex = 1, provenance = FontSourceProvenance("liberation.ttf")),
        )
        assertIs<FontError.OutOfBounds>(nonZero.error)

        val negative = assertIs<FontOperationResult.Failure>(
            Kalligraphie.embedded(ttf, faceIndex = -1, provenance = FontSourceProvenance("liberation.ttf")),
        )
        assertIs<FontError.InvalidFontData>(negative.error)
    }

    @Test
    fun rejectsOutOfRangeFaceIndexAndTruncatedCollectionWithTypedFailure() {
        val ttc = collectionBytes()
        val outOfRange = assertIs<FontOperationResult.Failure>(
            Kalligraphie.embedded(ttc, faceIndex = 2, provenance = FontSourceProvenance("liberation-amiri.ttc")),
        )
        assertIs<FontError.OutOfBounds>(outOfRange.error)

        val truncated = byteArrayOf('t'.code.toByte(), 't'.code.toByte(), 'c'.code.toByte(), 'f'.code.toByte(), 0, 1, 0, 0)
        assertIs<FontOperationResult.Failure>(
            Kalligraphie.embedded(truncated, FontSourceProvenance("truncated.ttc")),
        )
        assertIs<FontOperationResult.Failure>(
            Kalligraphie.embedded(truncated, faceIndex = 0, provenance = FontSourceProvenance("truncated.ttc")),
        )
    }

    @Test
    fun mutatingCallerArrayAfterEmbeddedCollectionCallDoesNotAffectCatalog() {
        val original = collectionBytes()
        val callerBuffer = original.copyOf()

        val catalog = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
            Kalligraphie.embedded(callerBuffer, FontSourceProvenance("liberation-amiri.ttc")),
        ).value
        callerBuffer.fill(0)

        assertAuditedA(catalog, "Amiri")
        val instance = collectionInstance(catalog, "Amiri")
        val copied = catalogSuccess(instance.copyOpenTypeData())
        assertContentEquals(original, copied.copyBytes())
    }
}
