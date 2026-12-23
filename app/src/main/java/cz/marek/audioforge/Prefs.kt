package cz.marek.audioforge

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

/** Nastavení. Hesla a přihlášení ke cloudům jsou zašifrované klíčem, který neopustí telefon (Android Keystore). */
class Prefs(ctx: Context) {
    val p = ctx.getSharedPreferences("audioforge", Context.MODE_PRIVATE)
    private val sec = ctx.getSharedPreferences("tajne", Context.MODE_PRIVATE)

    fun str(k: String, d: String = "") = p.getString(k, d) ?: d
    fun put(k: String, v: String) = p.edit().putString(k, v).apply()
    fun bool(k: String, d: Boolean) = p.getBoolean(k, d)
    fun put(k: String, v: Boolean) = p.edit().putBoolean(k, v).apply()
    fun int(k: String, d: Int) = p.getInt(k, d)
    fun put(k: String, v: Int) = p.edit().putInt(k, v).apply()

    fun objects(k: String): List<JSONObject> = runCatching {
        val a = JSONArray(str(k, "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }.getOrDefault(emptyList())

    fun put(k: String, l: List<JSONObject>) = put(k, JSONArray(l).toString())

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("cloudy", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("cloudy", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    @Synchronized
    fun secret(k: String, v: String?) {
        if (v == null) return sec.edit().remove(k).apply()
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        sec.edit().putString(k, Base64.encodeToString(c.iv + c.doFinal(v.toByteArray()), Base64.NO_WRAP)).apply()
    }

    @Synchronized
    fun secret(k: String): String {
        val b = Base64.decode(sec.getString(k, null) ?: return "", Base64.NO_WRAP)
        return runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
            String(c.doFinal(b, 12, b.size - 12))
        }.getOrDefault("")
    }
}
