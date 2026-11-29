// Mirror of protocol/PROTOCOL.md (v1). Keep the two in sync.
package dev.mobius.browser.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

object Protocol {
    const val VERSION = 1
    const val CLOSE_BAD_VERSION = 4000
    const val CLOSE_REPLACED = 4001
    const val CLOSE_MALFORMED = 4002
    const val CLOSE_USER_ENDED = 1000

    const val ACTION_TIMEOUT_MS = 15_000L
    const val CONFIRM_TIMEOUT_MS = 60_000L
    const val DEAD_CONNECTION_MS = 60_000L

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
}

object Tools {
    const val NAVIGATE = "navigate"
    const val READ_PAGE = "read_page"
    const val CLICK = "click"
    const val TYPE = "type"
    const val SCROLL = "scroll"
    const val SCREENSHOT = "screenshot"
    const val GET_URL_AND_TITLE = "get_url_and_title"
}

object ErrorCodes {
    const val TIMEOUT = "TIMEOUT"
    const val BAD_ARGS = "BAD_ARGS"
    const val REF_NOT_FOUND = "REF_NOT_FOUND"
    const val NAV_ERROR = "NAV_ERROR"
    const val BLOCKED_BY_ALLOWLIST = "BLOCKED_BY_ALLOWLIST"
    const val USER_DECLINED = "USER_DECLINED"
    const val BUSY = "BUSY"
    const val INTERNAL = "INTERNAL"
}

/** device -> relay, first frame after connect. */
@Serializable
data class Hello(
    val type: String = "hello",
    val v: Int = Protocol.VERSION,
    val app: String,
)

/** relay -> device. `args` shape depends on `tool`; see PROTOCOL.md. */
@Serializable
data class Request(
    val type: String,
    val id: String,
    val tool: String,
    val args: JsonObject = JsonObject(emptyMap()),
    val timeoutMs: Long = Protocol.ACTION_TIMEOUT_MS,
)

@Serializable
data class ErrorBody(val code: String, val message: String)

/** device -> relay. Exactly one of `result` (ok=true) or `error` (ok=false) is set. */
@Serializable
data class Response(
    val type: String = "res",
    val id: String,
    val ok: Boolean,
    val result: JsonObject? = null,
    val error: ErrorBody? = null,
) {
    companion object {
        fun ok(id: String, result: JsonObject) = Response(id = id, ok = true, result = result)
        fun err(id: String, code: String, message: String) =
            Response(id = id, ok = false, error = ErrorBody(code, message))
    }
}

/** Thrown by tool handlers; the relay client turns it into an error Response. */
class ToolException(val code: String, override val message: String) : Exception(message)
