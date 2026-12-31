@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.platform.apple

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.graphiks.kalligraphie.api.FontFaceRecord
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontSource
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.font.core.EmbeddedFontCatalogFactory

/**
 * Regression test for a documented gap in [openResolvedFace]: inside a collection (.ttc), the registry
 * descriptor does not carry the face index. A call without an explicit [openResolvedFace.faceIndex] must
 * find the face by its name (postScriptName / family + style), not open index 0.
 *
 * The test enumerates the collection's faces through the public catalog API, picks a target whose
 * postScriptName differs from the first face's, then verifies that name-based resolution opens THAT face
 * rather than index 0. Against the implementation that defaulted to index 0, this test was RED.
 */
class CoreTextOpenResolvedFaceCollectionTest {

    private fun fixture(path: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream(path)) { "Missing fixture $path" }.use { it.readBytes() }

    private fun withCollection(block: (Path) -> Unit) {
        val root = Files.createTempDirectory("coretext-open-resolved-collection")
        try {
            val collection = root.resolve("LiberationAmiri.ttc")
            Files.write(collection, fixture("/fonts/liberation-amiri-collection/LiberationAmiri.ttc"))
            block(collection)
        } finally {
            Files.walk(root).use { stream -> stream.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
        }
    }

    @Test
    fun collectionResolvesNamedFaceNotIndexZero() = withCollection { collection ->
        // Enumerate the collection's real faces to pick a non-trivial target.
        val bytes = Files.readAllBytes(collection)
        val source = FontSource(bytes, FontSourceProvenance("collection"))
        val snapshot = (EmbeddedFontCatalogFactory.create(listOf(source)) as FontOperationResult.Success).value
        val faces = snapshot.faces
        assertTrue(faces.size >= 2, "the collection must expose several faces to exercise the gap — ${faces.size}")

        val first = faces[0]
        val target = faces.firstOrNull {
            it.metadata.postScriptName != null && it.metadata.postScriptName != first.metadata.postScriptName
        }
        assertTrue(target != null, "a face whose postScriptName differs from index 0's is required")
        target as FontFaceRecord

        val registry = CoreTextFontRegistry {
            listOf(
                CoreTextRegisteredFont(
                    target.metadata.familyName,
                    target.metadata.styleName,
                    target.metadata.postScriptName!!,
                    collection.toString(),
                ),
            )
        }

        // Call WITHOUT an explicit faceIndex: must match by name, not open index 0.
        val result = registry.openResolvedFace(postScriptName = target.metadata.postScriptName)

        val success = assertIs<FontOperationResult.Success<ResolvedSystemFace>>(result)
        assertEquals(
            target.metadata.postScriptName,
            success.value.face.metadata.postScriptName,
            "must open the named face ${target.metadata.postScriptName} rather than index 0 ${first.metadata.postScriptName}",
        )
    }
}
