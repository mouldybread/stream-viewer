package com.tpn.streamviewer.service

import android.app.admin.DeviceAdminReceiver

/** Only here so lockNow() is allowed. It has no policy beyond force-lock (res/xml/device_admin.xml). */
class ScreenAdminReceiver : DeviceAdminReceiver()
