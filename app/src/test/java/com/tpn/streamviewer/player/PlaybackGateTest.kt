package com.tpn.streamviewer.player

import org.junit.Assert.*
import org.junit.Test

class PlaybackGateTest {
    private val gate = PlaybackGate()
    private val first = PlayRequest("http://host", "front", "auto")
    private val second = first.copy(streamName = "yard")

    @Test
    fun `pause rejects old callbacks and holds the last command for resume`() {
        gate.request(first)
        val old = gate.generation
        gate.openWeb(old)
        gate.pause(true)
        gate.request(first)
        gate.request(second)
        assertFalse(gate.allowed)
        assertFalse(gate.owns(gate.generation))
        gate.pause(false)
        gate.openWeb(old)
        assertNull(gate.webGeneration)
        assertFalse(gate.owns(old))
        assertEquals(second, gate.latest)
        assertTrue(gate.allowed)
    }

    @Test
    fun `blank and pause overlap in either order and stop cancels resume`() {
        gate.request(first)
        gate.blank(true)
        gate.pause(true)
        gate.blank(false)
        assertFalse(gate.allowed)
        gate.blank(true)
        gate.pause(false)
        assertFalse(gate.allowed)
        gate.request(null)
        gate.blank(false)
        assertNull(gate.latest)
        assertFalse(gate.owns(gate.generation))
    }
}
