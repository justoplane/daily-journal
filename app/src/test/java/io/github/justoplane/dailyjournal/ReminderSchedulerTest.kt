package io.github.justoplane.dailyjournal

import io.github.justoplane.dailyjournal.notify.ReminderScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ReminderSchedulerTest {
    private val ny = ZoneId.of("America/New_York")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, ny)

    @Test
    fun laterTodayWhenTimeNotReached() {
        assertEquals(at(2026, 12, 3, 21, 30), ReminderScheduler.nextFireTime(at(2026, 12, 3, 0, 40), 21, 30))
    }

    @Test
    fun tomorrowOnceTimeReached() {
        assertEquals(at(2026, 12, 4, 21, 30), ReminderScheduler.nextFireTime(at(2026, 12, 3, 21, 30), 21, 30))
        assertEquals(at(2026, 12, 4, 21, 30), ReminderScheduler.nextFireTime(at(2026, 12, 3, 23, 59), 21, 30))
    }

    @Test
    fun keepsWallClockTimeAcrossDaylightSaving() {
        // US DST ends Nov 1, 2026: still 21:30 local the next day.
        assertEquals(at(2026, 11, 1, 21, 30), ReminderScheduler.nextFireTime(at(2026, 10, 31, 22, 0), 21, 30))
    }

    @Test
    fun timePassed() {
        assertFalse(ReminderScheduler.reminderTimePassedToday(at(2026, 12, 3, 21, 29), 21, 30))
        assertTrue(ReminderScheduler.reminderTimePassedToday(at(2026, 12, 3, 21, 30), 21, 30))
    }

    @Test
    fun afterMidnightEntryDoesNotAnswerThatEveningsReminder() {
        val due = at(2026, 12, 3, 21, 30).toInstant().toEpochMilli()
        val afterMidnight = at(2026, 12, 3, 0, 40).toInstant().toEpochMilli()
        val justBefore = at(2026, 12, 3, 21, 0).toInstant().toEpochMilli()
        val start = ReminderScheduler.answerWindowStart(due)
        assertTrue(afterMidnight < start)
        assertTrue(justBefore >= start)
    }
}
