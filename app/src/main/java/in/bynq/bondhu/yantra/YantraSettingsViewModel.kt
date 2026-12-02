package `in`.bynq.bondhu.yantra

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import `in`.bynq.bondhu.BondhuApp
import `in`.bynq.bondhu.bench.FailureLog
import `in`.bynq.bondhu.upi.UpiNotificationListener
import `in`.bynq.bondhu.upi.UpiSync
import `in`.bynq.bondhu.voice.SttEngine
import `in`.bynq.bondhu.voice.SttPrefs
import `in`.bynq.bondhu.whatsapp.WhatsAppInbox
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsForm(
    val primaryUrl: String = "",
    val backupUrl: String = "",
    val token: String = "",
    val cfClientId: String = "",
    val cfClientSecret: String = ""
)

data class SettingsUi(
    val form: SettingsForm = SettingsForm(),
    val upiSyncEnabled: Boolean = false,
    val whatsappAssistEnabled: Boolean = false,
    val sttEngine: SttEngine = SttEngine.SERVER,
    val notificationAccess: Boolean = false,
    val testing: Boolean = false,
    val primaryProbe: ProbeResult? = null,
    val backupProbe: ProbeResult? = null,
    val message: String? = null
)

class YantraSettingsViewModel(app: Application) : AndroidViewModel(app) {

    private val bondhu = app as BondhuApp
    private val store = bondhu.configStore

    private val _ui = MutableStateFlow(
        store.current().let { c ->
            SettingsUi(
                form = SettingsForm(c.primaryUrl, c.backupUrl, c.token, c.cfClientId, c.cfClientSecret),
                upiSyncEnabled = c.upiSyncEnabled,
                whatsappAssistEnabled = c.whatsappAssistEnabled,
                sttEngine = SttPrefs.get(app)
            )
        }
    )
    val ui: StateFlow<SettingsUi> = _ui

    fun edit(change: (SettingsForm) -> SettingsForm) = _ui.update { it.copy(form = change(it.form), message = null) }

    /** Validates and stores the form. Returns false (with a message) when something is wrong. */
    fun save(): Boolean {
        val f = _ui.value.form
        val primary = UrlRules.normalize(f.primaryUrl)
        val backup = UrlRules.normalize(f.backupUrl)
        val problem = when {
            primary == null -> "Primary URL must start with https://"
            backup == null -> "Backup URL must start with https://"
            primary.isEmpty() && backup.isEmpty() -> "Enter at least one server URL."
            f.token.isBlank() -> "Enter YANTRA_UI_TOKEN."
            backup.isNotEmpty() && (f.cfClientId.isBlank() != f.cfClientSecret.isBlank()) ->
                "Enter both CF-Access Client ID and Secret (or neither)."
            else -> null
        }
        if (problem != null) {
            _ui.update { it.copy(message = problem) }
            return false
        }
        store.save(
            store.current().copy(
                primaryUrl = primary!!,
                backupUrl = backup!!,
                token = f.token.trim(),
                cfClientId = f.cfClientId.trim(),
                cfClientSecret = f.cfClientSecret.trim()
            )
        )
        _ui.update { it.copy(form = SettingsForm(primary, backup, f.token.trim(), f.cfClientId.trim(), f.cfClientSecret.trim()), message = "Saved (encrypted on this phone).") }
        return true
    }

    /** Saves, then probes both roads at the same time (health + authenticated /api/v1/holds). */
    fun testConnection() {
        if (_ui.value.testing) return
        if (!save()) return
        _ui.update { it.copy(testing = true, primaryProbe = null, backupProbe = null) }
        viewModelScope.launch {
            val p = async { bondhu.api.probe(Transport.PRIMARY) }
            val b = async { bondhu.api.probe(Transport.BACKUP) }
            val primary = p.await()
            val backup = b.await()
            _ui.update { it.copy(testing = false, primaryProbe = primary, backupProbe = backup, message = null) }
            if (primary.ok || backup.ok) UpiSync.enqueue(getApplication(), now = true)
        }
    }

    fun setUpiSync(enabled: Boolean) {
        store.setUpiSync(enabled)
        syncListenerComponent()
        _ui.update { it.copy(upiSyncEnabled = enabled) }
        if (enabled) UpiSync.enqueue(getApplication())
    }

    /** Opt-in WhatsApp Assist. Turning it off also forgets every cached message and reply handle. */
    fun setWhatsappAssist(enabled: Boolean) {
        store.setWhatsappAssist(enabled)
        syncListenerComponent()
        if (!enabled) WhatsAppInbox.clear()
        _ui.update { it.copy(whatsappAssistEnabled = enabled) }
    }

    fun setSttEngine(engine: SttEngine) {
        SttPrefs.set(getApplication(), engine)
        _ui.update { it.copy(sttEngine = engine) }
    }

    /** The one listener component is enabled while UPI Sync OR WhatsApp Assist is on. */
    private fun syncListenerComponent() {
        try {
            UpiNotificationListener.syncComponent(getApplication(), store.current())
        } catch (e: Exception) {
            FailureLog.logError("LISTENER_COMPONENT_TOGGLE", e)
        }
    }

    fun refreshAccess() {
        _ui.update { it.copy(notificationAccess = UpiNotificationListener.hasNotificationAccess(getApplication())) }
    }
}
