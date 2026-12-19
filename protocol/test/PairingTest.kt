package dev.mote.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Digests are the published vectors: FIPS 180-4 examples for SHA-256, RFC 4231 for HMAC-SHA256.
// Check digits follow PROTOCOL.md, Channel: first 4 bytes of the HMAC as a big-endian u32, modulo 10000.
class PairingTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun unhex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun sha256MatchesTheFipsExamples() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hex(Sha256.hash(ByteArray(0))))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            hex(Sha256.hash("abc".encodeToByteArray())),
        )
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            hex(Sha256.hash("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray())),
        )
    }

    @Test
    fun sha256PadsAMessageThatEndsNearABlockBoundary() {
        // 55 bytes fill one block with the padding; 56 need a second block.
        assertEquals("9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318", hex(Sha256.hash(ByteArray(55) { 'a'.code.toByte() })))
        assertEquals("b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a", hex(Sha256.hash(ByteArray(56) { 'a'.code.toByte() })))
    }

    @Test
    fun hmacMatchesRfc4231() {
        assertEquals(
            "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7",
            hex(Sha256.hmac(ByteArray(20) { 0x0b }, "Hi There".encodeToByteArray())),
        )
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            hex(Sha256.hmac("Jefe".encodeToByteArray(), "what do ya want for nothing?".encodeToByteArray())),
        )
        // A key longer than a block is hashed first.
        assertEquals(
            "60e431591ee0b67f0d8a26aacbf5b77f8e0bc6213728c5140546040f0ee37f54",
            hex(
                Sha256.hmac(
                    ByteArray(131) { 0xaa.toByte() },
                    "Test Using Larger Than Block-Size Key - Hash Key First".encodeToByteArray(),
                ),
            ),
        )
    }

    @Test
    fun checkDigitsAreTheHmacPrefixModuloTenThousand() {
        val fingerprint = ByteArray(32) { it.toByte() }
        // HMAC-SHA256("123456", 00..1f) starts c20c6fe6 = 3255594982; "000000" gives a27d5793 = 2726123411.
        assertEquals("4982", Pairing.checkDigits("123456", fingerprint))
        assertEquals("3411", Pairing.checkDigits("000000", fingerprint))
    }

    @Test
    fun checkDigitsKeepTheirLeadingZeros() {
        // HMAC-SHA256("143", 32 zero bytes) starts 42714710 = 1114720016.
        assertEquals("0016", Pairing.checkDigits("143", ByteArray(32)))
    }

    @Test
    fun aCodeMatchesOnlyItsOwnFingerprint() {
        val fingerprint = Pairing.fingerprint(unhex("3082"))
        val code = Pairing.code("123456", fingerprint)
        assertEquals("123456", Pairing.pin(code))
        assertTrue(Pairing.matches(code, fingerprint))
        assertFalse(Pairing.matches(code, Pairing.fingerprint(unhex("3083"))))
        assertFalse(Pairing.matches("1234", fingerprint))
    }
}
