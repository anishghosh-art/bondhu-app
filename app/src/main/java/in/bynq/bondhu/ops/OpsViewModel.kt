package `in`.bynq.bondhu.ops

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import `in`.bynq.bondhu.BondhuApp
import `in`.bynq.bondhu.yantra.OpsSnapshot
import `in`.bynq.bondhu.yantra.PolicyHold
import `in`.bynq.bondhu.yantra.YantraException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class OpsUi(
    val ops: OpsSnapshot? = null,
    val opsLive: Boolean = false,
    val opsError: String? = null,
    val holds: List<PolicyHold> = emptyList(),
    val loadingHolds: Boolean = false,
    val busyHoldId: String? = null,
    val message: String? = null
)

class OpsViewModel(app: Application) : AndroidViewModel(app) {

    private val api = (app as BondhuApp).api
    private val _ui = MutableStateFlow(OpsUi())
    val ui: StateFlow<OpsUi> = _ui

    /**
     * The one-time approval token. Kept ONLY in this in-memory flow, never in [OpsUi] (which may be
     * printed by tools), never logged, never saved. Cleared on dismiss and in onCleared.
     */
    private val _approvalToken = MutableStateFlow<String?>(null)
    val approvalToken: StateFlow<String?> = _approvalToken

    private var opsJob: Job? = null

    /** Called while the Ops tab is visible (STARTED). Reconnects every 5 s after an error. */
    fun startOps() {
        if (opsJob?.isActive == true) return
        opsJob = viewModelScope.launch {
            while (isActive) {
                try {
                    api.opsStream().collect { snap -> _ui.update { it.copy(ops = snap, opsLive = true, opsError = null) } }
                    _ui.update { it.copy(opsLive = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _ui.update { it.copy(opsLive = false, opsError = (e as? YantraException)?.message ?: "Ops stream lost") }
                }
                delay(5_000)
            }
        }
    }

    fun stopOps() {
        opsJob?.cancel()
        opsJob = null
        _ui.update { it.copy(opsLive = false) }
    }

    fun refreshHolds() {
        if (_ui.value.loadingHolds) return
        _ui.update { it.copy(loadingHolds = true, message = null) }
        viewModelScope.launch {
            try {
                val holds = api.holds()
                _ui.update { it.copy(holds = holds, loadingHolds = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(loadingHolds = false, message = errorText(e)) }
            }
        }
    }

    fun approve(id: String) = act(id) {
        val token = api.approveHold(id)
        _approvalToken.value = token
        _ui.update { s -> s.copy(holds = s.holds.filterNot { it.id == id }, message = "Approved.") }
    }

    fun reject(id: String) = act(id) {
        api.rejectHold(id)
        _ui.update { s -> s.copy(holds = s.holds.filterNot { it.id == id }, message = "Rejected.") }
    }

    private fun act(id: String, block: suspend () -> Unit) {
        if (_ui.value.busyHoldId != null) return
        _ui.update { it.copy(busyHoldId = id, message = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(message = errorText(e)) }
            } finally {
                _ui.update { it.copy(busyHoldId = null) }
            }
        }
    }

    fun dismissToken() {
        _approvalToken.value = null
    }

    private fun errorText(e: Exception) = (e as? YantraException)?.message ?: "Request failed."

    override fun onCleared() {
        _approvalToken.value = null
        super.onCleared()
    }
}
