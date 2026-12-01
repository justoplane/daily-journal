package io.github.justoplane.dailyjournal.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.justoplane.dailyjournal.Graph
import io.github.justoplane.dailyjournal.Startup
import kotlinx.coroutines.launch

/** Re-arms the reminder after reboot, app update, clock/zone changes or permission changes. */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Graph.appScope.launch {
            try {
                ReminderScheduler.schedule(context)
                when (intent.action) {
                    Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                        ReminderScheduler.catchUp(context)
                        Startup.recoverAndEnqueue(context)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
