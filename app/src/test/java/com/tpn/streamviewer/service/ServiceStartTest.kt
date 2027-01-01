package com.tpn.streamviewer.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceStartTest {
    @Test
    fun bootAndOwnUpdateStartTheService() {
        assertTrue(BootReceiver.startsService("android.intent.action.BOOT_COMPLETED"))
        assertTrue(BootReceiver.startsService("android.intent.action.MY_PACKAGE_REPLACED"))
    }

    @Test
    fun otherBroadcastsDoNot() {
        assertFalse(BootReceiver.startsService("android.intent.action.PACKAGE_REPLACED"))
        assertFalse(BootReceiver.startsService(null))
    }

    @Test
    fun watchdogOnlyBelowAndroid12() {
        assertTrue(ServiceWatchdog.canStartService(26))
        assertTrue(ServiceWatchdog.canStartService(30))
        assertFalse(ServiceWatchdog.canStartService(31))
        assertFalse(ServiceWatchdog.canStartService(34))
    }
}
