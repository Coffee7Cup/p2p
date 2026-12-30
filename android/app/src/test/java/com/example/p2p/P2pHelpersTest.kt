package com.example.p2p

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.backend.Message
import uniffi.backend.P2pException
import uniffi.backend.TorStatus
import uniffi.backend.User

class P2pHelpersTest {

    @Test
    fun formatTorStatus_handlesAllVariants() {
        assertEquals("Not connected", formatTorStatus(TorStatus.NotConnected))
        assertEquals("Connecting...", formatTorStatus(TorStatus.Connecting))
        assertEquals("Connected", formatTorStatus(TorStatus.Connected))
        assertEquals("Disconnecting...", formatTorStatus(TorStatus.Disconnecting))
        assertEquals("Failed: boom", formatTorStatus(TorStatus.Failed("boom")))
        assertEquals("Failed: unknown reason", formatTorStatus(TorStatus.Failed(null)))
    }

    @Test
    fun formatUser_handlesAnonymousAndKnown() {
        assertEquals("Anonymous", formatUser(User.Anonymous))
        val id = "a".repeat(56)
        assertEquals(id, formatUser(User.Known(id)))
    }

    @Test
    fun validateKnownIdentity_checksLengths56And62() {
        assertNull(validateKnownIdentity("a".repeat(56)))
        assertNull(validateKnownIdentity("a".repeat(62)))
        assertNotNull(validateKnownIdentity(""))
        assertNotNull(validateKnownIdentity("a".repeat(55)))
        assertNotNull(validateKnownIdentity("a".repeat(60)))
    }

    @Test
    fun buildOutgoingMessage_createsExpectedMessageV1() {
        val anon = buildOutgoingMessage(
            text = "hello",
            knownIdentity = null,
            isEncrypted = true,
            isCompressed = false,
        ) as Message.MessageV1
        assertEquals(1.toUByte(), anon.message.protocolVersion)
        assertEquals(User.Anonymous, anon.message.identity)
        assertArrayEquals("hello".toByteArray(Charsets.UTF_8), anon.message.payload)
        assertTrue(anon.message.isEncrypted)
        assertEquals(false, anon.message.isCompressed)

        val id = "b".repeat(62)
        val known = buildOutgoingMessage(
            text = "hi",
            knownIdentity = id,
            isEncrypted = false,
            isCompressed = true,
        ) as Message.MessageV1
        assertEquals(User.Known(id), known.message.identity)
        assertTrue(known.message.isCompressed)
    }

    @Test
    fun formatP2pError_formatsMissingLibraryAndExceptions() {
        assertEquals("Tor is not connected", formatP2pError(P2pException.TorNotConnected()))
        assertTrue(formatP2pError(P2pException.Network("timeout")).contains("timeout"))
        assertTrue(formatP2pError(UnsatisfiedLinkError("no backend")).contains("libbackend.so"))
    }

    @Test
    fun parseLogLevel_detectsTracingLevels() {
        assertEquals(LogLevel.ERROR, parseLogLevel("2026-12-27T12:00:00Z ERROR p2p_tokio backend: boom"))
        assertEquals(LogLevel.WARN, parseLogLevel("2026-12-27T12:00:00Z  WARN p2p_tokio backend: careful"))
        assertEquals(LogLevel.INFO, parseLogLevel("2026-12-27T12:00:00Z  INFO p2p_main backend: started"))
        assertEquals(LogLevel.DEBUG, parseLogLevel("2026-12-27T12:00:00Z DEBUG p2p_tokio backend: detail"))
        assertEquals(LogLevel.TRACE, parseLogLevel("2026-12-27T12:00:00Z TRACE p2p_tokio backend: verbose"))
        assertEquals(LogLevel.OTHER, parseLogLevel("No log file yet."))
        assertEquals(LogLevel.INFO, parseLogLevel("2026-12-27T12:00:00Z  INFO backend: no ERROR here"))
    }

    @Test
    fun matchesLogLevelRange_filtersDebugToError() {
        assertTrue(matchesLogLevelRange(LogLevel.DEBUG, 0, 3))
        assertTrue(matchesLogLevelRange(LogLevel.INFO, 0, 3))
        assertTrue(matchesLogLevelRange(LogLevel.WARN, 0, 3))
        assertTrue(matchesLogLevelRange(LogLevel.ERROR, 0, 3))
        assertEquals(false, matchesLogLevelRange(LogLevel.TRACE, 0, 3))
        assertEquals(false, matchesLogLevelRange(LogLevel.OTHER, 0, 3))

        assertEquals(false, matchesLogLevelRange(LogLevel.DEBUG, 1, 2))
        assertTrue(matchesLogLevelRange(LogLevel.INFO, 1, 2))
        assertTrue(matchesLogLevelRange(LogLevel.WARN, 1, 2))
        assertEquals(false, matchesLogLevelRange(LogLevel.ERROR, 1, 2))

        assertTrue(matchesLogLevelRange(LogLevel.ERROR, 3, 3))
        assertEquals(false, matchesLogLevelRange(LogLevel.WARN, 3, 3))
    }
}
