package com.tpn.streamviewer.data

import com.tpn.streamviewer.CameraConfig
import com.tpn.streamviewer.security.CameraInput
import org.json.JSONObject

/** Keep storage and GET /api/cameras in sync. Older rows need no rewrite. */
internal object CameraJson {
    fun read(obj: JSONObject, index: Int) = CameraConfig(
        id = obj.getString("id"),
        name = obj.getString("name"),
        streamName = obj.getString("streamName"),
        enabled = obj.optBoolean("enabled", true),
        protocol = (obj.opt("protocol") as? String)?.takeIf(CameraInput::isValidProtocol)
            ?.lowercase() ?: CameraInput.DEFAULT_PROTOCOL,
        order = obj.optInt("order", index),
        lowPowerStreamName = (obj.opt("lowPowerStreamName") as? String)?.takeIf(CameraInput::isValidStreamName)
    )

    fun write(cam: CameraConfig) = JSONObject().apply {
        put("id", cam.id)
        put("name", cam.name)
        put("streamName", cam.streamName)
        put("enabled", cam.enabled)
        put("protocol", cam.protocol)
        put("order", cam.order)
        cam.lowPowerStreamName?.let { put("lowPowerStreamName", it) }
    }
}
