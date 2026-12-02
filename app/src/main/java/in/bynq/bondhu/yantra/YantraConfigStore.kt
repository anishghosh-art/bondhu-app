package `in`.bynq.bondhu.yantra

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import `in`.bynq.bondhu.bench.FailureLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Stores [YantraConfig] ONLY in EncryptedSharedPreferences (AES-256, key kept in the Android
 * Keystore). Nothing here is ever written to plain prefs, logs or the failure log.
 *
 * The app has allowBackup="false", so these values are never copied to a cloud backup.
 */
class YantraConfigStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = openPrefs()
    private val _config = MutableStateFlow(read())
    val config: StateFlow<YantraConfig> = _config

    /** The current value (cheap; used by the API client on every request). */
    fun current(): YantraConfig = _config.value

    fun save(newConfig: YantraConfig) {
        prefs.edit()
            .putString(K_PRIMARY, newConfig.primaryUrl)
            .putString(K_BACKUP, newConfig.backupUrl)
            .putString(K_TOKEN, newConfig.token)
            .putString(K_CF_ID, newConfig.cfClientId)
            .putString(K_CF_SECRET, newConfig.cfClientSecret)
            .putBoolean(K_UPI, newConfig.upiSyncEnabled)
            .putBoolean(K_WA, newConfig.whatsappAssistEnabled)
            .apply()
        _config.value = newConfig
    }

    fun setUpiSync(enabled: Boolean) = save(current().copy(upiSyncEnabled = enabled))

    fun setWhatsappAssist(enabled: Boolean) = save(current().copy(whatsappAssistEnabled = enabled))

    private fun read() = YantraConfig(
        primaryUrl = prefs.getString(K_PRIMARY, "") ?: "",
        backupUrl = prefs.getString(K_BACKUP, "") ?: "",
        token = prefs.getString(K_TOKEN, "") ?: "",
        cfClientId = prefs.getString(K_CF_ID, "") ?: "",
        cfClientSecret = prefs.getString(K_CF_SECRET, "") ?: "",
        upiSyncEnabled = prefs.getBoolean(K_UPI, false),
        whatsappAssistEnabled = prefs.getBoolean(K_WA, false)
    )

    private fun create(): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    /**
     * Some phones lose the Keystore key (e.g. after a factory-reset restore), and then the encrypted
     * file cannot be opened any more. In that case we wipe it and start empty: the user re-enters the
     * values. We never fall back to unencrypted storage.
     */
    private fun openPrefs(): SharedPreferences = try {
        create()
    } catch (first: Exception) {
        // Keystore hiccups can be transient (e.g. right after boot): retry once before deleting anything.
        try {
            Thread.sleep(300)
            create()
        } catch (e: Exception) {
            FailureLog.log("CONFIG_STORE_RESET", e.javaClass.simpleName)
            appContext.deleteSharedPreferences(FILE)
            create()
        }
    }

    private companion object {
        const val FILE = "yantra_secure_config"
        const val K_PRIMARY = "primary_url"
        const val K_BACKUP = "backup_url"
        const val K_TOKEN = "yantra_ui_token"
        const val K_CF_ID = "cf_access_client_id"
        const val K_CF_SECRET = "cf_access_client_secret"
        const val K_UPI = "upi_sync_enabled"
        const val K_WA = "whatsapp_assist_enabled"
    }
}
