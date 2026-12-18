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
 * Relais via une base Firebase Realtime Database (offre gratuite), lue et écrite par son API REST.
 * Le code de partie sert à dériver le canal et la clé de chiffrement :
 * tout est chiffré (AES-GCM) avant l'envoi, Google ne voit qu'un contenu illisible.
 * Chaque message est stocké sous games/<canal>/<clé Firebase> = { t: heure serveur, d: contenu chiffré }.
 */
object Relay {
    const val DB = "https://traque-51f5c-default-rtdb.europe-west1.firebasedatabase.app"
    private const val PUSH_CHARS = "-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_abcdefghijklmnopqrstuvwxyz"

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

    /** Début d'une clé Firebase (les 8 caractères de l'heure) : les clés se trient par ordre d'envoi. */
    internal fun keyPrefix(ms: Long): String {
        var t = ms
        val c = CharArray(8)
        for (i in 7 downTo 0) { c[i] = PUSH_CHARS[(t % 64).toInt()]; t /= 64 }
        return String(c)
    }

    /** Point de départ d'une lecture : la dernière clé lue, ou les 12 dernières heures. */
    internal fun startKey(since: String?, now: Long): String =
        if (since != null && since.length >= 8 && since.startsWith("-")) since else keyPrefix(now - 12 * 3600_000L)

    private fun q(s: String) = URLEncoder.encode("\"" + s + "\"", "UTF-8")

    fun publish(code: String, o: JSONObject) {
        val conn = URL("$DB/games/${topic(code)}.json").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            val body = JSONObject().put("t", JSONObject().put(".sv", "timestamp")).put("d", encrypt(code, o.toString()))
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
        } finally {
            conn.disconnect()
        }
    }

    /** Messages après la clé [since] (ou des 12 dernières heures), du plus ancien au plus récent. */
    fun poll(code: String, since: String?): List<Pair<String, JSONObject>> {
        val start = startKey(since, System.currentTimeMillis())
        val url = "$DB/games/${topic(code)}.json?orderBy=" + q("\$key") + "&startAt=" + q(start) + "&limitToFirst=300"
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val text = conn.inputStream.bufferedReader().readText().trim()
            if (text == "null" || text.isEmpty()) return emptyList()
            val all = JSONObject(text)
            val out = mutableListOf<Pair<String, JSONObject>>()
            for (k in all.keys().asSequence().sorted()) {
                if (k == since) continue
                runCatching { out += k to JSONObject(decrypt(code, all.getJSONObject(k).getString("d"))) }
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
