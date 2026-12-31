package com.tpn.streamviewer.player.live

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/** Optional: scripts/ci/live-jvm.sh owns these two generated, loopback-only publishers. */
class LiveIntegrationTest {
    @Test(timeout = 30000)
    fun ffmpegDecodesReassembledVideo() {
        assumeTrue(System.getenv("SV_LOOPBACK_VIDEO") == "1")
        for ((name, codec) in listOf("avc" to VideoCodec.AVC, "hevc" to VideoCodec.HEVC)) {
            val video = ByteArrayOutputStream()
            var count = 0
            var last = -1L
            LiveRtsp("rtsp://127.0.0.1:18554/$name").use { session ->
                lateinit var reader: RtpAssembler
                session.receive({ track ->
                    assertEquals(codec, track.codec)
                    track.parameters.forEach { video.write(it) }
                    reader = RtpAssembler(codec, track.payload)
                }, { packet ->
                    reader.accept(packet, 0)?.let { frame ->
                        if (count == 0) assertTrue(frame.key)
                        assertTrue(frame.ptsUs > last)
                        last = frame.ptsUs
                        video.write(frame.data)
                        if (++count == 30) session.close()
                    }
                })
            }
            assertEquals(30, count)
            val format = if (codec == VideoCodec.AVC) "h264" else "hevc"
            val decoder = ProcessBuilder(
                "ffmpeg", "-v", "error", "-xerror", "-threads", "1", "-f", format,
                "-i", "pipe:0", "-progress", "pipe:1", "-f", "null", "-"
            ).redirectErrorStream(true).start()
            try {
                decoder.outputStream.use { video.writeTo(it) }
                assertTrue(decoder.waitFor(5, TimeUnit.SECONDS))
                val result = decoder.inputStream.bufferedReader().readText()
                assertEquals(result, 0, decoder.exitValue())
                assertTrue(result, result.lines().contains("frame=30"))
            } finally {
                decoder.destroyForcibly()
            }
        }
    }
}
