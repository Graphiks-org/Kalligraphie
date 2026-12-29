package org.graphiks.kalligraphie.platform.ios

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import org.graphiks.kalligraphie.api.CancellationToken
import org.graphiks.kalligraphie.api.FontDiagnosticLocation
import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFArrayRef
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFRelease
import platform.CoreText.CTFontCollectionCreateFromAvailableFonts
import platform.CoreText.CTFontCollectionCreateMatchingFontDescriptors
import platform.CoreText.CTFontCollectionRef
import platform.CoreText.CTFontCopyTable
import platform.CoreText.CTFontCreateWithFontDescriptor
import platform.CoreText.CTFontRef
import platform.CoreText.kCTFontTableOptionNoOptions

/**
 * The OpenType table tags copied from a CoreText font. A tag the font does not
 * carry yields no table; the set covers the standard TrueType, CFF and OpenType
 * layout/colour/variation tables that form a portable container.
 */
private val CORE_TEXT_TABLE_TAGS = listOf(
    "cmap", "head", "hhea", "hmtx", "maxp", "name", "OS/2", "post",
    "glyf", "loca", "cvt ", "fpgm", "prep", "gasp", "kern", "hdmx", "LTSH", "VDMX", "PCLT",
    "CFF ", "CFF2", "VORG", "vhea", "vmtx", "DSIG",
    "GDEF", "GPOS", "GSUB", "BASE", "JSTF", "MATH",
    "fvar", "gvar", "avar", "cvar", "HVAR", "VVAR", "MVAR", "STAT",
    "COLR", "CPAL", "SVG ", "sbix", "CBDT", "CBLC", "EBDT", "EBLC",
    "morx", "mort", "feat", "prop", "meta", "ltag", "Zapf", "TSI0", "TSI1", "TSI2", "TSI3", "TSI5",
)

/**
 * Registry backed by CoreText.
 *
 * One instance owns one capture session: the constructor acquires the
 * available-font collection and its matching descriptors, [captureFont] copies
 * and assembles a single font within the caller's bounds, and [close] releases
 * the collection and descriptors. Construction throws when CoreText cannot
 * supply the collection or descriptors; [IosSystemFontCatalog.open] converts
 * that into a typed `font.ios.registry-unavailable` failure. iOS does not hand
 * out system font file paths to an app, so the tables are the supported capture
 * route. A registry must not be used after [close].
 */
@OptIn(ExperimentalForeignApi::class)
public class CoreTextFontRegistry : IosFontRegistry {
    private val collection: CTFontCollectionRef
    private val descriptors: CFArrayRef
    private var closed = false

    init {
        val createdCollection = CTFontCollectionCreateFromAvailableFonts(null)
            ?: throw IllegalStateException("CTFontCollectionCreateFromAvailableFonts returned null.")
        collection = createdCollection
        descriptors = try {
            CTFontCollectionCreateMatchingFontDescriptors(createdCollection)
                ?: throw IllegalStateException("CTFontCollectionCreateMatchingFontDescriptors returned null.")
        } catch (failure: Throwable) {
            CFRelease(createdCollection)
            throw failure
        }
    }

    override fun availableFontCount(): Int = CFArrayGetCount(descriptors).toInt()

    override fun captureFont(
        index: Int,
        maxSourceBytes: Int,
        cancellationToken: CancellationToken,
    ): FontOperationResult<IosRegisteredFont> {
        val count = CFArrayGetCount(descriptors).toInt()
        if (index < 0 || index >= count) {
            return unassemblable("Capture index $index is outside the registry's $count fonts.")
        }
        val descriptor = CFArrayGetValueAtIndex(descriptors, index.toLong())
            ?: return unassemblable("The registry returned no descriptor at index $index.")
        val font = CTFontCreateWithFontDescriptor(descriptor.reinterpret(), 12.0, null)
            ?: return unassemblable("CoreText could not create a font for descriptor $index.")
        try {
            return when (val captured = captureBoundedFont(CORE_TEXT_TABLE_TAGS, maxSourceBytes, cancellationToken) { tag ->
                openTable(font, tag)
            }) {
                is FontOperationResult.Success -> FontOperationResult.Success(IosRegisteredFont(captured.value))
                is FontOperationResult.Failure -> captured
                is FontOperationResult.Cancelled -> FontOperationResult.Cancelled()
            }
        } finally {
            CFRelease(font)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        CFRelease(descriptors)
        CFRelease(collection)
    }

    /**
     * Opens one table for copying. A tag the font does not carry — or whose data
     * has no byte pointer — yields null, mirroring the legacy skip behavior; the
     * returned handle owns the CFData and must be released exactly once.
     */
    private fun openTable(font: CTFontRef, tag: String): PendingFontTable? {
        val data = CTFontCopyTable(font, tagToUInt(tag), kCTFontTableOptionNoOptions) ?: return null
        if (CFDataGetBytePtr(data) == null) {
            CFRelease(data)
            return null
        }
        return CoreTextPendingTable(data)
    }
}

@OptIn(ExperimentalForeignApi::class)
private class CoreTextPendingTable(private val data: CFDataRef) : PendingFontTable {
    override val size: Int
        get() = CFDataGetLength(data).toInt()

    override fun read(): ByteArray {
        val length = CFDataGetLength(data).toInt()
        val pointer = CFDataGetBytePtr(data)
            ?: throw IllegalStateException("CoreText table data has no byte pointer.")
        return pointer.reinterpret<ByteVar>().readBytes(length)
    }

    override fun release() {
        CFRelease(data)
    }
}

private fun unassemblable(message: String): FontOperationResult.Failure =
    FontOperationResult.Failure(
        FontError.FontDataFailure("font.ios.registered-font-unassemblable", message, FontDiagnosticLocation.Source),
    )

private fun unassemblable(failure: Throwable): FontOperationResult.Failure =
    unassemblable("A registered font's tables could not be copied or assembled: ${failure.message ?: failure::class.simpleName}.")

/**
 * One table opened for copying by [captureBoundedFont]. The declared [size] is
 * checked against the remaining byte budget before [read] is invoked, so an
 * oversized table is rejected without copying its bytes. [release] runs exactly
 * once on every path, including rejection, failure and cancellation.
 */
internal interface PendingFontTable {
    /** Declared table length in bytes. */
    val size: Int

    /** Copies the table bytes; called at most once, and only after [size] was accepted. */
    fun read(): ByteArray

    /** Releases the table's resources; called exactly once on every path. */
    fun release()
}

/**
 * CoreText-free bounded copy/assemble helper.
 *
 * Opens each of [tags] through [openTable], rejects a table before its bytes are
 * read when the declared size would push the copied total past [maxSourceBytes],
 * observes [cancellationToken] between tables and before every potentially large
 * read, then assembles the standalone SFNT container and re-checks the assembled
 * size because headers and padding add bytes.
 *
 * Returns the assembled container; an empty array when the font carries none of
 * [tags] (the catalog keeps its `font.ios.registered-font-empty` skip); a typed
 * `font.resource-limit-exceeded` failure when a byte bound is exceeded; a typed
 * `font.ios.registered-font-unassemblable` failure when a table open, read or
 * assembly throws; and [FontOperationResult.Cancelled] when cancellation is
 * observed. Every opened table is released on every path.
 */
internal fun captureBoundedFont(
    tags: List<String>,
    maxSourceBytes: Int,
    cancellationToken: CancellationToken,
    openTable: (String) -> PendingFontTable?,
): FontOperationResult<ByteArray> {
    if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
    val tables = ArrayList<SfntTable>()
    var copiedBytes = 0L
    for (tag in tags) {
        if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
        val pending = try {
            openTable(tag)
        } catch (failure: Throwable) {
            return unassemblable(failure)
        } ?: continue
        try {
            val size = try {
                pending.size
            } catch (failure: Throwable) {
                return unassemblable(failure)
            }
            if (size < 0) return unassemblable(IllegalStateException("Table $tag declared a negative size."))
            if (copiedBytes + size > maxSourceBytes.toLong()) return sourceByteLimitExceeded()
            if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
            val bytes = try {
                pending.read()
            } catch (failure: Throwable) {
                return unassemblable(failure)
            }
            tables += SfntTable(tag, bytes)
            copiedBytes += bytes.size
        } finally {
            pending.release()
        }
    }
    if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
    if (tables.isEmpty()) return FontOperationResult.Success(ByteArray(0))
    val assembled = try {
        assembleSfnt(tables)
    } catch (failure: Throwable) {
        return unassemblable(failure)
    }
    if (assembled.size.toLong() > maxSourceBytes.toLong()) return sourceByteLimitExceeded()
    return FontOperationResult.Success(assembled)
}

private fun sourceByteLimitExceeded(): FontOperationResult.Failure =
    FontOperationResult.Failure(
        FontError.FontDataFailure(
            "font.resource-limit-exceeded",
            "Source byte limit reached.",
            FontDiagnosticLocation.Source,
        ),
    )

