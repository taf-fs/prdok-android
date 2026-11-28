package io.tafdev.prdok.data.pairing

import io.tafdev.prdok.data.model.Credentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingInputTest {

    private val expected = Credentials(id = "42", ids = "s3cr3t", provoz = "testprovoz")

    // -- QR ------------------------------------------------------------------

    @Test
    fun `qr payload with six parts parses`() {
        assertEquals(expected, PairingInput.fromQr("zapp|klic|testprovoz_zamestnanci|42|s3cr3t|testprovoz"))
    }

    @Test
    fun `qr payload works for any facility, the table name is not hardcoded`() {
        assertEquals(
            Credentials(id = "7", ids = "tok", provoz = "jinyprovoz"),
            PairingInput.fromQr("zapp|klic|jinyprovoz_zamestnanci|7|tok|jinyprovoz"),
        )
    }

    @Test
    fun `qr payload with wrong part count is rejected`() {
        assertNull(PairingInput.fromQr("zapp|klic|testprovoz_zamestnanci|42|s3cr3t"))
        assertNull(PairingInput.fromQr("zapp|klic|testprovoz_zamestnanci|42|s3cr3t|testprovoz|extra"))
        assertNull(PairingInput.fromQr(""))
    }

    @Test
    fun `qr payload with an empty part is rejected`() {
        assertNull(PairingInput.fromQr("zapp|klic|testprovoz_zamestnanci||s3cr3t|testprovoz"))
    }

    // -- link ----------------------------------------------------------------

    @Test
    fun `link with all three params parses regardless of order or extra params`() {
        assertEquals(
            expected,
            PairingInput.fromLink("https://example.com/nasi/zamestnanci.php?provoz=testprovoz&foo=bar&ids=s3cr3t&id=42"),
        )
    }

    @Test
    fun `link values are url-decoded`() {
        assertEquals(
            Credentials("42", "a b+c", "testprovoz"),
            PairingInput.fromLink("https://x.y/p?id=42&ids=a%20b%2Bc&provoz=testprovoz"),
        )
    }

    @Test
    fun `link missing a param is rejected`() {
        assertNull(PairingInput.fromLink("https://example.com/p?id=42&ids=s3cr3t"))
        assertNull(PairingInput.fromLink("https://example.com/p?id=42&ids=&provoz=testprovoz"))
        assertNull(PairingInput.fromLink("https://example.com/p"))
        assertNull(PairingInput.fromLink("not a link at all"))
    }

    // -- typed ---------------------------------------------------------------

    @Test
    fun `typed values are trimmed`() {
        assertEquals(expected, PairingInput.fromTyped("  42 ", "s3cr3t\n", " testprovoz"))
    }

    @Test
    fun `typed values must all be non-empty`() {
        assertNull(PairingInput.fromTyped("42", "   ", "testprovoz"))
        assertNull(PairingInput.fromTyped("", "s3cr3t", "testprovoz"))
    }

    // -- auto-detect ---------------------------------------------------------

    @Test
    fun `parse detects qr then link`() {
        assertEquals(expected, PairingInput.parse("zapp|klic|testprovoz_zamestnanci|42|s3cr3t|testprovoz"))
        assertEquals(expected, PairingInput.parse("https://x.y/p?id=42&ids=s3cr3t&provoz=testprovoz"))
        assertNull(PairingInput.parse("garbage"))
    }

    // -- pasted pairing key --------------------------------------------------

    @Test
    fun `a six part key is accepted verbatim with provoz from part six`() {
        val key = "zapp|klic|cp_zamestnanci|1|a1B2c3|cp"
        assertEquals(PairingRequest.WithKey(key, "cp"), PairingInput.fromPastedKey(key))
    }

    @Test
    fun `surrounding whitespace and newlines are trimmed`() {
        val key = "zapp|klic|cp_zamestnanci|0|code|cp"
        assertEquals(key, PairingInput.fromPastedKey(" \n$key\r\n ")?.payload)
    }

    @Test
    fun `anything but the whole six part key is rejected`() {
        listOf(
            "",
            "   ",
            "zapp|par|code",
            "zapp|klic|cp_zamestnanci|0|code",
            "zapp|klic|cp_zamestnanci|0|code|cp|extra",
            "zapp|klic|cp_zamestnanci||code|cp",
            "zapp|klic|cp_zamestnanci|0|co de|cp",
            "zapp|klic|cp_zamestnanci|0|co\u00a0de|cp",
            "zapp|klic|cp_zamestnanci|0|code|cp|",
            "nope|klic|cp_zamestnanci|0|code|cp",
            "Here is my key: zapp|klic|cp_zamestnanci|0|code|cp",
            "https://example.com/?id=1&ids=2&provoz=cp",
        ).forEach { text -> assertNull(text, PairingInput.fromPastedKey(text)) }
    }

    @Test
    fun `a key longer than 256 characters is rejected`() {
        val prefix = "zapp|klic|cp_zamestnanci|0|"
        val fits = prefix + "c".repeat(256 - prefix.length - 3) + "|cp"
        assertEquals(256, fits.length)
        assertEquals(fits, PairingInput.fromPastedKey(fits)?.payload)
        assertNull(PairingInput.fromPastedKey(prefix + "c".repeat(256 - prefix.length - 2) + "|cp"))
    }

    @Test
    fun `the payload does not show in toString`() {
        val request = PairingInput.fromPastedKey("zapp|klic|cp_zamestnanci|0|secretcode|cp")!!
        assertTrue(!request.toString().contains("secretcode"))
    }
}
