package org.graphiks.kalligraphie.platform.ios

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.graphiks.kalligraphie.api.CancellationToken
import org.graphiks.kalligraphie.api.FontOperationResult

/**
 * Deterministic tests for the CoreText-free bounded capture helper.
 *
 * A scripted [FakeTableSource] stands in for CoreText table copies, so byte
 * limits, cancellation and thrown copy failures are exercised without
 * enumerating the real registry. With `head`(100) + `maxp`(50) the assembled
 * container is exactly 196 bytes: 12 header + 2*16 directory + 100 + 52 padded.
 */
class BoundedFontCaptureTest {
    @Test
    fun oversizedTableIsRejectedBeforeRemainingTablesAreRead() {
        val source = FakeTableSource(mapOf("head" to 100, "maxp" to 10_000, "name" to 50))

        val result = captureBoundedFont(listOf("head", "maxp", "name"), 150, CancellationToken.none, source::open)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.resource-limit-exceeded", failure.error.code)
        assertEquals(listOf("head"), source.readTags, "the oversized table must be rejected before its bytes are read")
        assertEquals(listOf("head", "maxp"), source.openedTags, "enumeration must stop at the rejected table")
        assertEquals(0, source.tables.getValue("maxp").readCalls)
        assertEquals(1, source.tables.getValue("head").releaseCalls)
        assertEquals(1, source.tables.getValue("maxp").releaseCalls, "the rejected table's handle must still be released")
    }

    @Test
    fun exactByteBoundaryRemainsValid() {
        val source = FakeTableSource(mapOf("head" to 100, "maxp" to 50))

        val result = captureBoundedFont(listOf("head", "maxp"), 196, CancellationToken.none, source::open)

        val success = assertIs<FontOperationResult.Success<ByteArray>>(result)
        assertEquals(196, success.value.size, "a container exactly at the byte limit must be accepted")
        assertEquals(listOf("head", "maxp"), source.readTags)
    }

    @Test
    fun assembledContainerSizeGuardRejectsHeaderOverhead() {
        val source = FakeTableSource(mapOf("head" to 100, "maxp" to 50))

        val result = captureBoundedFont(listOf("head", "maxp"), 195, CancellationToken.none, source::open)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.resource-limit-exceeded", failure.error.code)
        assertEquals(
            listOf("head", "maxp"),
            source.readTags,
            "both tables fit the copy budget; the assembled container must be rejected for header overhead",
        )
    }

    @Test
    fun cancellationBetweenTablesReturnsCancelled() {
        var cancelled = false
        val token = CancellationToken { cancelled }
        val source = FakeTableSource(mapOf("head" to 100, "maxp" to 50), onRead = { tag -> if (tag == "head") cancelled = true })

        val result = captureBoundedFont(listOf("head", "maxp"), 1_000, token, source::open)

        assertIs<FontOperationResult.Cancelled>(result)
        assertEquals(listOf("head"), source.openedTags, "cancellation observed between tables must stop enumeration")
        assertEquals(1, source.tables.getValue("head").releaseCalls)
    }

    @Test
    fun cancellationBeforeTableReadReturnsCancelled() {
        var cancelled = false
        val token = CancellationToken { cancelled }
        val source = FakeTableSource(mapOf("head" to 100, "maxp" to 50), onOpen = { tag -> if (tag == "maxp") cancelled = true })

        val result = captureBoundedFont(listOf("head", "maxp"), 1_000, token, source::open)

        assertIs<FontOperationResult.Cancelled>(result)
        assertEquals(listOf("head", "maxp"), source.openedTags)
        assertEquals(listOf("head"), source.readTags, "cancellation must be observed before the potentially large read")
        assertEquals(0, source.tables.getValue("maxp").readCalls)
        assertEquals(1, source.tables.getValue("maxp").releaseCalls, "the cancelled table's handle must still be released")
    }

    @Test
    fun cancellationAfterFinalTableReadReturnsCancelled() {
        var cancelled = false
        val token = CancellationToken { cancelled }
        val source = FakeTableSource(mapOf("head" to 100, "maxp" to 50), onRead = { tag -> if (tag == "maxp") cancelled = true })

        val result = captureBoundedFont(listOf("head", "maxp"), 1_000, token, source::open)

        assertIs<FontOperationResult.Cancelled>(result, "cancellation during the last table's copy must still publish no container")
        assertEquals(listOf("head", "maxp"), source.readTags)
    }

    @Test
    fun preCancelledTokenShortCircuitsBeforeAnyTable() {
        val source = FakeTableSource(mapOf("head" to 100))

        val result = captureBoundedFont(listOf("head"), 1_000, CancellationToken.cancelled, source::open)

        assertIs<FontOperationResult.Cancelled>(result)
        assertTrue(source.openedTags.isEmpty(), "a pre-cancelled token must not open any table")
    }

    @Test
    fun thrownTableOpenFailureReturnsTypedUnassemblable() {
        val source = FakeTableSource(mapOf("head" to 100, "maxp" to 50), onOpen = { tag ->
            if (tag == "maxp") throw IllegalStateException("Fake open failure.")
        })

        val result = captureBoundedFont(listOf("head", "maxp"), 1_000, CancellationToken.none, source::open)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.ios.registered-font-unassemblable", failure.error.code)
        assertEquals(1, source.tables.getValue("head").releaseCalls)
    }

    @Test
    fun thrownTableReadFailureReturnsTypedUnassemblable() {
        val source = FakeTableSource(mapOf("head" to 100, "maxp" to 50), onRead = { tag ->
            if (tag == "maxp") throw IllegalStateException("Fake read failure.")
        })

        val result = captureBoundedFont(listOf("head", "maxp"), 1_000, CancellationToken.none, source::open)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.ios.registered-font-unassemblable", failure.error.code)
        assertEquals(1, source.tables.getValue("head").releaseCalls)
        assertEquals(1, source.tables.getValue("maxp").releaseCalls, "the failing table's handle must be released")
    }

    @Test
    fun negativeTableSizeIsRejectedAsUnassemblable() {
        val source = FakeTableSource(mapOf("head" to -5))

        val result = captureBoundedFont(listOf("head"), 1_000, CancellationToken.none, source::open)

        val failure = assertIs<FontOperationResult.Failure>(result)
        assertEquals("font.ios.registered-font-unassemblable", failure.error.code)
        assertEquals(0, source.tables.getValue("head").readCalls, "a broken size must be rejected before the read")
        assertEquals(1, source.tables.getValue("head").releaseCalls)
    }

    @Test
    fun fontWithoutTablesYieldsEmptyContainer() {
        val source = FakeTableSource(emptyMap())

        val result = captureBoundedFont(listOf("head", "maxp"), 1_000, CancellationToken.none, source::open)

        val success = assertIs<FontOperationResult.Success<ByteArray>>(result)
        assertTrue(success.value.isEmpty(), "a font carrying none of the tags must yield an empty container")
    }
}

/** Scripted table source: declares per-tag sizes and records open/read calls. */
private class FakeTableSource(
    sizes: Map<String, Int>,
    private val onOpen: (tag: String) -> Unit = {},
    private val onRead: (tag: String) -> Unit = {},
) {
    private val sizes = sizes.toMap()
    val openedTags = mutableListOf<String>()
    val readTags = mutableListOf<String>()
    val tables = mutableMapOf<String, FakePendingTable>()

    fun open(tag: String): PendingFontTable? {
        openedTags += tag
        onOpen(tag)
        val size = sizes[tag] ?: return null
        return FakePendingTable(size) {
            readTags += tag
            onRead(tag)
        }.also { tables[tag] = it }
    }
}

private class FakePendingTable(
    override val size: Int,
    private val onRead: () -> Unit,
) : PendingFontTable {
    var readCalls = 0
    var releaseCalls = 0

    override fun read(): ByteArray {
        readCalls++
        onRead()
        return ByteArray(size.coerceAtLeast(0))
    }

    override fun release() {
        releaseCalls++
    }
}
