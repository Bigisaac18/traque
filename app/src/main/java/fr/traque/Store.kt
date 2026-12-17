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
    private fun gb(k: String) = prefs.getBoolean(k, false)
    private fun pb(k: String, v: Boolean) = prefs.edit().putBoolean(k, v).apply()

    // --- réglages du téléphone ---
    var role: String get() = gs("role") ?: ROLE_NONE; set(v) = ps("role", v)
    var code: String get() = gs("code") ?: "PARTIE"; set(v) = ps("code", v)
    var name: String get() = gs("name") ?: ""; set(v) = ps("name", v)
    var eco: Boolean get() = gb("eco"); set(v) = pb("eco", v)
    val deviceId: String
        get() = gs("deviceId") ?: UUID.randomUUID().toString().take(12).also { ps("deviceId", it) }

    // --- derniers réglages de règles choisis ---
    var ruleInterval: Int get() = gi("ruleInterval", 5); set(v) = pi("ruleInterval", v)
    var ruleDuration: Int get() = gi("ruleDuration", 0); set(v) = pi("ruleDuration", v)
    var ruleFuzz: Int get() = gi("ruleFuzz", 0); set(v) = pi("ruleFuzz", v)
    var ruleBonus: Int get() = gi("ruleBonus", 1); set(v) = pi("ruleBonus", v)
    var ruleZone: Int get() = gi("ruleZone", 0); set(v) = pi("ruleZone", v)

    // --- partie en cours ---
    var game: Game?
        get() = gs("game")?.let { runCatching { Game.fromJson(JSONObject(it)) }.getOrNull() }
        set(v) = ps("game", v?.toJson()?.toString())
    var ended: End?
        get() = gs("ended")?.let { runCatching { End.fromJson(JSONObject(it)) }.getOrNull() }
        set(v) = ps("ended", v?.toJson()?.toString())
    var joinedAt: Long get() = gl("joinedAt"); set(v) = pl("joinedAt", v)
    var gamePublished: Boolean get() = gb("gamePublished"); set(v) = pb("gamePublished", v)

    /** Dernière position de la cible (envoyée par la cible, ou reçue par un chasseur). */
    var last: Position?
        get() = gs("last")?.let { runCatching { Position.fromJson(JSONObject(it)) }.getOrNull() }
        set(v) = ps("last", v?.toJson("")?.toString())
    var history: List<Position>
        get() = runCatching {
            val a = JSONArray(gs("history") ?: "[]")
            (0 until a.length()).map { Position.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        set(v) = ps("history", JSONArray(v.takeLast(MAX_HISTORY).map { it.toJson("") }).toString())
    var mates: Map<String, Mate>
        get() = runCatching {
            val o = JSONObject(gs("mates") ?: "{}")
            o.keys().asSequence().associateWith { Mate.fromJson(o.getJSONObject(it)) }
        }.getOrDefault(emptyMap())
        set(v) = ps("mates", JSONObject().apply { v.forEach { (k, m) -> put(k, m.toJson("")) } }.toString())
    var chats: List<Chat>
        get() = runCatching {
            val a = JSONArray(gs("chats") ?: "[]")
            (0 until a.length()).map { Chat.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        set(v) = ps("chats", JSONArray(v.takeLast(20).map { it.toJson("") }).toString())

    var lastOk: Long get() = gl("lastOk"); set(v) = pl("lastOk", v)
    var nextSendAt: Long get() = gl("nextSendAt"); set(v) = pl("nextSendAt", v)
    var bonusUsed: Int get() = gi("bonusUsed", 0); set(v) = pi("bonusUsed", v)
    var bonusPending: Boolean get() = gb("bonusPending"); set(v) = pb("bonusPending", v)
    var lostAlerted: Boolean get() = gb("lostAlerted"); set(v) = pb("lostAlerted", v)
    var outAlerted: Boolean get() = gb("outAlerted"); set(v) = pb("outAlerted", v)
    var lastMsgId: String? get() = gs("lastMsgId"); set(v) = ps("lastMsgId", v)
    var error: String? get() = gs("error"); set(v) = ps("error", v)

    /** Oublie les données de la partie (sans toucher au suivi des messages). */
    fun clearGameData() {
        prefs.edit().apply {
            GAME_KEYS.forEach { remove(it) }
        }.apply()
    }

    /** Repart de zéro avec un nouveau rôle. */
    fun resetGame(newRole: String) {
        prefs.edit().apply {
            GAME_KEYS.forEach { remove(it) }
            remove("lastMsgId"); remove("error")
            putString("role", newRole)
            putLong("joinedAt", System.currentTimeMillis())
        }.apply()
    }

    companion object {
        const val MAX_HISTORY = 30
        const val ROLE_NONE = "none"
        const val ROLE_TARGET = "target"
        const val ROLE_HUNTER = "hunter"
        private val GAME_KEYS = listOf(
            "game", "ended", "gamePublished", "last", "history", "mates", "chats", "lastOk",
            "nextSendAt", "bonusUsed", "bonusPending", "lostAlerted", "outAlerted",
        )
    }
}
