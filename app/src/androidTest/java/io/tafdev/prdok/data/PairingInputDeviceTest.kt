package io.tafdev.prdok.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.tafdev.prdok.data.pairing.PairingInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Runs on a device because its regex engine is stricter than the desktop JVM's. */
@RunWith(AndroidJUnit4::class)
class PairingInputDeviceTest {

    @Test
    fun pastedKeyIsValidated() {
        val key = "zapp|klic|cp_zamestnanci|0|code|cp"
        assertEquals("cp", PairingInput.fromPastedKey(" $key\n")?.provoz)
        assertNull(PairingInput.fromPastedKey("zapp|par|code"))
        assertNull(PairingInput.fromPastedKey("zapp|klic|cp_zamestnanci|0|co de|cp"))
        assertNull(PairingInput.fromPastedKey("zapp|klic|cp_zamestnanci|0|co de|cp"))
        assertNull(PairingInput.fromPastedKey("an ordinary sentence"))
    }
}
