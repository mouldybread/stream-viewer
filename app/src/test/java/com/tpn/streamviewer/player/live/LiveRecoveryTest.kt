package com.tpn.streamviewer.player.live

import com.tpn.streamviewer.player.OutputStats
import com.tpn.streamviewer.player.PlayerKind
import org.junit.Assert.*
import org.junit.Test

class LiveRecoveryTest {
    private val scheduled = mutableListOf<Pair<Runnable, Long>>()
    private val recovery = LiveRecovery(
        post = { task, delay -> scheduled.add(task to delay) },
        remove = { task -> scheduled.removeAll { it.first === task } }
    )
    private var opened = 0
    private fun moving() = OutputStats(0).apply {
        frame(100, 0)
        frame(200, 100_000)
    }
    private fun retry(output: OutputStats, temporary: Boolean = true): Boolean =
        recovery.schedule(temporary, output) { opened++ }

    private fun runAfter(delay: Long) {
        val (task, actual) = scheduled.single()
        scheduled.clear()
        assertEquals(delay, actual)
        task.run()
    }

    @Test
    fun initialAbsenceOnePictureAndUnsupportedInputsGoStraightToFallback() {
        val empty = OutputStats(0)
        assertFalse(retry(empty))
        empty.frame(100, 0)
        empty.frame(200, 0)
        assertFalse(retry(empty))
        assertFalse(retry(moving(), temporary = false))
        assertTrue(scheduled.isEmpty())
    }

    @Test
    fun reconnectsStayBoundedAcrossAbsentAndSinglePictureAttempts() {
        assertTrue(retry(moving()))
        assertFalse(retry(moving())) // duplicate failure from a closing socket
        val waiting = recovery.waiting()
        assertEquals(PlayerKind.LIVE, waiting.player)
        assertEquals(1, waiting.reconnects)
        assertNull(waiting.firstMotionMs)
        assertNull(waiting.totalFrames)
        assertNull(waiting.decoder)
        runAfter(1000)
        assertTrue(retry(OutputStats(0)))
        runAfter(2000)
        assertTrue(retry(OutputStats(0).apply { frame(100, 0) }))
        runAfter(4000)
        assertFalse(retry(moving())) // even brief motion cannot renew a spent budget
        assertEquals(3, opened)
        assertEquals(3, recovery.reconnects)
    }

    @Test
    fun sustainedProgressRenewsOnlyBudgetAndTerminalFailureStillFallsBack() {
        assertTrue(retry(moving()))
        runAfter(1000)
        val healthy = moving().apply { frame(3100, 3_000_000); frame(5200, 5_100_000) }
        assertTrue(retry(healthy))
        runAfter(1000)
        assertEquals(2, recovery.reconnects)
        assertFalse(retry(healthy, temporary = false))
    }

    @Test
    fun stopSwitchOrPauseInvalidatesEvenAnAlreadyDequeuedTask() {
        assertTrue(retry(moving()))
        val old = scheduled.single().first
        recovery.cancel()
        assertTrue(scheduled.isEmpty())
        assertEquals(0, recovery.reconnects)
        assertFalse(retry(OutputStats(0)))
        assertTrue(retry(moving()))
        old.run()
        assertEquals(0, opened)
        val replacement = scheduled.single().first
        runAfter(1000)
        replacement.run()
        old.run()
        assertEquals(1, opened)
    }
}
