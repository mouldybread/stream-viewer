package com.tpn.streamviewer.security

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The optional API token for scripts and Home Assistant. There is none until one is made from the
 * web page. It is 256 random bits, sent as `Authorization: Bearer <token>`, and only its SHA-256
 * hash is stored, so the page shows a new token once and never again. Guessing it is hopeless, so
 * it skips the rate limiter: a lockout caused by someone else's wrong codes cannot shut it out.
 * A new access code removes it ([AccessControl.regenerateCode]).
 */
class ApiToken(
    private val store: SecretStore,
    private val random: SecureRandom = SecureRandom()
) {
    private val lock = Any()

    fun exists(): Boolean = synchronized(lock) { store.getString(KEY_HASH) != null }

    /** Makes a new token, replacing any old one, and returns it. Only its hash is kept. */
    fun regenerate(): String = synchronized(lock) {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        val token = toHex(bytes)
        store.putString(KEY_HASH, hash(token))
        token
    }

    fun revoke() = synchronized(lock) { store.remove(KEY_HASH) }

    /** Constant-time check of a supplied token against the stored hash. */
    fun matches(supplied: String?): Boolean {
        if (supplied.isNullOrEmpty() || supplied.length > MAX_LENGTH) return false
        val stored = synchronized(lock) { store.getString(KEY_HASH) } ?: return false
        return MessageDigest.isEqual(stored.toByteArray(Charsets.UTF_8), hash(supplied.trim()).toByteArray(Charsets.UTF_8))
    }

    companion object {
        const val KEY_HASH = "api_token_hash"
        const val TOKEN_BYTES = 32
        const val MAX_LENGTH = 256
        private const val HEX = "0123456789abcdef"

        /** The token from an `Authorization: Bearer` header, or null for any other header. */
        fun fromHeader(header: String?): String? {
            val value = header?.trim() ?: return null
            if (value.length < 7 || !value.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true)) return null
            return value.substring(7).trim().takeIf { it.isNotEmpty() }
        }

        private fun hash(token: String): String =
            toHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)))

        private fun toHex(bytes: ByteArray): String {
            val out = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xff
                out.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
            }
            return out.toString()
        }
    }
}
