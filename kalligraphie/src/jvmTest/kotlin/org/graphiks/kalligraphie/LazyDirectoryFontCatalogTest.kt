@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.graphiks.kalligraphie.api.CancellationToken
import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontFaceId
import org.graphiks.kalligraphie.api.FontInstance
import org.graphiks.kalligraphie.api.FontInstanceDescriptor
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontRenderAssetHandle
import org.graphiks.kalligraphie.api.FontRenderVariantKey
import org.graphiks.kalligraphie.api.FontRenderVariantSnapshot
import org.graphiks.kalligraphie.api.FontSourceId
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.api.FontGlyphRequest
import org.graphiks.kalligraphie.api.GlyphRepresentation
import org.graphiks.kalligraphie.api.LayoutUnit
import org.graphiks.kalligraphie.api.PlatformFontAssetContext
import org.graphiks.kalligraphie.api.PlatformFontRouteIdentity
import org.graphiks.kalligraphie.font.sfnt.SfntHeaderProbe
import org.junit.Assume.assumeTrue

class LazyDirectoryFontCatalogTest {
    @Test
    fun opensDirectoryByProbingHeadersOnlyAndLoadsFileBytesLazilyOnResolveFace() {
        withLazyCatalog(
            "a-liberation.ttf" to collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf"),
            "b-collection.ttc" to collectionBytes(),
            "not-a-font.ttf" to byteArrayOf(1, 2, 3, 4),
            "ignored.woff" to byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12),
        ) { opened, _ ->
            val catalog = opened.value
            // 1 face from a-liberation.ttf + 2 faces from b-collection.ttc; other candidates are skipped.
            assertEquals(3, catalog.faces.size)
            assertEquals(0, catalog.loadedFileCount())
            assertEquals(listOf("0", "1", "1"), catalog.faces.map { (it.id.source as FontSourceId.Opaque).sourceToken })
            assertTrue(opened.diagnostics.any { it.message.contains("not-a-font.ttf") }, "rejections are reported")

            // Resolving Amiri (face index 1 inside b-collection.ttc) loads ONLY b-collection.ttc.
            val amiriRecord = catalog.faces.single { it.metadata.familyName == "Amiri" }
            assertEquals(1, amiriRecord.id.faceIndex)
            val face = catalogSuccess(catalog.resolveFace(amiriRecord.id, collectionRequirements()))
            assertEquals(1, catalog.loadedFileCount())
            assertEquals(amiriRecord.id, face.id)
            assertEquals("Amiri", face.metadata.familyName)

            val instance = catalogSuccess(face.instantiate(FontInstanceDescriptor(LayoutUnit(1000f))))
            assertEquals(amiriRecord.id, instance.key.face)
            val glyphA = catalogSuccess(instance.resolveGlyph('A'.code)).glyphId
            assertEquals(6227, glyphA.value)
            val resolver = catalogSuccess(catalog.openAssetResolver())
            try {
                val asset = catalogSuccess(instance.acquireRenderAsset(resolver, FontRenderVariantKey.default, collectionRequirements()))
                try {
                    assertEquals(catalog.generation, asset.key.generation)
                    assertIs<GlyphRepresentation.Outline>(catalogSuccess(asset.resolveGlyph(FontGlyphRequest(glyphA))))
                } finally {
                    asset.close()
                }
            } finally {
                resolver.close()
            }
        }
    }

    @Test
    fun keepsPublicIdentityGenerationAndOpenTypeDataAcrossAssetsAndSupportsReopenAndDetach() {
        withLazyCatalog("a-liberation.ttf" to collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf")) { opened, dir ->
            val catalog = opened.value
            val record = catalog.faces.single()
            val source = assertIs<FontSourceId.Opaque>(record.id.source)
            assertEquals("lazy-directory-opentype", source.providerId)
            val face = catalogSuccess(catalog.resolveFace(record.id, collectionRequirements()))
            assertEquals(record.id, face.id)
            val instance = catalogSuccess(face.instantiate(FontInstanceDescriptor(LayoutUnit(1000f))))
            // The instance key and the OpenType data expose the public identifier, not the digest of the file.
            assertEquals(record.id, instance.key.face)
            assertEquals(record.id, catalogSuccess(instance.copyOpenTypeData()).face)
            assertTrue(catalogSuccess(instance.copyOpenTypeData()).copyBytes().size > 1000)
            val glyphA = FontGlyphRequest(catalogSuccess(instance.resolveGlyph('A'.code)).glyphId)

            val resolver = catalogSuccess(catalog.openAssetResolver())
            val otherCatalog = catalogSuccess(LazyDirectoryFontCatalog.open(LazyDirectoryFontCatalogOptions(listOf(dir.toString()))))
            val otherResolver = catalogSuccess(otherCatalog.openAssetResolver())
            val assets = mutableListOf<FontRenderAssetHandle>()
            try {
                // All four acquisition overloads, including the cancellation ones the layout pipeline calls.
                assets += catalogSuccess(instance.acquireRenderAsset(resolver, FontRenderVariantKey.default, collectionRequirements()))
                assets += catalogSuccess(instance.acquireRenderAsset(resolver, FontRenderVariantKey.default, collectionRequirements(), CancellationToken.none))
                assets += catalogSuccess(instance.acquireRenderAsset(resolver, FontRenderVariantSnapshot.default, collectionRequirements()))
                assets += catalogSuccess(instance.acquireRenderAsset(resolver, FontRenderVariantSnapshot.default, collectionRequirements(), CancellationToken.none))
                for (asset in assets) {
                    assertEquals(catalog.generation, asset.key.generation)
                    assertEquals(record.id, asset.faceId)
                    assertEquals(instance.key, asset.key.fontInstanceKey)
                    assertIs<GlyphRepresentation.Outline>(catalogSuccess(asset.resolveGlyph(glyphA)))
                }
                val key = assets[0].key
                for (reopened in listOf(catalogSuccess(resolver.reopen(key)), catalogSuccess(resolver.reopen(key, CancellationToken.none)))) {
                    try {
                        assertEquals(key, reopened.key)
                        assertIs<GlyphRepresentation.Outline>(catalogSuccess(reopened.resolveGlyph(glyphA)))
                    } finally {
                        reopened.close()
                    }
                }
                val detached = catalogSuccess(assets[1].detach())
                val detachedAgain = catalogSuccess(detached.detach())
                try {
                    assertEquals(key, detached.key)
                    assertEquals(record.id, detached.faceId)
                    assertEquals(key, detachedAgain.key)
                } finally {
                    detached.close()
                    detachedAgain.close()
                }
                val wrongGeneration = assertIs<FontOperationResult.Failure>(instance.acquireRenderAsset(otherResolver, FontRenderVariantKey.default, collectionRequirements()))
                assertIs<FontError.IncompatibleCatalogGeneration>(wrongGeneration.error)
                assertIs<FontError.IncompatibleCatalogGeneration>(assertIs<FontOperationResult.Failure>(resolver.reopen(key.copy(generation = otherCatalog.generation))).error)
            } finally {
                otherResolver.close()
                resolver.close()
                assets.forEach { it.close() }
            }
            assertTrue(resolver.close() is FontOperationResult.Success, "closing twice succeeds")
            assertIs<FontError.ResourceClosed>(assertIs<FontOperationResult.Failure>(instance.acquireRenderAsset(resolver, FontRenderVariantKey.default, collectionRequirements())).error)
            assertIs<FontError.ResourceClosed>(assertIs<FontOperationResult.Failure>(resolver.reopen(assets[0].key)).error)
        }
    }

    @Test
    fun probesCharacterCoverageThroughTheCharacterMapWithoutLoadingFiles() {
        withLazyCatalog(
            "a-liberation.ttf" to collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf"),
            "b-collection.ttc" to collectionBytes(),
        ) { opened, _ ->
            val catalog = opened.value
            val codePoints = intArrayOf('A'.code, 0x00E9, 0x0627, 0x3042, 0x2013, 0x1F600)
            for (face in catalog.faces) {
                assertEquals(face.metadata.familyName == "Amiri", catalog.coversCodePoint(face.id, 0x0627), "U+0627 on ${face.metadata.familyName}")
                assertFalse(catalog.coversCodePoint(face.id, 0x3042), "U+3042 on ${face.metadata.familyName}")
                assertFalse(catalog.coversCodePoint(face.id, 0xD800), "a surrogate is never covered")
            }
            assertEquals(0, catalog.loadedFileCount(), "coverage probing must not load files")
            assertFalse(catalog.coversCodePoint(FontFaceId(FontSourceId.Opaque("other", "generation", "token"), 0), 'A'.code))

            // The probed coverage is exactly what glyph resolution reports once the file is loaded.
            for (face in catalog.faces) {
                val loaded = catalogSuccess(catalog.resolveFace(face.id, FontAccessRequirementsSnapshot.layoutOnly()))
                val instance = catalogSuccess(loaded.instantiate(FontInstanceDescriptor(LayoutUnit(16f))))
                for (codePoint in codePoints) {
                    assertEquals(
                        catalogSuccess(instance.resolveGlyph(codePoint)).glyphId.value != 0,
                        catalog.coversCodePoint(face.id, codePoint),
                        "U+${codePoint.toString(16)} on ${face.metadata.familyName}",
                    )
                }
            }
            assertEquals(2, catalog.loadedFileCount())
        }
    }

    @Test
    fun reportsAFileChangedAfterOpeningInsteadOfServingForeignBytes() {
        withLazyCatalog("a-liberation.ttf" to collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf")) { opened, dir ->
            val catalog = opened.value
            val record = catalog.faces.single()
            Files.write(dir.resolve("a-liberation.ttf"), collectionFixture("/fonts/amiri/Amiri-Regular.ttf"))
            val failure = assertIs<FontOperationResult.Failure>(catalog.resolveFace(record.id, FontAccessRequirementsSnapshot.layoutOnly()))
            assertIs<FontError.AssetUnavailable>(failure.error)
            assertTrue(failure.error.message.contains("changed"), failure.error.message)
            assertEquals(0, catalog.loadedFileCount())
            assertFalse(catalog.coversCodePoint(record.id, 'A'.code))
        }
    }

    @Test
    fun enforcesSourceByteBudgetsWithTypedFailures() {
        val liberation = collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf")
        withLazyCatalog("a-liberation.ttf" to liberation) { _, dir ->
            val oversized = assertIs<FontOperationResult.Failure>(
                LazyDirectoryFontCatalog.open(LazyDirectoryFontCatalogOptions(listOf(dir.toString()), maxSourceBytes = liberation.size - 1)),
            )
            assertTrue(oversized.diagnostics.any { it.code == "font.resource-limit-exceeded" }, "an oversized file is reported")

            val catalog = catalogSuccess(
                LazyDirectoryFontCatalog.open(LazyDirectoryFontCatalogOptions(listOf(dir.toString()), maxTotalSourceBytes = liberation.size.toLong() - 1L)),
            )
            val limited = assertIs<FontOperationResult.Failure>(catalog.resolveFace(catalog.faces.single().id, FontAccessRequirementsSnapshot.layoutOnly()))
            assertIs<FontError.ResourceLimitExceeded>(limited.error)
            assertEquals(0, catalog.loadedFileCount(), "a refused load retains nothing")
        }
    }

    @Test
    fun closeIsLinearizableUnderRacingAcquisitionsAndAssetsOutliveTheResolver() {
        withLazyCatalog("a-liberation.ttf" to collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf")) { opened, _ ->
            val catalog = opened.value
            val face = catalogSuccess(catalog.resolveFace(catalog.faces.single().id, collectionRequirements()))
            val instance = catalogSuccess(face.instantiate(FontInstanceDescriptor(LayoutUnit(16f))))
            val glyph = FontGlyphRequest(catalogSuccess(instance.resolveGlyph('A'.code)).glyphId)
            val pool = Executors.newFixedThreadPool(8)
            try {
                for (round in 0 until 25) {
                    val resolver = catalogSuccess(catalog.openAssetResolver())
                    val start = CountDownLatch(1)
                    val pending = (1..8).map {
                        pool.submit<FontOperationResult<FontRenderAssetHandle>> {
                            start.await()
                            instance.acquireRenderAsset(resolver, FontRenderVariantKey.default, collectionRequirements(), CancellationToken.none)
                        }
                    }
                    start.countDown()
                    resolver.close()
                    for (result in pending.map { it.get() }) {
                        when (result) {
                            is FontOperationResult.Success -> try {
                                assertIs<GlyphRepresentation.Outline>(catalogSuccess(result.value.resolveGlyph(glyph)), "assets admitted before closure stay usable")
                            } finally {
                                result.value.close()
                            }
                            is FontOperationResult.Failure -> assertIs<FontError.ResourceClosed>(result.error, result.error.message)
                            is FontOperationResult.Cancelled -> error("nothing requested cancellation")
                        }
                    }
                    assertTrue(resolver.close() is FontOperationResult.Success)
                }
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun scansMacosSystemFontsByHeadersOnlyWithZeroFullFileReads() {
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        val opened = LazyDirectoryFontCatalog.open(LazyDirectoryFontCatalogOptions(LazyDirectoryFontCatalog.defaultSystemRoots()))
        val catalog = catalogSuccess(opened)
        assertEquals(0, catalog.loadedFileCount())
        assertTrue(catalog.faces.size >= 150, "Expected >= 150 system faces, got ${catalog.faces.size}")
        val families = catalog.faces.flatMap { listOfNotNull(it.metadata.familyName, it.metadata.typographicFamilyName) }.toSet()
        for (expected in listOf("Helvetica", "Helvetica Neue", "Menlo", "Arial", "Georgia")) {
            assertTrue(expected in families, "Expected system family '$expected'")
        }
        // Asking every face whether it draws one character stays a header-level operation.
        assertTrue(catalog.faces.any { catalog.coversCodePoint(it.id, 0x3042) }, "a Japanese system face covers U+3042")
        assertEquals(0, catalog.loadedFileCount())

        val helvetica = catalog.faces.first { it.metadata.familyName == "Helvetica" }
        val face = catalogSuccess(catalog.resolveFace(helvetica.id, FontAccessRequirementsSnapshot.layoutOnly()))
        assertEquals(1, catalog.loadedFileCount(), "resolving one face loads exactly its backing file")
        val instance = catalogSuccess(face.instantiate(FontInstanceDescriptor(LayoutUnit(16f))))
        assertTrue(catalogSuccess(instance.resolveGlyph('A'.code)).glyphId.value > 0)
    }

    @Test
    fun reopenRejectsKeysNoPortableAssetCanAnswer() {
        withLazyCatalog("a-liberation.ttf" to collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf")) { opened, _ ->
            val instance = instance(opened.value)
            val resolver = catalogSuccess(opened.value.openAssetResolver())
            val asset = catalogSuccess(instance.acquireRenderAsset(resolver, FontRenderVariantKey.default, collectionRequirements()))
            try {
                val platformKey = asset.key.copy(
                    platformContext = PlatformFontAssetContext(PlatformFontRouteIdentity("coretext", "bridge", "1", "runtime"), "token"),
                )
                val rejected = assertIs<FontOperationResult.Failure>(resolver.reopen(platformKey))
                assertIs<FontError.AssetUnavailable>(rejected.error)
                assertTrue(rejected.diagnostics.isNotEmpty(), "typed failures carry their diagnostic")
                val reopened = catalogSuccess(resolver.reopen(asset.key))
                try {
                    assertEquals(asset.key, reopened.key, "a reopened asset answers with exactly the requested key")
                } finally {
                    reopened.close()
                }
            } finally {
                asset.close()
                resolver.close()
            }
        }
    }

    @Test
    fun honoursCancellationBeforeDoingTheWork() {
        withLazyCatalog("a-liberation.ttf" to collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf")) { opened, dir ->
            val cancelled = LazyDirectoryFontCatalog.open(LazyDirectoryFontCatalogOptions(listOf(dir.toString())), CancellationToken.cancelled)
            assertIs<FontOperationResult.Cancelled>(cancelled, "a cancelled open publishes no snapshot")
            val instance = instance(opened.value)
            val resolver = catalogSuccess(opened.value.openAssetResolver())
            val asset = catalogSuccess(instance.acquireRenderAsset(resolver, FontRenderVariantKey.default, collectionRequirements()))
            try {
                val keyVariant = instance.acquireRenderAsset(resolver, FontRenderVariantKey.default, collectionRequirements(), CancellationToken.cancelled)
                assertIs<FontOperationResult.Cancelled>(keyVariant)
                val snapshotVariant = instance.acquireRenderAsset(resolver, FontRenderVariantSnapshot.default, collectionRequirements(), CancellationToken.cancelled)
                assertIs<FontOperationResult.Cancelled>(snapshotVariant)
                assertIs<FontOperationResult.Cancelled>(resolver.reopen(asset.key, CancellationToken.cancelled))
            } finally {
                asset.close()
                resolver.close()
            }
        }
    }

    @Test
    fun indexesEachFileOnceAcrossOverlappingRootsAndNeverFollowsSymbolicLinks() {
        val directory = Files.createTempDirectory("lazy-font-catalog")
        try {
            val font = collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf")
            Files.createDirectories(directory.resolve("sub"))
            Files.write(directory.resolve("sub").resolve("a-liberation.ttf"), font)
            try {
                Files.createSymbolicLink(directory.resolve("link.ttf"), directory.resolve("sub").resolve("a-liberation.ttf"))
            } catch (_: Exception) {
                // A platform without the privilege to create a link simply leaves it absent.
            }
            val roots = listOf(directory.toString(), directory.resolve("sub").toString())
            val catalog = catalogSuccess(LazyDirectoryFontCatalog.open(LazyDirectoryFontCatalogOptions(roots)))
            assertEquals(1, catalog.faces.size, "overlapping roots and symbolic links never index a file twice")
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun retriesACoverageProbeWhoseFileCouldNotBeRead() {
        withLazyCatalog("a-liberation.ttf" to collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf")) { opened, dir ->
            val record = opened.value.faces.single()
            val path = dir.resolve("a-liberation.ttf")
            val modified = Files.getLastModifiedTime(path)
            Files.delete(path)
            assertFalse(opened.value.coversCodePoint(record.id, 'A'.code), "a missing file covers nothing")
            Files.write(path, collectionFixture("/fonts/liberation/LiberationSans-Regular.ttf"))
            Files.setLastModifiedTime(path, modified)
            assertTrue(opened.value.coversCodePoint(record.id, 'A'.code), "a probe that failed is not cached")
            assertEquals(0, opened.value.loadedFileCount())
        }
    }

    @Test
    fun drivesTheRealLayoutPipelineLikeAnEagerCatalog() {
        withCollectionRoot { root ->
            val catalog = catalogSuccess(LazyDirectoryFontCatalog.open(LazyDirectoryFontCatalogOptions(listOf(root))))
            assertEquals(0, catalog.loadedFileCount())
            // Shapes through HarfBuzz (copyOpenTypeData), materializes through the cancellation
            // overloads, then reopens and detaches every asset through openLayoutHandle.
            assertCollectionJourney(catalog, "Amiri", 1000f, listOf(6227, 6631), listOf(612f, 795f))
            assertEquals(1, catalog.loadedFileCount(), "the journey loads only the collection")
        }
    }

    @Test
    fun probedCoverageAgreesWithLoadedGlyphResolutionAcrossTheFontCorpus() {
        val files = fontFixtureFiles() + systemFontSample()
        assumeTrue("no font corpus available on this machine", files.size >= 20)
        // Dense at the start of the Basic Multilingual Plane, then spread over the whole range.
        val codePoints = ((0..0x3000 step 7) + (0x3000..0x10FFFF step 997)).filter { it !in 0xD800..0xDFFF }
        withLazyCatalog(*files.mapIndexed { index, file -> "f$index-${file.fileName}" to Files.readAllBytes(file) }.toTypedArray()) { opened, _ ->
            val catalog = opened.value
            var faces = 0
            for (face in catalog.faces) {
                val loaded = catalogSuccess(catalog.resolveFace(face.id, FontAccessRequirementsSnapshot.layoutOnly()))
                val instance = catalogSuccess(loaded.instantiate(FontInstanceDescriptor(LayoutUnit(16f))))
                for (codePoint in codePoints) {
                    val drawn = catalogSuccess(instance.resolveGlyph(codePoint)).glyphId.value != 0
                    assertEquals(drawn, catalog.coversCodePoint(face.id, codePoint), "${face.metadata.familyName} U+${codePoint.toString(16)}")
                }
                faces++
            }
            assertTrue(faces >= 20, "compared $faces faces")
        }
    }

    @Test
    fun headerProbeAgreesWithTheEmbeddedProviderOnRealFonts() {
        val files = fontFixtureFiles() + systemFontSample()
        assumeTrue("no font corpus available on this machine", files.size >= 20)
        var compared = 0
        for (file in files) {
            val bytes = Files.readAllBytes(file)
            val probe = SfntHeaderProbe.probe(bytes)
            val embedded = Kalligraphie.embedded(bytes, FontSourceProvenance(file.fileName.toString()))
            when (probe) {
                is FontOperationResult.Success -> {
                    val catalog = catalogSuccess(embedded)
                    assertEquals(probe.value.size, catalog.faces.size, file.fileName.toString())
                    for (face in probe.value) {
                        val embeddedFace = catalog.faces.first { it.id.faceIndex == face.faceIndex }
                        assertEquals(embeddedFace.metadata, face.metadata, "${file.fileName} face ${face.faceIndex}")
                    }
                }
                is FontOperationResult.Failure -> assertIs<FontOperationResult.Failure>(embedded, "${file.fileName}: the probe rejected a font the embedded provider accepts")
                is FontOperationResult.Cancelled -> error("nothing requested cancellation")
            }
            compared++
        }
        assertTrue(compared >= 20, "compared $compared fonts")
    }
}

/**
 * Writes [fonts] into a fresh directory, opens a lazy catalog on it, calls [block] with the
 * successful opening result and the directory, and removes the directory afterwards.
 */
internal fun withLazyCatalog(
    vararg fonts: Pair<String, ByteArray>,
    block: (FontOperationResult.Success<LazyDirectoryFontCatalogSnapshot>, Path) -> Unit,
) {
    val directory = Files.createTempDirectory("lazy-font-catalog")
    try {
        for ((name, bytes) in fonts) Files.write(directory.resolve(name), bytes)
        block(
            assertIs<FontOperationResult.Success<LazyDirectoryFontCatalogSnapshot>>(
                LazyDirectoryFontCatalog.open(LazyDirectoryFontCatalogOptions(listOf(directory.toString()))),
            ),
            directory,
        )
    } finally {
        directory.toFile().deleteRecursively()
    }
}

/** An instance of the first face of the catalog, with its backing file loaded on demand. */
private fun instance(catalog: LazyDirectoryFontCatalogSnapshot): FontInstance {
    val face = catalogSuccess(catalog.resolveFace(catalog.faces.first().id, collectionRequirements()))
    return catalogSuccess(face.instantiate(FontInstanceDescriptor(LayoutUnit(1000f))))
}

/** Every standalone SFNT font or collection of the test fixtures. */
private fun fontFixtureFiles(): List<Path> {
    val anchor = checkNotNull(SystemFontCatalogJourneyTest::class.java.getResource("/fonts/liberation/LiberationSans-Regular.ttf"))
    val fonts = Path.of(anchor.toURI()).parent.parent
    return Files.walk(fonts).use { stream ->
        stream.filter { path -> path.fileName.toString().lowercase().let { it.endsWith(".ttf") || it.endsWith(".otf") || it.endsWith(".ttc") || it.endsWith(".otc") } }
            .sorted().toList()
    }
}

/** A bounded, spread-out sample of the system fonts, so the agreement sweep stays fast on CI. */
private fun systemFontSample(): List<Path> {
    val roots = LazyDirectoryFontCatalog.defaultSystemRoots().filter { Files.isDirectory(Path.of(it)) }
    val candidates = roots.flatMap { root ->
        try {
            Files.walk(Path.of(root)).use { stream ->
                stream.filter { path -> Files.isRegularFile(path) && Files.size(path) in 12L..(2L * 1024L * 1024L) }
                    .filter { path -> path.fileName.toString().substringAfterLast('.', "").lowercase() in setOf("ttf", "otf", "ttc", "otc") }
                    .sorted().toList()
            }
        } catch (_: Exception) {
            // An unreadable system directory only narrows the sample.
            emptyList()
        }
    }.sorted()
    if (candidates.size <= 32) return candidates
    return (0 until 32).map { candidates[it * candidates.size / 32] }
}
