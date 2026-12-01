package io.github.justoplane.dailyjournal

import android.app.Application
import io.github.justoplane.dailyjournal.notify.Notifications
import io.github.justoplane.dailyjournal.notify.ReminderScheduler
import kotlinx.coroutines.launch

class JournalApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Graph.init(this)
        Notifications.createChannels(this)
        Graph.appScope.launch {
            Startup.recoverAndEnqueue(this@JournalApp)
            ReminderScheduler.schedule(this@JournalApp)
        }
    }
}
