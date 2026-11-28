package io.tafdev.prdok.data.account

import io.tafdev.prdok.data.api.PrdokApi
import io.tafdev.prdok.data.pairing.FakePairingStore
import io.tafdev.prdok.data.pairing.Pairing
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class AccountRefresherTest {

    private lateinit var server: MockWebServer
    private lateinit var pairingStore: FakePairingStore
    private lateinit var accountStore: FakeAccountStateStore
    private lateinit var refresher: AccountRefresher

    private val pairing = Pairing("7abc", "99", "s", "testprovoz", null)
    private val link = OnlineVrchniLink("https://v.example/vrchni.php?id=1&auth=x", null)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        pairingStore = FakePairingStore(pairing)
        accountStore = FakeAccountStateStore(AccountState(onlineVrchni = link))
        refresher = AccountRefresher(PrdokApi(server.url("/").toString().trimEnd('/')), pairingStore, accountStore)
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `sends akce nic with the stored key and provoz`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"ulozsi":[],"err":[]}"""))
        refresher.refresh()
        assertEquals("klic=7abc&akce=nic&parametr=&provoz=testprovoz", server.takeRequest().body.readUtf8())
    }

    @Test
    fun `applies the response`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"ulozsi":{"lidid":"5","lidids":"q"},"err":[],"onlinevrchni":null}"""))
        refresher.refresh()
        assertEquals(AccountState(onlineVrchni = null, brana = BranaCredentials("5", "q")), accountStore.current.value)
    }

    @Test
    fun `a network failure keeps what is stored`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        refresher.refresh()
        assertEquals(AccountState(onlineVrchni = link), accountStore.current.value)
    }

    @Test
    fun `does nothing while unpaired`() = runBlocking {
        pairingStore.state.value = null
        refresher.refresh()
        assertEquals(0, server.requestCount)
    }
}
