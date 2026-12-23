package org.graphiks.kalligraphie

import org.graphiks.kalligraphie.api.CpalPaletteOverride
import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontGlyphRequest
import org.graphiks.kalligraphie.api.FontInstanceDescriptor
import org.graphiks.kalligraphie.api.FontMaterializationCachePolicy
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontRenderVariantSnapshot
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.api.GlyphColor
import org.graphiks.kalligraphie.api.GlyphId
import org.graphiks.kalligraphie.api.GlyphPaintCompositionMode
import org.graphiks.kalligraphie.api.GlyphPaintNode
import org.graphiks.kalligraphie.api.GlyphPaintNodeKind
import org.graphiks.kalligraphie.api.GlyphPaintOrigin
import org.graphiks.kalligraphie.api.GlyphRepresentation
import org.graphiks.kalligraphie.api.LayoutUnit
import org.graphiks.kalligraphie.api.OutlineProfile
import org.graphiks.kalligraphie.api.PaintGraphLimits
import org.graphiks.kalligraphie.api.PaintGraphProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ColrV0PaletteVariantTest {
    @Test
    fun restrictiveOutlineLimitsCannotReuseAPermissiveWarmColrResult() {
        materializationCachePolicies().forEach { cachePolicy ->
        val catalog = catalog(bungeeFixtureBytes(), cachePolicy)
        val permissiveRequirements = FontAccessRequirementsSnapshot.renderable(listOf(paintProfile()))
        val face = success(catalog.resolveFace(catalog.faces.single().id, permissiveRequirements))
        val instance = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(1_000f))))
        val resolver = success(catalog.openAssetResolver())

        try {
            val glyph = success(instance.resolveGlyph('A'.code)).glyphId
            val permissiveAsset = success(
                instance.acquireRenderAsset(
                    resolver,
                    FontRenderVariantSnapshot(cpalPaletteIndex = 0),
                    permissiveRequirements,
                ),
            )
            try {
                val paint = paint(permissiveAsset, glyph)
                assertEquals(listOf(292, 293), solidOutlines(paint).map { it.outline.glyphId })
            } finally {
                permissiveAsset.close()
            }

            val restrictiveRequirements = FontAccessRequirementsSnapshot.renderable(
                listOf(paintProfile(maxOutlinePoints = 1)),
            )
            val restrictiveAsset = success(
                instance.acquireRenderAsset(
                    resolver,
                    FontRenderVariantSnapshot(cpalPaletteIndex = 0),
                    restrictiveRequirements,
                ),
            )
            try {
                val failure = assertIs<FontOperationResult.Failure>(
                    restrictiveAsset.resolveGlyph(FontGlyphRequest(glyph)),
                )
                assertIs<FontError.ResourceLimitExceeded>(failure.error)
                assertEquals("font.resource-limit-exceeded", failure.error.code)
                kotlin.test.assertTrue(failure.diagnostics.any { it.code == "font.resource-limit-exceeded" })
            } finally {
                restrictiveAsset.close()
            }
        } finally {
            resolver.close()
        }
        }
    }

    @Test
    fun reopensTheExactSecondCpalPaletteWithoutChangingTheSelectedGlyphOrMetrics() {
        materializationCachePolicies().forEach { cachePolicy ->
        val catalog = catalog(bungeeFixtureBytes(), cachePolicy)
        val requirements = FontAccessRequirementsSnapshot.renderable(listOf(paintProfile()))
        val resolver = success(catalog.openAssetResolver())
        val face = success(catalog.resolveFace(catalog.faces.single().id, requirements))
        val instance = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(1_000f))))

        try {
            val glyph = success(instance.resolveGlyph('A'.code)).glyphId
            val metrics = success(instance.metrics(glyph))
            assertEquals(GlyphId(43), glyph)

            val paletteZero = success(
                instance.acquireRenderAsset(resolver, FontRenderVariantSnapshot(cpalPaletteIndex = 0), requirements),
            )
            val paletteZeroPaint = try {
                paint(paletteZero, glyph)
            } finally {
                paletteZero.close()
            }

            val paletteOne = success(
                instance.acquireRenderAsset(resolver, FontRenderVariantSnapshot(cpalPaletteIndex = 1), requirements),
            )
            val paletteOneInitial = paint(paletteOne, glyph)
            val paletteOneKey = paletteOne.key
            paletteOne.close()

            val reopened = success(resolver.reopen(paletteOneKey))
            val paletteOnePaint = try {
                paint(reopened, glyph)
            } finally {
                reopened.close()
            }

            assertEquals(listOf(292, 293), solidOutlines(paletteZeroPaint).map { it.outline.glyphId })
            assertEquals(
                listOf(GlyphColor(201, 9, 0), GlyphColor(255, 149, 128)),
                solidOutlines(paletteZeroPaint).map { it.color },
            )
            assertEquals(
                listOf(GlyphColor(255, 255, 255), GlyphColor(232, 232, 231)),
                solidOutlines(paletteOnePaint).map { it.color },
            )
            assertEquals(paletteOneInitial, paletteOnePaint)
            assertNotEquals(solidOutlines(paletteZeroPaint).map { it.color }, solidOutlines(paletteOnePaint).map { it.color })
            assertEquals(GlyphId(43), success(instance.resolveGlyph('A'.code)).glyphId)
            assertEquals(metrics, success(instance.metrics(glyph)))
        } finally {
            resolver.close()
        }
        }
    }

    @Test
    fun appliesTheColrForegroundSentinelWithoutTreatingItAsACpalIndex() {
        val catalog = catalog(bungeeFixtureBytes().withColrLayerPaletteIndex(layerIndex = 86, paletteIndex = 0xFFFF))
        val requirements = FontAccessRequirementsSnapshot.renderable(listOf(paintProfile()))
        val resolver = success(catalog.openAssetResolver())
        val face = success(catalog.resolveFace(catalog.faces.single().id, requirements))
        val instance = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(1_000f))))
        val foreground = GlyphColor(17, 34, 51, 68)

        try {
            val asset = success(
                instance.acquireRenderAsset(
                    resolver,
                    FontRenderVariantSnapshot(cpalPaletteIndex = 0, foregroundColor = foreground),
                    requirements,
                ),
            )
            try {
                val paint = paint(asset, GlyphId(43))
                assertEquals(
                    listOf(foreground, GlyphColor(255, 149, 128)),
                    solidOutlines(paint).map { it.color },
                )
            } finally {
                asset.close()
            }
        } finally {
            resolver.close()
        }
    }

    @Test
    fun colrV0LayersTakeTheOverriddenPaletteEntries() {
        materializationCachePolicies().forEach { cachePolicy ->
        val catalog = catalog(bungeeFixtureBytes(), cachePolicy)
        val requirements = FontAccessRequirementsSnapshot.renderable(listOf(paintProfile()))
        val face = success(catalog.resolveFace(catalog.faces.single().id, requirements))
        val instance = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(1_000f))))
        val resolver = success(catalog.openAssetResolver())
        val red = GlyphColor(255, 0, 0, 255)
        val overrides = success(face.cpalPalette(0)).colors.indices.map { CpalPaletteOverride(it, red) }

        try {
            val glyph = success(instance.resolveGlyph('A'.code)).glyphId
            val overridden = success(
                instance.acquireRenderAsset(
                    resolver,
                    FontRenderVariantSnapshot(cpalPaletteIndex = 0, cpalPaletteOverrides = overrides),
                    requirements,
                ),
            )
            val overriddenKey = overridden.key
            try {
                val changed = solidOutlines(paint(overridden, glyph)).map { it.color }
                assertTrue(changed.isNotEmpty())
                assertTrue(changed.all { it == red })
            } finally {
                overridden.close()
            }

            // A later asset without overrides must show the original colors: no cache leak between variants.
            val plain = success(
                instance.acquireRenderAsset(resolver, FontRenderVariantSnapshot(cpalPaletteIndex = 0), requirements),
            )
            try {
                val original = solidOutlines(paint(plain, glyph)).map { it.color }
                assertTrue(original.isNotEmpty())
                assertTrue(original.none { it == red })
                assertNotEquals(plain.key, overriddenKey)
            } finally {
                plain.close()
            }

            val profile = paintProfile()
            val none = FontRenderVariantSnapshot(cpalPaletteIndex = 0)
            val one = FontRenderVariantSnapshot(cpalPaletteIndex = 0, cpalPaletteOverrides = listOf(CpalPaletteOverride(0, red)))
            val two = FontRenderVariantSnapshot(
                cpalPaletteIndex = 0,
                cpalPaletteOverrides = listOf(CpalPaletteOverride(0, red), CpalPaletteOverride(1, red)),
            )

            // Every override is accounted for in the retained-byte estimate.
            val noneBytes = success(instance.estimateRenderAssetBytes(none, profile))
            val oneBytes = success(instance.estimateRenderAssetBytes(one, profile))
            val twoBytes = success(instance.estimateRenderAssetBytes(two, profile))
            assertTrue(oneBytes > noneBytes)
            assertTrue(twoBytes > oneBytes)
        } finally {
            resolver.close()
        }
        }
    }

    @Test
    fun twoOverrideSetsGiveTwoIndependentAssets() {
        materializationCachePolicies().forEach { cachePolicy ->
        val catalog = catalog(bungeeFixtureBytes(), cachePolicy)
        val requirements = FontAccessRequirementsSnapshot.renderable(listOf(paintProfile()))
        val face = success(catalog.resolveFace(catalog.faces.single().id, requirements))
        val instance = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(1_000f))))
        val resolver = success(catalog.openAssetResolver())
        val entries = success(face.cpalPalette(0)).colors.indices.toList()
        val blue = GlyphColor(0, 0, 255, 255)
        val red = GlyphColor(255, 0, 0, 255)

        try {
            val glyph = success(instance.resolveGlyph('A'.code)).glyphId
            val allBlue = success(
                instance.acquireRenderAsset(
                    resolver,
                    FontRenderVariantSnapshot(cpalPaletteIndex = 0, cpalPaletteOverrides = entries.map { CpalPaletteOverride(it, blue) }),
                    requirements,
                ),
            )
            val allRed = success(
                instance.acquireRenderAsset(
                    resolver,
                    FontRenderVariantSnapshot(cpalPaletteIndex = 0, cpalPaletteOverrides = entries.map { CpalPaletteOverride(it, red) }),
                    requirements,
                ),
            )
            try {
                assertEquals(listOf(blue, blue), solidOutlines(paint(allBlue, glyph)).map { it.color })
                assertEquals(listOf(red, red), solidOutlines(paint(allRed, glyph)).map { it.color })
                assertNotEquals(allBlue.key, allRed.key)
            } finally {
                allBlue.close()
                allRed.close()
            }
        } finally {
            resolver.close()
        }
        }
    }

    @Test
    fun defaultPaletteWithOverridesBehavesAsPaletteZero() {
        materializationCachePolicies().forEach { cachePolicy ->
        val catalog = catalog(bungeeFixtureBytes(), cachePolicy)
        val requirements = FontAccessRequirementsSnapshot.renderable(listOf(paintProfile()))
        val face = success(catalog.resolveFace(catalog.faces.single().id, requirements))
        val instance = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(1_000f))))
        val resolver = success(catalog.openAssetResolver())
        val red = GlyphColor(255, 0, 0, 255)
        val overrides = success(face.cpalPalette(0)).colors.indices.map { CpalPaletteOverride(it, red) }

        try {
            val glyph = success(instance.resolveGlyph('A'.code)).glyphId
            val defaultPalette = success(
                instance.acquireRenderAsset(resolver, FontRenderVariantSnapshot(cpalPaletteOverrides = overrides), requirements),
            )
            try {
                assertEquals(listOf(red, red), solidOutlines(paint(defaultPalette, glyph)).map { it.color })
            } finally {
                defaultPalette.close()
            }
        } finally {
            resolver.close()
        }
        }
    }

    @Test
    fun detachedAssetKeepsThePaletteOverrides() {
        val catalog = catalog(bungeeFixtureBytes())
        val requirements = FontAccessRequirementsSnapshot.renderable(listOf(paintProfile()))
        val face = success(catalog.resolveFace(catalog.faces.single().id, requirements))
        val instance = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(1_000f))))
        val resolver = success(catalog.openAssetResolver())
        val red = GlyphColor(255, 0, 0, 255)

        try {
            val glyph = success(instance.resolveGlyph('A'.code)).glyphId
            val original = success(
                instance.acquireRenderAsset(
                    resolver,
                    FontRenderVariantSnapshot(
                        cpalPaletteIndex = 0,
                        cpalPaletteOverrides = listOf(CpalPaletteOverride(0, red), CpalPaletteOverride(1, red)),
                    ),
                    requirements,
                ),
            )
            val key = original.key
            val detached = success(original.detach())
            try {
                success(original.close())
                success(resolver.close())

                // The detached asset outlives its resolver and still paints the overridden colours under the same key.
                assertEquals(listOf(red, red), solidOutlines(paint(detached, glyph)).map { it.color })
                assertEquals(key, detached.key)
            } finally {
                detached.close()
            }
        } finally {
            resolver.close()
        }
    }

    @Test
    fun originTellsALayerStackFromTheGlyphsOwnOutline() {
        val catalog = catalog(bungeeFixtureBytes())
        val requirements = FontAccessRequirementsSnapshot.renderable(listOf(paintProfile()))
        val face = success(catalog.resolveFace(catalog.faces.single().id, requirements))
        val instance = success(face.instantiate(FontInstanceDescriptor(LayoutUnit(1_000f))))
        val resolver = success(catalog.openAssetResolver())
        try {
            val asset = success(instance.acquireRenderAsset(resolver, FontRenderVariantSnapshot(cpalPaletteIndex = 0), requirements))
            try {
                // Bungee Color 'A' (gid 43) has two layers in the version 0 table.
                val layerStack = paint(asset, GlyphId(43))
                assertEquals(GlyphPaintOrigin.LEGACY_LAYERS, layerStack.origin)
                assertEquals(2, layerStack.nodes.count { it is GlyphPaintNode.SolidOutline })
                // 'A.alt002' (gid 293) has no layer: the handle paints its own outline as one solid layer.
                val ownOutline = paint(asset, GlyphId(293))
                assertEquals(GlyphPaintOrigin.OUTLINE, ownOutline.origin)
                assertEquals(1, ownOutline.nodes.size)
                assertIs<GlyphPaintNode.SolidOutline>(ownOutline.nodes.single())
            } finally {
                asset.close()
            }
        } finally {
            resolver.close()
        }
    }

    private fun catalog(
        bytes: ByteArray,
        cachePolicy: FontMaterializationCachePolicy = FontMaterializationCachePolicy(maxEvictableBytesPerFace = 1_000_000),
    ) = success(
        Kalligraphie.embedded(
            bytes,
            FontSourceProvenance("Bungee Color Regular"),
            cachePolicy,
        ),
    )

    private fun paintProfile(maxOutlinePoints: Int = 65_536): PaintGraphProfile = PaintGraphProfile(
        acceptedNodeKinds = listOf(GlyphPaintNodeKind.SOLID_OUTLINE, GlyphPaintNodeKind.GROUP),
        acceptedCompositionModes = listOf(GlyphPaintCompositionMode.SOURCE_OVER),
        limits = PaintGraphLimits(
            maxNodes = 3,
            maxReferences = 2,
            maxDepth = 2,
            maxSourceBytes = 16_384,
            maxPaths = 2,
            maxPalettes = 9,
            maxPaletteEntries = 2,
            maxColorRecords = 16,
            maxDecodedPaletteBytes = 72,
            maxBaseGlyphRecords = 288,
            maxLayerRecords = 576,
        ),
        outlineProfile = OutlineProfile(
            maxBytes = 1_000_000,
            maxContours = 1_024,
            maxPoints = maxOutlinePoints,
            maxCompositeDepth = 16,
            maxCompositeComponents = 256,
        ),
    )

    private fun paint(asset: org.graphiks.kalligraphie.api.FontRenderAssetHandle, glyph: GlyphId) =
        assertIs<GlyphRepresentation.Paint>(success(asset.resolveGlyph(FontGlyphRequest(glyph)))).paint

    private fun solidOutlines(paint: org.graphiks.kalligraphie.api.GlyphPaintIR): List<GlyphPaintNode.SolidOutline> =
        paint.nodes.filterIsInstance<GlyphPaintNode.SolidOutline>()

    private fun bungeeFixtureBytes(): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/fonts/bungee-color/BungeeColor-Regular.ttf")) {
            "Bungee Color COLR version 0 fixture is missing"
        }.use { input -> input.readBytes() }

    private fun <T> success(result: FontOperationResult<T>): T =
        assertIs<FontOperationResult.Success<T>>(result).value
}

private fun ByteArray.withColrLayerPaletteIndex(layerIndex: Int, paletteIndex: Int): ByteArray = copyOf().also { bytes ->
    val tableCount = ((bytes[4].toInt() and 0xFF) shl 8) or (bytes[5].toInt() and 0xFF)
    val recordOffset = (0 until tableCount)
        .map { index -> 12 + index * 16 }
        .first { offset -> bytes.decodeToString(offset, offset + 4) == "COLR" }
    val tableOffset =
        ((bytes[recordOffset + 8].toInt() and 0xFF) shl 24) or
            ((bytes[recordOffset + 9].toInt() and 0xFF) shl 16) or
            ((bytes[recordOffset + 10].toInt() and 0xFF) shl 8) or
            (bytes[recordOffset + 11].toInt() and 0xFF)
    val layerOffset =
        ((bytes[tableOffset + 8].toInt() and 0xFF) shl 24) or
            ((bytes[tableOffset + 9].toInt() and 0xFF) shl 16) or
            ((bytes[tableOffset + 10].toInt() and 0xFF) shl 8) or
            (bytes[tableOffset + 11].toInt() and 0xFF)
    val paletteOffset = tableOffset + layerOffset + layerIndex * 4 + 2
    bytes[paletteOffset] = (paletteIndex ushr 8).toByte()
    bytes[paletteOffset + 1] = paletteIndex.toByte()
}
