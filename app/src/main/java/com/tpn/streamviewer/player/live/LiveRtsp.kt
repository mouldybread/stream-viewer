package com.tpn.streamviewer.player.live

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Base64

internal data class VideoTrack(
    val codec: VideoCodec,
    val payload: Int,
    val control: String,
    val parameters: List<ByteArray>
) {
    companion object {
        /** Only non-interleaved AVC and HEVC without decoding-order fields, at 90 kHz. */
        fun parse(sdp: String): VideoTrack {
            val sections = sdp.split(Regex("(?m)^m=")).drop(1)
            for (section in sections) {
                val lines = section.lines().map { it.trim() }
                val media = lines.first().split(Regex("\\s+"))
                if (media.first() != "video") continue
                val control = lines.firstOrNull { it.startsWith("a=control:") }
                    ?.substringAfter(':')?.trim() ?: continue
                for (pt in media.drop(3)) {
                    val payload = pt.toIntOrNull()?.takeIf { it in 0..127 } ?: continue
                    val mapping = lines.firstOrNull { it.startsWith("a=rtpmap:$pt ") } ?: continue
                    val codec = when (mapping.substringAfter(' ').trim().uppercase()) {
                        "H264/90000" -> VideoCodec.AVC
                        "H265/90000" -> VideoCodec.HEVC
                        else -> continue
                    }
                    val fmtp = lines.firstOrNull { it.startsWith("a=fmtp:$pt ") } ?: continue
                    val options = fmtp.substringAfter(' ').split(';').associate {
                        it.substringBefore('=').trim().lowercase() to it.substringAfter('=').trim()
                    }
                    val sets = if (codec == VideoCodec.AVC) {
                        require(options["packetization-mode"] in listOf(null, "0", "1"))
                        requireNotNull(options["sprop-parameter-sets"]).split(',').take(2)
                    } else {
                        require(options["sprop-max-don-diff"] in listOf(null, "0"))
                        listOf("sprop-vps", "sprop-sps", "sprop-pps").map { options.getValue(it).substringBefore(',') }
                    }
                    val types = if (codec == VideoCodec.AVC) listOf(7, 8) else listOf(32, 33, 34)
                    require(sets.size == types.size)
                    val params = sets.mapIndexed { index, encoded ->
                        val nal = Base64.getDecoder().decode(encoded)
                        require(nal.size in 2..16384)
                        val type = if (codec == VideoCodec.AVC) nal[0].toInt() and 31 else (nal[0].toInt() ushr 1) and 63
                        require(type == types[index])
                        RtpAssembler.START_CODE + nal
                    }
                    return VideoTrack(codec, payload, control, params)
                }
            }
            error("No supported video track")
        }
    }
}

/** One blocking worker per active session. Closing its socket cancels connect, negotiation or read. */
internal class LiveRtsp(private val url: String) : Closeable {
    private val socket = Socket()
    private lateinit var input: DataInputStream
    private var cseq = 0
    private var session: String? = null
    @Volatile var closed = false
        private set

    private data class Reply(val headers: Map<String, String>, val body: String)

    fun receive(trackReady: (VideoTrack) -> Unit, packet: (ByteArray) -> Unit) {
        check(!closed)
        val uri = URI(url)
        require(uri.scheme == "rtsp" && uri.rawUserInfo == null)
        socket.soTimeout = 5000
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(uri.host, uri.port), 5000)
        input = DataInputStream(BufferedInputStream(socket.getInputStream(), 65536))
        write("DESCRIBE", url, "Accept: application/sdp")
        val description = response()
        val track = VideoTrack.parse(description.body)
        val base = description.headers["content-base"] ?: url
        val control = when {
            track.control == "*" -> url
            track.control.startsWith("rtsp://") -> track.control
            track.control.startsWith("/") -> "rtsp://" + uri.rawAuthority + track.control
            else -> base.trimEnd('/') + "/" + track.control
        }
        // No redirects or secondary sockets. A server-supplied target is used only on this socket.
        write("SETUP", control, "Transport: RTP/AVP/TCP;unicast;interleaved=0-1")
        val setup = response().headers
        val transport = setup.getValue("transport")
        require(transport.startsWith("RTP/AVP/TCP", ignoreCase = true))
        val channel = requireNotNull(Regex("(?i)interleaved=(\\d+)-").find(transport)).groupValues[1].toInt()
        require(channel in 0..254)
        val sessionHeader = setup.getValue("session")
        session = sessionHeader.substringBefore(';').trim().also { require(it.isNotEmpty()) }
        val timeout = sessionHeader.substringAfter("timeout=", "60").substringBefore(';').toLongOrNull() ?: 60
        val keepAliveNs = timeout.coerceIn(2, 60) * 500_000_000L
        write("PLAY", url)
        response()
        if (closed) return
        trackReady(track)
        var sent = System.nanoTime()
        var pending = false
        while (!closed) {
            if (System.nanoTime() - sent >= keepAliveNs) {
                check(!pending)
                write("OPTIONS", url)
                sent = System.nanoTime()
                pending = true
            }
            val first = input.readUnsignedByte()
            if (first == '$'.code) {
                val id = input.readUnsignedByte()
                val data = ByteArray(input.readUnsignedShort())
                input.readFully(data)
                if (id == channel && !closed) packet(data)
            } else {
                require(pending)
                response(first)
                pending = false
            }
        }
    }

    private fun write(method: String, target: String, extra: String? = null) {
        check(!closed)
        require(target.none { it <= ' ' } && session.orEmpty().none { it.isISOControl() })
        val request = buildString {
            append("$method $target RTSP/1.0\r\nCSeq: " + (++cseq) + "\r\n")
            session?.let { append("Session: $it\r\n") }
            extra?.let { append("$it\r\n") }
            append("\r\n")
        }
        socket.getOutputStream().write(request.toByteArray(Charsets.US_ASCII))
    }

    private fun response(first: Int = input.readUnsignedByte()): Reply {
        val status = line(first).split(' ', limit = 3)
        require(status.size >= 2 && status[0] == "RTSP/1.0")
        // An offline publisher often returns 404 while its server is still reachable. The
        // caller retries only previously moving streams; invalid SDP and 401s are terminal.
        if (status[1] in TEMPORARY) throw IOException("RTSP temporarily unavailable")
        require(status[1] == "200")
        val headers = mutableMapOf<String, String>()
        var count = 0
        while (true) {
            val line = line(input.readUnsignedByte())
            if (line.isEmpty()) break
            require(++count <= 64 && ':' in line)
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
        }
        require(headers["cseq"]?.toInt() == cseq)
        val length = headers["content-length"]?.toInt() ?: 0
        require(length in 0..131072)
        val body = ByteArray(length)
        input.readFully(body)
        return Reply(headers, String(body, Charsets.UTF_8))
    }

    private fun line(first: Int): String {
        val text = StringBuilder()
        var c = first
        while (c != 10) {
            require(text.length < 8192)
            text.append(c.toChar())
            c = input.readUnsignedByte()
        }
        return text.toString().removeSuffix("\r")
    }

    override fun close() {
        closed = true
        runCatching { socket.close() }
    }

    private companion object {
        val TEMPORARY = setOf("404", "408", "454", "500", "502", "503", "504")
    }
}
