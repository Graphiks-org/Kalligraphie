@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.platform.apple

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import org.graphiks.kalligraphie.api.FontAccessRequirementsSnapshot
import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontFace
import org.graphiks.kalligraphie.api.FontOperationResult
import org.graphiks.kalligraphie.api.FontSource
import org.graphiks.kalligraphie.api.FontSourceProvenance
import org.graphiks.kalligraphie.font.core.EmbeddedFontCatalogFactory

/**
 * A system font resolved by name and opened for rendering.
 *
 * Bundles the registry [descriptor] that matched, the captured portable [source] bytes read from
 * the descriptor's file, and the opened [face]. No platform font handle is created at any point:
 * the face is a portable Kalligraphie face parsed from the captured bytes.
 */
public data class ResolvedSystemFace(
    public val descriptor: CoreTextRegisteredFont,
    public val source: FontSource,
    public val face: FontFace,
)

/**
 * Resolves an activated font by name and opens it for rendering, in one call.
 *
 * Combines [resolve] with byte capture and face opening so a caller goes from a name query to a
 * renderable portable face without handling file paths or catalog machinery itself:
 * - [CoreTextFontResolution.None] fails with `font.coretext.no-match`;
 * - [CoreTextFontResolution.Ambiguous] fails with `font.coretext.ambiguous-match` (specify
 *   [styleName] or [postScriptName] to disambiguate);
 * - a missing or unreadable registered file fails with `font.coretext.registered-file-missing` /
 *   `font.coretext.registered-file-unreadable`;
 * - otherwise the resolved file's bytes are captured and the face is opened and returned.
 *
 * [faceIndex] selects the face within a TrueType collection; it defaults to 0, which is correct for
 * single-face files. A collection member resolved by name needs its actual index supplied by the
 * caller, because the registry descriptor carries the shared file path but not the per-face index.
 */
public fun CoreTextFontRegistry.openResolvedFace(
    familyName: String? = null,
    styleName: String? = null,
    postScriptName: String? = null,
    faceIndex: Int = 0,
    requirements: FontAccessRequirementsSnapshot = FontAccessRequirementsSnapshot.layoutOnly(),
): FontOperationResult<ResolvedSystemFace> =
    when (val resolution = resolve(familyName, styleName, postScriptName)) {
        is CoreTextFontResolution.None -> FontOperationResult.Failure(
            FontError.FontDataFailure(
                "font.coretext.no-match",
                "No activated font matches the provided name criteria.",
                FontDiagnosticLocation.Source,
            ),
        )

        is CoreTextFontResolution.Ambiguous -> FontOperationResult.Failure(
            FontError.FontDataFailure(
                "font.coretext.ambiguous-match",
                "Name criteria match ${resolution.candidates.size} activated faces;" +
                    " specify styleName or postScriptName to disambiguate.",
                FontDiagnosticLocation.Source,
            ),
        )

        is CoreTextFontResolution.Unique -> openUnique(resolution.font, faceIndex, requirements)
    }

private fun openUnique(
    font: CoreTextRegisteredFont,
    faceIndex: Int,
    requirements: FontAccessRequirementsSnapshot,
): FontOperationResult<ResolvedSystemFace> {
    val path = Path.of(font.filePath)
    if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) {
        return FontOperationResult.Failure(
            FontError.FontDataFailure(
                "font.coretext.registered-file-missing",
                "Registered font file is absent or not a regular file: ${font.filePath}",
                FontDiagnosticLocation.Source,
            ),
        )
    }
    val bytes = try {
        Files.readAllBytes(path)
    } catch (failure: Exception) {
        return FontOperationResult.Failure(
            FontError.FontDataFailure(
                "font.coretext.registered-file-unreadable",
                "Registered font file could not be read: ${failure.message ?: failure::class.simpleName}",
                FontDiagnosticLocation.Source,
            ),
        )
    }
    val source = FontSource(bytes, FontSourceProvenance(path.fileName.toString()))
    val snapshot = when (val created = EmbeddedFontCatalogFactory.createSingleFace(source, faceIndex)) {
        is FontOperationResult.Success -> created.value
        is FontOperationResult.Failure -> return FontOperationResult.Failure(created.error, created.diagnostics)
        is FontOperationResult.Cancelled -> return FontOperationResult.Cancelled(created.diagnostics)
    }
    val faceRecord = snapshot.faces.singleOrNull()
        ?: return FontOperationResult.Failure(
            FontError.FontDataFailure(
                "font.coretext.no-single-face",
                "Expected exactly one face in the opened catalog, found ${snapshot.faces.size}.",
                FontDiagnosticLocation.Source,
            ),
        )
    return when (val resolved = snapshot.resolveFace(faceRecord.id, requirements)) {
        is FontOperationResult.Success ->
            FontOperationResult.Success(ResolvedSystemFace(font, source, resolved.value), resolved.diagnostics)
        is FontOperationResult.Failure -> FontOperationResult.Failure(resolved.error, resolved.diagnostics)
        is FontOperationResult.Cancelled -> FontOperationResult.Cancelled(resolved.diagnostics)
    }
}
