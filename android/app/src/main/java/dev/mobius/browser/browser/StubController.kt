package dev.mobius.browser.browser

import android.webkit.WebView
import dev.mobius.browser.protocol.ErrorCodes
import dev.mobius.browser.protocol.ToolException
import dev.mobius.browser.protocol.Tools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Temporary controller: only get_url_and_title works. Replaced in the next milestone. */
class StubController(private val webView: WebView) : BrowserController {
    override suspend fun execute(tool: String, args: JsonObject): JsonObject {
        if (tool != Tools.GET_URL_AND_TITLE) {
            throw ToolException(ErrorCodes.INTERNAL, "Not implemented yet")
        }
        return withContext(Dispatchers.Main) {
            buildJsonObject {
                put("url", webView.url ?: "")
                put("title", webView.title ?: "")
            }
        }
    }
}
