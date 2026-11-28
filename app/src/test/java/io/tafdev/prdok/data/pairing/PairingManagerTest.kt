package io.tafdev.prdok.data.pairing

import io.tafdev.prdok.data.account.AccountState
import io.tafdev.prdok.data.account.BranaCredentials
import io.tafdev.prdok.data.account.FakeAccountStateStore
import io.tafdev.prdok.data.account.OnlineVrchniLink
import io.tafdev.prdok.data.api.PrdokApi
import io.tafdev.prdok.data.model.Credentials
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PairingManagerTest {

    private lateinit var server: MockWebServer
    private lateinit var store: FakePairingStore
    private lateinit var accountStore: FakeAccountStateStore
    private lateinit var manager: PairingManager
    private var purgeCount = 0

    private val typed = Credentials(id = "42", ids = "typed-secret", provoz = "testprovoz")

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = FakePairingStore()
        accountStore = FakeAccountStateStore()
        manager = PairingManager(
            api = PrdokApi(server.url("/").toString().trimEnd('/')),
            store = store,
            pairingInitKey = "INIT-KEY",
            accountStore = accountStore,
            purgeCaches = { purgeCount++ },
        )
    }

    @After
    fun tearDown() = server.shutdown()

    private fun enqueue(json: String) = server.enqueue(MockResponse().setBody(json))

    private val initResponse =
        """{"ulozsi":{"klic":"7abc","lidauths":"id=1&ids=x"},"pak":["init"],"err":["Nove nainstalovana aplikace.","nerozpoznán zaměstnanec."]}"""

    @Test
    fun `happy path persists server-resolved credentials`() = runBlocking {
        enqueue(initResponse)
        enqueue("""{"ulozsi":{"zamid":"99","zamids":"server-secret","provoz":"testprovoz","lidauths":"id=7&ids=q"},"err":["propojeno"]}""")

        assertEquals(PairingResult.Success, manager.pair(typed))

        // note: id/ids come from the server, NOT from what was typed
        assertEquals(
            Pairing(klic = "7abc", id = "99", ids = "server-secret", provoz = "testprovoz", skladnik = "id=7&ids=q"),
            store.state.value,
        )
    }

    @Test
    fun `handshake sends the init key first and the issued key second`() = runBlocking {
        enqueue(initResponse)
        enqueue("""{"ulozsi":{"zamid":"99","zamids":"s"},"err":[]}""")
        manager.pair(typed)

        val step1 = server.takeRequest().body.readUtf8()
        assertTrue(step1.contains("klic=INIT-KEY"))
        assertTrue(step1.contains("akce=init"))
        assertTrue(step1.contains("provoz=testprovoz"))

        val step2 = java.net.URLDecoder.decode(server.takeRequest().body.readUtf8(), "UTF-8")
        assertTrue(step2.contains("klic=7abc"))
        assertTrue(step2.contains("akce=propojit_klicem"))
        assertTrue(step2.contains("parametr=zapp|7abc|testprovoz_zamestnanci|42|typed-secret|testprovoz"))
    }

    @Test
    fun `the employee table in parametr is derived from the facility`() = runBlocking {
        enqueue(initResponse)
        enqueue("""{"ulozsi":{"zamid":"99","zamids":"s"},"err":[]}""")
        manager.pair(Credentials(id = "7", ids = "tok", provoz = "jinyprovoz"))

        server.takeRequest() // step 1
        val step2 = java.net.URLDecoder.decode(server.takeRequest().body.readUtf8(), "UTF-8")
        assertTrue(step2.contains("parametr=zapp|7abc|jinyprovoz_zamestnanci|7|tok|jinyprovoz"))
    }

    @Test
    fun `provoz falls back to typed value and skladnik is null when server omits them`() = runBlocking {
        enqueue(initResponse)
        enqueue("""{"ulozsi":{"zamid":"99","zamids":"s","provoz":"","lidauths":""},"err":[]}""")
        manager.pair(typed)

        assertEquals("testprovoz", store.state.value?.provoz)
        assertNull(store.state.value?.skladnik)
    }

    @Test
    fun `wrong credentials come back as failure with the server message and no state`() = runBlocking {
        enqueue(initResponse)
        enqueue("""{"ulozsi":[],"err":["nenalezen zaměstnanec s tímto id a ids."]}""")

        val result = manager.pair(typed)
        assertEquals(PairingResult.Failure("nenalezen zaměstnanec s tímto id a ids."), result)
        assertNull(store.state.value)
    }

    @Test
    fun `init without a key is a failure and no state`() = runBlocking {
        enqueue("""{"ulozsi":[],"err":[]}""")
        val result = manager.pair(typed)
        assertTrue(result is PairingResult.Failure)
        assertNull(store.state.value)
        assertEquals(1, server.requestCount) // step 2 never attempted
    }

    @Test
    fun `network failure is a failure not a crash`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(manager.pair(typed) is PairingResult.Failure)
        assertNull(store.state.value)
    }

    @Test
    fun `unpair calls the server then clears the store`() = runBlocking {
        store.state.value = Pairing("7abc", "99", "s", "testprovoz", null)
        enqueue("""{"ulozsi":[],"err":["Aplikace odpárována."]}""")

        manager.unpair()

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("akce=odparovat"))
        assertTrue(body.contains("klic=7abc"))
        assertNull(store.state.value)
    }

    @Test
    fun `unpair keeps local state when the server call fails`() {
        val existing = Pairing("7abc", "99", "s", "testprovoz", null)
        store.state.value = existing
        server.enqueue(MockResponse().setResponseCode(500))

        val thrown = runCatching { runBlocking { manager.unpair() } }.exceptionOrNull()
        assertTrue(thrown is io.tafdev.prdok.data.api.PrdokApiException)
        assertEquals(existing, store.state.value)
    }

    @Test
    fun `caches are purged on successful pairing and on unpair, not on failure`() = runBlocking {
        enqueue(initResponse)
        enqueue("""{"ulozsi":[],"err":["nenalezen zaměstnanec."]}""")
        manager.pair(typed)
        assertEquals(0, purgeCount)

        enqueue(initResponse)
        enqueue("""{"ulozsi":{"zamid":"99","zamids":"s"},"err":[]}""")
        manager.pair(typed)
        assertEquals(1, purgeCount)

        enqueue("""{"ulozsi":[],"err":["Aplikace odpárována."]}""")
        manager.unpair()
        assertEquals(2, purgeCount)
    }

    // -- pasted pairing key --------------------------------------------------

    private val pastedKey = "zapp|klic|cp_zamestnanci|0|one-time-code|cp"

    @Test
    fun `a pasted key is forwarded verbatim with provoz from part six`() = runBlocking {
        enqueue(initResponse)
        enqueue("""{"ulozsi":{"zamid":"99","zamids":"s"},"err":[]}""")

        val request = PairingInput.fromPastedKey("  $pastedKey\n")!!
        assertEquals(PairingResult.Success, manager.pair(request))

        val step1 = server.takeRequest().body.readUtf8()
        assertTrue(step1.contains("akce=init"))
        assertTrue(step1.contains("provoz=cp"))
        val step2 = java.net.URLDecoder.decode(server.takeRequest().body.readUtf8(), "UTF-8")
        assertTrue(step2.contains("klic=7abc"))
        assertTrue(step2.contains("akce=propojit_klicem"))
        assertTrue(step2.contains("parametr=$pastedKey&"))
        assertEquals("cp", store.state.value?.provoz)
    }

    @Test
    fun `an already used key fails with the server text`() = runBlocking {
        enqueue(initResponse)
        enqueue("""{"ulozsi":[],"err":["Propojovací kód byl již použit."]}""")
        val result = manager.pair(PairingInput.fromPastedKey(pastedKey)!!)
        assertEquals(PairingResult.Failure("Propojovací kód byl již použit."), result)
        assertNull(store.state.value)
    }

    @Test
    fun `pairing replaces the previous person's account links with the new ones`() = runBlocking {
        accountStore.current.value = AccountState(
            onlineVrchni = OnlineVrchniLink("https://v.example/old", null),
            brana = BranaCredentials("1", "old"),
        )
        enqueue(initResponse)
        enqueue("""{"ulozsi":{"zamid":"99","zamids":"s","lidid":"","lidids":""},"err":[],"onlinevrchni":{"url":"https://v.example/new","id":3,"jmeno":"N"}}""")
        manager.pair(typed)

        assertEquals(
            AccountState(onlineVrchni = OnlineVrchniLink("https://v.example/new", "N"), brana = null),
            accountStore.current.value,
        )
    }

    @Test
    fun `pairing without account fields in the response leaves no old links behind`() = runBlocking {
        accountStore.current.value = AccountState(brana = BranaCredentials("1", "old"))
        enqueue(initResponse)
        enqueue("""{"ulozsi":{"zamid":"99","zamids":"s"},"err":[]}""")
        manager.pair(typed)
        assertEquals(AccountState.EMPTY, accountStore.current.value)
    }

    @Test
    fun `a failed pairing keeps the account links`() = runBlocking {
        val existing = AccountState(brana = BranaCredentials("1", "kept"))
        accountStore.current.value = existing
        enqueue(initResponse)
        enqueue("""{"ulozsi":[],"err":["nenalezen zaměstnanec."]}""")
        manager.pair(typed)
        assertEquals(existing, accountStore.current.value)
    }

    @Test
    fun `unpair clears the account links`() = runBlocking {
        store.state.value = Pairing("7abc", "99", "s", "testprovoz", "id=1&ids=x")
        accountStore.current.value = AccountState(brana = BranaCredentials("1", "x"))
        enqueue("""{"ulozsi":[],"err":["Aplikace odpárována."]}""")
        manager.unpair()
        assertEquals(AccountState.EMPTY, accountStore.current.value)
    }
}
