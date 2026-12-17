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

    private fun title() = if (store.role == Store.ROLE_TARGET) "Vous êtes la cible" else "Traque en cours"

    // ---------------- boucle principale ----------------

    private fun loop() {
        var lastPoll = 0L
        try {
            while (true) {
                val role = store.role
                if (role == Store.ROLE_NONE) break
                val now = System.currentTimeMillis()
                val g = store.game

                if (role == Store.ROLE_TARGET && g != null && !store.gamePublished) {
                    if (store.send(g.toJson())) store.gamePublished = true
                }
                val pollMs = if (role == Store.ROLE_TARGET) 30_000L else 20_000L
                if (now - lastPoll >= pollMs) {
                    lastPoll = now
                    poll()
                }
                store.ended?.let { finish(it); return }

                if (g != null && now >= g.endsAt) {
                    val end = End(g.id, "time", "", g.endsAt)
                    if (role == Store.ROLE_TARGET) store.send(end.toJson())
                    store.ended = end
                    continue
                }
                if (g != null) {
                    if (role == Store.ROLE_TARGET) {
                        if (store.bonusPending || now >= store.nextSendAt) sendPosition(g)
                    } else {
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

    private fun finish(end: End) {
        val g = store.game
        val text = when (end.reason) {
            "caught" -> "${g?.targetName ?: "La cible"} a été attrapée par ${end.by} !"
            "time" -> "Temps écoulé : ${g?.targetName ?: "la cible"} a survécu !"
            else -> "${end.by} a arrêté la partie."
        }
        Notifs.alert(this, Notifs.ID_END, "Partie terminée", text)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateNotification() {
        val g = store.game
        val last = store.last
        val text = when {
            g == null -> "En attente que la cible lance la partie…"
            store.role == Store.ROLE_TARGET ->
                if (store.lastOk > 0) "Dernier envoi à ${Notifs.hhmm(store.lastOk)} · prochain vers ${Notifs.hhmm(store.nextSendAt)}"
                else "Envoi de votre position…"
            last == null -> "En attente de la première position de la cible…"
            else -> "Cible vue à ${Notifs.hhmm(last.fixTime)}" + if (last.outOfZone) " · HORS ZONE" else ""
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
        var newPos: Position? = null
        for ((_, o) in msgs) {
            try {
                process(o, catchUp)?.let { newPos = it }
            } catch (_: Exception) {
            }
        }
        msgs.lastOrNull()?.let { store.lastMsgId = it.first }
        newPos?.let { if (!catchUp) Notifs.newPosition(this, it) }
    }

    /** Traite un message ; renvoie la position de la cible si c'en est une nouvelle (chasseur). */
    private fun process(o: JSONObject, catchUp: Boolean): Position? {
        val role = store.role
        val from = o.optString("from")
        val name = o.optString("name", "?")
        val type = o.optString("type")
        val mine = from == store.deviceId

        if (type == "game") {
            if (role != Store.ROLE_HUNTER) return null
            val gm = Game.fromJson(o)
            val cur = store.game
            if (cur == null || (gm.start > cur.start && gm.id != cur.id)) {
                store.clearGameData()
                store.game = gm
                if (!catchUp) Notifs.alert(this, Notifs.ID_ALERT, "La partie commence !", "${gm.targetName} est la cible. Bonne chasse !")
            }
            return null
        }

        val g = store.game ?: return null
        if (o.optString("game") != g.id) return null

        when (type) {
            "end" -> {
                val end = End.fromJson(o)
                if (role == Store.ROLE_HUNTER && end.at < store.joinedAt) {
                    store.clearGameData() // partie déjà finie avant qu'on arrive : on attend la suivante
                } else {
                    store.ended = end
                }
            }
            "pos" -> if (role == Store.ROLE_HUNTER) {
                val p = Position.fromJson(o)
                val last = store.last
                if (last == null || p.sent > last.sent) {
                    store.history = store.history + p
                    store.last = p
                    store.lastOk = System.currentTimeMillis()
                    store.lostAlerted = false
                    Notifs.cancel(this, Notifs.ID_LOST)
                    if (p.outOfZone && !store.outAlerted) {
                        store.outAlerted = true
                        if (!catchUp) Notifs.alert(this, Notifs.ID_OUT, "⚠ La cible est sortie de la zone !", "Position de ${Notifs.hhmm(p.fixTime)} en dehors de la zone de jeu.")
                    }
                    if (!p.outOfZone) store.outAlerted = false
                    return p
                }
            }
            "hpos" -> if (role == Store.ROLE_HUNTER && !mine) {
                store.mates = store.mates + (from to Mate.fromJson(o))
            }
            "chat" -> if (role == Store.ROLE_HUNTER) {
                val c = Chat.fromJson(o)
                store.chats = store.chats + c
                if (!mine && !catchUp) Notifs.alert(this, Notifs.ID_MESSAGE, "💬 ${c.name}", c.text)
            }
            "bonus" -> {
                store.bonusUsed = store.bonusUsed + 1
                if (store.bonusUsed <= g.bonus) {
                    if (role == Store.ROLE_TARGET) {
                        store.bonusPending = true
                        if (!catchUp) Notifs.alert(this, Notifs.ID_BONUS, "⚡ Les chasseurs ont utilisé un bonus", "Votre position est envoyée maintenant !")
                    } else if (!mine && !catchUp) {
                        Notifs.alert(this, Notifs.ID_BONUS, "⚡ $name a utilisé un bonus", "Nouvelle position de la cible dans un instant.")
                    }
                }
            }
        }
        return null
    }

    // ---------------- cible ----------------

    private fun sendPosition(g: Game) {
        val loc = getFix(store.eco)
        val now = System.currentTimeMillis()
        if (loc == null) {
            store.error = "Pas de position GPS — nouvel essai dans 1 min"
            store.nextSendAt = now + 60_000
            return
        }
        val out = g.zone?.let { !it.contains(loc.latitude, loc.longitude) } ?: false
        var lat = loc.latitude
        var lon = loc.longitude
        var acc = loc.accuracy
        if (g.fuzzM > 0) {
            // position volontairement floue : décalage aléatoire, le vrai point reste dans le cercle
            val a = Random.nextDouble() * 2 * PI
            val d = sqrt(Random.nextDouble()) * g.fuzzM
            lat += d * cos(a) / 111_320.0
            lon += d * sin(a) / (111_320.0 * cos(Math.toRadians(loc.latitude)))
            acc = max(acc, g.fuzzM.toFloat())
        }
        val p = Position(lat, lon, acc, loc.time, battery(), now, out)
        if (store.send(p.toJson(g.id))) {
            store.last = p
            store.history = store.history + p
            store.lastOk = now
            store.error = null
            store.nextSendAt = now + g.intervalMs
            store.bonusPending = false
            if (out && !store.outAlerted) {
                store.outAlerted = true
                Notifs.alert(this, Notifs.ID_OUT, "⚠ Vous êtes hors zone !", "Les chasseurs sont prévenus. Revenez dans la zone de jeu.")
            }
            if (!out) store.outAlerted = false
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
            val m = Mate(store.deviceId, store.name, f.latitude, f.longitude, f.accuracy, f.time)
            if (store.send(m.toJson(g.id), tries = 1)) {
                myLastPub = now
                myLastPubFix = f
            }
        }
    }

    /** Prévient si la cible n'a rien envoyé depuis bien plus longtemps que prévu. */
    private fun checkLost(g: Game) {
        val now = System.currentTimeMillis()
        val ref = store.last?.sent ?: g.start
        if (now - ref > g.intervalMs + 10 * 60_000 && !store.lostAlerted) {
            store.lostAlerted = true
            Notifs.alert(
                this, Notifs.ID_LOST, "Pas de nouvelles de la cible",
                "Aucune position depuis ${Notifs.durationText(now - ref)} (batterie vide, plus de réseau ?)"
            )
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
