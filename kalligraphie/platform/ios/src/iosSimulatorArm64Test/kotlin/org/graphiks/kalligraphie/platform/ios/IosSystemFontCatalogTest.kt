package org.graphiks.kalligraphie.platform.ios

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.graphiks.kalligraphie.api.CancellationToken
import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontCatalogSnapshot
import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontInstanceDescriptor
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontRenderVariantKey
import org.graphiks.kalligraphie.api.LayoutUnit
import org.graphiks.kalligraphie.api.OutlineProfile

/**
 * CoreText-registry tests for the iOS system provider.
 *
 * The real-registry tests enumerate the platform's CoreText registry through
 * `CTFontCollection` on an iOS simulator; the bounded-capture tests supply a
 * scripted [FakeFontRegistry] so limits, cancellation, per-font failures and
 * close ownership are exercised deterministically without enumerating the real
 * registry.
 */
class IosSystemFontCatalogTest {
    @Test
    fun capturesTheCoreTextRegistryAndMaterializesFromTheRebuiltBytes() {
        // Real CoreText materialization smoke test, kept fast by bounding the
        // capture to the first few registered fonts instead of the whole registry.
        val catalog = success(IosSystemFontCatalog.open(options = realRegistryOptions(maxFonts = 32, maxFaces = 8)))

        assertTrue(catalog.faces.isNotEmpty(), "the CoreText registry must report at least one face")
        assertTrue(catalog.faces.all { it.metadata.familyName.isNotBlank() }, "every face must carry a family name")
        assertEquals("ios-coretext-registry", catalog.generation.provider.value)

        val resolver = success(catalog.openAssetResolver())
        try {
            val face = catalog.faces.first()
            val instance = success(success(catalog.resolveFace(face.id, renderable())).instantiate(FontInstanceDescriptor(LayoutUnit(2048f))))
            val asset = success(instance.acquireRenderAsset(resolver, FontRenderVariantKey.default, renderable()))
            asset.close()
        } finally {
            resolver.close()
        }
    }

    @Test
    fun refreshMintsANewGenerationWithoutInvalidatingThePreviousSnapshot() {
        val first = success(IosSystemFontCatalog.open(options = realRegistryOptions(maxFonts = 16, maxFaces = 4)))
        val firstFaceIds = first.faces.map { it.id }

        val second = success(IosSystemFontCatalog.open(options = realRegistryOptions(maxFonts = 16, maxFaces = 4)))

        assertNotEquals(first.generation, second.generation)
        assertEquals(firstFaceIds, first.faces.map { it.id }, "the previous snapshot must stay immutable")
        assertEquals(second.faces.map { it.id }, second.faces.map { it.id })
    }

    @Test
    fun maxFontsStopsCaptureDuringEnumeration() {
        val registry = FakeFontRegistry(count = 5)

        val result = IosSystemFontCatalog.open(
            options = IosSystemFontCatalogOptions(maxFonts = 2, maxFaces = 10),
            registry = registry,
        )

        val success = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(result)
        assertEquals(2, success.value.faces.size)
        assertEquals(listOf(0, 1), registry.captureCalls, "maxFonts must stop captureFont calls during enumeration")
        assertTrue(success.diagnostics.any { it.code == "font.resource-limit-exceeded" })
        assertEquals(1, registry.closeCalls, "open must close the registry on success")
    }

    @Test
    fun maxFacesStopsCaptureAfterAcceptedFaceBound() {
        val registry = FakeFontRegistry(count = 5)

        val result = IosSystemFontCatalog.open(
            options = IosSystemFontCatalogOptions(maxFonts = 10, maxFaces = 2),
            registry = registry,
        )

        val success = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(result)
        assertEquals(2, success.value.faces.size)
        assertEquals(listOf(0, 1), registry.captureCalls, "maxFaces must stop capture after the accepted-face bound")
        assertEquals(1, registry.closeCalls, "open must close the registry on success")
    }

    @Test
    fun cancellationBetweenCapturesPublishesNoPartialCatalog() {
        var cancelled = false
        val token = CancellationToken { cancelled }
        val registry = FakeFontRegistry(count = 5) { index, _ ->
            if (index == 0) cancelled = true
            FontOperationResult.Success(IosRegisteredFont(minimalFontBytes("Fake Family $index")))
        }

        val result = IosSystemFontCatalog.open(registry = registry, cancellationToken = token)

        assertIs<FontOperationResult.Cancelled>(result)
        assertEquals(listOf(0), registry.captureCalls, "cancellation must stop enumeration between captures")
        assertEquals(1, registry.closeCalls, "open must close the registry on cancellation")
    }

    @Test
    fun perFontCaptureFailureIsSkippedWithBoundedDiagnostic() {
        val registry = FakeFontRegistry(count = 3) { index, _ ->
            if (index == 1) {
                FontOperationResult.Failure(
                    FontError.FontDataFailure(
                        "font.ios.registered-font-unassemblable",
                        "Fake table copy failed.",
                        FontDiagnosticLocation.Source,
                    ),
                )
            } else {
                FontOperationResult.Success(IosRegisteredFont(minimalFontBytes("Fake Family $index")))
            }
        }

        val result = IosSystemFontCatalog.open(registry = registry)

        val success = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(result)
        assertEquals(2, success.value.faces.size, "one failed font must not fail the whole capture")
        assertEquals(listOf(0, 1, 2), registry.captureCalls)
        assertTrue(success.diagnostics.any { it.code == "font.ios.registered-font-unassemblable" })
        assertEquals(1, registry.closeCalls, "open must close the registry after per-font failures")
    }

    @Test
    fun thrownCaptureFailureIsContainedAsSkipDiagnostic() {
        val registry = FakeFontRegistry(count = 3) { index, _ ->
            if (index == 1) throw IllegalStateException("Fake capture throw.")
            FontOperationResult.Success(IosRegisteredFont(minimalFontBytes("Fake Family $index")))
        }

        // The seam contract is that open() returns a typed result and never throws;
        // capturing any escaped exception as a value turns a contract violation into
        // an assertion failure instead of a test error.
        val outcome: Any = try {
            IosSystemFontCatalog.open(registry = registry)
        } catch (failure: Throwable) {
            failure
        }

        val success = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(outcome)
        assertEquals(2, success.value.faces.size, "fonts after the throwing index must still be captured")
        assertEquals(listOf(0, 1, 2), registry.captureCalls)
        assertTrue(success.diagnostics.any { it.code == "font.ios.registered-font-unassemblable" })
        assertEquals(1, registry.closeCalls, "open must close the registry after a contained throw")
    }

    @Test
    fun allCaptureFailuresYieldNoCapturableFonts() {
        val registry = FakeFontRegistry(count = 2) { _, _ ->
            FontOperationResult.Failure(
                FontError.FontDataFailure(
                    "font.ios.registered-font-unassemblable",
                    "Fake table copy failed.",
                    FontDiagnosticLocation.Source,
                ),
            )
        }

        val result = IosSystemFontCatalog.open(registry = registry)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.ios.no-capturable-fonts", failure.error.code)
        assertEquals(listOf(0, 1), registry.captureCalls)
        assertEquals(1, registry.closeCalls, "open must close the registry when no font can be captured")
    }

    @Test
    fun registryCountFailureRemainsRegistryUnavailable() {
        val registry = FakeFontRegistry(count = 3).apply { countFailure = IllegalStateException("Fake count failure.") }

        val result = IosSystemFontCatalog.open(registry = registry)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.ios.registry-unavailable", failure.error.code)
        assertTrue(registry.captureCalls.isEmpty(), "a failed count must not start any capture")
        assertEquals(1, registry.closeCalls, "open must close the registry even when the count fails")
    }

    @Test
    fun fontWithoutTablesKeepsRegisteredFontEmptySkip() {
        val registry = FakeFontRegistry(count = 2) { index, _ ->
            if (index == 0) {
                FontOperationResult.Success(IosRegisteredFont(ByteArray(0)))
            } else {
                FontOperationResult.Success(IosRegisteredFont(minimalFontBytes("Fake Family $index")))
            }
        }

        val result = IosSystemFontCatalog.open(registry = registry)

        val success = assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(result)
        assertEquals(1, success.value.faces.size)
        assertEquals(listOf(0, 1), registry.captureCalls)
        assertTrue(success.diagnostics.any { it.code == "font.ios.registered-font-empty" })
        assertEquals(1, registry.closeCalls)
    }

    @Test
    fun concurrentOpensMintDistinctGenerations() = runTest {
        val start = CompletableDeferred<Unit>()
        val generations = coroutineScope {
            val jobs = (1..GENERATION_WORKERS).map {
                async(Dispatchers.Default) {
                    start.await()
                    (1..GENERATION_OPENS_PER_WORKER).map {
                        val result = IosSystemFontCatalog.open(registry = FakeFontRegistry(count = 1))
                        assertIs<FontOperationResult.Success<FontCatalogSnapshot>>(result).value.generation.value
                    }
                }
            }
            start.complete(Unit)
            jobs.awaitAll().flatten()
        }

        assertEquals(
            GENERATION_WORKERS * GENERATION_OPENS_PER_WORKER,
            generations.toSet().size,
            "every concurrent open must mint a distinct generation",
        )
    }

    @Test
    fun refusesAnEmptyRegistryWithATypedError() {
        val registry = FakeFontRegistry(count = 0)

        val result = IosSystemFontCatalog.open(registry = registry)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertIs<FontError.FontDataFailure>(failure.error)
        assertEquals("font.ios.no-registered-fonts", failure.error.code)
        assertEquals(1, registry.closeCalls, "open must close the registry even when it reports no fonts")
    }

    private fun realRegistryOptions(maxFonts: Int, maxFaces: Int) =
        IosSystemFontCatalogOptions(maxFonts = maxFonts, maxFaces = maxFaces)

    private companion object {
        const val GENERATION_WORKERS = 32
        const val GENERATION_OPENS_PER_WORKER = 8
    }

    private fun renderable(): FontAccessRequirementsSnapshot = FontAccessRequirementsSnapshot.renderable(
        OutlineProfile(
            maxBytes = 1_000_000,
            maxContours = 4_096,
            maxPoints = 1_000_000,
            maxCompositeDepth = 16,
            maxCompositeComponents = 1_024,
        ),
    )

    private fun <T> success(result: FontOperationResult<T>): T =
        assertIs<FontOperationResult.Success<T>>(result).value
}

/**
 * Scripted registry double for the bounded-capture tests.
 *
 * [captureFont] records every call and delegates to [behavior], so tests observe
 * exactly which indices the catalog captures; [closeCalls] tracks close
 * ownership on every exit path.
 */
private class FakeFontRegistry(
    private val count: Int,
    private val behavior: (index: Int, token: CancellationToken) -> FontOperationResult<IosRegisteredFont> = { index, _ ->
        FontOperationResult.Success(IosRegisteredFont(minimalFontBytes("Fake Family $index")))
    },
) : IosFontRegistry {
    val captureCalls = mutableListOf<Int>()
    var closeCalls = 0
    var countFailure: Throwable? = null

    override fun availableFontCount(): Int {
        countFailure?.let { throw it }
        return count
    }

    override fun captureFont(
        index: Int,
        maxSourceBytes: Int,
        cancellationToken: CancellationToken,
    ): FontOperationResult<IosRegisteredFont> {
        captureCalls += index
        return behavior(index, cancellationToken)
    }

    override fun close() {
        closeCalls++
    }
}

/** Builds a minimal parseable TrueType container through the production assembler. */
private fun minimalFontBytes(familyName: String): ByteArray = assembleSfnt(
    listOf(
        SfntTable("head", headTable()),
        SfntTable("maxp", maxpTable()),
        SfntTable("name", nameTable(familyName)),
        SfntTable("cmap", ByteArray(4)),
        SfntTable("hhea", ByteArray(4)),
        SfntTable("hmtx", ByteArray(4)),
        SfntTable("loca", ByteArray(4)),
        SfntTable("glyf", ByteArray(4)),
    ),
)

private fun headTable(): ByteArray = ByteArray(54).also { bytes ->
    bytes.writeUInt16(18, 2048)
    bytes.writeUInt16(50, 0)
}

private fun maxpTable(): ByteArray = ByteArray(32).also { bytes ->
    bytes.writeUInt32(0, 0x00010000)
    bytes.writeUInt16(4, 3)
    bytes.writeUInt16(6, 128)
    bytes.writeUInt16(8, 16)
    bytes.writeUInt16(10, 128)
    bytes.writeUInt16(12, 16)
    bytes.writeUInt16(28, 8)
    bytes.writeUInt16(30, 8)
}

private fun nameTable(familyName: String): ByteArray {
    val family = familyName.encodeUtf16Be()
    val style = "Regular".encodeUtf16Be()
    val stringOffset = 6 + 2 * 12
    val bytes = ByteArray(stringOffset + family.size + style.size)
    bytes.writeUInt16(0, 0)
    bytes.writeUInt16(2, 2)
    bytes.writeUInt16(4, stringOffset)
    bytes.writeUInt16(6, 3)
    bytes.writeUInt16(8, 1)
    bytes.writeUInt16(10, 0x0409)
    bytes.writeUInt16(12, 1)
    bytes.writeUInt16(14, family.size)
    bytes.writeUInt16(16, 0)
    bytes.writeUInt16(18, 3)
    bytes.writeUInt16(20, 1)
    bytes.writeUInt16(22, 0x0409)
    bytes.writeUInt16(24, 2)
    bytes.writeUInt16(26, style.size)
    bytes.writeUInt16(28, family.size)
    family.copyInto(bytes, destinationOffset = stringOffset)
    style.copyInto(bytes, destinationOffset = stringOffset + family.size)
    return bytes
}

private fun String.encodeUtf16Be(): ByteArray {
    val bytes = ByteArray(length * 2)
    for (index in indices) {
        val code = this[index].code
        bytes[index * 2] = (code shr 8).toByte()
        bytes[index * 2 + 1] = code.toByte()
    }
    return bytes
}

private fun ByteArray.writeUInt16(offset: Int, value: Int) {
    this[offset] = (value shr 8).toByte()
    this[offset + 1] = value.toByte()
}

private fun ByteArray.writeUInt32(offset: Int, value: Int) {
    this[offset] = (value shr 24).toByte()
    this[offset + 1] = (value shr 16).toByte()
    this[offset + 2] = (value shr 8).toByte()
    this[offset + 3] = value.toByte()
}
