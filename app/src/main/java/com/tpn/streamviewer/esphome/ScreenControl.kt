package com.tpn.streamviewer.esphome

/** The device screen, as the Screen power switch sees it. */
interface ScreenControl {
    /** True when the screen can be switched off: the app's device admin is active. */
    fun available(): Boolean

    fun isOn(): Boolean

    fun set(on: Boolean)
}
