package com.tpn.streamviewer.player

/** Controlled emulator comparisons only. The released app always uses STANDARD. */
internal enum class BufferProfile(val minMs: Int, val maxMs: Int, val startMs: Int, val rebufferMs: Int) {
    STANDARD(500, 1500, 250, 500),
    SHORT(250, 750, 100, 250),
    LONG(1000, 3000, 500, 1000);

    companion object {
        fun parse(value: String?, debug: Boolean): BufferProfile =
            if (debug) entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: STANDARD else STANDARD
    }
}
