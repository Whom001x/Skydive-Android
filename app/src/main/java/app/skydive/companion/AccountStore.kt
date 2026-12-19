package app.skydive.companion

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object AccountStore {
    const val PREF = "credentials_v1"
    private const val STORE = "AndroidKeyStore"
    private const val ALIAS = "skydive_account_v1"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val IV_SIZE = 12

    private fun existing(): SecretKey? = KeyStore.getInstance(STORE).run {
        load(null)
        getKey(ALIAS, null) as? SecretKey
    }

    private fun generate(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).run {
        init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        generateKey()
    }

    fun encrypt(token: String, account: String): String {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, existing() ?: generate())
        check(cipher.iv.size == IV_SIZE)
        val clear = JSONArray().put(token).put(account).toString().toByteArray(Charsets.UTF_8)
        return try {
            Base64.encodeToString(cipher.iv + cipher.doFinal(clear), Base64.NO_WRAP)
        } finally {
            clear.fill(0)
        }
    }

    fun load(prefs: SharedPreferences): Pair<String,String>? {
        val saved = prefs.getString(PREF, null) ?: return null
        val packet = Base64.decode(saved, Base64.NO_WRAP)
        require(packet.size > IV_SIZE + 16)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, checkNotNull(existing()), GCMParameterSpec(128, packet, 0, IV_SIZE))
        val clear = cipher.doFinal(packet, IV_SIZE, packet.size - IV_SIZE)
        return try {
            val fields = JSONArray(String(clear, Charsets.UTF_8))
            fields.getString(0) to fields.getString(1)
        } finally {
            clear.fill(0)
        }
    }
}
