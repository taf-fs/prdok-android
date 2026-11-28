package io.tafdev.prdok.data.account

import io.tafdev.prdok.data.api.PrdokApi
import io.tafdev.prdok.data.api.PrdokApiException
import io.tafdev.prdok.data.pairing.PairingStore
import kotlinx.coroutines.flow.first

/**
 * Keeps the account links current after pairing. Run on launch and on every return to the
 * foreground, so an account granted on the server shows up without re-pairing.
 */
class AccountRefresher(
    private val api: PrdokApi,
    private val pairingStore: PairingStore,
    private val accountStore: AccountStateStore,
) {
    /** Does nothing while unpaired. A failed request keeps what is stored. */
    suspend fun refresh() {
        val pairing = pairingStore.pairing.first() ?: return
        val update = try {
            api.fetchAccountState(pairing.klic, pairing.provoz)
        } catch (_: PrdokApiException) {
            return
        }
        // An unpair or re-pair while the request ran already reset the state; don't write the old one back.
        if (pairingStore.pairing.first()?.klic != pairing.klic) return
        accountStore.apply(update)
    }
}
