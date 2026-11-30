package dev.mobius.browser

import android.graphics.Bitmap
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import dev.mobius.browser.browser.BrowserRegistry
import dev.mobius.browser.browser.StubController
import dev.mobius.browser.relay.ConnState
import dev.mobius.browser.relay.RelayControl
import dev.mobius.browser.relay.RelayStatus
import dev.mobius.browser.settings.SettingsStore
import dev.mobius.browser.ui.BrowserScreen
import dev.mobius.browser.ui.SettingsScreen
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private lateinit var settingsStore: SettingsStore

    /** Latest allowlist from SettingsStore; read on the main thread by the WebViewClient. */
    private var allowlist: List<String> = emptyList()

    private val currentUrl = mutableStateOf("")
    private val pageTitle = mutableStateOf("")
    private val loading = mutableStateOf(false)
    private val pageProgress = mutableIntStateOf(0)
    private val showSettings = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)

        settingsStore = SettingsStore(this)
        lifecycleScope.launch {
            settingsStore.settings.collect { allowlist = it.allowlist }
        }

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    return isBlocked(request.url.toString())
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    loading.value = true
                    pageProgress.intValue = 0
                    currentUrl.value = url ?: ""
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    loading.value = false
                    currentUrl.value = url ?: ""
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView, title: String?) {
                    pageTitle.value = title ?: ""
                }

                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    pageProgress.intValue = newProgress
                }
            }
        }
        webView.loadUrl("https://www.google.com")
        BrowserRegistry.controller = StubController(webView)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    showSettings.value -> showSettings.value = false
                    webView.canGoBack() -> webView.goBack()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        setContent {
            val connState by RelayStatus.state.collectAsState()
            val detail by RelayStatus.detail.collectAsState()
            MaterialTheme {
                if (showSettings.value) {
                    SettingsScreen(
                        store = settingsStore,
                        connState = connState,
                        detail = detail,
                        onStart = { RelayControl.start(this@MainActivity) },
                        onStop = { RelayControl.stop(this@MainActivity) },
                        onBack = { showSettings.value = false },
                    )
                } else {
                    BrowserScreen(
                        webView = webView,
                        url = currentUrl.value,
                        title = pageTitle.value,
                        loading = loading.value,
                        progress = pageProgress.intValue,
                        connState = connState,
                        onNavigate = ::navigateTo,
                        onOpenSettings = { showSettings.value = true },
                    )
                }
            }
        }
    }

    /** Normalises typed input (adds https:// when there is no scheme), checks the allowlist, then loads. */
    private fun navigateTo(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val target = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        if (isBlocked(target)) return
        webView.loadUrl(target)
    }

    /** True (and a toast shown) if the URL must not load. Only checks main-frame navigations. */
    private fun isBlocked(url: String): Boolean {
        val uri = android.net.Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            Toast.makeText(this, "Blocked scheme: ${scheme ?: "none"}", Toast.LENGTH_SHORT).show()
            return true
        }
        val host = uri.host.orEmpty()
        if (host.isEmpty() || !SettingsStore.hostAllowed(host, allowlist)) {
            Toast.makeText(this, "Blocked by allowlist: $host", Toast.LENGTH_SHORT).show()
            return true
        }
        return false
    }

    override fun onDestroy() {
        BrowserRegistry.controller = null
        webView.destroy()
        super.onDestroy()
    }
}
