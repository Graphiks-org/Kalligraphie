package org.graphiks.kalligraphie.platform.apple

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.graphiks.kalligraphie.api.FontOperationResult

/**
 * Controlled-registry tests for [CoreTextFontRegistry.openResolvedFace]: the one-call
 * convenience that resolves a system font by name and opens it for rendering.
 *
 * Resolution reads only descriptors; opening reads the resolved file's bytes and parses
 * them, so the success path writes a real fixture font to a temporary file and points a
 * deterministic registry at it. No platform handle is created at any point.
 */
class CoreTextOpenResolvedFaceTest {

    private fun fixture(path: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream(path)) { "Missing fixture $path" }.use { it.readBytes() }

    private fun withLiberation(block: (Path) -> Unit) {
        val root = Files.createTempDirectory("coretext-open-resolved")
        try {
            val liberation = root.resolve("LiberationSans-Regular.ttf")
            Files.write(liberation, fixture("/fonts/liberation/LiberationSans-Regular.ttf"))
            block(liberation)
        } finally {
            Files.walk(root).use { stream -> stream.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
        }
    }

    private fun registryOf(vararg fonts: CoreTextRegisteredFont): CoreTextFontRegistry =
        CoreTextFontRegistry { fonts.toList() }

    @Test
    fun uniqueNameOpensTheFaceWithItsMetadata() = withLiberation { liberation ->
        val registry = registryOf(
            CoreTextRegisteredFont("Liberation Sans", "Regular", "LiberationSans-Regular", liberation.toString()),
        )

        val result = registry.openResolvedFace(familyName = "Liberation Sans", styleName = "Regular")

        val success = assertIs<FontOperationResult.Success<ResolvedSystemFace>>(result)
        assertEquals("LiberationSans-Regular", success.value.descriptor.postScriptName)
        assertEquals("Liberation Sans", success.value.face.metadata.familyName)
        assertEquals("Regular", success.value.face.metadata.styleName)
        assertTrue(success.value.face.metadata.unitsPerEm > 0, "unitsPerEm doit être positif")
        assertTrue(success.value.face.metadata.glyphCount > 0, "glyphCount doit être positif")
    }

    @Test
    fun postScriptNameAloneOpensTheFace() = withLiberation { liberation ->
        val registry = registryOf(
            CoreTextRegisteredFont("Liberation Sans", "Regular", "LiberationSans-Regular", liberation.toString()),
        )

        val result = registry.openResolvedFace(postScriptName = "LiberationSans-Regular")

        val success = assertIs<FontOperationResult.Success<ResolvedSystemFace>>(result)
        assertEquals("Liberation Sans", success.value.face.metadata.familyName)
    }

    @Test
    fun unknownNameFailsWithNoMatch() {
        val registry = registryOf(
            CoreTextRegisteredFont("Liberation Sans", "Regular", "LiberationSans-Regular", "/nonexistent/Library/Fonts/X.ttf"),
        )

        val result = registry.openResolvedFace(familyName = "NoSuchFamily")

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.coretext.no-match", failure.error.code)
    }

    @Test
    fun ambiguousNameFailsWithAmbiguousMatch() {
        val registry = registryOf(
            CoreTextRegisteredFont("Liberation Sans", "Regular", "LiberationSans-Regular", "/nonexistent/a.ttf"),
            CoreTextRegisteredFont("Liberation Sans", "Bold", "LiberationSans-Bold", "/nonexistent/b.ttf"),
        )

        val result = registry.openResolvedFace(familyName = "Liberation Sans")

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.coretext.ambiguous-match", failure.error.code)
    }

    @Test
    fun missingRegisteredFileFailsWithRegisteredFileMissing() {
        val registry = registryOf(
            CoreTextRegisteredFont("Liberation Sans", "Regular", "LiberationSans-Regular", "/nonexistent/Library/Fonts/Missing.ttf"),
        )

        val result = registry.openResolvedFace(postScriptName = "LiberationSans-Regular")

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.coretext.registered-file-missing", failure.error.code)
    }
}
