package dev.mobius.browser.relay

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Connection state shown in the UI. Written only by RelayService. */
enum class ConnState { STOPPED, CONNECTING, ONLINE, RECONNECTING, ERROR }

object RelayStatus {
    internal val mutableState = MutableStateFlow(ConnState.STOPPED)
    /** Short human-readable detail, e.g. "Unauthorized - check the device token". Never page content or tokens. */
    internal val mutableDetail = MutableStateFlow<String?>(null)

    val state: StateFlow<ConnState> = mutableState.asStateFlow()
    val detail: StateFlow<String?> = mutableDetail.asStateFlow()
}

/** The only way the UI talks to RelayService. */
object RelayControl {
    const val ACTION_START = "dev.mobius.browser.action.START_SESSION"
    const val ACTION_STOP = "dev.mobius.browser.action.STOP_SESSION"

    /** Starts the foreground service, which reads the relay URL and token from SettingsStore. */
    fun start(context: Context) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, RelayService::class.java).setAction(ACTION_START),
        )
    }

    /** Closes the socket with code 1000 (no auto-reconnect) and stops the service. */
    fun stop(context: Context) {
        context.startService(Intent(context, RelayService::class.java).setAction(ACTION_STOP))
    }
}
