package io.tafdev.prdok.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.tafdev.prdok.data.account.AccountState
import io.tafdev.prdok.data.account.AccountUpdate
import io.tafdev.prdok.data.account.BranaCredentials
import io.tafdev.prdok.data.account.Change
import io.tafdev.prdok.data.account.EncryptedAccountStateStore
import io.tafdev.prdok.data.account.OnlineVrchniLink
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Keystore exists only on a device. This writes into the app's own account store and
 * clears it afterwards; a paired install gets its links back on the next foreground.
 */
@RunWith(AndroidJUnit4::class)
class AccountStateStoreDeviceTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = EncryptedAccountStateStore(context)

    private val link = OnlineVrchniLink("https://v.example/vrchni.php?id=1&auth=dummyauth", "nick")
    private val brana = BranaCredentials("5", "dummylidids")

    @Test
    fun valuesRoundTripAndAreNotStoredInPlainText() = runBlocking {
        store.apply(AccountUpdate(Change.Set(link), Change.Set(brana)))
        assertEquals(AccountState(link, brana), store.state.first())

        val onDisk = File(context.filesDir, "datastore/account.preferences_pb").readBytes()
            .toString(Charsets.ISO_8859_1)
        assertFalse(onDisk.contains("dummyauth"))
        assertFalse(onDisk.contains("dummylidids"))

        store.apply(AccountUpdate(Change.Keep, Change.Set(null)))
        assertEquals(AccountState(link, null), store.state.first())

        store.clear()
        assertEquals(AccountState.EMPTY, store.state.first())
    }
}
