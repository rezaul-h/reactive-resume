package me.rxresu.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private val Context.authDataStore by preferencesDataStore(name = "native_auth")

interface AuthStorage {
    suspend fun get(name: String): String?

    suspend fun put(name: String, value: String?)
}

/** Every value encrypted; key name authenticated as AAD prevents swapping account records. */
class SecureStorage(context: Context) : AuthStorage {
    private val store = context.applicationContext.authDataStore

    @Synchronized
    private fun key(): SecretKey {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey("rr.auth.aes.v1", null) as? SecretKey)?.let {
            return it
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            "rr.auth.aes.v1",
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
            }
            .generateKey()
    }

    override suspend fun get(name: String): String? =
        withContext(Dispatchers.IO) {
            val encrypted =
                store.data.first()[stringPreferencesKey(name)] ?: return@withContext null
            val bytes = Base64.getDecoder().decode(encrypted)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            cipher.updateAAD(name.toByteArray())
            cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
        }

    override suspend fun put(name: String, value: String?) =
        withContext(Dispatchers.IO) {
            val encrypted = value?.let {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key())
                cipher.updateAAD(name.toByteArray())
                Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(it.toByteArray()))
            }
            store.edit { prefs ->
                val pref = stringPreferencesKey(name)
                if (encrypted == null) prefs.remove(pref) else prefs[pref] = encrypted
            }
            Unit
        }
}
