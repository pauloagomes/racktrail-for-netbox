package br.com.fieldcompanion.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class LatestTimeClockTest {
    @Test fun neverGoesBackAndKeepsTheLatestTime() {
        var saved = 0L
        var wall = 1_000L
        val clock = LatestTimeClock({ saved }, { saved = it }, { wall })
        assertEquals(1_000L, clock.now())
        assertEquals(1_000L, saved)
        wall = 500 // the clock was set back
        assertEquals(1_000L, clock.now())
        wall = 2_000
        assertEquals(2_000L, clock.now())
        assertEquals(2_000L, saved)

        // After a restart, the saved time still counts.
        wall = 100
        assertEquals(2_000L, LatestTimeClock({ saved }, { saved = it }, { wall }).now())
    }

    @Test fun unreadableOrUnwritableStorageStillGivesATime() {
        val clock = LatestTimeClock({ error("unreadable") }, { error("unwritable") }, { 5_000L })
        assertEquals(5_000L, clock.now())
        assertEquals(5_000L, clock.now())
    }
}
