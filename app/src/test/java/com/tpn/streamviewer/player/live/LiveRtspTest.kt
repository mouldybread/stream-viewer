package com.tpn.streamviewer.player.live

import org.junit.Assert.*
import org.junit.Test
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class LiveRtspTest {
    private val sdp = listOf(
        "v=0", "m=audio 0 RTP/AVP 8", "a=control:audio",
        "m=video 0 RTP/AVP 96", "a=rtpmap:96 H264/90000",
        "a=fmtp:96 packetization-mode=1;sprop-parameter-sets=ZwE=,aAE=", "a=control:video"
    ).joinToString("\r\n", postfix = "\r\n")

    @Test
    fun videoOnlySdpSupportsHevcAndRejectsUnsupportedModes() {
        val track = VideoTrack.parse(sdp)
        assertEquals(VideoCodec.AVC, track.codec)
        assertEquals("video", track.control)
        val hevc = sdp.replace("H264", "H265").replace(
            "packetization-mode=1;sprop-parameter-sets=ZwE=,aAE=", "sprop-vps=QAE=;sprop-sps=QgE=;sprop-pps=RAE="
        )
        assertEquals(3, VideoTrack.parse(hevc).parameters.size)
        assertThrows(IllegalArgumentException::class.java) { VideoTrack.parse(sdp.replace("mode=1", "mode=2")) }
        assertThrows(IllegalStateException::class.java) { VideoTrack.parse(sdp.replace("H264", "JPEG")) }
    }

    @Test(timeout = 5000)
    fun interleavedLoopbackSkipsRtcpAndStopsOnClose() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val url = "rtsp://127.0.0.1:" + server.localPort + "/test"
            val peer = FutureTask {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    val output = DataOutputStream(socket.getOutputStream())
                    fun answer(method: String, seq: Int, headers: String = "", body: String = "") {
                        assertEquals("$method RTSP/1.0", input.readLine())
                        val request = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        assertTrue("CSeq: $seq" in request)
                        if (seq == 2) assertTrue("Transport: RTP/AVP/TCP;unicast;interleaved=0-1" in request)
                        if (seq == 3) assertTrue("Session: test" in request)
                        output.writeBytes("RTSP/1.0 200 OK\r\nCSeq: $seq\r\n$headers" +
                            "Content-Length: " + body.length + "\r\n\r\n$body")
                    }
                    answer("DESCRIBE $url", 1, body = sdp)
                    answer("SETUP $url/video", 2,
                        "Session: test;timeout=20\r\nTransport: RTP/AVP/TCP;unicast;interleaved=2-3\r\n")
                    answer("PLAY $url", 3)
                    for (id in listOf(3, 2)) {
                        val data = rtp(1, 42, true, 0x65, id)
                        output.writeByte(36)
                        output.writeByte(id)
                        output.writeShort(data.size)
                        output.write(data)
                    }
                    assertEquals(-1, input.read())
                }
            }
            Thread(peer).apply { isDaemon = true }.start()
            LiveRtsp(url).use { session ->
                lateinit var reader: RtpAssembler
                session.receive({ reader = RtpAssembler(it.codec, it.payload) }, {
                    assertEquals(2, reader.accept(it, 0)!!.data.last().toInt())
                    session.close()
                })
                assertTrue(session.closed)
            }
            peer.get(1, TimeUnit.SECONDS)
        }
    }

    @Test(timeout = 3000)
    fun cancellationInterruptsBlockedDescribeAndRejectsRestart() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val session = LiveRtsp("rtsp://127.0.0.1:" + server.localPort + "/test")
            val task = FutureTask { runCatching { session.receive({}, {}) }.isFailure }
            Thread(task).apply { isDaemon = true }.start()
            server.accept().use { socket ->
                assertTrue(socket.getInputStream().read() >= 0)
                session.close()
                assertTrue(task.get(1, TimeUnit.SECONDS))
                assertThrows(IllegalStateException::class.java) { session.receive({}, {}) }
            }
        }
    }

    @Test(timeout = 5000)
    fun closeWhileReadingPartialInterleavedPacketDoesNotDeliverIt() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val session = LiveRtsp("rtsp://127.0.0.1:" + server.localPort + "/test")
            val ready = java.util.concurrent.CountDownLatch(1)
            var delivered = false
            val worker = FutureTask {
                runCatching { session.receive({ ready.countDown() }, { delivered = true }) }
            }
            Thread(worker).apply { isDaemon = true }.start()
            server.accept().use { socket ->
                socket.soTimeout = 1500
                val input = socket.getInputStream().bufferedReader()
                val output = DataOutputStream(socket.getOutputStream())
                for (seq in 1..3) {
                    while (input.readLine().isNotEmpty()) { /* consume request */ }
                    val body = if (seq == 1) sdp else ""
                    val setup = if (seq == 2) "Session: demo\r\nTransport: RTP/AVP/TCP;interleaved=0-1\r\n" else ""
                    output.writeBytes("RTSP/1.0 200 OK\r\nCSeq: $seq\r\n${setup}Content-Length: ${body.length}\r\n\r\n$body")
                }
                output.write(byteArrayOf(36, 0, 0, 48, 1, 2))
                assertTrue(ready.await(1, TimeUnit.SECONDS))
                session.close()
                session.close()
                worker.get(1, TimeUnit.SECONDS)
                assertFalse(delivered)
                assertTrue(session.closed)
            }
        }
    }

    @Test
    fun closeBeforeConnectIsTerminalAndHasNoCallbacks() {
        val session = LiveRtsp("rtsp://127.0.0.1:1/test")
        session.close()
        assertThrows(IllegalStateException::class.java) {
            session.receive({ fail("unexpected track") }, { fail("unexpected packet") })
        }
    }

    @Test(timeout = 5000)
    fun temporaryAbsenceIsDistinctFromRejectedCredentialsOrUnsupportedSdp() {
        fun responseFailure(code: Int, body: String = ""): Throwable? {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val worker = FutureTask {
                    LiveRtsp("rtsp://127.0.0.1:" + server.localPort + "/test").use { session ->
                        runCatching { session.receive({}, {}) }.exceptionOrNull()
                    }
                }
                Thread(worker).apply { isDaemon = true }.start()
                server.accept().use { peer ->
                    peer.soTimeout = 1000
                    val input = peer.getInputStream().bufferedReader()
                    while (input.readLine().isNotEmpty()) { /* consume DESCRIBE */ }
                    // On error the client closes immediately after the status line. Do not race
                    // that close by making a separate socket write for every byte of the headers.
                    val reply = "RTSP/1.0 $code Status\r\nCSeq: 1\r\nContent-Length: ${body.length}\r\n\r\n$body"
                    peer.getOutputStream().write(reply.toByteArray(Charsets.US_ASCII))
                    return worker.get(1, TimeUnit.SECONDS)
                }
            }
        }
        assertTrue(responseFailure(404) is java.io.IOException)
        assertTrue(responseFailure(503) is java.io.IOException)
        assertTrue(responseFailure(401) is IllegalArgumentException)
        assertTrue(responseFailure(200, sdp.replace("H264", "JPEG")) is IllegalStateException)
    }
}
