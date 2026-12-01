package io.github.justoplane.dailyjournal.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import io.github.justoplane.dailyjournal.Graph
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

object ReminderScheduler {
    private const val TAG = "ReminderScheduler"
    private const val REQ_ALARM = 20

    fun canScheduleExact(context: Context): Boolean {
        val am = context.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
    }

    /** Next time the reminder should fire, strictly after [now]. */
    fun nextFireTime(now: ZonedDateTime, hour: Int, minute: Int): ZonedDateTime {
        val today = now.toLocalDate().atTime(LocalTime.of(hour, minute)).atZone(now.zone)
        return if (today.isAfter(now)) today else today.toLocalDate().plusDays(1)
            .atTime(LocalTime.of(hour, minute)).atZone(now.zone)
    }

    /** True if today's reminder time has already passed. */
    fun reminderTimePassedToday(now: ZonedDateTime, hour: Int, minute: Int): Boolean =
        !now.toLocalTime().isBefore(LocalTime.of(hour, minute))

    private fun alarmIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, REQ_ALARM,
            Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.ACTION_FIRE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    suspend fun schedule(context: Context) {
        val s = Graph.settings.current()
        val next = nextFireTime(ZonedDateTime.now(ZoneId.systemDefault()), s.reminderHour, s.reminderMinute)
        val am = context.getSystemService(AlarmManager::class.java)
        val at = next.toInstant().toEpochMilli()
        val pi = alarmIntent(context)
        if (canScheduleExact(context)) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            // Without exact-alarm permission the reminder may be a few minutes late.
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
        Log.i(TAG, "Next reminder at $next (exact=${canScheduleExact(context)})")
    }

    /**
     * Posts today's reminder if its time has passed and no entry has been recorded today.
     * Used after reboot or an app update, when the notification may have been lost.
     */
    suspend fun catchUp(context: Context) {
        val s = Graph.settings.current()
        val now = ZonedDateTime.now(ZoneId.systemDefault())
        val today = now.toLocalDate()
        if (reminderTimePassedToday(now, s.reminderHour, s.reminderMinute) && !entryRecordedOn(today)) {
            Notifications.showReminder(context, today)
        }
    }

    suspend fun entryRecordedOn(date: LocalDate): Boolean =
        Graph.db.entries().countOnDate(date.toString()) > 0
}
