package dev.mobius.browser.browser

import kotlinx.serialization.json.JsonObject

/**
 * The seam between the relay connection (RelayService) and the WebView (owned by MainActivity).
 *
 * - MainActivity registers its implementation in [BrowserRegistry] when the WebView is created
 *   and clears it in onDestroy.
 * - RelayService calls [execute] for every incoming request. It is called from a background
 *   coroutine; implementations switch to the main thread for any WebView work.
 * - On failure implementations throw dev.mobius.browser.protocol.ToolException(code, message)
 *   using codes from dev.mobius.browser.protocol.ErrorCodes. The message must never contain
 *   page content.
 * - The 15 s action timeout is enforced by the caller (RelayService), not here.
 */
interface BrowserController {
    suspend fun execute(tool: String, args: JsonObject): JsonObject
}

object BrowserRegistry {
    @Volatile
    var controller: BrowserController? = null
}
