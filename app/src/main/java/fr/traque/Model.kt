package fr.traque

import android.location.Location
import org.json.JSONObject

fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = FloatArray(1)
    Location.distanceBetween(lat1, lon1, lat2, lon2, r)
    return r[0].toDouble()
}

/** Zone de jeu : un cercle. */
data class Zone(val lat: Double, val lon: Double, val radius: Int) {
    fun contains(la: Double, lo: Double) = distanceM(la, lo, lat, lon) <= radius
}

/** Règles de la partie, choisies par la cible au lancement. */
data class Game(
    val id: String,
    val start: Long,
    val durationMin: Int,   // 0 = illimitée
    val intervalMin: Int,
    val fuzzM: Int,         // 0 = position exacte
    val bonus: Int,
    val zone: Zone?,
    val targetName: String,
) {
    val intervalMs get() = intervalMin * 60_000L
    val endsAt get() = if (durationMin > 0) start + durationMin * 60_000L else Long.MAX_VALUE

    fun toJson(): JSONObject = JSONObject()
        .put("type", "game").put("game", id).put("start", start).put("dur", durationMin)
        .put("int", intervalMin).put("fuzz", fuzzM).put("bonus", bonus).put("tname", targetName)
        .apply { zone?.let { put("zlat", it.lat); put("zlon", it.lon); put("zr", it.radius) } }

    companion object {
        fun fromJson(o: JSONObject) = Game(
            o.getString("game"), o.getLong("start"), o.getInt("dur"), o.getInt("int"),
            o.getInt("fuzz"), o.getInt("bonus"),
            if (o.has("zr")) Zone(o.getDouble("zlat"), o.getDouble("zlon"), o.getInt("zr")) else null,
            o.optString("tname", "La cible"),
        )
    }
}

/** Position envoyée par la cible. */
data class Position(
    val lat: Double,
    val lon: Double,
    val accuracy: Float,
    val fixTime: Long,     // heure de la mesure
    val battery: Int,
    val sent: Long,        // heure de l'envoi
    val outOfZone: Boolean,
) {
    fun toJson(gameId: String): JSONObject = JSONObject()
        .put("type", "pos").put("game", gameId).put("lat", lat).put("lon", lon)
        .put("acc", accuracy.toDouble()).put("t", fixTime).put("bat", battery)
        .put("sent", sent).put("out", outOfZone)

    companion object {
        fun fromJson(o: JSONObject) = Position(
            o.getDouble("lat"), o.getDouble("lon"), o.getDouble("acc").toFloat(), o.getLong("t"),
            o.optInt("bat", -1), o.optLong("sent", o.getLong("t")), o.optBoolean("out", false),
        )
    }
}

/** Position d'un chasseur. */
data class Mate(val id: String, val name: String, val lat: Double, val lon: Double, val accuracy: Float, val t: Long) {
    fun toJson(gameId: String): JSONObject = JSONObject()
        .put("type", "hpos").put("game", gameId).put("from", id).put("name", name)
        .put("lat", lat).put("lon", lon).put("acc", accuracy.toDouble()).put("t", t)

    companion object {
        fun fromJson(o: JSONObject) = Mate(
            o.getString("from"), o.optString("name", "?"), o.getDouble("lat"), o.getDouble("lon"),
            o.optDouble("acc", 0.0).toFloat(), o.getLong("t"),
        )
    }
}

/** Message rapide entre chasseurs. */
data class Chat(val from: String, val name: String, val text: String, val t: Long) {
    fun toJson(gameId: String): JSONObject = JSONObject()
        .put("type", "chat").put("game", gameId).put("from", from).put("name", name)
        .put("text", text).put("t", t)

    companion object {
        fun fromJson(o: JSONObject) =
            Chat(o.optString("from"), o.optString("name", "?"), o.optString("text"), o.optLong("t"))
    }
}

/** Fin de partie : "caught" (attrapée), "time" (temps écoulé), "stopped" (arrêtée par la cible). */
data class End(val gameId: String, val reason: String, val by: String, val at: Long) {
    fun toJson(): JSONObject = JSONObject()
        .put("type", "end").put("game", gameId).put("reason", reason).put("by", by).put("at", at)

    companion object {
        fun fromJson(o: JSONObject) =
            End(o.getString("game"), o.optString("reason", "stopped"), o.optString("by", "?"), o.optLong("at"))
    }
}
