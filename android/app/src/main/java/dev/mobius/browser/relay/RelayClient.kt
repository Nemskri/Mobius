package dev.mobius.browser.relay

import android.util.Log
import dev.mobius.browser.BuildConfig
import dev.mobius.browser.browser.BrowserRegistry
import dev.mobius.browser.protocol.ErrorCodes
import dev.mobius.browser.protocol.Hello
import dev.mobius.browser.protocol.Protocol
import dev.mobius.browser.protocol.Request
import dev.mobius.browser.protocol.Response
import dev.mobius.browser.protocol.ToolException
import dev.mobius.browser.protocol.Tools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import okhttp3.Request as HttpRequest
import okhttp3.Response as HttpResponse

/**
 * WebSocket connection from the phone to the relay (PROTOCOL.md, device side).
 * Owns reconnect/backoff; the caller owns the scope and receives state through [onState].
 * Never logs the token, URL, request args or results.
 */
class RelayClient(
    private val url: String,
    private val token: String,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val scope: CoroutineScope,
    private val onState: (ConnState, String?) -> Unit,
) {
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .build()

    private val busy = AtomicBoolean(false)
    @Volatile private var stopped = false
    @Volatile private var backoffIndex = 0
    @Volatile private var reconnectJob: Job? = null
    @Volatile private var stableJob: Job? = null
    @Volatile private var socket: WebSocket? = null

    fun connect() {
        if (stopped) return
        onState(ConnState.CONNECTING, null)
        val request = try {
            HttpRequest.Builder().url(url).header("Authorization", "Bearer $token").build()
        } catch (e: IllegalArgumentException) {
            fail("Invalid relay URL")
            return
        }
        socket = client.newWebSocket(request, listener)
    }

    /** Closes with 1000 and suppresses reconnect. The caller tears down the scope. */
    fun stop() {
        stopped = true
        reconnectJob?.cancel()
        stableJob?.cancel()
        socket?.close(Protocol.CLOSE_USER_ENDED, "user ended")
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: HttpResponse) {
            if (stopped) {
                webSocket.close(Protocol.CLOSE_USER_ENDED, "user ended")
                return
            }
            Log.i(TAG, "relay connected")
            webSocket.send(Protocol.json.encodeToString(Hello(app = appVersion)))
            onState(ConnState.ONLINE, null)
            // Reset backoff only once the connection has proven stable.
            stableJob = scope.launch {
                delay(STABLE_MS)
                backoffIndex = 0
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val req = runCatching { Protocol.json.decodeFromString<Request>(text) }.getOrNull()
            if (req == null) {
                Log.w(TAG, "dropped undecodable frame")
                return
            }
            if (req.type != "req") {
                Log.w(TAG, "ignored frame of type ${req.type}")
                return
            }
            if (!busy.compareAndSet(false, true)) {
                webSocket.send(Protocol.json.encodeToString(Response.err(req.id, ErrorCodes.BUSY, "Another request is running")))
                return
            }
            scope.launch(Dispatchers.Default) {
                try {
                    val response = execute(req)
                    webSocket.send(Protocol.json.encodeToString(response))
                } finally {
                    busy.set(false)
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            // Complete the close handshake; the decision is made in onClosed.
            webSocket.close(code, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.i(TAG, "relay closed, code $code")
            stableJob?.cancel()
            when {
                stopped -> Unit
                code == Protocol.CLOSE_BAD_VERSION -> fail("Relay speaks a different protocol version")
                code == Protocol.CLOSE_REPLACED -> fail("Another device connected to this relay")
                else -> scheduleReconnect()
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: HttpResponse?) {
            // Log the exception class only; its message may contain URL or host details.
            Log.w(TAG, "relay failure ${t::class.java.simpleName}, http ${response?.code ?: "none"}")
            response?.close()
            stableJob?.cancel()
            when {
                stopped -> Unit
                response?.code == 401 -> fail("Unauthorized: check the device token")
                else -> scheduleReconnect()
            }
        }
    }

    private suspend fun execute(req: Request): Response {
        val controller = BrowserRegistry.controller
            ?: return Response.err(req.id, ErrorCodes.INTERNAL, "Browser is not open on the phone.")
        val timeout = req.timeoutMs +
            if (req.tool == Tools.CLICK || req.tool == Tools.TYPE) Protocol.CONFIRM_TIMEOUT_MS else 0L
        val started = System.nanoTime()
        return try {
            val result = withTimeout(timeout) { controller.execute(req.tool, req.args) }
            Log.i(TAG, "tool ${req.tool} ok in ${elapsedMs(started)} ms")
            Response.ok(req.id, result)
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "tool ${req.tool} timed out after ${elapsedMs(started)} ms")
            Response.err(req.id, ErrorCodes.TIMEOUT, "Action took longer than ${timeout / 1000} s")
        } catch (e: ToolException) {
            Log.i(TAG, "tool ${req.tool} failed with ${e.code} in ${elapsedMs(started)} ms")
            Response.err(req.id, e.code, e.message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "tool ${req.tool} failed with ${e::class.java.simpleName}")
            Response.err(req.id, ErrorCodes.INTERNAL, e::class.java.simpleName)
        }
    }

    private fun fail(message: String) {
        reconnectJob?.cancel()
        onState(ConnState.ERROR, message)
    }

    private fun scheduleReconnect() {
        val baseSec = BACKOFF_SECONDS[backoffIndex]
        if (backoffIndex < BACKOFF_SECONDS.lastIndex) backoffIndex++
        val delayMs = baseSec * 1000L + Random.nextLong(0, baseSec * 1000L / 5 + 1)
        onState(ConnState.RECONNECTING, "Retrying in ${(delayMs + 999) / 1000} s")
        reconnectJob = scope.launch {
            delay(delayMs)
            connect()
        }
    }

    private fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / 1_000_000

    private companion object {
        const val TAG = "Mobius"
        const val STABLE_MS = 30_000L
        val BACKOFF_SECONDS = longArrayOf(1, 2, 4, 8, 16, 30)
    }
}
