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

    // A found host is offered only until it is saved, and once however many interfaces announce it.
    @Test
    fun foundHostsThatAreSavedOrRepeatedAreNotOffered() {
        val saved = listOf(Host("id", "desk", "192.168.1.5", "1234567890"))
        val found = listOf(Found("desk", "192.168.1.5"), Found("den", "192.168.1.6"), Found("den", "192.168.1.6"))
        assertEquals(listOf(Found("den", "192.168.1.6")), unsaved(found, saved))
    }

    // PROTOCOL.md: port 7878 by default, and the saved form of an address leaves the default port out.
    @Test
    fun aFoundHostTakesTheSavedFormOfItsAddress() {
        assertEquals(Found("den", "192.168.1.6"), Found.of("den", "192.168.1.6", 7878))
        assertEquals(Found("den", "den.local:7879"), Found.of("den", "den.local.", 7879))
        assertEquals(Found("192.168.1.6", "192.168.1.6"), Found.of("", "192.168.1.6", 7878))
    }

    // PROTOCOL.md, Channel: once a client keeps a fingerprint it closes any connection with another certificate,
    // so a later pairing result must not replace the kept one.
    @Test
    fun aKeptFingerprintIsNotReplaced() {
        val hosts = Hosts(MemorySettings())
        hosts.put(Host("id", "desk", "192.168.1.5", "1234567890"), 0)
        hosts.paired("id", "aa")
        hosts.paired("id", "bb")
        assertEquals("aa", hosts.load().single().fingerprint)
    }

    // Stats show rates per second whatever the time between two readings was.
    @Test
    fun ratesAreOverTheTimeBetweenReadings() {
        val before = Counters(frames = 10, keyframes = 1, bytes = 1_000)
        assertEquals(Rates(30, 2000), rates(before, Counters(40, 1, 251_000), 1000))
        assertEquals(Rates(15, 1000), rates(before, Counters(40, 1, 251_000), 2000))
        assertEquals(Rates(0, 0), rates(before, before, 0))
        assertEquals("2.4", megabits(2449))
        assertEquals("0.0", megabits(99))
    }

    // PROTOCOL.md, Timing: round trip is received - sent, the host's lead is hostMicros - (sent + received) / 2,
    // and a frame's age is the client's clock plus the lead minus pts.
    @Test
    fun timingComesFromOnePingAndItsPong() {
        val timing = timing(sent = 1_000, received = 5_000, hostMicros = 903_000)
        assertEquals(Timing(roundTripMicros = 4_000, leadMicros = 900_000), timing)
        assertEquals(30_000, frameAge(now = 10_000, timing = timing, pts = 880_000))
        assertEquals("4.0", millis(4_000))
        assertEquals("0.0", millis(-5))
    }
}

private class MemorySettings : Settings {
    private val values = HashMap<String, String>()

    override fun getString(key: String): String? = values[key]

    override fun putString(key: String, value: String) {
        values[key] = value
    }
}
