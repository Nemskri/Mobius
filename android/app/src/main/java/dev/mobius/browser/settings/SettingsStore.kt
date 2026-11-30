package dev.mobius.browser.settings

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.dataStore by preferencesDataStore(name = "mobius_settings")

val DEFAULT_CONFIRM_KEYWORDS = listOf(
    "pay", "buy", "purchase", "order", "checkout", "delete", "remove",
    "send", "transfer", "confirm", "subscribe",
)

data class Settings(
    val relayUrl: String,
    val hasToken: Boolean,
    /** Host suffixes, e.g. "example.com" also allows "www.example.com". Empty = allow all. */
    val allowlist: List<String>,
    val confirmEnabled: Boolean,
    val confirmKeywords: List<String>,
)

/**
 * App settings in DataStore. The device token is encrypted with an AES-256-GCM key that lives
 * in the Android Keystore and never leaves it; DataStore only holds base64(iv || ciphertext).
 */
class SettingsStore(context: Context) {
    private val store = context.applicationContext.dataStore

    val settings: Flow<Settings> = store.data.map { p ->
        Settings(
            relayUrl = p[RELAY_URL] ?: "",
            hasToken = !p[TOKEN_ENC].isNullOrEmpty(),
            allowlist = splitList(p[ALLOWLIST]),
            confirmEnabled = p[CONFIRM_ENABLED] ?: true,
            confirmKeywords = p[CONFIRM_KEYWORDS]?.let(::splitList) ?: DEFAULT_CONFIRM_KEYWORDS,
        )
    }

    suspend fun current(): Settings = settings.first()

    /** Decrypted device token, or null if not paired or the key was lost (e.g. app data restore). */
    suspend fun deviceToken(): String? {
        val enc = store.data.first()[TOKEN_ENC] ?: return null
        return runCatching { decrypt(enc) }.getOrNull()
    }

    /** Throws IllegalArgumentException with a user-facing message if the input is invalid. */
    suspend fun savePairing(relayUrl: String, token: String) {
        var url = relayUrl.trim().removeSuffix("/")
        validateRelayUrl(url)?.let { throw IllegalArgumentException(it) }
        // Accept "wss://host" and complete it to the relay's device endpoint.
        if (Uri.parse(url).path.isNullOrEmpty()) url += "/device"
        val t = token.trim()
        require(t.length >= 32) { "Device token must be at least 32 characters." }
        val enc = encrypt(t)
        store.edit {
            it[RELAY_URL] = url
            it[TOKEN_ENC] = enc
        }
    }

    suspend fun clearPairing() {
        store.edit {
            it.remove(RELAY_URL)
            it.remove(TOKEN_ENC)
        }
    }

    suspend fun saveAllowlist(hosts: List<String>) {
        store.edit { it[ALLOWLIST] = hosts.map { h -> h.trim().lowercase() }.filter { h -> h.isNotEmpty() }.joinToString("\n") }
    }

    suspend fun saveConfirm(enabled: Boolean, keywords: List<String>) {
        store.edit {
            it[CONFIRM_ENABLED] = enabled
            it[CONFIRM_KEYWORDS] = keywords.map { k -> k.trim().lowercase() }.filter { k -> k.isNotEmpty() }.joinToString("\n")
        }
    }

    // --- crypto ---------------------------------------------------------------------------

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(enc: String): String {
        val bytes = Base64.decode(enc, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_LEN))
        return String(cipher.doFinal(bytes, IV_LEN, bytes.size - IV_LEN), Charsets.UTF_8)
    }

    companion object {
        private val RELAY_URL = stringPreferencesKey("relay_url")
        private val TOKEN_ENC = stringPreferencesKey("device_token_enc")
        private val ALLOWLIST = stringPreferencesKey("allowlist")
        private val CONFIRM_ENABLED = booleanPreferencesKey("confirm_enabled")
        private val CONFIRM_KEYWORDS = stringPreferencesKey("confirm_keywords")

        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "mobius_device_token_key"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_LEN = 12

        private fun splitList(s: String?): List<String> =
            s?.split('\n', ',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

        private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")

        /** Returns an error message, or null if the URL is acceptable. ws:// only for local hosts. */
        fun validateRelayUrl(url: String): String? {
            val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return "Not a valid URL."
            val host = uri.host ?: return "URL has no host."
            return when (uri.scheme) {
                "wss" -> null
                "ws" -> if (host in LOCAL_HOSTS) null else "Use wss:// (ws:// is only allowed for localhost)."
                else -> "Relay URL must start with wss://"
            }
        }

        /** True if [host] matches the allowlist (empty list allows everything). */
        fun hostAllowed(host: String, allowlist: List<String>): Boolean {
            if (allowlist.isEmpty()) return true
            val h = host.lowercase()
            return allowlist.any { a -> h == a || h.endsWith(".$a") }
        }
    }
}
