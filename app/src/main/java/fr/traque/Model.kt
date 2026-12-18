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

/** Point situé à [dist] mètres de (lat, lon), dans la direction [bearing] (radians). */
fun offsetM(lat: Double, lon: Double, dist: Double, bearing: Double): Pair<Double, Double> =
    (lat + dist * Math.cos(bearing) / 111_320.0) to
        (lon + dist * Math.sin(bearing) / (111_320.0 * Math.cos(Math.toRadians(lat))))

/** Point au hasard dans un cercle de rayon [r] (le vrai point peut être n'importe où dedans). */
fun randomInCircle(lat: Double, lon: Double, r: Double, rnd: java.util.Random = java.util.Random()): Pair<Double, Double> =
    offsetM(lat, lon, Math.sqrt(rnd.nextDouble()) * r, rnd.nextDouble() * 2 * Math.PI)

/** Cercle de flou après [level] pénalités : −1/3 du cercle de départ par drapeau manqué (600 → 400 → 200 → exact). */
fun flagCircle(base: Int, level: Int): Int = base * (Game.FLAG_STEPS - level.coerceIn(0, Game.FLAG_STEPS)) / Game.FLAG_STEPS

/** Niveau de pénalité après un drapeau manqué (+1) ou atteint (−1, on regagne un tiers). */
fun flagLevelAfter(level: Int, reached: Boolean): Int =
    if (reached) maxOf(0, level - 1) else minOf(Game.FLAG_STEPS, level + 1)

/** Nombre « au hasard » dans [0, 1) mais identique sur tous les téléphones pour une même graine (splitmix64). */
fun seeded(seed: Long): Double {
    var z = seed + -0x61c8864680b583ebL
    z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
    z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
    z = z xor (z ushr 31)
    return (z ushr 11).toDouble() / (1L shl 53).toDouble()
}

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
    val intervalMax: Int = intervalMin,     // > intervalMin : envois à intervalle aléatoire
    val shrinkPct: Int = 0,                 // battle royale : rayon final en % (0 = zone fixe)
    val hunterFuzzM: Int = 0,               // flou des chasseurs vus par les cibles
    val flagMin: Int = 0,                   // drapeaux : un nouveau toutes les flagMin minutes (0 = sans)
    val flagR0: Int = FLAG_R0,              // drapeaux : cercle de flou au départ
) {
    /** start = 0 : la partie est encore dans le salon d'attente. */
    val started get() = start > 0
    val zombie get() = mode == MODE_ZOMBIE
    val intervalMs get() = intervalMin * 60_000L
    val endsAt get() = if (durationMin > 0) start + durationMin * 60_000L else Long.MAX_VALUE
    val firstPosAt get() = start + headStartMin * 60_000L
    val randomInterval get() = intervalMax > intervalMin

    // ---- calendrier des envois : le même sur tous les téléphones (tiré du n° de partie) ----

    /** Délai entre l'envoi k-1 et l'envoi k. */
    private fun gap(k: Int): Long {
        val min = intervalMin * 60_000L
        val max = maxOf(intervalMax, intervalMin) * 60_000L
        if (max == min) return min
        return min + (seeded(id.hashCode().toLong() * 1_000_003L + k) * (max - min)).toLong() / 1000 * 1000
    }

    /** Heure de l'envoi n° k (le n° 0 est à la fin de l'avance des cibles). */
    fun slotTime(k: Int): Long {
        var t = firstPosAt
        for (i in 1..k) t += gap(i)
        return t
    }

    /** N° du dernier envoi prévu avant [t] (-1 s'il n'y en a pas encore eu). */
    fun slotIndex(t: Long): Int {
        if (t < firstPosAt) return -1
        var k = 0
        var s = firstPosAt
        while (true) {
            val n = s + gap(k + 1)
            if (n > t) return k
            s = n
            k++
        }
    }

    /** Fenêtre dans laquelle tombera le prochain envoi (début, fin). */
    fun nextWindow(t: Long): Pair<Long, Long> {
        val k = slotIndex(t)
        if (k < 0) return firstPosAt to firstPosAt
        val last = slotTime(k)
        return last + intervalMin * 60_000L to last + maxOf(intervalMax, intervalMin) * 60_000L
    }

    // ---- drapeaux : un nouveau pour chaque cible toutes les flagMin minutes (en même temps pour tous) ----

    /** N° du drapeau en cours à [t] (-1 avant le premier). */
    fun flagIndex(t: Long): Int = if (flagMin <= 0 || t < firstPosAt) -1 else ((t - firstPosAt) / (flagMin * 60_000L)).toInt()

    /** Heure d'apparition du drapeau n° k (= heure limite du drapeau k-1). */
    fun flagTime(k: Int): Long = firstPosAt + k * flagMin * 60_000L

    // ---- battle royale : la zone rétrécit par paliers ----

    val shrinks get() = shrinkPct in 1..99 && zone != null && durationMin > 0

    /** Heure du rétrécissement n° s (1..SHRINK_STAGES). */
    fun shrinkTime(s: Int) = firstPosAt + s * (endsAt - firstPosAt) / (SHRINK_STAGES + 1)

    fun zoneStage(t: Long): Int = if (!shrinks) 0 else (1..SHRINK_STAGES).count { shrinkTime(it) <= t }

    fun zoneForStage(st: Int): Zone? {
        val z = zone ?: return null
        if (!shrinks || st <= 0) return z
        val rEnd = z.radius * shrinkPct / 100.0
        // centre final tiré au hasard (le même pour tous), la zone finale reste dans la zone de départ
        val r = java.util.Random(id.hashCode().toLong() * 7_919L + 17)
        val (clat, clon) = offsetM(z.lat, z.lon, Math.sqrt(r.nextDouble()) * (z.radius - rEnd) * 0.9, r.nextDouble() * 2 * Math.PI)
        val f = st.toDouble() / SHRINK_STAGES
        return Zone(z.lat + (clat - z.lat) * f, z.lon + (clon - z.lon) * f, (z.radius - (z.radius - rEnd) * f).toInt())
    }

    fun zoneAt(t: Long) = zoneForStage(zoneStage(t))

    /** Prochain rétrécissement : (heure, nouvelle zone), ou null. */
    fun nextZone(t: Long): Pair<Long, Zone>? {
        val st = zoneStage(t)
        if (!shrinks || st >= SHRINK_STAGES) return null
        return shrinkTime(st + 1) to zoneForStage(st + 1)!!
    }

    fun toJson(): JSONObject = JSONObject()
        .put("type", "game").put("game", id).put("start", start).put("dur", durationMin)
        .put("int", intervalMin).put("fuzz", fuzzM).put("bonus", bonus)
        .put("host", hostId).put("tname", hostName).put("head", headStartMin).put("pow", powers)
        .put("created", created).put("mode", mode)
        .put("roster", JSONArray(roster.map { it.toJson() }))
        .put("imax", intervalMax).put("shrink", shrinkPct).put("hfuzz", hunterFuzzM).put("flag", flagMin).put("fr0", flagR0)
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
            o.optInt("imax", o.getInt("int")), o.optInt("shrink", 0), o.optInt("hfuzz", 0), o.optInt("flag", 0),
            o.optInt("fr0", FLAG_R0),
        )

        const val MODE_CLASSIC = "classic"
        const val MODE_ZOMBIE = "zombie"
        const val SHRINK_STAGES = 5
        /** Cercle de flou d'une cible au départ (et au maximum) en mode drapeaux. */
        const val FLAG_R0 = 600
        /** Un drapeau manqué coûte 1/FLAG_STEPS du cercle de départ. */
        const val FLAG_STEPS = 3
        /** Distance à laquelle un drapeau est atteint. */
        const val FLAG_REACH = 40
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
    val flags: Int = 0,             // drapeaux atteints
) {
    val last get() = history.lastOrNull()
    val caught get() = caughtBy != null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("emo", emoji)
        .put("hist", JSONArray(history.map { it.toJson("") }))
        .put("cby", caughtBy ?: JSONObject.NULL).put("cat", caughtAt).put("skip", skippedAt)
        .put("oa", outAlerted).put("la", lostAlerted).put("fl", flags)

    companion object {
        const val MAX_HISTORY = 200
        fun fromJson(o: JSONObject): TargetState {
            val h = o.optJSONArray("hist") ?: JSONArray()
            return TargetState(
                o.getString("id"), o.optString("name", "?"), o.optString("emo", "🎯"),
                (0 until h.length()).map { Position.fromJson(h.getJSONObject(it)) },
                if (o.isNull("cby")) null else o.optString("cby"), o.optLong("cat"), o.optLong("skip"),
                o.optBoolean("oa"), o.optBoolean("la"), o.optInt("fl"),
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
