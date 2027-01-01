package com.tpn.streamviewer.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerKindTest {
    @Test
    fun parsesPlayersInAnyCase() {
        assertEquals(PlayerKind.LIVE, PlayerKind.parse(" Live "))
        assertEquals(PlayerKind.WEBVIEW, PlayerKind.parse("webview"))
        assertEquals(PlayerKind.MEDIA3, PlayerKind.parse("Media3"))
        assertEquals(PlayerKind.MEDIA3, PlayerKind.parse("  MEDIA3 "))
    }

    @Test
    fun unknownOrEmptyValuesAreRejected() {
        assertNull(PlayerKind.parse("vlc"))
        assertNull(PlayerKind.parse(""))
        assertNull(PlayerKind.parse(null))
        assertFalse(PlayerKind.isValid("exoplayer"))
        assertTrue(PlayerKind.isValid("webview"))
    }

    @Test
    fun theDefaultIsLive() {
        assertEquals(PlayerKind.LIVE, PlayerKind.DEFAULT)
        assertEquals("live", PlayerKind.DEFAULT.id)
    }
}
