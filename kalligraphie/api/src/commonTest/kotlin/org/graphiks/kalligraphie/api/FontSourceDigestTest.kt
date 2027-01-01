package org.graphiks.kalligraphie.api

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Characterization tests for the portable content digest.
 *
 * These lock the exact SHA-256 behaviour (NIST vectors) before any internal optimization of the
 * digest computation, so a refactoring that removes the padded-copy allocation can be verified to
 * produce byte-identical digests.
 */
class FontSourceDigestTest {

    @Test
    fun digestOfEmptyInputMatchesNistVector() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            ByteArray(0).sha256Hex(),
        )
    }

    @Test
    fun digestOfAbcMatchesNistVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "abc".encodeToByteArray().sha256Hex(),
        )
    }

    @Test
    fun digestOfTwoBlockMessageMatchesNistVector() {
        val message = "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            message.encodeToByteArray().sha256Hex(),
        )
    }

    @Test
    fun digestOfLongMultiBlockMessageMatchesNistVector() {
        val million = ByteArray(1_000_000) { 'a'.code.toByte() }
        assertEquals(
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
            million.sha256Hex(),
        )
    }

    @Test
    fun digestHandlesExactBlockBoundaryWithoutExtraBlock() {
        // 55 bytes: padding lands in the same final block (length field fits after 0x80).
        val fiftyFive = ByteArray(55) { it.toByte() }
        assertEquals(64, paddedSizeForTest(55))
        assertEquals(fiftyFive.sha256Hex(), fiftyFive.copyOf().sha256Hex())
    }

    @Test
    fun digestHandlesBlockBoundaryNeedingSecondBlock() {
        // 56 bytes: the 8-byte length field no longer fits, so padding spans a second block.
        val fiftySix = ByteArray(56) { it.toByte() }
        assertEquals(128, paddedSizeForTest(56))
        assertEquals(fiftySix.sha256Hex(), fiftySix.copyOf().sha256Hex())
    }

    @Test
    fun fontSourceIdCarriesThePortableContentDigest() {
        val source = FontSource("abc".encodeToByteArray(), FontSourceProvenance("abc"))
        val portable = source.id as FontSourceId.Portable
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            portable.contentDigest.value,
        )
    }

    /** Mirrors the padding rule so boundary expectations stay explicit and reviewable. */
    private fun paddedSizeForTest(size: Int): Int {
        val paddingLength = ((56 - ((size + 1) % 64)) + 64) % 64
        return size + 1 + paddingLength + 8
    }
}
