package io.github.sugarglance

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where the glucose comes from. */
enum class SourceKind(val id: String, val shown: String) {
    SERVER("server", "Your own server"),
    NIGHTSCOUT("nightscout", "Nightscout"),
    DEXCOM("dexcom", "Dexcom Share"),
    LIBRE("libre", "LibreLinkUp"),
    ;

    companion object {
        fun of(id: String?): SourceKind? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Everything one family sets up, sent by the desktop installer (SetupReceiver)
 * and kept on the watch, encrypted. Only the fields for [source] are used.
 *
 * - SERVER: [url] + [token] (the /bg and /watch-rules contract, see README)
 * - NIGHTSCOUT: [url] + [token] (an access token, or the API secret)
 * - DEXCOM: [username] + [password] + [region] ("us", "ous" or "jp")
 * - LIBRE: [username] (email) + [password] + [patientId] (only if the
 *   LibreLinkUp account follows more than one person)
 */
data class WatchSettings(
    val source: SourceKind? = null,
    val url: String = "",
    val token: String = "",
    val username: String = "",
    val password: String = "",
    val region: String = "us",
    val patientId: String = "",
    val people: List<Person> = emptyList(),
    val pin: String = "",
    /** Alarm rules, the same JSON as the server's /watch-rules. Blank = defaults. */
    val rulesJson: String = "",
) {
    val isSetUp: Boolean get() = source != null && pin.length >= 4

    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("source", source?.id ?: JSONObject.NULL)
        .put("url", url)
        .put("token", token)
        .put("username", username)
        .put("password", password)
        .put("region", region)
        .put("patientId", patientId)
        .put("pin", pin)
        .put("rules", if (rulesJson.isBlank()) JSONObject.NULL else JSONObject(rulesJson))
        .put(
            "people",
            JSONArray().apply {
                people.forEach { p ->
                    put(
                        JSONObject()
                            .put("label", p.label)
                            .put("number", p.number)
                            .put("names", JSONArray(p.names.toList())),
                    )
                }
            },
        )

    /** For showing back to the installer: secrets replaced by whether they're set. */
    fun toMaskedJson(): JSONObject = toJson().apply {
        put("token", if (token.isEmpty()) "" else "(set)")
        put("password", if (password.isEmpty()) "" else "(set)")
        put("pin", if (pin.isEmpty()) "" else "(set)")
    }

    companion object {
        /**
         * Parses and checks settings from the installer. Throws
         * IllegalArgumentException with a readable reason if anything is off.
         */
        fun fromJson(o: JSONObject): WatchSettings {
            val source = SourceKind.of(o.optString("source").ifEmpty { null })
                ?: throw IllegalArgumentException("source must be one of: ${SourceKind.entries.joinToString { it.id }}")
            val s = WatchSettings(
                source = source,
                url = o.optString("url").trim().trimEnd('/'),
                token = o.optString("token").trim(),
                username = o.optString("username").trim(),
                password = o.optString("password"),
                region = o.optString("region", "us").trim().lowercase(),
                patientId = o.optString("patientId").trim(),
                pin = o.optString("pin").trim(),
                rulesJson = o.optJSONObject("rules")?.toString() ?: "",
                people = o.optJSONArray("people")?.let { arr ->
                    (0 until arr.length()).map { i ->
                        val p = arr.getJSONObject(i)
                        val names = p.optJSONArray("names")
                        Person(
                            label = p.getString("label").trim(),
                            number = p.getString("number").filter(Char::isDigit),
                            names = (0 until (names?.length() ?: 0)).map { names!!.getString(it).trim() }
                                .filter(String::isNotEmpty).toSet(),
                        )
                    }
                } ?: emptyList(),
            )
            s.check()
            return s
        }
    }

    private fun check() {
        fun need(ok: Boolean, why: String) = require(ok) { why }
        when (source) {
            SourceKind.SERVER, SourceKind.NIGHTSCOUT -> {
                need(url.startsWith("https://"), "url must start with https://")
                need(token.isNotEmpty() || source == SourceKind.NIGHTSCOUT, "token is required")
            }
            SourceKind.DEXCOM -> {
                need(username.isNotEmpty() && password.isNotEmpty(), "Dexcom username and password are required")
                need(region in setOf("us", "ous", "jp"), "region must be us, ous or jp")
            }
            SourceKind.LIBRE -> need(
                username.isNotEmpty() && password.isNotEmpty(),
                "LibreLinkUp email and password are required",
            )
            null -> Unit
        }
        need(pin.length in 4..8 && pin.all(Char::isDigit), "pin must be 4-8 digits")
        need(people.size <= 4, "at most 4 people (the 2 x 2 picker)")
        people.forEach {
            need(it.label.isNotEmpty() && it.label.length <= 10, "each person needs a short label (up to 10 characters)")
            need(it.number.length in 7..15, "phone number for ${it.label} looks wrong")
            need(it.names.isNotEmpty(), "${it.label} needs at least one contact name, as saved in the child's contacts")
        }
    }
}

/**
 * The settings in use. Loaded once per process (SugarGlanceApp), replaced by
 * [save]. Reading [current] never touches the disk.
 */
object Settings {

    @Volatile var current = WatchSettings()
        private set

    private const val PREFS = "settings"
    private const val BLOB = "blob"

    fun load(context: Context) {
        val blob = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(BLOB, null) ?: return
        current = runCatching { WatchSettings.fromJson(JSONObject(SecureBox.open(blob))) }
            .onFailure { Log.w(TAG, "settings: couldn't read saved settings (${it.javaClass.simpleName})") }
            .getOrDefault(WatchSettings())
    }

    fun save(context: Context, settings: WatchSettings) {
        val blob = SecureBox.seal(settings.toJson().toString())
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(BLOB, blob).commit()
        current = settings
        Log.i(TAG, "settings: saved (source=${settings.source?.id}, people=${settings.people.size})")
    }
}

/**
 * Encrypts small strings with an AES key that lives in the Android Keystore:
 * the key never leaves the watch's secure hardware, and it's wiped with the app.
 */
object SecureBox {

    private const val ALIAS = "sugarglance-settings"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    fun seal(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    fun open(blob: String): String {
        val (iv, sealed) = blob.split(":", limit = 2).map { Base64.decode(it, Base64.NO_WRAP) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        return String(cipher.doFinal(sealed), Charsets.UTF_8)
    }
}
