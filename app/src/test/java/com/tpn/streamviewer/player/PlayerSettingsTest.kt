package com.tpn.streamviewer.player

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerSettingsTest {
    // Reads only: even an attempt to acquire an editor fails this test.
    private fun settings(saved: String?): PlayerSettings {
        val type = SharedPreferences::class.java
        val prefs = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            check(method.name == "getString") { "Unexpected preferences call: ${method.name}" }
            assertEquals("player", args[0])
            saved ?: args[1]
        } as SharedPreferences
        return PlayerSettings(prefs)
    }

    @Test
    fun missingOrUnrecognizedPreferenceStartsLiveWithoutWriting() {
        for (saved in listOf(null, "", "unknown")) {
            val settings = settings(saved)
            assertEquals("live", settings.player.id)
            val selector = PlayerSelector(maxFailures = 1)
            selector.globalDefault = settings.player
            assertEquals(PlayerKind.LIVE, selector.choose("front"))
            assertEquals(PlayerKind.MEDIA3, selector.reportFailure("front", PlayerKind.LIVE))
            assertEquals(PlayerKind.WEBVIEW, selector.reportFailure("front", PlayerKind.MEDIA3))
            assertEquals(PlayerKind.LIVE, settings.player)
        }
    }

    @Test
    fun savedPlayersStillDetermineTheFirstChoice() {
        for (kind in listOf(PlayerKind.MEDIA3, PlayerKind.WEBVIEW, PlayerKind.LIVE)) {
            val settings = settings(kind.id)
            assertEquals(kind, settings.player)
            val selector = PlayerSelector()
            selector.globalDefault = settings.player
            assertEquals(kind, selector.choose("front"))
        }
    }
}
