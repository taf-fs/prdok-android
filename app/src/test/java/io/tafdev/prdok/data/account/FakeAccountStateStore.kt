package io.tafdev.prdok.data.account

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** In-memory stand-in for the encrypted store, shared by the unit tests. */
class FakeAccountStateStore(initial: AccountState = AccountState.EMPTY) : AccountStateStore {
    val current = MutableStateFlow(initial)
    override val state: Flow<AccountState> = current
    override suspend fun apply(update: AccountUpdate) { current.value = current.value.applying(update) }
    override suspend fun clear() { current.value = AccountState.EMPTY }
}
