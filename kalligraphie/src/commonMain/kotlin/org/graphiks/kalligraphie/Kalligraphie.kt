package org.graphiks.kalligraphie

import org.graphiks.kalligraphie.api.FontCatalogSnapshot
import org.graphiks.kalligraphie.api.FontCacheBudget
import org.graphiks.kalligraphie.api.FontCacheScope
import org.graphiks.kalligraphie.api.FontMaterializationCachePolicy
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.CancellationToken
import org.graphiks.kalligraphie.api.FontSource
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.api.KalligraphieInternalApi
import org.graphiks.kalligraphie.api.TextDecodingResult
import org.graphiks.kalligraphie.api.TextDecodingOutcome
import org.graphiks.kalligraphie.api.TextDecodingProfile
import org.graphiks.kalligraphie.api.TextSlice
import org.graphiks.kalligraphie.api.TextVersion
import org.graphiks.kalligraphie.font.core.EmbeddedFontCatalogFactory
import org.graphiks.kalligraphie.font.core.FontCacheCoordinator
import org.graphiks.kalligraphie.unicode.TextSnapshots

/**
 * Entry point for loading font sources supported by the portable API.
 *
 * The facade performs parsing and validation only; it does not select a
 * document, renderer, platform font service, or rasterization backend.
 */
@OptIn(KalligraphieInternalApi::class)
public object Kalligraphie {
    /**
     * Creates a caller-owned domain bounding aggregate retention across attached font captures.
     * Local policies still apply; source snapshots and consumer-owned assets are excluded.
     * Charges include reservations, cleanup in progress and uncertain cleanup. Closing the domain
     * disables caching while leaving captures and independent consumer owners usable.
     */
    public fun fontCacheScope(budget: FontCacheBudget): FontCacheScope = FontCacheScope(FontCacheCoordinator(budget))

    /**
     * Decodes UTF-8 source slices into one immutable, canonical [TextDecodingResult].
     *
     * [version] remains the opaque identity of the returned snapshot. Array-constructed slices
     * own defensive copies; borrowed slices read their immutable storage directly for this call
     * and are not retained afterward. Slice seams must fall between complete valid scalars or
     * malformed maximal subparts. Malformed subsequences are replaced according to Unicode
     * maximal-subpart rules and reported as structured diagnostics. The result owns compact
     * scalar and source-boundary tables and is safe to share between threads.
     */
    public fun decodeUtf8(
        version: TextVersion,
        slices: List<TextSlice.Utf8>,
    ): TextDecodingResult = TextSnapshots.decodeUtf8(version, slices)

    /**
     * Decodes UTF-8 source under an explicit resource [profile] and cancellation signal.
     *
     * Source-unit limits are checked before traversal. Slices are consumed directly without a
     * joined source buffer. Scalar limits and [cancellationToken] are observed during traversal.
     * A source failure, cancellation, or limit exposes no partial snapshot or diagnostics; a
     * successful result preserves the same canonical Unicode and source-range semantics as
     * [decodeUtf8].
     */
    public fun decodeUtf8(
        version: TextVersion,
        slices: List<TextSlice.Utf8>,
        profile: TextDecodingProfile,
        cancellationToken: CancellationToken = CancellationToken.none,
    ): TextDecodingOutcome = TextSnapshots.decodeUtf8(version, slices, profile, cancellationToken)

    /**
     * Decodes UTF-16 source slices into one immutable, canonical [TextDecodingResult].
     *
     * [version] remains the opaque identity of the returned snapshot. Array-constructed slices
     * own defensive copies; borrowed slices read their immutable storage directly for this call
     * and are not retained afterward. Slice seams must fall between complete valid scalars or
     * malformed maximal subparts. Malformed subsequences are replaced according to Unicode
     * maximal-subpart rules and reported as structured diagnostics. The result owns compact
     * scalar and source-boundary tables and is safe to share between threads.
     */
    public fun decodeUtf16(
        version: TextVersion,
        slices: List<TextSlice.Utf16>,
    ): TextDecodingResult = TextSnapshots.decodeUtf16(version, slices)

    /**
     * Decodes UTF-16 source under an explicit resource [profile] and cancellation signal.
     *
     * Source-unit limits are checked before traversal. Slices are consumed directly without a
     * joined source buffer. Scalar limits and [cancellationToken] are observed during traversal.
     * A source failure, cancellation, or limit exposes no partial snapshot or diagnostics; a
     * successful result preserves the same canonical Unicode and source-range semantics as
     * [decodeUtf16].
     */
    public fun decodeUtf16(
        version: TextVersion,
        slices: List<TextSlice.Utf16>,
        profile: TextDecodingProfile,
        cancellationToken: CancellationToken = CancellationToken.none,
    ): TextDecodingOutcome = TextSnapshots.decodeUtf16(version, slices, profile, cancellationToken)

    /**
     * Loads a standalone OpenType/TrueType font or TrueType/OpenType collection from an in-memory byte array.
     *
     * The input is captured before parsing, so subsequent mutations of
     * [sourceBytes] cannot change the returned catalog. [provenance] is
     * retained as the caller-supplied origin label for diagnostics; it is not
     * treated as a cryptographic identity. Accepted formats are standalone SFNT
     * (`0x00010000`, `true`, and `OTTO` for CFF/CFF2), TrueType/OpenType
     * collections (`ttcf` v1/v2, exposing every valid face with its original
     * `faceIndex`), and single-face WOFF 1.0 (`wOFF`) and WOFF 2.0 (`wOF2`)
     * containers decoded to standalone SFNT before parsing. WOFF/WOFF2 `ttcf`
     * collections, Type 1 (`typ1`), truncated data, missing tables, and
     * malformed table ranges produce typed [FontOperationResult.Failure] values.
     *
     * A successful catalog is an immutable snapshot safe to share between
     * threads. It owns the parsed source snapshot but not any renderer
     * resources; callers own every resolver and render asset returned from it
     * and must close those handles. Closing a resolver drains already-admitted
     * acquisitions while rejecting later ones. The catalog and layout values
     * remain usable independently of resolver closure.
     *
     * @param sourceBytes bytes containing a supported SFNT face, a `ttcf`
     * collection, or a single-face WOFF 1.0 / WOFF 2.0 container.
     * @param provenance caller-declared name or origin used for diagnostics and
     * audit trails.
     * @param cachePolicy simultaneous per-face and aggregate per-catalog retention bounds for
     * complete portable representations; this does not bound sources or caller-owned assets.
     * @param cacheScope optional shared retention owner; a closed domain leaves this capture usable uncached.
     * @return a catalog snapshot, or a typed failure describing why the bytes
     * cannot be consumed.
     */
    public fun embedded(
        sourceBytes: ByteArray,
        provenance: FontSourceProvenance,
        cachePolicy: FontMaterializationCachePolicy = FontMaterializationCachePolicy.disabled,
        cacheScope: FontCacheScope? = null,
    ): FontOperationResult<FontCatalogSnapshot> = embedded(
        listOf(FontSource(sourceBytes = sourceBytes, provenance = provenance)),
        cachePolicy,
        cacheScope,
    )

    /**
     * Loads a single face at [faceIndex] from an in-memory collection (`ttcf`) or standalone font
     * without parsing sibling collection directories.
     *
     * Standalone SFNT/WOFF/WOFF2 inputs accept only `faceIndex == 0`; negative or out-of-range
     * indices return a typed [FontOperationResult.Failure].
     */
    public fun embedded(
        sourceBytes: ByteArray,
        faceIndex: Int,
        provenance: FontSourceProvenance,
        cachePolicy: FontMaterializationCachePolicy = FontMaterializationCachePolicy.disabled,
        cacheScope: FontCacheScope? = null,
    ): FontOperationResult<FontCatalogSnapshot> = EmbeddedFontCatalogFactory.createSingleFace(
        source = FontSource(sourceBytes = sourceBytes, provenance = provenance),
        faceIndex = faceIndex,
        cachePolicy = cachePolicy,
        cacheScope = cacheScope,
    )

    /**
     * Loads an ordered immutable catalog from multiple in-memory OpenType/TrueType [sources].
     *
     * The list is captured before parsing and each [FontSource] already owns a defensive byte
     * copy. Provider order is preserved as the standard deterministic fallback order from which
     * callers can build a `FontResolutionPolicySnapshot`. Each standalone SFNT/WOFF/WOFF2 source
     * contributes one face, while each `ttcf` collection contributes every valid face in original
     * `faceIndex` order; duplicate source content, an empty list, malformed data, and unsupported
     * containers produce typed [FontOperationResult.Failure] values. A successful catalog retains
     * no native handle or renderer resource and is safe to share between threads. [cachePolicy] is
     * a retention budget only: it never changes catalog, face, instance, asset, or representation
     * identity and never retains a caller's resolver or asset handle.
     *
     * @param cachePolicy simultaneous per-face and aggregate per-catalog retention bounds for
     * complete portable representations; this does not bound sources or caller-owned assets.
     * @param cacheScope optional shared retention owner; local bounds and disabled defaults still apply.
     */
    public fun embedded(
        sources: List<FontSource>,
        cachePolicy: FontMaterializationCachePolicy = FontMaterializationCachePolicy.disabled,
        cacheScope: FontCacheScope? = null,
    ): FontOperationResult<FontCatalogSnapshot> = EmbeddedFontCatalogFactory.create(sources, cachePolicy, cacheScope)
}
