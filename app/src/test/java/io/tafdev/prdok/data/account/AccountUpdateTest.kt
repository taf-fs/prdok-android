package io.tafdev.prdok.data.account

import io.tafdev.prdok.data.api.ApiEnvelope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountUpdateTest {

    private val link = OnlineVrchniLink("https://vrchni.example/vrchni.php?id=12&auth=a1", "nick")
    private val manager = BranaCredentials("5", "lid-secret")
    private val stored = AccountState(onlineVrchni = link, brana = manager)

    private fun update(json: String) = AccountUpdate.from(ApiEnvelope.parse(json))

    // -- Online vrchní -------------------------------------------------------

    @Test
    fun `a valid object is saved with url and jmeno`() {
        val u = update("""{"ulozsi":[],"err":[],"onlinevrchni":{"url":"https://v.example/vrchni.php?id=1&auth=x","id":1,"jmeno":" Pepa "}}""")
        assertEquals(
            OnlineVrchniLink("https://v.example/vrchni.php?id=1&auth=x", "Pepa"),
            AccountState.EMPTY.applying(u).onlineVrchni,
        )
    }

    @Test
    fun `json null deletes the stored link`() {
        val u = update("""{"ulozsi":[],"err":[],"onlinevrchni":null}""")
        assertEquals(null, stored.applying(u).onlineVrchni)
    }

    @Test
    fun `a missing key keeps the stored link`() {
        val u = update("""{"ulozsi":[],"err":[]}""")
        assertEquals(link, stored.applying(u).onlineVrchni)
    }

    @Test
    fun `an object with an unusable url keeps the stored link`() {
        listOf(
            """{"url":"http://v.example/vrchni.php?id=1&auth=x"}""",
            """{"url":"javascript:alert(1)"}""",
            """{"url":""}""",
            """{"url":null}""",
            """{"url":42}""",
            """{"id":1}""",
            "\"https://v.example/\"",
        ).forEach { obj ->
            val u = update("""{"ulozsi":[],"err":[],"onlinevrchni":$obj}""")
            assertEquals(obj, link, stored.applying(u).onlineVrchni)
        }
    }

    @Test
    fun `the url is not checked beyond https and a host`() {
        assertTrue(AccountUpdate.isOpenableUrl("https://elsewhere.example/any/path?whatever=1"))
        assertFalse(AccountUpdate.isOpenableUrl("ftp://v.example/"))
        assertFalse(AccountUpdate.isOpenableUrl("vrchni.example/vrchni.php"))
    }

    @Test
    fun `onlinevrchni inside ulozsi is ignored`() {
        val u = update("""{"ulozsi":{"onlinevrchni":null},"err":[]}""")
        assertEquals(link, stored.applying(u).onlineVrchni)
    }

    // -- Brána ---------------------------------------------------------------

    @Test
    fun `lidid and lidids both set make the user eligible`() {
        val u = update("""{"ulozsi":{"lidid":"9","lidids":"abc","lidauths":"id=9&ids=abc"},"err":[]}""")
        assertEquals(BranaCredentials("9", "abc"), AccountState.EMPTY.applying(u).brana)
    }

    @Test
    fun `a numeric lidid is read as text`() {
        val u = update("""{"ulozsi":{"lidid":9,"lidids":"abc"},"err":[]}""")
        assertEquals(BranaCredentials("9", "abc"), AccountState.EMPTY.applying(u).brana)
    }

    @Test
    fun `empty lid fields remove eligibility even when lidauths holds the generic account`() {
        val u = update("""{"ulozsi":{"lidid":"","lidids":"","lidauths":"id=1&ids=generic"},"err":[]}""")
        assertEquals(null, stored.applying(u).brana)
    }

    @Test
    fun `null lid fields remove eligibility`() {
        val u = update("""{"ulozsi":{"lidid":null,"lidids":null},"err":[]}""")
        assertEquals(null, stored.applying(u).brana)
    }

    @Test
    fun `only one of the two set is not eligible`() {
        val u = update("""{"ulozsi":{"lidid":"9","lidids":""},"err":[]}""")
        assertEquals(null, stored.applying(u).brana)
    }

    @Test
    fun `ulozsi without lidid keeps the stored credentials`() {
        assertEquals(manager, stored.applying(update("""{"ulozsi":[],"err":[]}""")).brana)
        assertEquals(manager, stored.applying(update("""{"ulozsi":{"email":"x"},"err":[]}""")).brana)
    }

    @Test
    fun `secrets do not show in toString`() {
        assertFalse(link.toString().contains("auth"))
        assertFalse(manager.toString().contains("lid-secret"))
    }
}
