package io.tafdev.prdok.data.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Persists the [AccountState]. An interface so that the logic on top of it can be
 * unit-tested with an in-memory fake.
 */
interface AccountStateStore {
    /** Emits the stored state, [AccountState.EMPTY] when nothing is stored. Re-emits on every change. */
    val state: Flow<AccountState>

    suspend fun apply(update: AccountUpdate)

    /** Run on unpair and before a new pairing, so nobody inherits the previous person's links. */
    suspend fun clear()
}

private val Context.accountDataStore: DataStore<Preferences> by preferencesDataStore(name = "account")

/**
 * DataStore with every value encrypted by a key that never leaves the Android Keystore, because
 * the Online vrchní URL and `lidids` open those accounts by themselves.
 *
 * A value that no longer decrypts (for example data restored from a backup onto a new device,
 * where the key does not exist) reads as not stored; the next refresh fills it in again.
 */
class EncryptedAccountStateStore(context: Context) : AccountStateStore {

    private val dataStore = context.applicationContext.accountDataStore
    private val cipher = KeystoreCipher(KEY_ALIAS)

    override val state: Flow<AccountState> = dataStore.data.map { prefs ->
        val url = prefs.decrypted(ONLINE_VRCHNI_URL)
        val lidid = prefs.decrypted(LIDID)
        val lidids = prefs.decrypted(LIDIDS)
        AccountState(
            onlineVrchni = url
                ?.takeIf { AccountUpdate.isOpenableUrl(it) }
                ?.let { OnlineVrchniLink(it, prefs.decrypted(ONLINE_VRCHNI_JMENO)) },
            brana = if (!lidid.isNullOrEmpty() && !lidids.isNullOrEmpty()) BranaCredentials(lidid, lidids) else null,
        )
    }

    override suspend fun apply(update: AccountUpdate) {
        if (update == AccountUpdate.NONE) return
        dataStore.edit { prefs ->
            (update.onlineVrchni as? Change.Set)?.let { change ->
                prefs.putEncrypted(ONLINE_VRCHNI_URL, change.value?.url)
                prefs.putEncrypted(ONLINE_VRCHNI_JMENO, change.value?.jmeno)
            }
            (update.brana as? Change.Set)?.let { change ->
                prefs.putEncrypted(LIDID, change.value?.lidid)
                prefs.putEncrypted(LIDIDS, change.value?.lidids)
            }
        }
    }

    override suspend fun clear() {
        dataStore.edit { it.clear() }
    }

    private fun Preferences.decrypted(key: Preferences.Key<String>): String? =
        this[key]?.let(cipher::decrypt)

    /** A null value is written as a removal, so "not eligible" never reads back as a stored record. */
    private fun MutablePreferences.putEncrypted(key: Preferences.Key<String>, value: String?) {
        if (value.isNullOrEmpty()) remove(key) else this[key] = cipher.encrypt(value)
    }

    private companion object {
        const val KEY_ALIAS = "prdok.account"
        val ONLINE_VRCHNI_URL = stringPreferencesKey("onlinevrchni.url")
        val ONLINE_VRCHNI_JMENO = stringPreferencesKey("onlinevrchni.jmeno")
        val LIDID = stringPreferencesKey("brana.lidid")
        val LIDIDS = stringPreferencesKey("brana.lidids")
    }
}

/** AES-GCM with a Keystore key created on first use. Output is `base64(iv):base64(ciphertext)`. */
private class KeystoreCipher(private val alias: String) {

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return encode(cipher.iv) + SEPARATOR + encode(sealed)
    }

    fun decrypt(stored: String): String? = runCatching {
        val (iv, sealed) = stored.split(SEPARATOR, limit = 2).also { require(it.size == 2) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, existingKey() ?: return null, GCMParameterSpec(TAG_BITS, decode(iv)))
        String(cipher.doFinal(decode(sealed)), Charsets.UTF_8)
    }.getOrNull()

    private fun keyStore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun existingKey(): SecretKey? = keyStore().getKey(alias, null) as? SecretKey

    @Synchronized
    private fun key(): SecretKey = existingKey() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        .apply {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }
        .generateKey()

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(text: String) = Base64.decode(text, Base64.NO_WRAP)

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val SEPARATOR = ":"
    }
}
