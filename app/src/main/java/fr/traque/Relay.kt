package fr.traque

import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Relais via le service public ntfy.sh (aucun compte, aucun serveur à installer).
 * Le code de partie sert à dériver le "topic" et la clé de chiffrement :
 * tout est chiffré (AES-GCM) avant l'envoi, ntfy.sh ne voit qu'un contenu illisible.
 */
object Relay {
    private const val SERVER = "https://ntfy.sh"

    fun normalize(code: String) = code.trim().uppercase()

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())

    internal fun topic(code: String) =
        "traque_" + sha256("topic:" + normalize(code)).joinToString("") { "%02x".format(it) }.take(32)

    private fun key(code: String) = SecretKeySpec(sha256("key:" + normalize(code)), "AES")

    internal fun encrypt(code: String, plain: String): String {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(code), GCMParameterSpec(128, iv))
        return Base64.encodeToString(iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    internal fun decrypt(code: String, blob: String): String {
        val raw = Base64.decode(blob, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(code), GCMParameterSpec(128, raw, 0, 12))
        return String(c.doFinal(raw, 12, raw.size - 12))
    }

    fun publish(code: String, o: JSONObject) {
        val conn = URL("$SERVER/${topic(code)}").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Cache", "yes")
            conn.setRequestProperty("Firebase", "no")
            conn.outputStream.use { it.write(encrypt(code, o.toString()).toByteArray()) }
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
        } finally {
            conn.disconnect()
        }
    }

    /** Messages depuis [since] (id de message ntfy ou durée "12h"), du plus ancien au plus récent. */
    fun poll(code: String, since: String): List<Pair<String, JSONObject>> {
        val url = "$SERVER/${topic(code)}/json?poll=1&since=" + URLEncoder.encode(since, "UTF-8")
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val out = mutableListOf<Pair<String, JSONObject>>()
            conn.inputStream.bufferedReader().forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                runCatching {
                    val o = JSONObject(line)
                    if (o.optString("event") == "message") {
                        out += o.getString("id") to JSONObject(decrypt(code, o.getString("message")))
                    }
                }
            }
            return out
        } finally {
            conn.disconnect()
        }
    }
}

/** Envoie un message signé de ce téléphone, avec quelques tentatives. Bloquant : hors du thread UI. */
fun Store.send(o: JSONObject, tries: Int = 3): Boolean {
    if (!o.has("from")) o.put("from", deviceId)
    if (!o.has("name")) o.put("name", name)
    if (!o.has("emo")) o.put("emo", emoji)
    repeat(tries) { attempt ->
        try {
            Relay.publish(code, o)
            return true
        } catch (e: Exception) {
            if (attempt < tries - 1) try { Thread.sleep(8_000) } catch (_: InterruptedException) { return false }
        }
    }
    return false
}
