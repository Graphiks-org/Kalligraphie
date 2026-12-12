@file:OptIn(org.graphiks.kalligraphie.api.KalligraphieInternalApi::class)

package org.graphiks.kalligraphie.font.sfnt

import org.graphiks.kalligraphie.api.FontError
import org.graphiks.kalligraphie.api.FontOperationResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class KernReaderTest {
    @Test
    fun readsOpenTypeVersion0Format0SubtablesWithAccumulationAndOverride() {
        val addSub1 = otFormat0Subtable(
            coverage = 0x0001, // horizontal, format 0, additive
            pairs = listOf(Triple(1, 2, -50), Triple(3, 4, 20)),
        )
        val addSub2 = otFormat0Subtable(
            coverage = 0x0001, // additive
            pairs = listOf(Triple(1, 2, -10), Triple(5, 6, -30)),
        )
        val verticalSub = otFormat0Subtable(
            coverage = 0x0000, // vertical -> ignored
            pairs = listOf(Triple(1, 2, 999)),
        )
        val crossStreamSub = otFormat0Subtable(
            coverage = 0x0005, // horizontal + cross-stream -> ignored
            pairs = listOf(Triple(1, 2, 888)),
        )
        val table = otKernTable(listOf(addSub1, addSub2, verticalSub, crossStreamSub))
        val kern = assertIs<FontOperationResult.Success<KernTableData>>(KernReader.read(table)).value

        assertEquals(-60, kern.adjustment(1, 2))
        assertEquals(20, kern.adjustment(3, 4))
        assertEquals(-30, kern.adjustment(5, 6))
        assertEquals(0, kern.adjustment(2, 1))

        // Override bit (0x0008) replaces prior accumulated value for matching pair.
        val overrideSub = otFormat0Subtable(
            coverage = 0x0009, // horizontal + override
            pairs = listOf(Triple(1, 2, -15)),
        )
        val overridden = assertIs<FontOperationResult.Success<KernTableData>>(
            KernReader.read(otKernTable(listOf(addSub1, overrideSub))),
        ).value
        assertEquals(-15, overridden.adjustment(1, 2))
        assertEquals(20, overridden.adjustment(3, 4))
    }

    @Test
    fun readsAppleVersion1Format0SubtablesAndIgnoresVerticalOrCrossStream() {
        val horiz = appleFormat0Subtable(
            coverage = 0x0000, // horizontal, format 0
            pairs = listOf(Triple(10, 20, -45), Triple(20, 30, 12)),
        )
        val vert = appleFormat0Subtable(
            coverage = 0x8000, // vertical -> ignored
            pairs = listOf(Triple(10, 20, 500)),
        )
        val table = appleKernTable(listOf(horiz, vert))
        val kern = assertIs<FontOperationResult.Success<KernTableData>>(KernReader.read(table)).value

        assertEquals(-45, kern.adjustment(10, 20))
        assertEquals(12, kern.adjustment(20, 30))
        assertEquals(0, kern.adjustment(1, 1))
    }

    @Test
    fun rejectsTruncatedOrUnsupportedKernHeaderWithTypedFailure() {
        assertIs<FontError.InvalidFontData>(assertIs<FontOperationResult.Failure>(KernReader.read(byteArrayOf(0, 0))).error)

        val badVersion = byteArrayOf(0, 9, 0, 0, 0, 0, 0, 0)
        assertIs<FontError.InvalidFontData>(assertIs<FontOperationResult.Failure>(KernReader.read(badVersion)).error)

        // Subtable declares length exceeding table size.
        val truncSub = ByteArray(14).also { b ->
            b.u16(0, 0); b.u16(2, 1) // OT v0, 1 subtable
            b.u16(4, 0); b.u16(6, 50); b.u16(8, 0x0001) // length = 50 > remaining
        }
        assertIs<FontError.InvalidFontData>(assertIs<FontOperationResult.Failure>(KernReader.read(truncSub)).error)
    }
}

private fun otFormat0Subtable(coverage: Int, pairs: List<Triple<Int, Int, Int>>): ByteArray {
    val sorted = pairs.sortedBy { (it.first.toLong() shl 16) or it.second.toLong() }
    val len = 6 + 8 + sorted.size * 6
    return ByteArray(len).also { b ->
        b.u16(0, 0) // subtable version
        b.u16(2, len)
        b.u16(4, coverage)
        b.u16(6, sorted.size)
        for ((i, p) in sorted.withIndex()) {
            val at = 14 + i * 6
            b.u16(at, p.first)
            b.u16(at + 2, p.second)
            b.u16(at + 4, p.third and 0xFFFF)
        }
    }
}

private fun otKernTable(subtables: List<ByteArray>): ByteArray {
    val out = ByteArray(4 + subtables.sumOf { it.size })
    out.u16(0, 0); out.u16(2, subtables.size)
    var cur = 4
    for (s in subtables) { s.copyInto(out, cur); cur += s.size }
    return out
}

private fun appleFormat0Subtable(coverage: Int, pairs: List<Triple<Int, Int, Int>>): ByteArray {
    val sorted = pairs.sortedBy { (it.first.toLong() shl 16) or it.second.toLong() }
    val len = 8 + 8 + sorted.size * 6
    return ByteArray(len).also { b ->
        b.u32(0, len)
        b.u16(4, coverage)
        b.u16(6, 0) // tupleIndex
        b.u16(8, sorted.size)
        for ((i, p) in sorted.withIndex()) {
            val at = 16 + i * 6
            b.u16(at, p.first)
            b.u16(at + 2, p.second)
            b.u16(at + 4, p.third and 0xFFFF)
        }
    }
}

private fun appleKernTable(subtables: List<ByteArray>): ByteArray {
    val out = ByteArray(8 + subtables.sumOf { it.size })
    out.u32(0, 0x00010000); out.u32(4, subtables.size)
    var cur = 8
    for (s in subtables) { s.copyInto(out, cur); cur += s.size }
    return out
}

private fun ByteArray.u16(at: Int, v: Int) { this[at] = (v ushr 8).toByte(); this[at + 1] = v.toByte() }
private fun ByteArray.u32(at: Int, v: Int) {
    this[at] = (v ushr 24).toByte(); this[at + 1] = (v ushr 16).toByte()
    this[at + 2] = (v ushr 8).toByte(); this[at + 3] = v.toByte()
}
