package fr.traque

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Tourne en arrière-plan pendant la partie, pour la cible comme pour les chasseurs :
 *  - cible : envoie sa position à l'intervalle choisi (ou tout de suite en cas de bonus) ;
 *  - chasseur : partage sa propre position, surveille la cible ;
 *  - tous : reçoivent les messages de la partie (positions, messages, bonus, fin).
 */
class GameService : Service() {
    companion object {
        const val EXTRA_FROM_BOOT = "fromBoot"
        private const val TICK_MS = 5_000L
        /** Rayon du pouvoir « brouiller ». */
        const val SCRAMBLE_M = 1000
    }

    private lateinit var store: Store
    @Volatile private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val looperThread = HandlerThread("gps").apply { start() }

    // position du chasseur (mise à jour en continu)
    @Volatile private var myFix: Location? = null
    private var hunterLocOn = false
    private var myLastPub = 0L
    private var myLastPubFix: Location? = null
    private val hunterListener = LocationListener { l ->
        val cur = myFix
        if (cur == null || l.time - cur.time > 30_000 || l.accuracy <= cur.accuracy) myFix = l
    }
    private var lastNotifText = ""
    private var polledOnce = false

    override fun onBind(intent: Intent?): IBinder? = null

    private fun hasLoc() =
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        store = Store(this)
        Notifs.createChannels(this)
        val role = store.role
        if (role == Store.ROLE_NONE || store.ended != null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val fromBoot = intent?.getBooleanExtra(EXTRA_FROM_BOOT, false) ?: false
        val useLoc = hasLoc() && (role == Store.ROLE_TARGET || !fromBoot)
        val loc = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        val type = when {
            Build.VERSION.SDK_INT < 29 -> 0
            role == Store.ROLE_TARGET -> loc
            Build.VERSION.SDK_INT >= 34 ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or (if (useLoc) loc else 0)
            else -> if (useLoc) loc else 0
        }
        try {
            ServiceCompat.startForeground(
                this, Notifs.ID_SERVICE, Notifs.service(this, title(), "Démarrage…"), type
            )
        } catch (e: Exception) {
            // ex. relancé par le système sans pouvoir accéder à la localisation
            Notifs.resume(this)
            stopSelf()
            return START_NOT_STICKY
        }
        Notifs.cancel(this, Notifs.ID_RESUME)
        if (role == Store.ROLE_HUNTER && useLoc) startHunterLocation()
        if (worker == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "traque:game")
                .apply { acquire() }
            worker = Thread(::loop, "game").apply { start() }
        }
        return START_STICKY
    }

    private fun title() = if (store.role == Store.ROLE_TARGET) "Vous êtes une cible" else "Traque en cours"

    // ---------------- boucle principale ----------------

    private var lastHello = 0L
    private var helloDue = true

    private fun loop() {
        var lastPoll = 0L
        try {
            while (true) {
                val role = store.role
                if (role == Store.ROLE_NONE) break
                val now = System.currentTimeMillis()
                val g = store.game

                if (role == Store.ROLE_TARGET && g != null && store.isHost && !store.gamePublished) {
                    if (store.send(g.toJson())) store.gamePublished = true
                }
                if (helloDue || now - lastHello > 5 * 60_000) sayHello()

                val pollMs = if (role == Store.ROLE_TARGET) 30_000L else 20_000L
                if (now - lastPoll >= pollMs) {
                    lastPoll = now
                    poll()
                }
                store.ended?.let { finish(it); return }

                if (g != null && now >= g.endsAt) {
                    val end = End(g.id, "time", "", g.endsAt)
                    if (store.isHost) store.send(end.toJson())
                    store.ended = end
                    continue
                }
                if (g != null) {
                    if (role == Store.ROLE_TARGET) targetTick(g, now)
                    else {
                        maybePublishMe(g)
                        checkLost(g)
                    }
                }
                updateNotification()
                Thread.sleep(TICK_MS)
            }
        } catch (_: InterruptedException) {
            return
        }
        stopSelf()
    }

    /** Signale sa présence (liste des joueurs). */
    private fun sayHello() {
        val now = System.currentTimeMillis()
        val g = store.game
        val o = org.json.JSONObject().put("type", "hello").put("role", store.role)
            .put("game", g?.id ?: "").put("t", now)
        if (store.send(o, tries = 1)) {
            lastHello = now
            helloDue = false
        } else lastHello = now - 4 * 60_000 // réessai dans 1 min
    }

    private fun finish(end: End) {
        val g = store.game
        val text = when {
            end.reason == "quit" -> null
            end.reason == "caught" && store.role == Store.ROLE_TARGET -> "Vous avez été attrapé·e par ${end.by} !"
            end.reason == "caught" -> "Toutes les cibles ont été attrapées !"
            end.reason == "time" -> "Temps écoulé : fin de la partie !"
            else -> "${end.by} a arrêté la partie."
        }
        if (text != null) Notifs.alert(this, Notifs.Kind.URGENT, Notifs.ID_END, "Partie terminée", text)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateNotification() {
        val g = store.game
        val now = System.currentTimeMillis()
        val text = when {
            g == null -> "En attente du lancement de la partie…"
            now < g.firstPosAt -> "Avance des cibles : première position à ${Notifs.hhmm(g.firstPosAt)}"
            store.role == Store.ROLE_TARGET ->
                if (store.lastOk > 0) "Dernier envoi à ${Notifs.hhmm(store.lastOk)} · prochain vers ${Notifs.hhmm(store.nextSendAt)}"
                else "Envoi de votre position…"
            else -> store.targets.values.filter { !it.caught }.joinToString(" · ") { t ->
                t.last?.let { "${t.name} vue à ${Notifs.hhmm(it.fixTime)}" + if (it.outOfZone) " (HORS ZONE)" else "" }
                    ?: "${t.name} : pas encore de position"
            }.ifEmpty { "En attente des cibles…" }
        }
        if (text != lastNotifText) {
            lastNotifText = text
            Notifs.update(this, title(), text)
        }
    }

    // ---------------- réception ----------------

    private fun poll() {
        // 1re lecture sans historique : on rattrape la partie sans notifier tout le passé
        val catchUp = store.lastMsgId == null && !polledOnce
        val msgs = try {
            Relay.poll(store.code, store.lastMsgId ?: "12h")
        } catch (e: Exception) {
            store.error = "Réseau indisponible"
            return
        }
        polledOnce = true
        if (store.error == "Réseau indisponible") store.error = null
        for ((_, o) in msgs) {
            try {
                process(o, catchUp)
            } catch (_: Exception) {
            }
        }
        msgs.lastOrNull()?.let { store.lastMsgId = it.first }
    }

    private fun process(o: JSONObject, catchUp: Boolean) {
        val role = store.role
        val me = store.deviceId
        val from = o.optString("from")
        val name = o.optString("name", "?")
        val emo = o.optString("emo", "")
        val type = o.optString("type")
        val mine = from == me
        val now = System.currentTimeMillis()

        if (type == "hello") {
            if (from.isEmpty()) return
            val p = Player(from, name, emo.ifEmpty { "🙂" }, o.optString("role"), o.optLong("t", now))
            store.players = store.players + (from to p)
            val g = store.game
            if (p.role == Store.ROLE_TARGET && g != null && o.optString("game") == g.id) {
                store.updateTarget(from, name, emo) { it }
            }
            return
        }

        if (type == "game") {
            val adopt = role == Store.ROLE_HUNTER || (role == Store.ROLE_TARGET && !store.isHost)
            if (!adopt) return
            val gm = Game.fromJson(o)
            val cur = store.game
            if (cur == null || (gm.start > cur.start && gm.id != cur.id)) {
                store.clearGameData()
                store.game = gm
                if (role == Store.ROLE_TARGET) {
                    store.scrambleLeft = gm.powers
                    store.skipLeft = gm.powers
                    store.updateTarget(me, store.name, store.emoji) { it }
                }
                helloDue = true
                if (!catchUp) Notifs.alert(
                    this, Notifs.Kind.INFO, Notifs.ID_START, "La partie commence !",
                    if (role == Store.ROLE_TARGET) "Vous êtes une des cibles. Sauvez-vous !"
                    else "${gm.hostName} a lancé la partie. Bonne chasse !"
                )
            }
            return
        }

        val g = store.game ?: return
        if (o.optString("game") != g.id) return

        when (type) {
            "end" -> {
                val end = End.fromJson(o)
                if (!store.isHost && end.at < store.joinedAt) {
                    store.clearGameData() // partie déjà finie avant qu'on arrive : on attend la suivante
                } else {
                    store.ended = end
                }
            }
            "pos" -> {
                val p = Position.fromJson(o)
                var isNew = false
                var outAlert = false
                store.updateTarget(from, name, emo) { t ->
                    val last = t.last
                    if (last != null && p.sent <= last.sent) return@updateTarget t
                    isNew = true
                    outAlert = p.outOfZone && !t.outAlerted
                    t.copy(
                        history = (t.history + p).takeLast(TargetState.MAX_HISTORY),
                        lostAlerted = false,
                        outAlerted = if (p.outOfZone) true else false,
                    )
                }
                if (isNew && role == Store.ROLE_HUNTER && !catchUp) {
                    Notifs.cancel(this, Notifs.idFor(Notifs.P_LOST, from))
                    if (outAlert) Notifs.alert(
                        this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_OUT, from),
                        "⚠ $name est sortie de la zone !", "Position de ${Notifs.hhmm(p.fixTime)} en dehors de la zone de jeu."
                    ) else Notifs.alert(
                        this, Notifs.Kind.POSITION, Notifs.idFor(Notifs.P_POSITION, from),
                        "📍 Nouvelle position de $name" + if (p.scrambled) " (brouillée)" else "",
                        "${Notifs.hhmm(p.fixTime)} · ±${p.accuracy.toInt()} m — toucher pour voir la carte"
                    )
                }
                if (isNew && role == Store.ROLE_HUNTER) store.lastOk = now
            }
            "skip" -> {
                store.updateTarget(from, name, emo) { it.copy(skippedAt = o.optLong("t", now), lostAlerted = false) }
                if (role == Store.ROLE_HUNTER && !catchUp) Notifs.alert(
                    this, Notifs.Kind.INFO, Notifs.idFor(Notifs.P_POWER, from),
                    "🙈 $name a utilisé un pouvoir", "Elle saute son prochain envoi de position."
                )
            }
            "hpos" -> {
                val m = Mate.fromJson(o)
                if (!mine) store.mates = store.mates + (from to m)
                val tr = store.trails
                val pts = tr[from].orEmpty()
                if (pts.lastOrNull() != (m.lat to m.lon)) store.trails = tr + (from to pts + (m.lat to m.lon))
            }
            "chat" -> if (role == Store.ROLE_HUNTER) {
                val c = Chat.fromJson(o)
                store.chats = store.chats + c
                if (!mine && !catchUp) Notifs.alert(this, Notifs.Kind.MESSAGE, Notifs.ID_MESSAGE, "💬 ${c.emoji} ${c.name}", c.text)
            }
            "bonus" -> {
                store.bonusUsed = store.bonusUsed + 1
                if (store.bonusUsed <= g.bonus) {
                    if (role == Store.ROLE_TARGET) {
                        store.bonusPending = true
                        if (!catchUp) Notifs.alert(this, Notifs.Kind.INFO, Notifs.ID_BONUS, "⚡ Les chasseurs ont utilisé un bonus", "Votre position va être envoyée tout de suite !")
                    } else if (!mine && !catchUp) {
                        Notifs.alert(this, Notifs.Kind.INFO, Notifs.ID_BONUS, "⚡ $name a utilisé un bonus", "Nouvelle position des cibles dans un instant.")
                    }
                }
            }
            "caught" -> {
                val tid = o.optString("target")
                val quit = o.optBoolean("quit", false)
                val at = o.optLong("at", now)
                val by = o.optString("by", name)
                store.updateTarget(tid, o.optString("tname"), o.optString("temo")) {
                    if (it.caught) it else it.copy(caughtBy = if (quit) "" else by, caughtAt = at)
                }
                if (tid == me && role == Store.ROLE_TARGET) {
                    store.ended = End(g.id, if (quit) "quit" else "caught", by, at)
                    return
                }
                val tname = store.targets[tid]?.name ?: "Une cible"
                if (role == Store.ROLE_HUNTER && !catchUp) Notifs.alert(
                    this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_CAUGHT, tid),
                    if (quit) "$tname a abandonné" else "✋ $tname attrapée par $by !",
                    store.targets.values.count { !it.caught }.let { n ->
                        if (n == 0) "Plus aucune cible en jeu." else "Encore $n cible${if (n > 1) "s" else ""} en jeu."
                    }
                )
                // toutes les cibles attrapées : fin de partie pour les chasseurs
                val all = store.targets.values
                if (role == Store.ROLE_HUNTER && all.isNotEmpty() && all.all { it.caught }) {
                    store.ended = End(g.id, "caught", by, at)
                }
            }
        }
    }

    // ---------------- cible ----------------

    private fun targetTick(g: Game, now: Long) {
        if (store.skipPending) {
            val o = JSONObject().put("type", "skip").put("game", g.id).put("t", now)
            if (store.send(o)) {
                store.skipPending = false
                store.nextSendAt = max(store.nextSendAt, max(now, g.firstPosAt)) + g.intervalMs
                store.updateTarget(store.deviceId, store.name, store.emoji) { it.copy(skippedAt = now) }
            }
        }
        if (now >= g.firstPosAt && (store.bonusPending || now >= store.nextSendAt)) sendPosition(g)
    }

    private fun sendPosition(g: Game) {
        val loc = getFix(store.eco)
        val now = System.currentTimeMillis()
        if (loc == null) {
            store.error = "Pas de position GPS — nouvel essai dans 1 min"
            store.nextSendAt = now + 60_000
            return
        }
        val out = g.zone?.let { !it.contains(loc.latitude, loc.longitude) } ?: false
        val scramble = store.scramblePending
        val fuzz = if (scramble) max(g.fuzzM, SCRAMBLE_M) else g.fuzzM
        var lat = loc.latitude
        var lon = loc.longitude
        var acc = loc.accuracy
        if (fuzz > 0) {
            // position volontairement floue : décalage aléatoire, le vrai point reste dans le cercle
            val a = Random.nextDouble() * 2 * PI
            val d = sqrt(Random.nextDouble()) * fuzz
            lat += d * cos(a) / 111_320.0
            lon += d * sin(a) / (111_320.0 * cos(Math.toRadians(loc.latitude)))
            acc = max(acc, fuzz.toFloat())
        }
        val p = Position(lat, lon, acc, loc.time, battery(), now, out, scramble)
        if (store.send(p.toJson(g.id))) {
            var alertOut = false
            store.updateTarget(store.deviceId, store.name, store.emoji) { t ->
                alertOut = out && !t.outAlerted
                t.copy(history = (t.history + p).takeLast(TargetState.MAX_HISTORY), outAlerted = out)
            }
            store.lastOk = now
            store.error = null
            store.nextSendAt = now + g.intervalMs
            store.bonusPending = false
            if (scramble) store.scramblePending = false
            if (alertOut) Notifs.alert(
                this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_OUT, store.deviceId),
                "⚠ Vous êtes hors zone !", "Les chasseurs sont prévenus. Revenez dans la zone de jeu."
            )
        } else {
            store.error = "Envoi impossible (réseau ?) — nouvel essai dans 1 min"
            store.nextSendAt = now + 60_000
        }
    }

    private fun battery() =
        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    /**
     * Mesure ponctuelle : le GPS n'est allumé que le temps d'obtenir la position.
     * Mode éco : réseau (Wi-Fi/antennes) d'abord, GPS court seulement si c'est trop imprécis.
     */
    @SuppressLint("MissingPermission")
    private fun getFix(eco: Boolean): Location? {
        val lm = getSystemService(LocationManager::class.java)
        fun fresh(provider: String, timeoutSec: Long): Location? {
            if (!runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)) return null
            var result: Location? = null
            val latch = CountDownLatch(1)
            val listener = LocationListener { l -> result = l; latch.countDown() }
            return try {
                lm.requestLocationUpdates(provider, 0L, 0f, listener, looperThread.looper)
                latch.await(timeoutSec, TimeUnit.SECONDS)
                result
            } catch (e: SecurityException) {
                null
            } finally {
                lm.removeUpdates(listener)
            }
        }
        if (eco) {
            val net = fresh(LocationManager.NETWORK_PROVIDER, 20)
            if (net != null && net.accuracy <= 100) return net
            return fresh(LocationManager.GPS_PROVIDER, 30) ?: net ?: lastKnown(lm)
        }
        return fresh(LocationManager.GPS_PROVIDER, 60) ?: fresh(LocationManager.NETWORK_PROVIDER, 20) ?: lastKnown(lm)
    }

    @SuppressLint("MissingPermission")
    private fun lastKnown(lm: LocationManager) =
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }

    // ---------------- chasseur ----------------

    @SuppressLint("MissingPermission")
    private fun startHunterLocation() {
        if (hunterLocOn) return
        val lm = getSystemService(LocationManager::class.java)
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER))
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 15_000L, 10f, hunterListener, looperThread.looper)
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 30_000L, 10f, hunterListener, looperThread.looper)
            hunterLocOn = true
        } catch (_: Exception) {
        }
    }

    /** Partage la position du chasseur : dès qu'il a bougé (max 1/min), sinon toutes les 5 min. */
    private fun maybePublishMe(g: Game) {
        val f = myFix ?: return
        val now = System.currentTimeMillis()
        val since = now - myLastPub
        val moved = myLastPubFix?.distanceTo(f)?.toDouble() ?: Double.MAX_VALUE
        if ((since >= 60_000 && moved >= 25) || since >= 5 * 60_000) {
            val m = Mate(store.deviceId, store.name, store.emoji, f.latitude, f.longitude, f.accuracy, f.time)
            if (store.send(m.toJson(g.id), tries = 1)) {
                myLastPub = now
                myLastPubFix = f
            }
        }
    }

    /** Prévient si une cible n'a rien envoyé depuis bien plus longtemps que prévu. */
    private fun checkLost(g: Game) {
        val now = System.currentTimeMillis()
        for (t in store.targets.values) {
            if (t.caught || t.lostAlerted) continue
            val ref = maxOf(t.last?.sent ?: 0, t.skippedAt, g.firstPosAt)
            if (now - ref > g.intervalMs + 10 * 60_000) {
                store.updateTarget(t.id, t.name, t.emoji) { it.copy(lostAlerted = true) }
                Notifs.alert(
                    this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_LOST, t.id),
                    "Pas de nouvelles de ${t.name}",
                    "Aucune position depuis ${Notifs.durationText(now - ref)} (batterie vide, plus de réseau ?)"
                )
            }
        }
    }

    override fun onDestroy() {
        worker?.interrupt()
        worker = null
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(hunterListener) }
        looperThread.quitSafely()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
