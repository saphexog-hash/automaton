package com.example.domain

import java.security.SecureRandom
import java.util.UUID

data class GeneratedIdentity(
    val accountId: String,
    val identityFingerprint: String
)

/**
 * Generates sandbox account identifiers and SHA-256 identity fingerprints.
 * These are strictly internal sandbox IDs for audit integrity, not live cryptocurrency wallets or keys.
 */
object AgentIdentityGenerator {
    private val random = SecureRandom()

    fun generate(seedLabel: String = "automaton"): GeneratedIdentity {
        val entropy = ByteArray(16).also { random.nextBytes(it) }
        val hexPart = entropy.joinToString("") { "%02x".format(it) }
        val accountId = "acct_${hexPart.take(12)}_${UUID.randomUUID().toString().take(4)}"
        val fingerprintInput = "$seedLabel:$accountId:${System.nanoTime()}:$hexPart"
        val fingerprint = ConstitutionGuard.sha256Hex(fingerprintInput)
        return GeneratedIdentity(
            accountId = accountId,
            identityFingerprint = fingerprint
        )
    }

    fun shortFingerprint(fullFingerprint: String): String {
        if (fullFingerprint.length <= 16) return fullFingerprint
        return "${fullFingerprint.take(8)}…${fullFingerprint.takeLast(6)}"
    }

    fun formatCredits(amount: Double): String = "%.2f CR".format(amount)
}
