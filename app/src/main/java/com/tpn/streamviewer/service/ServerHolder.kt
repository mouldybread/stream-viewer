package com.tpn.streamviewer.service

import com.tpn.streamviewer.AndroidWebServer
import com.tpn.streamviewer.BuildConfig

/** The running server and the link to the screen, shared by the service and the Activity. */
object ServerHolder {
    /** The port is fixed. A busy port is retried with backoff, never replaced by another one. */
    val PORT = if (BuildConfig.TV_BENCH) 19090 else 9090

    @Volatile
    var server: AndroidWebServer? = null

    val display = DisplayBridge()
}
