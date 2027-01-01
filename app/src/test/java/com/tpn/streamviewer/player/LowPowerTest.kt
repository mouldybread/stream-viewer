package com.tpn.streamviewer.player

import com.tpn.streamviewer.data.CameraJson
import com.tpn.streamviewer.server.BadRequest
import com.tpn.streamviewer.server.CameraHandlers
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LowPowerTest {
    private val old = JSONObject("""{"id":"a","name":"Front","streamName":"front"}""")

    @Test
    fun `old rows retain defaults and the API and storage round trip an alternate`() {
        val legacy = CameraJson.read(old, 7)
        assertEquals("webrtc", legacy.protocol)
        assertEquals("webrtc", CameraHandlers.parseCamera(JSONArray().put(old), 0).protocol)
        assertEquals("mse", CameraJson.read(JSONObject(old.toString()).put("protocol", "mse"), 0).protocol)
        assertNull(legacy.lowPowerStreamName)
        assertEquals(7, legacy.order)
        assertFalse(CameraJson.write(legacy).has("lowPowerStreamName"))
        val saved = CameraHandlers.parseCamera(JSONArray().put(old.put("lowPowerStreamName", "front-sub")), 0)
        assertEquals("front-sub", saved.lowPowerStreamName)
        assertEquals(saved, CameraJson.read(JSONObject(CameraJson.write(saved).toString()), 3))
        for (invalid in listOf(55, "x".repeat(129), "x\ny")) {
            assertThrows(BadRequest::class.java) {
                CameraHandlers.parseCamera(JSONArray().put(old.put("lowPowerStreamName", invalid)), 0)
            }
        }
    }

    @Test
    fun `only the source changes and normal fallback cannot recursively select the substream`() {
        val cameras = listOf(CameraJson.read(old, 0).copy(lowPowerStreamName = "front-sub"))
        val regular = PlayRequest("http://host", "front", "webrtc")
        val small = regular.copy(lowPower = true).resolve(cameras)
        assertEquals("front-sub", small.sourceName)
        assertTrue(small.usingAlternate)
        assertEquals(regular.streamName, small.streamName)
        assertEquals(regular, small.normal().resolve(cameras))
        assertEquals("yard", PlayRequest("http://host", "yard", "mse", true).resolve(cameras).sourceName)
        assertFalse(regular.resolve(cameras).usingAlternate)
    }

    @Test
    fun globalSwitchUsesOnlyKnownSubstreamsAndNeverChainsThem() {
        val main = CameraJson.read(old, 0)
        val sub = main.copy(id = "b", streamName = "front_sub", enabled = false)
        val cameras = listOf(main, sub, sub.copy(id = "c", streamName = "front_sub_sub"))
        val request = PlayRequest("http://host", "front", "webrtc", true)
        assertEquals("front_sub", request.resolve(cameras).sourceName)
        assertEquals("front", request.normal().resolve(cameras).sourceName)
        assertEquals("front", request.resolve(listOf(main)).sourceName)
        assertEquals("front_sub", PlayRequest("http://host", "front_sub", "webrtc", true).resolve(cameras).sourceName)
        assertEquals("front-sub", request.resolve(listOf(main, sub.copy(streamName = "front-sub"))).sourceName)
    }

    @Test
    fun `buffer experiments are debug only and defaults do not change`() {
        assertEquals(BufferProfile.SHORT, BufferProfile.parse("short", true))
        assertEquals(BufferProfile.STANDARD, BufferProfile.parse("short", false))
        assertEquals(BufferProfile.STANDARD, BufferProfile.parse("other", true))
        with(BufferProfile.STANDARD) {
            assertEquals(listOf(500, 1500, 250, 500), listOf(minMs, maxMs, startMs, rebufferMs))
        }
    }
}
