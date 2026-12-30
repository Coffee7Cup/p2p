package com.example.p2p

import uniffi.backend.Message
import uniffi.backend.MessageV1
import uniffi.backend.P2pException
import uniffi.backend.TorStatus
import uniffi.backend.User

enum class LogLevel {
    ERROR, WARN, INFO, DEBUG, TRACE, OTHER
}

fun formatTorStatus(status: TorStatus): String {
    return when (status) {
        TorStatus.NotConnected -> "Not connected"
        TorStatus.Connecting -> "Connecting..."
        TorStatus.Connected -> "Connected"
        TorStatus.Disconnecting -> "Disconnecting..."
        is TorStatus.Failed -> {
            val reason = status.reason
            if (reason.isNullOrEmpty()) "Failed: unknown reason" else "Failed: $reason"
        }
    }
}

fun formatUser(user: User): String {
    return when (user) {
        User.Anonymous -> "Anonymous"
        is User.Known -> user.identity
    }
}

const val DEFAULT_NICKNAME = "android-user"

fun validateOnionNickname(nickname: String): String? {
    if (nickname.isBlank()) {
        return "Nickname cannot be empty"
    }
    val invalidChars = nickname.filterNot { it in 'a'..'z' || it in '2'..'7' || it == '-' }.toSet()
    if (invalidChars.isNotEmpty()) {
        val formatted = invalidChars.joinToString(" ") { "'$it'" }
        return "Invalid character(s): $formatted. Use only a-z, 2-7, and hyphens."
    }
    return null
}

fun validateKnownIdentity(identity: String): String? {
    if (identity.length == 56 || identity.length == 62) {
        return null
    }
    return "Onion address must be 56 or 62 characters long"
}

fun buildOutgoingMessage(
    text: String,
    knownIdentity: String?,
    isEncrypted: Boolean,
    isCompressed: Boolean,
): Message {
    val identity = if (knownIdentity != null) {
        User.Known(knownIdentity)
    } else {
        User.Anonymous
    }
    val messageV1 = MessageV1(
        protocolVersion = 1.toUByte(),
        identity = identity,
        payload = text.toByteArray(Charsets.UTF_8),
        isEncrypted = isEncrypted,
        isCompressed = isCompressed,
    )
    return Message.MessageV1(messageV1)
}

fun formatP2pError(e: Throwable): String {
    return when (e) {
        is P2pException.TorNotConnected -> "Tor is not connected"
        is P2pException.TorInit -> "Tor init failed: ${e.reason}"
        is P2pException.TorBootstrap -> "Tor bootstrap failed: ${e.reason}"
        is P2pException.AlreadyConnected -> "Tor is already connected"
        is P2pException.NotConnected -> "Not connected to peer"
        is P2pException.EngineShuttingDown -> "Engine is shutting down"
        is P2pException.ChannelClosed -> "Channel closed"
        is P2pException.Encoding -> "Encoding error: ${e.reason}"
        is P2pException.Decoding -> "Decoding error: ${e.reason}"
        is P2pException.Network -> "Network error: ${e.reason}"
        is P2pException.Runtime -> "Runtime error: ${e.reason}"
        is P2pException.Internal -> "Internal error: ${e.reason}"
        is P2pException.TorConfig -> "Tor config error: ${e.reason}"
        is P2pException.CommandFailed -> "Command failed"
        is UnsatisfiedLinkError -> "Failed to load native library libbackend.so: ${e.message}"
        else -> e.message ?: "Unknown error"
    }
}

fun parseLogLevel(line: String): LogLevel {
    val regex = Regex("""\b(ERROR|WARN|INFO|DEBUG|TRACE)\b""")
    val match = regex.find(line)
    return when (match?.value) {
        "ERROR" -> LogLevel.ERROR
        "WARN" -> LogLevel.WARN
        "INFO" -> LogLevel.INFO
        "DEBUG" -> LogLevel.DEBUG
        "TRACE" -> LogLevel.TRACE
        else -> LogLevel.OTHER
    }
}

val FILTERABLE_LOG_LEVELS = listOf(
    LogLevel.DEBUG,
    LogLevel.INFO,
    LogLevel.WARN,
    LogLevel.ERROR,
)

fun logLevelSeverity(level: LogLevel): Int? {
    return when (level) {
        LogLevel.DEBUG -> 0
        LogLevel.INFO -> 1
        LogLevel.WARN -> 2
        LogLevel.ERROR -> 3
        LogLevel.TRACE, LogLevel.OTHER -> null
    }
}

fun matchesLogLevelRange(level: LogLevel, minIndex: Int, maxIndex: Int): Boolean {
    val low = minOf(minIndex, maxIndex).coerceIn(0, FILTERABLE_LOG_LEVELS.lastIndex)
    val high = maxOf(minIndex, maxIndex).coerceIn(0, FILTERABLE_LOG_LEVELS.lastIndex)
    val severity = logLevelSeverity(level) ?: return false
    return severity in low..high
}
