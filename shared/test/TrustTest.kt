package dev.mote.client

import dev.mote.protocol.Pairing
import kotlin.test.Test
import kotlin.test.assertEquals

// The rules are PROTOCOL.md, Channel: pair only with the certificate the typed code was made for, and afterwards
// accept only the kept fingerprint.
class TrustTest {
    private val certificate = byteArrayOf(0x30, 0x03, 0x01, 0x02, 0x03)
    private val other = byteArrayOf(0x30, 0x03, 0x01, 0x02, 0x04)
    private val code = Pairing.code("123456", Pairing.fingerprint(certificate))

    @Test
    fun aNewHostPairsWhenTheCodeWasMadeForItsCertificate() {
        assertEquals(Trust.Pair, trust(code, kept = "", certificate))
    }

    @Test
    fun aNewHostWithAnotherCertificateIsRefused() {
        assertEquals(Trust.WrongCode, trust(code, kept = "", other))
    }

    @Test
    fun aKnownHostIsAcceptedByItsFingerprintWhateverTheCode() {
        assertEquals(Trust.Known, trust("0000000000", kept = hex(Pairing.fingerprint(certificate)), certificate))
    }

    @Test
    fun aKnownHostWithAnotherCertificateIsRefusedEvenWhenTheCodeFitsIt() {
        val codeForOther = Pairing.code("123456", Pairing.fingerprint(other))
        assertEquals(Trust.HostChanged, trust(codeForOther, kept = hex(Pairing.fingerprint(certificate)), other))
    }
}
