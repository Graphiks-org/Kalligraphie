@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.graphiks.kalligraphie.api.*
import org.graphiks.kalligraphie.font.sfnt.ProbedFontFace
import org.graphiks.kalligraphie.font.sfnt.RandomAccessFontBytes
import org.graphiks.kalligraphie.font.sfnt.SfntHeaderProbe
import org.graphiks.kalligraphie.font.sfnt.TableRecord
import org.graphiks.kalligraphie.font.scaler.UnicodeCmapCoverage

/** Immutable options for a header-only lazy directory font catalog on the JVM. */
public class LazyDirectoryFontCatalogOptions(
    roots: List<String>,
    /** Maximum filesystem paths inspected across all roots, including the roots. */
    public val maxPathsToVisit: Int = 4_096,
    /** Maximum faces indexed across all files. */
    public val maxFaces: Int = 4_096,
    /** Largest backing file that may be indexed and later read on demand. */
    public val maxSourceBytes: Int = 256 * 1024 * 1024,
    /** Aggregate size of backing files read on demand; a load beyond it fails with a typed limit. */
    public val maxTotalSourceBytes: Long = 1024L * 1024L * 1024L,
    /** Maximum faces indexed inside one TTC/OTC collection. */
    public val maxFacesPerCollection: Int = LazyDirectoryFontCatalog.MAX_FACES_PER_COLLECTION,
    /** Largest `cmap` table read while probing character coverage. */
    public val maxCharacterMapBytes: Int = 16 * 1024 * 1024,
    /** Maximum diagnostics reported by one `open`. */
    public val maxDiagnostics: Int = 64,
    /** Per-face materialization cache policy applied to lazily loaded files. */
    public val materializationCachePolicy: FontMaterializationCachePolicy = FontMaterializationCachePolicy.disabled,
    /** Optional shared retention scope applied to lazily loaded files. */
    public val cacheScope: FontCacheScope? = null,
) {
    /** Immutable root directories inspected in supplied order. */
    public val roots: List<String> = roots.immutableListSnapshot()

    init {
        require(roots.isNotEmpty() && roots.all(String::isNotBlank)) { "Nonblank font roots are required." }
        require(roots.distinct().size == roots.size) { "Font roots must not repeat." }
        require(
            maxPathsToVisit > 0 && maxFaces > 0 && maxSourceBytes > 0 && maxTotalSourceBytes > 0L &&
                maxCharacterMapBytes > 0 && maxDiagnostics > 0,
        ) {
            "Catalog bounds must be positive."
        }
        require(maxFacesPerCollection in 1..LazyDirectoryFontCatalog.MAX_FACES_PER_COLLECTION) {
            "maxFacesPerCollection must lie between 1 and the collection face limit of the embedded provider."
        }
    }
}

/** One indexed backing file, as it was when its catalog was opened. */
internal class LazyFontFile(
    val path: Path,
    /** Size in bytes observed at open time. */
    val size: Long,
    /** Last-modified time observed at open time in milliseconds, or `-1` when unavailable. */
    val modifiedMillis: Long,
    /** `cmap` location and glyph count of each probed face, by face index. */
    val characterMaps: Map<Int, Pair<TableRecord, Int>>,
)

/**
 * Immutable directory-backed [FontCatalogSnapshot] over standalone SFNT fonts and TTC/OTC collections.
 *
 * [LazyDirectoryFontCatalog.open] indexes faces by reading only font headers. A backing file is
 * read completely on demand, the first time one of its faces is resolved or reopened, and is then
 * retained by this snapshot; character coverage ([coversCodePoint]) reads only its `cmap` tables.
 * Every face, instance and render asset carries the identifier and generation of this snapshot, so
 * asset keys and OpenType data stay consistent across layout handoff and shaping.
 *
 * The snapshot describes the files as they were when it was opened: a file that changed on disk
 * afterwards is reported as unavailable instead of serving bytes its index no longer describes.
 */
public class LazyDirectoryFontCatalogSnapshot internal constructor(
    override val generation: FontCatalogGeneration,
    records: List<FontFaceRecord>,
    private val entries: List<Entry>,
    options: LazyDirectoryFontCatalogOptions,
) : FontCatalogSnapshot {
    internal class Entry(val file: LazyFontFile, val faceIndex: Int, val languages: FontLanguageTags)

    /** Stable face records in provider order, each with an identifier unique to this generation. */
    override val faces: List<FontFaceRecord> = records.immutableListSnapshot()

    private val indexById: Map<FontFaceId, Int> = records.withIndex().associate { it.value.id to it.index }
    private val files = LazyFileStore(options)

    /** Number of backing files whose complete bytes have been read on demand so far. */
    public fun loadedFileCount(): Int = files.loadedFileCount()

    /** `meta` `dlng`/`slng` tags probed for [faceId], or empty tags for an unknown face. */
    public fun languageTags(faceId: FontFaceId): FontLanguageTags =
        entries[indexById[faceId] ?: return FontLanguageTags.empty].languages

    /**
     * Returns whether [faceId] maps [codePoint] to a non-zero glyph, reading only its `cmap`
     * table. An unknown face, an invalid scalar value, or a face whose mapping cannot be read is
     * reported as not covered; no backing file is loaded.
     */
    public fun coversCodePoint(faceId: FontFaceId, codePoint: Int): Boolean {
        val located = locate(faceId) ?: return false
        val coverage = files.coverage(located.first)
        return coverage is FontOperationResult.Success && coverage.value[located.second]?.covers(codePoint) == true
    }

    override fun openAssetResolver(): FontOperationResult<FontAssetResolverHandle> =
        FontOperationResult.Success(LazyDirectoryAssetResolver(generation, this))

    override fun resolveFace(
        faceId: FontFaceId,
        requirements: FontAccessRequirementsSnapshot,
    ): FontOperationResult<FontFace> {
        val record = faces[indexById[faceId]
            ?: return unavailable("The requested face does not belong to this lazy directory catalog generation.")]
        val (fileCatalog, loadedRecord) = when (val verified = verifiedCatalog(faceId)) {
            is FontOperationResult.Success -> verified.value
            is FontOperationResult.Failure -> return verified
            is FontOperationResult.Cancelled -> return verified
        }
        return when (val resolved = fileCatalog.resolveFace(loadedRecord.id, requirements)) {
            is FontOperationResult.Success -> FontOperationResult.Success(
                LazyDirectoryFontFace(record, generation, resolved.value),
                resolved.diagnostics,
            )
            is FontOperationResult.Failure -> resolved
            is FontOperationResult.Cancelled -> resolved
        }
    }

    /** Loads the backing file of [faceId] on demand and checks that it still describes the indexed face. */
    private fun verifiedCatalog(faceId: FontFaceId): FontOperationResult<Pair<FontCatalogSnapshot, FontFaceRecord>> {
        val located = locate(faceId)
            ?: return unavailable("The requested face does not belong to this lazy directory catalog generation.")
        val fileCatalog = when (val loaded = files.catalog(located.first)) {
            is FontOperationResult.Success -> loaded.value
            is FontOperationResult.Failure -> return loaded
            is FontOperationResult.Cancelled -> return loaded
        }
        val loadedRecord = fileCatalog.faces.firstOrNull { it.id.faceIndex == located.second } ?: return changed(located.first)
        if (loadedRecord.metadata != faces[indexById.getValue(faceId)].metadata) return changed(located.first)
        return FontOperationResult.Success(fileCatalog to loadedRecord)
    }

    /** The same guarded load as [resolveFace], for operations that address a face without resolving it. */
    internal fun verifyFace(faceId: FontFaceId): FontOperationResult<Unit> = when (val verified = verifiedCatalog(faceId)) {
        is FontOperationResult.Success -> FontOperationResult.Success(Unit)
        is FontOperationResult.Failure -> verified
        is FontOperationResult.Cancelled -> verified
    }

    /** Backing file and face index of a public face identifier. */
    private fun locate(faceId: FontFaceId): Pair<LazyFontFile, Int>? =
        indexById[faceId]?.let { index -> entries[index].let { it.file to it.faceIndex } }

    internal fun fileCatalog(file: LazyFontFile): FontOperationResult<FontCatalogSnapshot> = files.catalog(file)

    internal fun faceFile(faceId: FontFaceId): LazyFontFile? = locate(faceId)?.first

    internal fun faceIndexOf(faceId: FontFaceId): Int? = locate(faceId)?.second
}

/**
 * Pure-Kotlin JVM directory font catalog that indexes fonts from their headers and loads file
 * bytes on demand. It uses no platform API; family aliases, visibility filters and language
 * preferences are the caller's concern (see [FontCatalogSelector]).
 *
 * Only standalone SFNT fonts (`.ttf`, `.otf`) and TrueType/OpenType collections (`.ttc`, `.otc`)
 * are indexed; other containers such as WOFF and WOFF2 are ignored (see [FontDirectoryCatalog]).
 * Symbolic links are never followed.
 */
public object LazyDirectoryFontCatalog {
    /** Collection face limit of the embedded provider that backs every lazily loaded file. */
    public const val MAX_FACES_PER_COLLECTION: Int = 256

    private const val PROVIDER_ID = "lazy-directory-opentype"
    private val FONT_EXTENSIONS = setOf("ttf", "otf", "ttc", "otc")
    private val nextGeneration = AtomicLong()

    /** Returns default OS font directories without calling any native platform API. */
    public fun defaultSystemRoots(): List<String> {
        val os = System.getProperty("os.name", "").lowercase(Locale.ROOT)
        val home = System.getProperty("user.home", "")
        return when {
            os.startsWith("mac") -> MacosSystemFontCatalogOptions().roots
            os.startsWith("linux") -> LinuxSystemFontCatalog.defaultRoots()
            os.startsWith("windows") -> buildList {
                val windowsDirectory = System.getenv("WINDIR")?.takeIf(String::isNotBlank) ?: "C:\\Windows"
                add("$windowsDirectory\\Fonts")
                val localAppData = System.getenv("LOCALAPPDATA")?.takeIf(String::isNotBlank)
                    ?: if (home.isNotBlank()) "$home\\AppData\\Local" else null
                if (localAppData != null) add("$localAppData\\Microsoft\\Windows\\Fonts")
            }.distinct()
            else -> emptyList()
        }
    }

    /**
     * Indexes the fonts under [options] roots and returns an immutable
     * [LazyDirectoryFontCatalogSnapshot] whose faces can be resolved on demand.
     *
     * Files that are absent, unreadable, oversized or not supported OpenType containers are
     * skipped and reported as bounded diagnostics; the operation fails only when no face remains.
     * Cancellation never publishes a partial snapshot.
     */
    public fun open(
        options: LazyDirectoryFontCatalogOptions,
        cancellationToken: CancellationToken = CancellationToken.none,
    ): FontOperationResult<LazyDirectoryFontCatalogSnapshot> {
        if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
        val diagnostics = ScanDiagnostics(options.maxDiagnostics)
        // A set, keyed by the real path: overlapping roots never index a file twice.
        val candidates = LinkedHashSet<Path>()
        var pathsVisited = 0
        for (root in options.roots) {
            if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled(diagnostics.values())
            if (pathsVisited >= options.maxPathsToVisit) {
                diagnostics.limit("Path discovery limit reached.")
                break
            }
            pathsVisited++
            val budget = options.maxPathsToVisit - pathsVisited
            var remaining = budget
            var walkCancelled = false
            try {
                val configured = Path.of(root).toAbsolutePath().normalize()
                if (Files.isSymbolicLink(configured)) {
                    diagnostics.add(FontError.InvalidFontData("Symbolic font root is excluded."))
                    continue
                }
                if (!Files.exists(configured, NOFOLLOW_LINKS)) {
                    diagnostics.add(FontError.InvalidFontData("Font root is absent."))
                    continue
                }
                val realRoot = configured.toRealPath()
                if (Files.isRegularFile(realRoot, NOFOLLOW_LINKS)) {
                    if (isFontCandidate(realRoot)) candidates.add(realRoot)
                } else {
                    // walkFileTree, unlike a stream walk, survives an unreadable entry.
                    Files.walkFileTree(
                        realRoot,
                        object : SimpleFileVisitor<Path>() {
                            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                                if (attrs.isSymbolicLink) return FileVisitResult.SKIP_SUBTREE
                                // The walk starts with the root, which is already charged.
                                if (dir == realRoot) return FileVisitResult.CONTINUE
                                if (cancellationToken.isCancellationRequested()) {
                                    walkCancelled = true
                                    return FileVisitResult.TERMINATE
                                }
                                return if (remaining-- <= 0) {
                                    diagnostics.limit("Path discovery limit reached.")
                                    FileVisitResult.TERMINATE
                                } else {
                                    FileVisitResult.CONTINUE
                                }
                            }

                            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                                if (cancellationToken.isCancellationRequested()) {
                                    walkCancelled = true
                                    return FileVisitResult.TERMINATE
                                }
                                if (remaining-- <= 0) {
                                    diagnostics.limit("Path discovery limit reached.")
                                    return FileVisitResult.TERMINATE
                                }
                                if (attrs.isRegularFile && !attrs.isSymbolicLink && isFontCandidate(file)) candidates.add(file)
                                return FileVisitResult.CONTINUE
                            }

                            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                                // An unreadable entry is still a visited path: it is charged and remains interruptible.
                                // The root was already charged, even when it is the entry that cannot be read.
                                if (file == realRoot) return FileVisitResult.CONTINUE
                                if (cancellationToken.isCancellationRequested()) {
                                    walkCancelled = true
                                    return FileVisitResult.TERMINATE
                                }
                                return if (remaining-- <= 0) {
                                    diagnostics.limit("Path discovery limit reached.")
                                    FileVisitResult.TERMINATE
                                } else {
                                    FileVisitResult.CONTINUE
                                }
                            }
                        },
                    )
                }
            } catch (_: Exception) {
                diagnostics.add(FontError.InvalidFontData("Font root could not be inspected."))
            }
            pathsVisited += budget - maxOf(remaining, 0)
            if (walkCancelled) return FontOperationResult.Cancelled(diagnostics.values())
        }

        val generation = FontCatalogGeneration(FontProviderId(PROVIDER_ID), "lazy-${nextGeneration.incrementAndGet()}")
        val records = ArrayList<FontFaceRecord>()
        val entries = ArrayList<LazyDirectoryFontCatalogSnapshot.Entry>()
        var fileIndex = 0
        var faceLimitReached = false
        for (path in candidates.sortedBy(Path::toString)) {
            if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled(diagnostics.values())
            if (records.size >= options.maxFaces) {
                faceLimitReached = true
                break
            }
            when (val probed = probeFile(path, options)) {
                is FontOperationResult.Success -> {
                    val sourceId = FontSourceId.Opaque(PROVIDER_ID, generation.value, fileIndex.toString())
                    fileIndex++
                    for (face in probed.value.second) {
                        if (records.size >= options.maxFaces) {
                            faceLimitReached = true
                            break
                        }
                        records += FontFaceRecord(FontFaceId(sourceId, face.faceIndex), face.metadata, face.capabilities)
                        entries += LazyDirectoryFontCatalogSnapshot.Entry(
                            probed.value.first,
                            face.faceIndex,
                            FontLanguageTags(face.designLanguages, face.supportedLanguages),
                        )
                    }
                }
                is FontOperationResult.Failure -> diagnostics.reject(path.fileName.toString(), probed)
                is FontOperationResult.Cancelled -> return FontOperationResult.Cancelled(diagnostics.values())
            }
        }
        if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled(diagnostics.values())
        if (faceLimitReached) diagnostics.limit("Accepted face limit reached.")
        if (records.isEmpty()) {
            return FontOperationResult.Failure(
                FontError.InvalidFontData("No supported OpenType face was found in the configured directories."),
                diagnostics.values(),
            )
        }
        return FontOperationResult.Success(
            LazyDirectoryFontCatalogSnapshot(generation, records, entries, options),
            diagnostics.values(),
        )
    }

    private fun isFontCandidate(path: Path): Boolean =
        path.fileName.toString().substringAfterLast('.', "").lowercase(Locale.ROOT) in FONT_EXTENSIONS

    private fun probeFile(
        path: Path,
        options: LazyDirectoryFontCatalogOptions,
    ): FontOperationResult<Pair<LazyFontFile, List<ProbedFontFace>>> {
        val modified = try {
            Files.getLastModifiedTime(path, NOFOLLOW_LINKS).toMillis()
        } catch (_: Exception) {
            -1L
        }
        return try {
            Files.newByteChannel(path, setOf(StandardOpenOption.READ, NOFOLLOW_LINKS)).use { channel ->
                // The size comes from the open channel, so it cannot disagree with the bytes read through it.
                val size = channel.size()
                if (size > options.maxSourceBytes.toLong()) {
                    return@use limit("Font file ($size bytes) exceeds maxSourceBytes (${options.maxSourceBytes}).")
                }
                when (val probed = SfntHeaderProbe.probe(ChannelFontBytes(channel, size), options.maxFacesPerCollection)) {
                    is FontOperationResult.Success -> {
                        val characterMaps = HashMap<Int, Pair<TableRecord, Int>>()
                        for (face in probed.value) {
                            face.tableRecords["cmap"]?.let { characterMaps[face.faceIndex] = it to face.metadata.glyphCount }
                        }
                        FontOperationResult.Success(
                            LazyFontFile(path, size, modified, Collections.unmodifiableMap(characterMaps)) to probed.value.immutableListSnapshot(),
                        )
                    }
                    is FontOperationResult.Failure -> probed
                    is FontOperationResult.Cancelled -> probed
                }
            }
        } catch (_: Exception) {
            unreadable(path)
        }
    }
}

/** Random-access view of one open channel; a failed read is reported as `null`, never thrown. */
internal class ChannelFontBytes(
    private val channel: SeekableByteChannel,
    override val sizeInBytes: Long,
) : RandomAccessFontBytes {
    override fun readAt(offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length < 0 || offset > sizeInBytes || length.toLong() > sizeInBytes - offset) return null
        if (length == 0) return ByteArray(0)
        return try {
            val bytes = ByteArray(length)
            val buffer = ByteBuffer.wrap(bytes)
            channel.position(offset)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) return null
            }
            bytes
        } catch (_: IOException) {
            null
        }
    }
}

/** Per-snapshot retention of lazily loaded files. Each backing file has its own cell and lock. */
private class LazyFileStore(private val options: LazyDirectoryFontCatalogOptions) {
    private val cells = ConcurrentHashMap<Path, LazyFileCell>()
    private val retainedBytes = AtomicLong()

    fun loadedFileCount(): Int = cells.values.count { it.isLoaded }

    fun catalog(file: LazyFontFile): FontOperationResult<FontCatalogSnapshot> = cell(file).catalog(this, file)

    fun coverage(file: LazyFontFile): FontOperationResult<Map<Int, UnicodeCmapCoverage>> = cell(file).coverage(this, file)

    private fun cell(file: LazyFontFile): LazyFileCell = cells.computeIfAbsent(file.path) { LazyFileCell() }

    fun loadCatalog(file: LazyFontFile): FontOperationResult<FontCatalogSnapshot> {
        if (file.size > options.maxSourceBytes.toLong()) return limit("Font file exceeds maxSourceBytes.")
        // Reserve before reading: concurrent loads of distinct files share one aggregate bound, and
        // a reservation that does not fit leaves the counter untouched for the other loaders.
        if (!reserve(file.size)) return limit("Aggregate source byte limit reached.")
        var retained = false
        return try {
            when (val bytes = readRange(file, 0L, file.size.toInt())) {
                is FontOperationResult.Success -> {
                    val embedded = Kalligraphie.embedded(
                        bytes.value,
                        FontSourceProvenance(file.path.fileName.toString()),
                        options.materializationCachePolicy,
                        options.cacheScope,
                    )
                    retained = embedded is FontOperationResult.Success
                    embedded
                }
                is FontOperationResult.Failure -> bytes
                is FontOperationResult.Cancelled -> bytes
            }
        } finally {
            if (!retained) retainedBytes.addAndGet(-file.size)
        }
    }

    /** Adds [bytes] to the retained total only when the result stays within the aggregate bound. */
    private fun reserve(bytes: Long): Boolean {
        while (true) {
            val current = retainedBytes.get()
            if (bytes > options.maxTotalSourceBytes - current) return false
            if (retainedBytes.compareAndSet(current, current + bytes)) return true
        }
    }

    fun loadCoverage(file: LazyFontFile): FontOperationResult<Map<Int, UnicodeCmapCoverage>> {
        if (file.characterMaps.isEmpty()) return FontOperationResult.Success(emptyMap())
        if (isModified(file)) return changed(file)
        val result: FontOperationResult<Map<Int, UnicodeCmapCoverage>> = try {
            Files.newByteChannel(file.path, setOf(StandardOpenOption.READ, NOFOLLOW_LINKS)).use { channel ->
                if (channel.size() != file.size) return@use changed(file)
                val reader = ChannelFontBytes(channel, file.size)
                val coverages = LinkedHashMap<Int, UnicodeCmapCoverage>()
                for ((faceIndex, characterMap) in file.characterMaps) {
                    if (characterMap.first.length > options.maxCharacterMapBytes.toLong()) continue
                    // Bounds were validated at index time and the size still matches, so a refused read is an
                    // I/O failure: it must not be cached as "this face draws nothing".
                    val bytes = reader.readAt(characterMap.first.offset, characterMap.first.length.toInt())
                        ?: return@use unreadable(file)
                    when (val coverage = UnicodeCmapCoverage.read(bytes, characterMap.second)) {
                        is FontOperationResult.Success -> coverages[faceIndex] = coverage.value
                        is FontOperationResult.Failure -> Unit
                        is FontOperationResult.Cancelled -> return@use coverage
                    }
                }
                FontOperationResult.Success<Map<Int, UnicodeCmapCoverage>>(Collections.unmodifiableMap(coverages))
            }
        } catch (_: Exception) {
            unreadable(file)
        }
        return result
    }

    private fun readRange(file: LazyFontFile, offset: Long, length: Int): FontOperationResult<ByteArray> {
        if (isModified(file)) return changed(file)
        return try {
            Files.newByteChannel(file.path, setOf(StandardOpenOption.READ, NOFOLLOW_LINKS)).use { channel ->
                if (channel.size() != file.size) {
                    changed(file)
                } else {
                    ChannelFontBytes(channel, file.size).readAt(offset, length)
                        ?.let { FontOperationResult.Success(it) }
                        ?: unreadable(file)
                }
            }
        } catch (_: Exception) {
            unreadable(file)
        }
    }
}

/** One backing file's lazily loaded catalog and character coverage. Only successes are retained. */
private class LazyFileCell {
    @Volatile
    private var catalog: FontCatalogSnapshot? = null

    @Volatile
    private var coverage: Map<Int, UnicodeCmapCoverage>? = null

    val isLoaded: Boolean get() = catalog != null

    fun catalog(store: LazyFileStore, file: LazyFontFile): FontOperationResult<FontCatalogSnapshot> {
        catalog?.let { return FontOperationResult.Success(it) }
        return synchronized(this) {
            catalog?.let { return@synchronized FontOperationResult.Success(it) }
            when (val result = store.loadCatalog(file)) {
                is FontOperationResult.Success -> {
                    catalog = result.value
                    result
                }
                is FontOperationResult.Failure -> result
                is FontOperationResult.Cancelled -> result
            }
        }
    }

    fun coverage(store: LazyFileStore, file: LazyFontFile): FontOperationResult<Map<Int, UnicodeCmapCoverage>> {
        coverage?.let { return FontOperationResult.Success(it) }
        return synchronized(this) {
            coverage?.let { return@synchronized FontOperationResult.Success(it) }
            when (val result = store.loadCoverage(file)) {
                is FontOperationResult.Success -> {
                    coverage = result.value
                    result
                }
                is FontOperationResult.Failure -> result
                is FontOperationResult.Cancelled -> result
            }
        }
    }
}

/**
 * Resolver of one lazy directory snapshot. It opens one embedded resolver per backing file, on
 * demand, and presents every acquired or reopened asset under the public identifier and generation
 * of its snapshot.
 */
private class LazyDirectoryAssetResolver(
    override val generation: FontCatalogGeneration,
    private val snapshot: LazyDirectoryFontCatalogSnapshot,
) : FontAssetResolverHandle {
    private class Child(val catalog: FontCatalogSnapshot, val resolver: FontAssetResolverHandle)

    private val children = ConcurrentHashMap<Path, Child>()
    private val owner = LazyResolverOwner(::closeChildren)

    fun acquire(
        instance: LazyDirectoryFontInstance,
        renderVariant: FontRenderVariantSnapshot,
        requirements: FontAccessRequirementsSnapshot,
        cancellationToken: CancellationToken,
    ): FontOperationResult<FontRenderAssetHandle> = admitted(cancellationToken) {
        located(childResolver(instance.key.face)) { child ->
            adapt(
                instance.delegate.acquireRenderAsset(child.resolver, renderVariant, requirements, cancellationToken),
                child,
                instance.internalKey,
                instance.key,
                renderVariant.key,
            )
        }
    }

    override fun reopen(key: FontRenderAssetKey): FontOperationResult<FontRenderAssetHandle> = reopen(key, CancellationToken.none)

    override fun reopen(
        key: FontRenderAssetKey,
        cancellationToken: CancellationToken,
    ): FontOperationResult<FontRenderAssetHandle> = admitted(cancellationToken) {
        if (key.generation != generation) {
            return@admitted failure(
                FontError.IncompatibleCatalogGeneration("Asset key belongs to another lazy directory catalog generation."),
            )
        }
        if (key.platformContext != null) {
            return@admitted failure(
                FontError.AssetUnavailable("This catalog issues portable assets only: its asset keys carry no platform context."),
            )
        }
        val faceId = key.fontInstanceKey.face
        located(childResolver(faceId)) { child ->
            // The same guarded load as resolveFace, so a reopened asset never comes from an unchecked file.
            when (val verified = snapshot.verifyFace(faceId)) {
                is FontOperationResult.Success -> Unit
                is FontOperationResult.Failure -> return@admitted verified
                is FontOperationResult.Cancelled -> return@admitted verified
            }
            val faceIndex = snapshot.faceIndexOf(faceId)
            val internalFace = child.catalog.faces.firstOrNull { it.id.faceIndex == faceIndex }
                ?: return@admitted failure(
                    FontError.AssetUnavailable("The asset face is not available in this lazy directory catalog generation."),
                )
            val internalKey = key.copy(
                fontInstanceKey = key.fontInstanceKey.copy(face = internalFace.id),
                generation = child.resolver.generation,
            )
            when (val reopened = adapt(child.resolver.reopen(internalKey, cancellationToken), child, internalKey.fontInstanceKey, key.fontInstanceKey, key.variant)) {
                is FontOperationResult.Success ->
                    if (reopened.value.key == key) {
                        reopened
                    } else {
                        reopened.value.close()
                        failure(FontError.AssetUnavailable("The embedded provider reopened a different complete asset key."))
                    }
                is FontOperationResult.Failure -> reopened
                is FontOperationResult.Cancelled -> reopened
            }
        }
    }

    override fun close(): FontOperationResult<Unit> = owner.close()

    private inline fun <Value> located(
        result: FontOperationResult<Value>,
        block: (Value) -> FontOperationResult<FontRenderAssetHandle>,
    ): FontOperationResult<FontRenderAssetHandle> = when (result) {
        is FontOperationResult.Success -> block(result.value)
        is FontOperationResult.Failure -> result
        is FontOperationResult.Cancelled -> result
    }

    /** Must run inside an admitted operation, so a child created here cannot race the drain. */
    private fun childResolver(faceId: FontFaceId): FontOperationResult<Child> {
        val file = snapshot.faceFile(faceId)
            ?: return unavailable("Asset face is absent from this lazy directory catalog generation.")
        children[file.path]?.let { return FontOperationResult.Success(it) }
        val catalog = when (val loaded = snapshot.fileCatalog(file)) {
            is FontOperationResult.Success -> loaded.value
            is FontOperationResult.Failure -> return loaded
            is FontOperationResult.Cancelled -> return loaded
        }
        val resolver = when (val opened = catalog.openAssetResolver()) {
            is FontOperationResult.Success -> opened.value
            is FontOperationResult.Failure -> return opened
            is FontOperationResult.Cancelled -> return opened
        }
        val created = Child(catalog, resolver)
        val existing = children.putIfAbsent(file.path, created)
        if (existing != null) {
            resolver.close()
            return FontOperationResult.Success(existing)
        }
        return FontOperationResult.Success(created)
    }

    /** Validates that the embedded provider served the exact internal selection, then re-identifies it. */
    private fun adapt(
        result: FontOperationResult<FontRenderAssetHandle>,
        child: Child,
        internalInstanceKey: FontInstanceKey,
        publicInstanceKey: FontInstanceKey,
        variant: FontRenderVariantKey,
    ): FontOperationResult<FontRenderAssetHandle> = when (result) {
        is FontOperationResult.Success -> {
            val asset = result.value
            if (asset.key.fontInstanceKey != internalInstanceKey || asset.key.variant != variant ||
                asset.key.generation != child.resolver.generation || asset.faceId != internalInstanceKey.face ||
                asset.key.platformContext != null
            ) {
                asset.close()
                return failure(FontError.AssetUnavailable("The embedded provider issued an asset for a different exact selection."))
            }
            FontOperationResult.Success(
                LazyDirectoryRenderAsset(asset, asset.key.copy(fontInstanceKey = publicInstanceKey, generation = generation)),
                result.diagnostics,
            )
        }
        is FontOperationResult.Failure -> result
        is FontOperationResult.Cancelled -> result
    }

    private fun closeChildren(): FontOperationResult<Unit> {
        var failure: FontOperationResult<Unit>? = null
        for (child in children.values) {
            val closed: FontOperationResult<Unit> = child.resolver.close()
            if (closed !is FontOperationResult.Success && failure == null) failure = closed
        }
        children.clear()
        return failure ?: FontOperationResult.Success(Unit)
    }

    private inline fun admitted(
        cancellationToken: CancellationToken,
        block: () -> FontOperationResult<FontRenderAssetHandle>,
    ): FontOperationResult<FontRenderAssetHandle> {
        val operation = owner.acquire() ?: return failure(FontError.ResourceClosed("Asset resolver is closed."))
        return try {
            cancelledAssetTransfer(cancellationToken, block)
        } finally {
            operation.close()
        }
    }
}

/**
 * Admission parent of one resolver. An operation admitted before closure keeps the resolver's
 * children alive until it ends; [onDrained] runs exactly once, when the last one has left.
 */
private class LazyResolverOwner(private val onDrained: () -> FontOperationResult<Unit>) {
    private var closed = false
    private var active = 0

    fun acquire(): LazyResolverLease? = synchronized(this) {
        if (closed) null else {
            active++
            LazyResolverLease(this)
        }
    }

    fun release() {
        val drain = synchronized(this) {
            active--
            closed && active == 0
        }
        // `close` already returned when a drain happens here, so its result has no caller left to reach.
        if (drain) onDrained()
    }

    fun close(): FontOperationResult<Unit> {
        val drain = synchronized(this) {
            if (closed) false else {
                closed = true
                active == 0
            }
        }
        return if (drain) onDrained() else FontOperationResult.Success(Unit)
    }
}

private class LazyResolverLease(private val owner: LazyResolverOwner) {
    private val released = AtomicBoolean(false)

    fun close() {
        if (released.compareAndSet(false, true)) owner.release()
    }
}

/** A render asset of the embedded provider, presented under the public snapshot identity. */
private class LazyDirectoryRenderAsset(
    private val delegate: FontRenderAssetHandle,
    override val key: FontRenderAssetKey,
) : FontRenderAssetHandle {
    private val underlyingKey = delegate.key

    override val faceId: FontFaceId get() = key.fontInstanceKey.face

    override fun detach(): FontOperationResult<FontRenderAssetHandle> = when (val result = delegate.detach()) {
        is FontOperationResult.Success -> {
            if (result.value.key != underlyingKey) {
                result.value.close()
                failure(FontError.AssetUnavailable("Detachment returned a different complete underlying asset key."))
            } else {
                FontOperationResult.Success(LazyDirectoryRenderAsset(result.value, key), result.diagnostics)
            }
        }
        is FontOperationResult.Failure -> result
        is FontOperationResult.Cancelled -> result
    }

    override fun resolveGlyph(request: FontGlyphRequest): FontOperationResult<GlyphRepresentation> = delegate.resolveGlyph(request)

    override fun resolveGlyph(
        request: FontGlyphRequest,
        cancellationToken: CancellationToken,
    ): FontOperationResult<GlyphRepresentation> = delegate.resolveGlyph(request, cancellationToken)

    override fun close(): FontOperationResult<Unit> = delegate.close()
}

/** A resolved face, presented under the public snapshot identifier. */
private class LazyDirectoryFontFace(
    private val record: FontFaceRecord,
    private val generation: FontCatalogGeneration,
    private val delegate: FontFace,
) : FontFace by delegate {
    override val id: FontFaceId get() = record.id
    override val metadata: FontFaceMetadata get() = record.metadata

    override fun instantiate(descriptor: FontInstanceDescriptor): FontOperationResult<FontInstance> =
        when (val result = delegate.instantiate(descriptor)) {
            is FontOperationResult.Success -> FontOperationResult.Success(
                LazyDirectoryFontInstance(result.value.key.copy(face = record.id), result.value.key, generation, result.value),
                result.diagnostics,
            )
            is FontOperationResult.Failure -> result
            is FontOperationResult.Cancelled -> result
        }
}

/**
 * An instance of a lazily loaded face. [key] carries the public face identifier; every acquisition
 * overload is overridden because interface delegation would otherwise forward the cancellation
 * overloads to the embedded instance, which rejects resolvers of this catalog.
 */
private class LazyDirectoryFontInstance(
    override val key: FontInstanceKey,
    val internalKey: FontInstanceKey,
    private val generation: FontCatalogGeneration,
    val delegate: FontInstance,
) : FontInstance by delegate {
    override fun copyOpenTypeData(): FontOperationResult<OpenTypeFontData> = when (val result = delegate.copyOpenTypeData()) {
        is FontOperationResult.Success -> FontOperationResult.Success(result.value.withFace(key.face), result.diagnostics)
        is FontOperationResult.Failure -> result
        is FontOperationResult.Cancelled -> result
    }

    override fun acquireRenderAsset(
        resolver: FontAssetResolverHandle,
        variant: FontRenderVariantKey,
        requirements: FontAccessRequirementsSnapshot,
    ): FontOperationResult<FontRenderAssetHandle> = acquireRenderAsset(resolver, variant, requirements, CancellationToken.none)

    override fun acquireRenderAsset(
        resolver: FontAssetResolverHandle,
        variant: FontRenderVariantKey,
        requirements: FontAccessRequirementsSnapshot,
        cancellationToken: CancellationToken,
    ): FontOperationResult<FontRenderAssetHandle> {
        if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
        return if (variant == FontRenderVariantKey.default) {
            acquireRenderAsset(resolver, FontRenderVariantSnapshot.default, requirements, cancellationToken)
        } else {
            failure(
                FontError.UnsupportedRepresentationProfile(
                    "A full render-variant snapshot is required for a non-default asset.",
                    FontDiagnosticLocation.FaceId(key.face),
                ),
            )
        }
    }

    override fun acquireRenderAsset(
        resolver: FontAssetResolverHandle,
        renderVariant: FontRenderVariantSnapshot,
        requirements: FontAccessRequirementsSnapshot,
    ): FontOperationResult<FontRenderAssetHandle> = acquireRenderAsset(resolver, renderVariant, requirements, CancellationToken.none)

    override fun acquireRenderAsset(
        resolver: FontAssetResolverHandle,
        renderVariant: FontRenderVariantSnapshot,
        requirements: FontAccessRequirementsSnapshot,
        cancellationToken: CancellationToken,
    ): FontOperationResult<FontRenderAssetHandle> {
        if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
        if (resolver.generation != generation) {
            return failure(
                FontError.IncompatibleCatalogGeneration(
                    "Resolver does not belong to this lazy directory catalog generation.",
                    FontDiagnosticLocation.FaceId(key.face),
                ),
            )
        }
        val lazyResolver = resolver as? LazyDirectoryAssetResolver
            ?: return failure(
                FontError.AssetUnavailable("Resolver cannot acquire this lazy directory instance.", FontDiagnosticLocation.FaceId(key.face)),
            )
        return lazyResolver.acquire(this, renderVariant, requirements, cancellationToken)
    }
}

/** Contract of [FontAssetResolverHandle]: a handle produced after cancellation is closed, not transferred. */
private inline fun cancelledAssetTransfer(
    cancellationToken: CancellationToken,
    dispatch: () -> FontOperationResult<FontRenderAssetHandle>,
): FontOperationResult<FontRenderAssetHandle> {
    if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
    val result = dispatch()
    var transferred = false
    try {
        if (cancellationToken.isCancellationRequested()) return FontOperationResult.Cancelled()
        transferred = true
        return result
    } finally {
        if (!transferred && result is FontOperationResult.Success) result.value.close()
    }
}

/** Whether the file's modification time differs from the indexed one; an unreadable time is unknown, not a change. */
private fun isModified(file: LazyFontFile): Boolean {
    if (file.modifiedMillis < 0L) return false
    return try {
        Files.getLastModifiedTime(file.path, NOFOLLOW_LINKS).toMillis() != file.modifiedMillis
    } catch (_: Exception) {
        false
    }
}

private fun failure(error: FontError): FontOperationResult.Failure =
    FontOperationResult.Failure(error, listOf(error.toDiagnostic()))

private fun unavailable(message: String): FontOperationResult.Failure =
    failure(FontError.AssetUnavailable(message, FontDiagnosticLocation.Source))

private fun limit(message: String): FontOperationResult.Failure =
    failure(FontError.ResourceLimitExceeded(message, FontDiagnosticLocation.Source))

/** A file that no longer matches what the index described is not the asset this generation captured. */
private fun changed(file: LazyFontFile): FontOperationResult.Failure = failure(
    FontError.AssetUnavailable(
        "Font file ${file.path.fileName} changed on disk after the catalog snapshot was opened.",
        FontDiagnosticLocation.Source,
    ),
)

private fun unreadable(file: LazyFontFile): FontOperationResult.Failure = failure(
    FontError.InvalidFontData("Font file ${file.path.fileName} could not be read.", FontDiagnosticLocation.Source),
)

private fun unreadable(path: Path): FontOperationResult.Failure = failure(
    FontError.InvalidFontData("Font candidate ${path.fileName} could not be read.", FontDiagnosticLocation.Source),
)

/** Bounded diagnostics of one directory scan. */
private class ScanDiagnostics(private val maximum: Int) {
    private val retained = ArrayList<FontDiagnostic>()
    private var truncated = false

    fun add(error: FontError) = addAll(listOf(error.toDiagnostic()))

    fun addAll(values: List<FontDiagnostic>) {
        for (value in values) {
            if (retained.size < maximum) retained += value else truncated = true
        }
    }

    fun limit(message: String) = add(FontError.ResourceLimitExceeded(message, FontDiagnosticLocation.Source))

    fun reject(context: String, rejection: FontOperationResult.Failure) = addAll(
        rejection.diagnostics.ifEmpty { listOf(rejection.error.toDiagnostic()) }.map { it.copy(message = "$context: ${it.message}") },
    )

    fun values(): List<FontDiagnostic> = if (!truncated) {
        retained.toList()
    } else {
        retained.take(maximum - 1) + FontDiagnostic(
            "font.lazy-directory.diagnostics-truncated",
            FontDiagnosticSeverity.WARNING,
            FontDiagnosticLocation.Source,
            "Catalog diagnostics were truncated.",
        )
    }
}

/** Builds a selector over a lazy directory snapshot; language tags and character coverage come from its headers. */
public fun FontCatalogSelector.Companion.forLazyDirectory(
    catalog: LazyDirectoryFontCatalogSnapshot,
    options: FontCatalogSelectorOptions = FontCatalogSelectorOptions(),
): FontCatalogSelector = FontCatalogSelector(
    faces = catalog.faces,
    languageTags = { catalog.languageTags(it.id) },
    covers = { record, codePoint -> catalog.coversCodePoint(record.id, codePoint) },
    options = options,
)
