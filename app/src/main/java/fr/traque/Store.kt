package fr.traque

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** État persistant partagé entre l'écran et le service. */
class Store(ctx: Context) {
    val prefs: SharedPreferences = ctx.getSharedPreferences("traque", Context.MODE_PRIVATE)

    private fun gs(k: String): String? = prefs.getString(k, null)
    private fun ps(k: String, v: String?) = prefs.edit().putString(k, v).apply()
    private fun gi(k: String, d: Int) = prefs.getInt(k, d)
    private fun pi(k: String, v: Int) = prefs.edit().putInt(k, v).apply()
    private fun gl(k: String) = prefs.getLong(k, 0)
    private fun pl(k: String, v: Long) = prefs.edit().putLong(k, v).apply()
    private fun gb(k: String, d: Boolean = false) = prefs.getBoolean(k, d)
    private fun pb(k: String, v: Boolean) = prefs.edit().putBoolean(k, v).apply()

    private fun <T> jsonMap(k: String, parse: (JSONObject) -> T): Map<String, T> = runCatching {
        val o = JSONObject(gs(k) ?: "{}")
        o.keys().asSequence().associateWith { parse(o.getJSONObject(it)) }
    }.getOrDefault(emptyMap())

    private fun <T> putJsonMap(k: String, v: Map<String, T>, ser: (T) -> JSONObject) =
        ps(k, JSONObject().apply { v.forEach { (id, x) -> put(id, ser(x)) } }.toString())

    // --- réglages du téléphone ---
    var role: String get() = gs("role") ?: ROLE_NONE; set(v) = ps("role", v)
    var code: String get() = gs("code") ?: "PARTIE"; set(v) = ps("code", v)
    var name: String get() = gs("name") ?: ""; set(v) = ps("name", v)
    var emoji: String get() = gs("emoji") ?: "🦊"; set(v) = ps("emoji", v)
    var eco: Boolean get() = gb("eco"); set(v) = pb("eco", v)
    var keepScreenOn: Boolean get() = gb("keepScreenOn"); set(v) = pb("keepScreenOn", v)
    /** "auto", "standard", "dark", "satellite" */
    var mapStyle: String get() = gs("mapStyle") ?: "auto"; set(v) = ps("mapStyle", v)
    val deviceId: String
        get() = gs("deviceId") ?: UUID.randomUUID().toString().take(12).also { ps("deviceId", it) }

    // --- derniers réglages de règles choisis ---
    var ruleInterval: Int get() = gi("ruleInterval", 5); set(v) = pi("ruleInterval", v)
    var ruleDuration: Int get() = gi("ruleDuration", 0); set(v) = pi("ruleDuration", v)
    var ruleFuzz: Int get() = gi("ruleFuzz", 0); set(v) = pi("ruleFuzz", v)
    var ruleZone: Int get() = gi("ruleZone", 0); set(v) = pi("ruleZone", v)
    var ruleHead: Int get() = gi("ruleHead", 5); set(v) = pi("ruleHead", v)
    var rulePowers: Int get() = gi("rulePowers", 1); set(v) = pi("rulePowers", v)
    var ruleZombie: Boolean get() = gb("ruleZombie"); set(v) = pb("ruleZombie", v)
    /** Envoi aléatoire entre ruleInterval et ruleIntervalMax (égaux = intervalle fixe). */
    var ruleIntervalMax: Int get() = gi("ruleIntervalMax", 0).let { if (it < ruleInterval) ruleInterval else it }; set(v) = pi("ruleIntervalMax", v)
    var ruleShrink: Int get() = gi("ruleShrink", 0); set(v) = pi("ruleShrink", v)
    var ruleHunterFuzz: Int get() = gi("ruleHunterFuzz", 150); set(v) = pi("ruleHunterFuzz", v)
    var ruleFlag: Int get() = gi("ruleFlag", 0); set(v) = pi("ruleFlag", v)
    var ruleFlagR0: Int get() = gi("ruleFlagR0", Game.FLAG_R0); set(v) = pi("ruleFlagR0", v)

    /** Rôle choisi dans le salon d'attente (cible / chasseur). */
    var wantRole: String get() = gs("wantRole") ?: ROLE_HUNTER; set(v) = ps("wantRole", v)

    // --- partie en cours ---
    var game: Game?
        get() = gs("game")?.let { runCatching { Game.fromJson(JSONObject(it)) }.getOrNull() }
        set(v) = ps("game", v?.toJson()?.toString())
    val isHost get() = game?.hostId == deviceId
    var ended: End?
        get() = gs("ended")?.let { runCatching { End.fromJson(JSONObject(it)) }.getOrNull() }
        set(v) = ps("ended", v?.toJson()?.toString())
    var joinedAt: Long get() = gl("joinedAt"); set(v) = pl("joinedAt", v)
    var gamePublished: Boolean get() = gb("gamePublished"); set(v) = pb("gamePublished", v)

    var targets: Map<String, TargetState>
        get() = jsonMap("targets") { TargetState.fromJson(it) }
        set(v) = putJsonMap("targets", v) { it.toJson() }
    fun updateTarget(id: String, name: String, emoji: String, f: (TargetState) -> TargetState) {
        val all = targets
        val cur = all[id] ?: TargetState(id, name, emoji)
        targets = all + (id to f(cur.copy(name = name.ifEmpty { cur.name }, emoji = emoji.ifEmpty { cur.emoji })))
    }

    var mates: Map<String, Mate>
        get() = jsonMap("mates") { Mate.fromJson(it) }
        set(v) = putJsonMap("mates", v) { it.toJson("") }
    var trails: Trails
        get() = runCatching {
            val o = JSONObject(gs("trails") ?: "{}")
            o.keys().asSequence().associateWith { k ->
                val a = o.getJSONArray(k)
                (0 until a.length()).map { a.getJSONArray(it).let { p -> p.getDouble(0) to p.getDouble(1) } }
            }
        }.getOrDefault(emptyMap())
        set(v) = ps("trails", JSONObject().apply {
            v.forEach { (k, pts) -> put(k, JSONArray(pts.takeLast(300).map { JSONArray().put(it.first).put(it.second) })) }
        }.toString())
    var players: Map<String, Player>
        get() = jsonMap("players") { Player.fromJson(it) }
        set(v) = putJsonMap("players", v) { it.toJson() }
    /** Ce que la cible a vu des chasseurs lors de son dernier envoi. */
    var seenHunters: Map<String, Mate>
        get() = jsonMap("seenHunters") { Mate.fromJson(it) }
        set(v) = putJsonMap("seenHunters", v) { it.toJson("") }
    var seenAt: Long get() = gl("seenAt"); set(v) = pl("seenAt", v)

    // côté cible
    var lastOk: Long get() = gl("lastOk"); set(v) = pl("lastOk", v)
    var nextSendAt: Long get() = gl("nextSendAt"); set(v) = pl("nextSendAt", v)
    /** Dernier n° d'envoi traité (envoyé ou sauté). */
    var lastSlot: Int get() = gi("lastSlot", -1); set(v) = pi("lastSlot", v)
    /** Drapeau à atteindre (mode drapeaux). */
    var flag: Pair<Double, Double>?
        get() = gs("flag")?.split(",")?.let { runCatching { it[0].toDouble() to it[1].toDouble() }.getOrNull() }
        set(v) = ps("flag", v?.let { "${it.first},${it.second}" })
    var flagSince: Long get() = gl("flagSince"); set(v) = pl("flagSince", v)
    /** N° du drapeau en cours, atteint ou non, et cercle de flou actuel. */
    var flagIdx: Int get() = gi("flagIdx", -1); set(v) = pi("flagIdx", v)
    var flagReached: Boolean get() = gb("flagReached"); set(v) = pb("flagReached", v)
    var flagLevel: Int get() = gi("flagLevel", 0); set(v) = pi("flagLevel", v)
    fun flagCircle(g: Game) = flagCircle(g.flagR0, flagLevel)
    // battle royale : paliers déjà annoncés
    var zoneStage: Int get() = gi("zoneStage", 0); set(v) = pi("zoneStage", v)
    var zoneWarned: Int get() = gi("zoneWarned", 0); set(v) = pi("zoneWarned", v)
    var scrambleLeft: Int get() = gi("scrambleLeft", 0); set(v) = pi("scrambleLeft", v)
    var skipLeft: Int get() = gi("skipLeft", 0); set(v) = pi("skipLeft", v)
    var scramblePending: Boolean get() = gb("scramblePending"); set(v) = pb("scramblePending", v)
    var skipPending: Boolean get() = gb("skipPending"); set(v) = pb("skipPending", v)

    var lastMsgId: String? get() = gs("lastMsgId"); set(v) = ps("lastMsgId", v)
    var error: String? get() = gs("error"); set(v) = ps("error", v)

    /** Oublie les données de la partie (sans toucher au suivi des messages ni aux joueurs vus). */
    fun clearGameData() {
        prefs.edit().apply { GAME_KEYS.forEach { remove(it) } }.apply()
    }

    /** Entre dans une partie lancée avec le rôle donné (au lancement, en retard ou mordu). */
    fun enter(newRole: String, g: Game) {
        role = newRole
        val now = System.currentTimeMillis()
        if (newRole == ROLE_TARGET) {
            scrambleLeft = g.powers
            skipLeft = g.powers
            // en retard : on attend le prochain envoi commun, pour rester synchronisé avec les autres
            lastSlot = if (now < g.start + 2 * 60_000) -1 else g.slotIndex(now)
        }
        zoneStage = g.zoneStage(now)
        zoneWarned = zoneStage
        for (p in g.roster) if (p.role == ROLE_TARGET) updateTarget(p.id, p.name, p.emoji) { it }
        if (newRole == ROLE_TARGET) updateTarget(deviceId, name, emoji) { it }
    }

    /** Repart de zéro avec un nouveau rôle. */
    fun resetGame(newRole: String) {
        prefs.edit().apply {
            GAME_KEYS.forEach { remove(it) }
            remove("lastMsgId"); remove("error"); remove("players")
            putString("role", newRole)
            putLong("joinedAt", System.currentTimeMillis())
        }.apply()
    }

    companion object {
        const val ROLE_NONE = "none"
        const val ROLE_LOBBY = "lobby"
        const val ROLE_TARGET = "target"
        const val ROLE_HUNTER = "hunter"
        private val GAME_KEYS = listOf(
            "game", "ended", "gamePublished", "targets", "mates", "trails", "lastOk",
            "nextSendAt", "seenHunters", "seenAt", "scrambleLeft", "skipLeft",
            "scramblePending", "skipPending", "lastSlot", "flag", "flagSince", "flagIdx", "flagReached", "flagLevel", "zoneStage", "zoneWarned",
        )
    }
}
