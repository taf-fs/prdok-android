package io.tafdev.prdok.ui.setup

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.tafdev.prdok.R
import io.tafdev.prdok.data.pairing.PairingClipboard
import io.tafdev.prdok.data.pairing.PairingManager

private enum class SetupStep { LANDING, CREDENTIALS, QR_SCANNER }

/**
 * The unpaired part of the app: the landing screen, then either the credentials form or the
 * QR scanner. Three screens one step deep still don't justify a navigation library.
 */
@Composable
fun SetupFlow(
    pairingManager: PairingManager,
    clipboard: PairingClipboard,
    modifier: Modifier = Modifier,
) {
    // An enum is saveable as it is, so the open step survives rotation.
    var step by rememberSaveable { mutableStateOf(SetupStep.LANDING) }

    // viewModel() scopes the instance to the Activity, so it survives rotation while an
    // in-flight pairing keeps running. Every step gets the same instance.
    val viewModel: PairingViewModel = viewModel { PairingViewModel(pairingManager, clipboard) }

    if (step == SetupStep.LANDING) {
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        SetupScreen(
            // Connect either pairs with a key copied on the employee site or opens the form
            // with the other ways in. Without a key there is nothing to tell the user first.
            onConnect = { if (!viewModel.pairWithClipboard()) step = SetupStep.CREDENTIALS },
            onConnectWithQr = { step = SetupStep.QR_SCANNER },
            isConnecting = uiState.isLoading,
            modifier = modifier,
        )
        // An error here means the server refused the copied key. Dismissing it opens the form.
        uiState.error?.let { error ->
            val toCredentials = {
                viewModel.dismissError()
                step = SetupStep.CREDENTIALS
            }
            AlertDialog(
                onDismissRequest = toCredentials,
                text = { Text(pairingErrorMessage(error)) },
                confirmButton = {
                    TextButton(onClick = toCredentials) { Text(stringResource(R.string.ok)) }
                },
            )
        }
        return
    }

    val back = {
        // An error belongs to the screen that caused it, not to the next one opened.
        viewModel.dismissError()
        step = SetupStep.LANDING
    }
    BackHandler(onBack = back)

    when (step) {
        SetupStep.CREDENTIALS -> CredentialsScreen(viewModel = viewModel, onBack = back, modifier = modifier)
        SetupStep.QR_SCANNER -> QrScannerScreen(viewModel = viewModel, onClose = back, modifier = modifier)
        SetupStep.LANDING -> Unit
    }
}
