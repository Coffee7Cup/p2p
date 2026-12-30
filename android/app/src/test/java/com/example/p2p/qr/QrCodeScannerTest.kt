package com.example.p2p.qr

import com.example.p2p.validateKnownIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class QrCodeScannerTest {

    @Test
    fun extractOnionAddress_trimsWhitespaceAndStripsSupportedSchemes() {
        val raw56 = "a".repeat(56)
        val raw62 = "${"b".repeat(56)}.onion"

        assertEquals(raw56, QrCodeScanner.extractOnionAddress("  $raw56\n"))
        assertEquals(raw62, QrCodeScanner.extractOnionAddress("tor://$raw62/"))
        assertEquals(raw56, QrCodeScanner.extractOnionAddress("p2p://$raw56"))
        assertEquals(raw62, QrCodeScanner.extractOnionAddress("onion://$raw62"))
    }

    @Test
    fun extractedAddress_integratesWithValidateKnownIdentity() {
        val valid = QrCodeScanner.extractOnionAddress("  tor://${"c".repeat(56)}.onion/ ")
        assertNull(validateKnownIdentity(valid))

        val invalid = QrCodeScanner.extractOnionAddress("tor://too-short")
        assertNotNull(validateKnownIdentity(invalid))
    }
}
