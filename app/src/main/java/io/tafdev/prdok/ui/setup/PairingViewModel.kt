package io.tafdev.prdok.ui.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.tafdev.prdok.data.model.Credentials
import io.tafdev.prdok.data.pairing.ClipboardText
import io.tafdev.prdok.data.pairing.PairingClipboard
import io.tafdev.prdok.data.pairing.PairingInput
import io.tafdev.prdok.data.pairing.PairingManager
import io.tafdev.prdok.data.pairing.PairingRequest
import io.tafdev.prdok.data.pairing.PairingResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Why the user could not pair. Kept as a type (not a string) so the ViewModel stays
 * free of Android resources; the screen maps each case to a localized message.
 */
sealed class PairingError {
    data object MissingFields : PairingError()
    data object InvalidLink : PairingError()
    data object InvalidQr : PairingError()

    /** The clipboard held no text, or text that is not a pairing key. */
    data object KeyNotRecognised : PairingError()
    data class Server(val message: String) : PairingError()
}

data class PairingUiState(
    val isLoading: Boolean = false,
    val error: PairingError? = null,
)

class PairingViewModel(
    private val pairingManager: PairingManager,
    private val clipboard: PairingClipboard,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PairingUiState())
    val uiState: StateFlow<PairingUiState> = _uiState.asStateFlow()

    fun pairWithCredentials(id: String, ids: String, provoz: String) {
        val credentials = PairingInput.fromTyped(id, ids, provoz)
        if (credentials == null) {
            _uiState.update { it.copy(error = PairingError.MissingFields) }
            return
        }
        pair(credentials)
    }

    fun pairWithLink(link: String) {
        val credentials = PairingInput.parse(link)
        if (credentials == null) {
            _uiState.update { it.copy(error = PairingError.InvalidLink) }
            return
        }
        pair(credentials)
    }

    /** A scanned code; only the QR format counts here, a link encoded as QR does not. */
    fun pairWithQr(payload: String) {
        val credentials = PairingInput.fromQr(payload)
        if (credentials == null) {
            _uiState.update { it.copy(error = PairingError.InvalidQr) }
            return
        }
        pair(credentials)
    }

    /**
     * Pairs with a key the user copied on the employee site. Call only from a tap on a button
     * that asks for it: this is the one place the clipboard is read.
     *
     * Returns false when the clipboard holds no pairing key. Nothing is reported then, because
     * what that means depends on the button that was tapped.
     */
    fun pairWithClipboard(): Boolean {
        if (_uiState.value.isLoading) return true
        val clip = clipboard.read() ?: return false
        val request = PairingInput.fromPastedKey(clip.text) ?: return false
        pair(request, usedClip = clip)
        return true
    }

    fun reportKeyNotRecognised() {
        _uiState.update { it.copy(error = PairingError.KeyNotRecognised) }
    }

    fun dismissError() {
        _uiState.update { it.copy(error = null) }
    }

    private fun pair(credentials: Credentials) = pair(PairingRequest.WithCredentials(credentials))

    /** [usedClip] is the clipboard text the key came from; it is removed once the key is used up. */
    private fun pair(request: PairingRequest, usedClip: ClipboardText? = null) {
        if (_uiState.value.isLoading) return
        // Busy before the request starts: a key's one-time code is spent by the first attempt,
        // so a second one in flight would only fail confusingly.
        _uiState.value = PairingUiState(isLoading = true)
        viewModelScope.launch {
            val startedAt = System.currentTimeMillis()
            val result = pairingManager.pair(request)
            if (result == PairingResult.Success && usedClip != null) clipboard.clearIfUnchanged(usedClip)

            // Minimum spinner duration so fast networks don't produce a flicker.
            val elapsed = System.currentTimeMillis() - startedAt
            if (elapsed < MIN_SPINNER_MS) delay(MIN_SPINNER_MS - elapsed)

            _uiState.value = when (result) {
                // On success there's nothing to show: the root screen observes the
                // PairingStore and switches to the main UI on its own.
                PairingResult.Success -> PairingUiState()
                is PairingResult.Failure -> PairingUiState(error = PairingError.Server(result.message))
            }
        }
    }

    private companion object {
        const val MIN_SPINNER_MS = 600L
    }
}
