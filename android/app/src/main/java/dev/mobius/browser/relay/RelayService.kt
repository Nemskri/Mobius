package dev.mobius.browser.relay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.mobius.browser.MainActivity
import dev.mobius.browser.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Foreground service that keeps the relay connection alive while a session is active. */
class RelayService : Service() {
    private val lock = Any()
    @Volatile private var client: RelayClient? = null
    /** Non-null while a session is active. Written under [lock]. */
    @Volatile private var scope: CoroutineScope? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Browser session", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            RelayControl.ACTION_START -> {
                if (scope == null) {
                    RelayStatus.mutableState.value = ConnState.CONNECTING
                    RelayStatus.mutableDetail.value = null
                }
                // Must happen immediately after startForegroundService.
                goForeground()
                startSession()
            }
            RelayControl.ACTION_STOP -> endService(ConnState.STOPPED, null)
            else -> if (scope == null) {
                goForeground()
                endService(ConnState.STOPPED, null)
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        synchronized(lock) {
            client?.stop()
            client = null
            scope?.cancel()
            scope = null
        }
        RelayStatus.mutableState.value = ConnState.STOPPED
        RelayStatus.mutableDetail.value = null
        super.onDestroy()
    }

    private fun startSession() {
        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        synchronized(lock) {
            if (scope != null) return // a second ACTION_START is a no-op
            scope = sessionScope
        }
        sessionScope.launch {
            val store = SettingsStore(applicationContext)
            val settings = store.current()
            val token = store.deviceToken()
            if (settings.relayUrl.isBlank() || token.isNullOrBlank()) {
                endService(ConnState.ERROR, "Not paired: enter relay URL and token")
                return@launch
            }
            synchronized(lock) {
                if (scope !== sessionScope) return@launch // stopped while reading settings
                client = RelayClient(
                    url = settings.relayUrl,
                    token = token,
                    scope = sessionScope,
                    onState = ::onClientState,
                ).also { it.connect() }
            }
        }
    }

    private fun onClientState(state: ConnState, detail: String?) {
        RelayStatus.mutableState.value = state
        RelayStatus.mutableDetail.value = detail
        if (scope != null) {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(state, detail))
        }
    }

    private fun endService(finalState: ConnState, detail: String?) {
        synchronized(lock) {
            client?.stop()
            client = null
            scope?.cancel()
            scope = null
        }
        RelayStatus.mutableState.value = finalState
        RelayStatus.mutableDetail.value = detail
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun goForeground() {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            buildNotification(RelayStatus.mutableState.value, RelayStatus.mutableDetail.value),
            type,
        )
    }

    private fun buildNotification(state: ConnState, detail: String?): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, RelayService::class.java).setAction(RelayControl.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Mobius session")
            .setContentText(textFor(state, detail))
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun textFor(state: ConnState, detail: String?): String = when (state) {
        ConnState.CONNECTING -> "Connecting…"
        ConnState.ONLINE -> "Connected — Claude can control the browser"
        ConnState.RECONNECTING -> "Reconnecting…"
        ConnState.ERROR -> detail ?: "Error"
        ConnState.STOPPED -> "Stopped"
    }

    private companion object {
        const val NOTIF_ID = 1
        const val CHANNEL_ID = "mobius_relay"
    }
}
