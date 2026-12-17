package fr.traque

import android.location.Location
import org.json.JSONArray
import org.json.JSONObject

fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = FloatArray(1)
    Location.distanceBetween(lat1, lon1, lat2, lon2, r)
    return r[0].toDouble()
}

/** Longueur d'un trajet (en mètres). */
fun pathLength(points: List<Pair<Double, Double>>): Double =
    points.zipWithNext().sumOf { (a, b) -> distanceM(a.first, a.second, b.first, b.second) }

/** Zone de jeu : un cercle. */
data class Zone(val lat: Double, val lon: Double, val radius: Int) {
    fun contains(la: Double, lo: Double) = distanceM(la, lo, lat, lon) <= radius
}

/** Règles de la partie, choisies par la cible qui la crée (l'hôte). */
data class Game(
    val id: String,
    val start: Long,
    val durationMin: Int,   // 0 = illimitée
    val intervalMin: Int,
    val fuzzM: Int,         // 0 = position exacte
    val bonus: Int,
    val zone: Zone?,
    val hostId: String,
    val hostName: String,
    val headStartMin: Int,  // avance des cibles avant la 1re position
    val powers: Int,        // nombre de chaque pouvoir par cible
    val created: Long = start,
    val mode: String = MODE_CLASSIC,
    val roster: List<Player> = emptyList(), // rôles figés au lancement
) {
    /** start = 0 : la partie est encore dans le salon d'attente. */
    val started get() = start > 0
    val zombie get() = mode == MODE_ZOMBIE
    val intervalMs get() = intervalMin * 60_000L
    val endsAt get() = if (durationMin > 0) start + durationMin * 60_000L else Long.MAX_VALUE
    val firstPosAt get() = start + headStartMin * 60_000L

    fun toJson(): JSONObject = JSONObject()
        .put("type", "game").put("game", id).put("start", start).put("dur", durationMin)
        .put("int", intervalMin).put("fuzz", fuzzM).put("bonus", bonus)
        .put("host", hostId).put("tname", hostName).put("head", headStartMin).put("pow", powers)
        .put("created", created).put("mode", mode)
        .put("roster", JSONArray(roster.map { it.toJson() }))
        .apply { zone?.let { put("zlat", it.lat); put("zlon", it.lon); put("zr", it.radius) } }

    companion object {
        fun fromJson(o: JSONObject) = Game(
            o.getString("game"), o.getLong("start"), o.getInt("dur"), o.getInt("int"),
            o.getInt("fuzz"), o.getInt("bonus"),
            if (o.has("zr")) Zone(o.getDouble("zlat"), o.getDouble("zlon"), o.getInt("zr")) else null,
            o.optString("host", o.optString("from")), o.optString("tname", "La cible"),
            o.optInt("head", 0), o.optInt("pow", 0),
            o.optLong("created", o.getLong("start")), o.optString("mode", MODE_CLASSIC),
            (o.optJSONArray("roster") ?: JSONArray()).let { a -> (0 until a.length()).map { Player.fromJson(a.getJSONObject(it)) } },
        )

        const val MODE_CLASSIC = "classic"
        const val MODE_ZOMBIE = "zombie"
    }
}

/** Les mots du jeu, selon le mode (classique ou zombie). */
class Terms(val zombie: Boolean) {
    val target = if (zombie) "survivant" else "cible"
    val targets = if (zombie) "survivants" else "cibles"
    val hunter = if (zombie) "zombie" else "chasseur"
    val hunters = if (zombie) "zombies" else "chasseurs"
    val targetIcon = if (zombie) "🧍" else "🎯"
    val hunterIcon = if (zombie) "🧟" else "🔎"
    val caught = if (zombie) "mordu·e" else "attrapé·e"
    val caughtBtnHunter = if (zombie) "🧟 Mordu !" else "✋ Attrapé !"
    val caughtBtnTarget = if (zombie) "🧟 Mordu·e" else "✋ Attrapé·e"
    fun role(r: String) = if (r == Store.ROLE_TARGET) target else hunter
    fun roleIcon(r: String) = if (r == Store.ROLE_TARGET) targetIcon else hunterIcon

    companion object {
        fun of(g: Game?) = Terms(g?.zombie == true)
    }
}

/** Position envoyée par une cible. */
data class Position(
    val lat: Double,
    val lon: Double,
    val accuracy: Float,
    val fixTime: Long,
    val battery: Int,
    val sent: Long,
    val outOfZone: Boolean,
    val scrambled: Boolean = false,
) {
    fun toJson(gameId: String): JSONObject = JSONObject()
        .put("type", "pos").put("game", gameId).put("lat", lat).put("lon", lon)
        .put("acc", accuracy.toDouble()).put("t", fixTime).put("bat", battery)
        .put("sent", sent).put("out", outOfZone).put("scr", scrambled)

    companion object {
        fun fromJson(o: JSONObject) = Position(
            o.getDouble("lat"), o.getDouble("lon"), o.getDouble("acc").toFloat(), o.getLong("t"),
            o.optInt("bat", -1), o.optLong("sent", o.getLong("t")), o.optBoolean("out", false),
            o.optBoolean("scr", false),
        )
    }
}

/** Ce que l'on sait d'une cible. */
data class TargetState(
    val id: String,
    val name: String,
    val emoji: String,
    val history: List<Position> = emptyList(),
    val caughtBy: String? = null,   // pseudo du chasseur, "" = a abandonné
    val caughtAt: Long = 0,
    val skippedAt: Long = 0,        // dernier envoi sauté (pouvoir)
    val outAlerted: Boolean = false,
    val lostAlerted: Boolean = false,
) {
    val last get() = history.lastOrNull()
    val caught get() = caughtBy != null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("emo", emoji)
        .put("hist", JSONArray(history.map { it.toJson("") }))
        .put("cby", caughtBy ?: JSONObject.NULL).put("cat", caughtAt).put("skip", skippedAt)
        .put("oa", outAlerted).put("la", lostAlerted)

    companion object {
        const val MAX_HISTORY = 200
        fun fromJson(o: JSONObject): TargetState {
            val h = o.optJSONArray("hist") ?: JSONArray()
            return TargetState(
                o.getString("id"), o.optString("name", "?"), o.optString("emo", "🎯"),
                (0 until h.length()).map { Position.fromJson(h.getJSONObject(it)) },
                if (o.isNull("cby")) null else o.optString("cby"), o.optLong("cat"), o.optLong("skip"),
                o.optBoolean("oa"), o.optBoolean("la"),
            )
        }
    }
}

/** Position d'un chasseur. */
data class Mate(val id: String, val name: String, val emoji: String, val lat: Double, val lon: Double, val accuracy: Float, val t: Long) {
    fun toJson(gameId: String): JSONObject = JSONObject()
        .put("type", "hpos").put("game", gameId).put("from", id).put("name", name).put("emo", emoji)
        .put("lat", lat).put("lon", lon).put("acc", accuracy.toDouble()).put("t", t)

    companion object {
        fun fromJson(o: JSONObject) = Mate(
            o.getString("from"), o.optString("name", "?"), o.optString("emo", "🔎"),
            o.getDouble("lat"), o.getDouble("lon"), o.optDouble("acc", 0.0).toFloat(), o.getLong("t"),
        )
    }
}

/** Un joueur vu récemment (présence). */
data class Player(val id: String, val name: String, val emoji: String, val role: String, val t: Long, val game: String = "") {
    fun toJson(): JSONObject = JSONObject()
        .put("from", id).put("name", name).put("emo", emoji).put("role", role).put("t", t).put("game", game)

    companion object {
        fun fromJson(o: JSONObject) = Player(
            o.getString("from"), o.optString("name", "?"), o.optString("emo", "🙂"),
            o.optString("role", Store.ROLE_HUNTER), o.optLong("t"), o.optString("game"),
        )
    }
}

/**
 * Fin de partie (ou fin personnelle pour une cible attrapée) :
 * "caught" (toutes les cibles attrapées / moi attrapé), "time", "stopped", "quit".
 */
data class End(val gameId: String, val reason: String, val by: String, val at: Long) {
    fun toJson(): JSONObject = JSONObject()
        .put("type", "end").put("game", gameId).put("reason", reason).put("by", by).put("at", at)

    companion object {
        fun fromJson(o: JSONObject) =
            End(o.getString("game"), o.optString("reason", "stopped"), o.optString("by", "?"), o.optLong("at"))
    }
}

/** Petit carnet des trajets des chasseurs (pour l'écran de fin). */
typealias Trails = Map<String, List<Pair<Double, Double>>>
