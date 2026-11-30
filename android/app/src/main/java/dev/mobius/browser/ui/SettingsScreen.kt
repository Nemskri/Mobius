package dev.mobius.browser.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.mobius.browser.relay.ConnState
import dev.mobius.browser.settings.Settings
import dev.mobius.browser.settings.SettingsStore
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    store: SettingsStore,
    connState: ConnState,
    detail: String?,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val saved by store.settings.collectAsState<Settings, Settings?>(null)

    var loaded by remember { mutableStateOf(false) }
    var relayUrl by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var pairingStatus by remember { mutableStateOf<String?>(null) }
    var allowText by remember { mutableStateOf("") }
    var allowStatus by remember { mutableStateOf<String?>(null) }
    var confirmEnabled by remember { mutableStateOf(true) }
    var keywords by remember { mutableStateOf("") }
    var confirmStatus by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(saved) {
        val s = saved ?: return@LaunchedEffect
        if (!loaded) {
            loaded = true
            relayUrl = s.relayUrl
            allowText = s.allowlist.joinToString("\n")
            confirmEnabled = s.confirmEnabled
            keywords = s.confirmKeywords.joinToString(", ")
        }
    }

    // Start the session whether or not the notification permission was granted.
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onStart()
    }
    fun startWithPermission() {
        val needsPrompt = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (needsPrompt) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) else onStart()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxWidth()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Pairing
            Text("Pairing", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = relayUrl,
                onValueChange = { relayUrl = it },
                label = { Text("Relay URL") },
                placeholder = { Text("wss://your-relay/device") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text("Device token") },
                placeholder = if (saved?.hasToken == true) ({ Text("Saved — enter to replace") }) else null,
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            pairingError?.let { Text(it, color = Color.Red, style = MaterialTheme.typography.bodySmall) }
            pairingStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    scope.launch {
                        try {
                            store.savePairing(relayUrl, token)
                            token = ""
                            pairingError = null
                            pairingStatus = "Saved"
                        } catch (e: IllegalArgumentException) {
                            pairingStatus = null
                            pairingError = e.message ?: "Invalid pairing details."
                        }
                    }
                }) { Text("Save") }
                TextButton(onClick = {
                    scope.launch {
                        store.clearPairing()
                        relayUrl = ""
                        token = ""
                        pairingError = null
                        pairingStatus = "Pairing forgotten"
                    }
                }) { Text("Forget pairing") }
            }

            HorizontalDivider()

            // 2. Session
            Text("Session", style = MaterialTheme.typography.titleMedium)
            val statusText = buildString {
                append("Status: ").append(connState.name.lowercase())
                detail?.takeIf { it.isNotBlank() }?.let { append(" - ").append(it) }
            }
            Text(statusText, style = MaterialTheme.typography.bodyMedium)
            if (connState == ConnState.STOPPED || connState == ConnState.ERROR) {
                Button(onClick = ::startWithPermission) { Text("Start session") }
            } else {
                Button(onClick = onStop) { Text("Stop session") }
            }

            HorizontalDivider()

            // 3. Allowlist
            Text("Allowlist", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = allowText,
                onValueChange = { allowText = it },
                label = { Text("Allowed hosts") },
                supportingText = { Text("One host per line. Subdomains are included. Empty = allow all.") },
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            allowStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Button(onClick = {
                scope.launch {
                    store.saveAllowlist(allowText.split('\n', ','))
                    allowStatus = "Allowlist saved"
                }
            }) { Text("Save allowlist") }

            HorizontalDivider()

            // 4. Confirmations
            Text("Confirmations", style = MaterialTheme.typography.titleMedium)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Ask before sensitive clicks")
                Switch(checked = confirmEnabled, onCheckedChange = { confirmEnabled = it })
            }
            OutlinedTextField(
                value = keywords,
                onValueChange = { keywords = it },
                label = { Text("Keywords") },
                supportingText = { Text("Comma separated") },
                modifier = Modifier.fillMaxWidth(),
            )
            confirmStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Button(onClick = {
                scope.launch {
                    store.saveConfirm(confirmEnabled, keywords.split(','))
                    confirmStatus = "Confirmation settings saved"
                }
            }) { Text("Save confirmations") }
        }
    }
}
