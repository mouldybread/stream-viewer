package com.tpn.streamviewer.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiTokenTest {
    private val store = MemorySecretStore()
    private val token = ApiToken(store)

    @Test
    fun thereIsNoTokenUntilOneIsMade() {
        assertFalse(token.exists())
        assertFalse(token.matches("0".repeat(64)))
        assertFalse(token.matches(""))
        assertFalse(token.matches(null))
    }

    @Test
    fun aNewTokenIs64HexCharactersAndOnlyItsHashIsStored() {
        val made = token.regenerate()
        assertTrue(made.matches(Regex("[0-9a-f]{64}")))
        assertTrue(token.exists())
        assertTrue(token.matches(made))
        val stored = store.getString(ApiToken.KEY_HASH)!!
        assertNotEquals(made, stored)
        assertFalse(stored.contains(made))
    }

    @Test
    fun regenerateReplacesTheOldToken() {
        val first = token.regenerate()
        val second = token.regenerate()
        assertNotEquals(first, second)
        assertFalse(token.matches(first))
        assertTrue(token.matches(second))
    }

    @Test
    fun revokeRemovesTheToken() {
        val made = token.regenerate()
        token.revoke()
        assertFalse(token.exists())
        assertFalse(token.matches(made))
    }

    @Test
    fun aNewAccessCodeRemovesTheToken() {
        val made = token.regenerate()
        AccessControl(store).regenerateCode()
        assertFalse(token.exists())
        assertFalse(token.matches(made))
    }

    @Test
    fun overlongTokensAreRefused() {
        token.regenerate()
        assertFalse(token.matches("a".repeat(ApiToken.MAX_LENGTH + 1)))
    }

    @Test
    fun onlyTheBearerSchemeIsRead() {
        assertEquals("abc", ApiToken.fromHeader("Bearer abc"))
        assertEquals("abc", ApiToken.fromHeader("  bearer   abc  "))
        assertNull(ApiToken.fromHeader("Basic dXNlcjpwYXNz"))
        assertNull(ApiToken.fromHeader("Bearer "))
        assertNull(ApiToken.fromHeader("Bearer"))
        assertNull(ApiToken.fromHeader(null))
    }
}
