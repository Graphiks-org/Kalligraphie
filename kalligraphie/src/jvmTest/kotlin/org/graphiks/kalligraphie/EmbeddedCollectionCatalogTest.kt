package org.graphiks.kalligraphie

import org.graphiks.kalligraphie.api.FontCatalogSnapshot
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontRenderVariantKey
import org.graphiks.kalligraphie.api.FontSourceProvenance
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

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

    @Test
    fun singleFaceZeroCollectionCatalogHasDistinctGenerationFromFullCollectionCatalog() {
        val ttc = collectionBytes()
        val full = catalogSuccess(Kalligraphie.embedded(ttc, FontSourceProvenance("liberation-amiri.ttc")))
        val singleZero = catalogSuccess(Kalligraphie.embedded(ttc, faceIndex = 0, provenance = FontSourceProvenance("liberation-amiri.ttc")))

        assertNotEquals(full.generation, singleZero.generation)
        val fullResolver = catalogSuccess(full.openAssetResolver())
        val singleResolver = catalogSuccess(singleZero.openAssetResolver())
        val amiriAsset = catalogSuccess(
            collectionInstance(full, "Amiri").acquireRenderAsset(fullResolver, FontRenderVariantKey.default, collectionRequirements()),
        )
        try {
            val reopened = assertIs<FontOperationResult.Failure>(singleResolver.reopen(amiriAsset.key))
            assertIs<FontError.IncompatibleCatalogGeneration>(reopened.error)
        } finally {
            amiriAsset.close()
            fullResolver.close()
            singleResolver.close()
        }
    }

    @Test
    fun collectionWithInvalidSiblingFacePreservesValidFaceIndexAndRejectsZeroValidOrCorruptDirectory() {
        // Corrupt face 0's scaler tag to OTTO-without-CFF so face 0 is unsupported while face 1 (Amiri) stays valid.
        val partialTtc = collectionBytes().also { bytes ->
            val face0Offset = ((bytes[12].toInt() and 0xFF) shl 24) or ((bytes[13].toInt() and 0xFF) shl 16) or
                ((bytes[14].toInt() and 0xFF) shl 8) or (bytes[15].toInt() and 0xFF)
            bytes[face0Offset] = 'O'.code.toByte()
            bytes[face0Offset + 1] = 'T'.code.toByte()
            bytes[face0Offset + 2] = 'T'.code.toByte()
            bytes[face0Offset + 3] = 'O'.code.toByte()
        }
        val partial = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(
            Kalligraphie.embedded(partialTtc, FontSourceProvenance("partial.ttc")),
        )
        assertEquals(listOf(1), partial.value.faces.map { it.id.faceIndex })
        assertTrue(partial.diagnostics.isNotEmpty())
        assertAuditedA(partial.value, "Amiri")

        // Selecting face 1 directly succeeds even though face 0 is invalid.
        val directFace1 = catalogSuccess(Kalligraphie.embedded(partialTtc, faceIndex = 1, provenance = FontSourceProvenance("partial.ttc")))
        assertEquals(listOf(1), directFace1.faces.map { it.id.faceIndex })
        assertAuditedA(directFace1, "Amiri")

        // Corrupt face 1 as well -> 0 valid faces -> Failure.
        val allBadTtc = partialTtc.copyOf().also { bytes ->
            val face1Offset = ((bytes[16].toInt() and 0xFF) shl 24) or ((bytes[17].toInt() and 0xFF) shl 16) or
                ((bytes[18].toInt() and 0xFF) shl 8) or (bytes[19].toInt() and 0xFF)
            bytes[face1Offset] = 'O'.code.toByte()
            bytes[face1Offset + 1] = 'T'.code.toByte()
            bytes[face1Offset + 2] = 'T'.code.toByte()
            bytes[face1Offset + 3] = 'O'.code.toByte()
        }
        assertIs<FontOperationResult.Failure>(Kalligraphie.embedded(allBadTtc, FontSourceProvenance("all-bad.ttc")))

        // Corrupt face 0 directory offset beyond file size -> OutOfBounds failure.
        val corruptOffset = collectionBytes().also { bytes ->
            bytes[12] = 0x7F; bytes[13] = 0xFF.toByte(); bytes[14] = 0xFF.toByte(); bytes[15] = 0xFF.toByte()
        }
        assertIs<FontError.OutOfBounds>(
            assertIs<FontOperationResult.Failure>(Kalligraphie.embedded(corruptOffset, FontSourceProvenance("bad-offset.ttc"))).error,
        )
        assertIs<FontError.InvalidFontData>(
            assertIs<FontOperationResult.Failure>(Kalligraphie.embedded(collectionBytes(), faceIndex = -1, provenance = FontSourceProvenance("neg.ttc"))).error,
        )
    }
}
