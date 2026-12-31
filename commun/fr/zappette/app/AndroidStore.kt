package fr.zappette.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import fr.zappette.core.Store
import java.io.File
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Private preferences. Secrets (API key, MCP token, TLS key) are encrypted with a key kept in the Android Keystore. */
class AndroidStore(context: Context) : Store {
    private val blobs = File(context.filesDir, "blobs")
    private val prefs = context.getSharedPreferences("zappette", Context.MODE_PRIVATE)

    override fun get(key: String): String? = prefs.getString(key, null)
    override fun put(key: String, value: String?) = prefs.edit().putString(key, value).apply()

    /** Secrets already decrypted. The state is read again at each news from the TV, and the Android Keystore sometimes fails when asked too often. */
    private val opened = ConcurrentHashMap<String, Pair<String, String>>()

    override fun getSecret(key: String): String? {
        val stored = prefs.getString("secret.$key", null) ?: return null
        opened[key]?.let { (source, value) -> if (source == stored) return value }
        return (decrypt(stored) ?: decrypt(stored))?.also { opened[key] = stored to it }
    }

    private fun decrypt(stored: String): String? {
        return try {
            val data = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, IV_SIZE))
            String(cipher.doFinal(data, IV_SIZE, data.size - IV_SIZE), Charsets.UTF_8)
        } catch (_: Exception) {
            null // Keystore key lost: the secret must be entered again.
        }
    }

    override fun putSecret(key: String, value: String?) {
        if (value == null) return prefs.edit().remove("secret.$key").apply()
        val data = try { encrypt(value) } catch (_: Exception) { encrypt(value) } // the Keystore often succeeds on the second try
        prefs.edit().putString("secret.$key", Base64.encodeToString(data, Base64.NO_WRAP)).apply()
    }

    private fun encrypt(value: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
    }

    override fun getBlob(key: String): ByteArray? = File(blobs, key).takeIf { it.isFile }?.readBytes()

    override fun putBlob(key: String, value: ByteArray?) {
        val file = File(blobs, key)
        if (value == null) file.delete() else { blobs.mkdirs(); file.writeBytes(value) }
    }

    @Synchronized
    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "zappette"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}
