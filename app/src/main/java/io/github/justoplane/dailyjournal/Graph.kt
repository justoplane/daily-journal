package io.github.justoplane.dailyjournal

import android.content.Context
import io.github.justoplane.dailyjournal.data.AppDatabase
import io.github.justoplane.dailyjournal.data.Settings
import io.github.justoplane.dailyjournal.drive.DriveClient
import io.github.justoplane.dailyjournal.drive.GoogleAuth
import io.github.justoplane.dailyjournal.openai.OpenAiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Tiny manual service locator; the app is small enough not to need a DI framework. */
object Graph {
    lateinit var appContext: Context
        private set

    val db: AppDatabase by lazy { AppDatabase.create(appContext) }
    val settings: Settings by lazy { Settings(appContext) }

    /** Long-lived scope for fire-and-forget work started from receivers and services. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.MINUTES)
            .readTimeout(5, TimeUnit.MINUTES)
            .build()
    }

    val googleAuth: GoogleAuth by lazy { GoogleAuth(appContext, settings) }
    val drive: DriveClient by lazy { DriveClient(http) { googleAuth.accessToken() } }
    val openAi: OpenAiClient by lazy { OpenAiClient(http) { settings.openAiKey() } }

    fun init(context: Context) {
        appContext = context.applicationContext
    }
}
