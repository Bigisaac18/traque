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
 *  - cible : envoie sa position à l'intervalle choisi ;
 *  - chasseur : partage sa propre position, surveille la cible ;
 *  - tous : reçoivent les messages de la partie (positions, pouvoirs, fin).
 */
class GameService : Service() {
    companion object {
        const val EXTRA_FROM_BOOT = "fromBoot"
        private const val TICK_MS = 5_000L
        /** Rayon du pouvoir « brouiller ». */
        const val SCRAMBLE_M = 1000
        /** La position est mesurée jusqu'à 60 s avant l'heure d'envoi, pour partir pile à l'heure. */
        private const val PREFIX_MS = 60_000L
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
        locAllowed = useLoc
        if (role == Store.ROLE_HUNTER && useLoc) startHunterLocation()
        if (worker == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "traque:game")
                .apply { acquire() }
            worker = Thread(::loop, "game").apply { start() }
        }
        return START_STICKY
    }

    @Volatile private var locAllowed = false

    private fun terms() = Terms.of(store.game)

    private fun title() = when (store.role) {
        Store.ROLE_LOBBY -> "Salon de la partie"
        Store.ROLE_TARGET -> "Vous êtes ${if (terms().zombie) "un survivant" else "une cible"}"
        else -> if (terms().zombie) "Vous êtes un zombie" else "Traque en cours"
    }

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

                // l'organisateur publie la partie ; dans le salon, il la republie de temps en temps
                if (g != null && store.isHost) {
                    if (!g.started && now - lastDraftPub > 4 * 60_000) store.gamePublished = false
                    if (!store.gamePublished && store.send(g.toJson().put("pub", now))) {
                        store.gamePublished = true
                        lastDraftPub = now
                    }
                }
                val sig = helloSig()
                if (sig != lastHelloSig) helloDue = true
                val helloEvery = if (role == Store.ROLE_LOBBY) 60_000L else 5 * 60_000L
                if (helloDue || now - lastHello > helloEvery) sayHello()

                // juste après un envoi commun, on interroge souvent : tout le monde reçoit les positions en même temps
                val k = g?.takeIf { it.started }?.slotIndex(now) ?: -1
                val burst = g != null && k >= 0 && now - g.slotTime(k) < 90_000
                val pollMs = when {
                    role == Store.ROLE_LOBBY -> 5_000L
                    burst && role == Store.ROLE_HUNTER -> 4_000L
                    role == Store.ROLE_TARGET -> 30_000L
                    else -> 20_000L
                }
                if (now - lastPoll >= pollMs) {
                    lastPoll = now
                    poll()
                }
                store.ended?.let { finish(it); return }

                if (role == Store.ROLE_LOBBY) {
                    // la partie est lancée : tout le salon y entre automatiquement, avec le rôle choisi
                    val me = g?.roster?.firstOrNull { it.id == store.deviceId }
                    if (g != null && g.started) {
                        val myRole = me?.role ?: store.wantRole
                        store.enter(myRole, g)
                        helloDue = true
                        val t = Terms.of(g)
                        Notifs.alert(
                            this, Notifs.Kind.INFO, Notifs.ID_START, "La partie commence !",
                            if (myRole == Store.ROLE_TARGET) "Vous êtes ${if (t.zombie) "un survivant" else "une cible"}. Sauvez-vous !"
                            else if (t.zombie) "Vous êtes un zombie. À la chasse !" else "Vous êtes chasseur. Bonne chasse !"
                        )
                        continue
                    }
                    updateNotification()
                    Thread.sleep(TICK_MS)
                    continue
                }
                if (role == Store.ROLE_HUNTER && locAllowed && !hunterLocOn) startHunterLocation()
                // mode drapeaux : la cible a besoin de sa position en continu pour savoir si elle a atteint le drapeau
                if (role == Store.ROLE_TARGET && g != null && g.flagMin > 0 && locAllowed && !hunterLocOn) startHunterLocation()
                if (g != null) zoneTick(g, now)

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

    private var lastDraftPub = 0L
    private var lastHelloSig = ""

    private fun lobby() = store.role == Store.ROLE_LOBBY
    private fun helloRole() = if (lobby()) store.wantRole else store.role
    private fun helloSig() = listOf(helloRole(), store.name, store.emoji, store.game?.id ?: "", lobby()).joinToString("|")

    /** Signale sa présence (liste des joueurs, rôle choisi dans le salon). */
    private fun sayHello() {
        val now = System.currentTimeMillis()
        val g = store.game
        val sig = helloSig()
        val o = org.json.JSONObject().put("type", "hello").put("role", helloRole())
            .put("game", g?.id ?: "").put("t", now).put("lobby", lobby())
        if (store.send(o, tries = 1)) {
            lastHello = now
            helloDue = false
            lastHelloSig = sig
        } else {
            lastHello = now - 4 * 60_000 // réessai dans 1 min
            helloDue = false
            lastHelloSig = sig
        }
    }

    private fun finish(end: End) {
        val t = terms()
        val text = when {
            end.reason == "quit" -> null
            end.reason == "caught" && store.role == Store.ROLE_TARGET -> "Vous avez été attrapé·e par ${end.by} !"
            end.reason == "caught" && t.zombie -> "Tous les survivants ont été mordus : victoire des zombies !"
            end.reason == "caught" -> "Toutes les cibles ont été attrapées !"
            end.reason == "time" && t.zombie -> "Temps écoulé : les survivants ont gagné !"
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
        val tm = terms()
        val text = when {
            store.role == Store.ROLE_LOBBY ->
                if (g == null) "En attente de l'organisateur de la partie…"
                else if (g.started) "La partie a commencé : ouvrez l'appli pour la rejoindre"
                else "En attente du lancement · vous serez ${if (store.wantRole == Store.ROLE_TARGET) tm.target else tm.hunter}"
            g == null -> "En attente du lancement de la partie…"
            now < g.firstPosAt -> "Avance des ${tm.targets} : première position à ${Notifs.hhmm(g.firstPosAt)}"
            store.role == Store.ROLE_TARGET -> {
                if (store.lastOk > 0) "Dernier envoi de votre position à ${Notifs.hhmm(store.lastOk)}" else "Votre position sera envoyée sans prévenir"
            }
            else -> store.targets.values.filter { !it.caught }.joinToString(" · ") { t ->
                t.last?.let { "${t.name} vue à ${Notifs.hhmm(it.fixTime)}" + if (it.outOfZone) " (HORS ZONE)" else "" }
                    ?: "${t.name} : pas encore de position"
            }.ifEmpty { "En attente des ${tm.targets}…" }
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
        freshPos.clear()
        for ((_, o) in msgs) {
            try {
                process(o, catchUp)
            } catch (_: Exception) {
            }
        }
        msgs.lastOrNull()?.let { store.lastMsgId = it.first }
        notifyFreshPositions()
    }

    /** Nouvelles positions reçues lors de cette lecture : (cible, position). */
    private val freshPos = mutableListOf<Pair<String, Position>>()

    /** Une seule notification pour toutes les cibles qui ont envoyé en même temps. */
    private fun notifyFreshPositions() {
        if (freshPos.isEmpty() || store.role != Store.ROLE_HUNTER) return
        val tm = terms()
        val ts = store.targets
        val list = freshPos.distinctBy { it.first }
        freshPos.clear()
        list.forEach { Notifs.cancel(this, Notifs.idFor(Notifs.P_LOST, it.first)) }
        val title = if (list.size == 1) {
            val (id, p) = list[0]
            "📍 Nouvelle position de ${ts[id]?.name ?: "?"}" + if (p.scrambled) " (brouillée)" else ""
        } else "📍 ${list.size} nouvelles positions"
        val text = list.joinToString(" · ") { (id, p) ->
            "${ts[id]?.emoji ?: tm.targetIcon} ${ts[id]?.name ?: "?"} ±${p.accuracy.toInt()} m" + if (p.scrambled) " 🌫" else ""
        } + " — toucher pour voir la carte"
        Notifs.alert(this, Notifs.Kind.POSITION, Notifs.idFor(Notifs.P_POSITION, "all"), title, text)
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
            val p = Player(from, name, emo.ifEmpty { "🙂" }, o.optString("role"), o.optLong("t", now), o.optString("game"))
            store.players = store.players + (from to p)
            val g = store.game
            if (p.role == Store.ROLE_TARGET && !o.optBoolean("lobby") && g != null && g.started && p.game == g.id) {
                store.updateTarget(from, name, emo) { it }
            }
            return
        }
        if (type == "bye") {
            store.players = store.players - from
            return
        }

        if (type == "game") {
            // seuls les joueurs du salon suivent les annonces ; l'organisateur garde la sienne
            if (role != Store.ROLE_LOBBY || store.isHost) return
            val gm = Game.fromJson(o)
            if (gm.started && now > gm.endsAt) return
            if (!gm.started && now - o.optLong("pub", gm.created) > 10 * 60_000) return // salon abandonné
            val cur = store.game
            if (cur == null || gm.id == cur.id || gm.created > cur.created) {
                if (cur != null && gm.id != cur.id) store.clearGameData()
                store.game = gm
            }
            return
        }

        val g = store.game ?: return
        if (o.optString("game") != g.id) return

        when (type) {
            "end" -> {
                val end = End.fromJson(o)
                if (role == Store.ROLE_LOBBY || (!store.isHost && end.at < store.joinedAt)) {
                    // partie annulée ou déjà finie avant qu'on la rejoigne : on attend la suivante
                    store.clearGameData()
                    if (role == Store.ROLE_LOBBY && !catchUp && !g.started) Notifs.alert(
                        this, Notifs.Kind.INFO, Notifs.ID_START, "Partie annulée", "${end.by} a annulé la partie."
                    )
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
                val tm = Terms.of(g)
                if (isNew && role == Store.ROLE_HUNTER && !catchUp) {
                    if (outAlert) Notifs.alert(
                        this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_OUT, from),
                        "⚠ $name est sorti·e de la zone !", "Position de ${Notifs.hhmm(p.fixTime)} en dehors de la zone de jeu."
                    )
                    freshPos += from to p
                }
                if (isNew && role == Store.ROLE_HUNTER) store.lastOk = now
            }
            "skip" -> {
                store.updateTarget(from, name, emo) { it.copy(skippedAt = o.optLong("t", now), lostAlerted = false) }
                if (role == Store.ROLE_HUNTER && !catchUp) Notifs.alert(
                    this, Notifs.Kind.INFO, Notifs.idFor(Notifs.P_POWER, from),
                    "🙈 $name a utilisé un pouvoir", "Pas de position pour cet envoi : rendez-vous au suivant."
                )
            }
            "flag", "flagmiss" -> {
                val hit = type == "flag"
                val c = o.optInt("circle", 0)
                if (hit) store.updateTarget(from, name, emo) { it.copy(flags = o.optInt("n", it.flags + 1)) }
                if (role == Store.ROLE_HUNTER && !catchUp) Notifs.alert(
                    this, Notifs.Kind.INFO, Notifs.idFor(Notifs.P_FLAG, from),
                    if (hit) "🚩 $name a atteint son drapeau" else "🚩 $name a raté son drapeau !",
                    if (c > 0) "Sa position est maintenant floue à ±$c m." else "Sa position est maintenant exacte !"
                )
            }
            "hpos" -> {
                val m = Mate.fromJson(o)
                if (!mine) store.mates = store.mates + (from to m)
                val tr = store.trails
                val pts = tr[from].orEmpty()
                if (pts.lastOrNull() != (m.lat to m.lon)) store.trails = tr + (from to pts + (m.lat to m.lon))
            }
            "caught" -> {
                val tid = o.optString("target")
                val quit = o.optBoolean("quit", false)
                val at = o.optLong("at", now)
                val by = o.optString("by", name)
                store.updateTarget(tid, o.optString("tname"), o.optString("temo")) {
                    if (it.caught) it else it.copy(caughtBy = if (quit) "" else by, caughtAt = at)
                }
                val tm = Terms.of(g)
                var r = role
                if (tid == me && role == Store.ROLE_TARGET) {
                    if (!g.zombie || quit) {
                        store.ended = End(g.id, if (quit) "quit" else "caught", by, at)
                        return
                    }
                    // mode zombie : le survivant mordu devient zombie
                    store.role = Store.ROLE_HUNTER
                    r = Store.ROLE_HUNTER
                    store.scramblePending = false
                    store.skipPending = false
                    helloDue = true
                    if (locAllowed) startHunterLocation()
                    Notifs.alert(
                        this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_CAUGHT, tid),
                        "🧟 Vous avez été mordu·e par $by", "Vous êtes maintenant un zombie : à vous de chasser les survivants !"
                    )
                } else if (r == Store.ROLE_HUNTER && !catchUp && !mine) {
                    val tname = store.targets[tid]?.name ?: "Une ${tm.target}"
                    Notifs.alert(
                        this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_CAUGHT, tid),
                        when {
                            quit -> "$tname a abandonné"
                            tm.zombie -> "🧟 $tname a été mordu·e par $by !"
                            else -> "✋ $tname attrapé·e par $by !"
                        },
                        store.targets.values.count { !it.caught }.let { n ->
                            if (n == 0) "Plus aucun·e ${tm.target} en jeu."
                            else "Encore $n ${if (n > 1) tm.targets else tm.target} en jeu."
                        }
                    )
                } else if (r == Store.ROLE_TARGET && tm.zombie && !quit && !catchUp) {
                    val tname = store.targets[tid]?.name ?: "Un survivant"
                    Notifs.alert(
                        this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_CAUGHT, tid),
                        "🧟 $tname a été mordu·e !", "Un zombie de plus… Restez sur vos gardes."
                    )
                }
                // toutes les cibles attrapées : fin de partie pour les chasseurs
                val all = store.targets.values
                if (r == Store.ROLE_HUNTER && all.isNotEmpty() && all.all { it.caught }) {
                    store.ended = End(g.id, "caught", by, at)
                }
            }
        }
    }

    // ---------------- cible ----------------

    @Volatile private var preFix: Location? = null
    private var preFixSlot = -2
    private var retryAt = 0L

    /** Envoie la position à chaque heure d'envoi commune (calendrier partagé par tous). */
    private fun targetTick(g: Game, now0: Long) {
        if (g.flagMin > 0) flagTick(g, now0)
        var now = now0
        if (now < retryAt) return
        var k = store.lastSlot + 1
        val due = g.slotIndex(now)
        if (due > k) k = due // envoi raté (pas de réseau…) : on passe directement au plus récent
        val t = g.slotTime(k)
        if (now < t - PREFIX_MS) return
        if (now < t) {
            // mesure un peu avant, envoi pile à l'heure : tout le monde part en même temps
            if (preFixSlot != k) {
                preFix = currentFix(g)
                preFixSlot = k
            }
            now = System.currentTimeMillis()
            if (now < t) Thread.sleep(t - now)
        }
        if (store.skipPending) {
            val o = JSONObject().put("type", "skip").put("game", g.id).put("t", t).put("slot", k)
            if (store.send(o)) {
                store.skipPending = false
                store.lastSlot = k
                store.updateTarget(store.deviceId, store.name, store.emoji) { it.copy(skippedAt = t) }
            } else retryAt = System.currentTimeMillis() + 30_000
            return
        }
        val fix = (if (preFixSlot == k) preFix else null) ?: currentFix(g)
        sendPosition(g, k, fix)
    }

    /** Position actuelle : celle suivie en continu si elle est récente, sinon une mesure. */
    private fun currentFix(g: Game): Location? {
        val f = myFix
        if (hunterLocOn && f != null && System.currentTimeMillis() - f.time < 30_000) return f
        return getFix(store.eco)
    }

    private fun sendPosition(g: Game, k: Int, loc: Location?) {
        var now = System.currentTimeMillis()
        if (loc == null) {
            store.error = "Pas de position GPS — nouvel essai dans 30 s"
            retryAt = now + 30_000
            return
        }
        // dernières nouvelles des chasseurs, pour la photo prise au moment de l'envoi
        poll()
        if (store.role != Store.ROLE_TARGET || store.ended != null) return
        now = System.currentTimeMillis()
        val zone = g.zoneAt(now)
        val out = zone?.let { !it.contains(loc.latitude, loc.longitude) } ?: false
        val scramble = store.scramblePending
        val flagFuzz = if (g.flagMin > 0) store.flagCircle(g) else 0
        val fuzz = maxOf(g.fuzzM, flagFuzz, if (scramble) SCRAMBLE_M else 0)
        var lat = loc.latitude
        var lon = loc.longitude
        var acc = loc.accuracy
        if (fuzz > 0) {
            // position volontairement floue : décalage aléatoire, le vrai point reste dans le cercle
            randomInCircle(lat, lon, fuzz.toDouble()).let { lat = it.first; lon = it.second }
            acc = max(acc, fuzz.toFloat())
        }
        val p = Position(lat, lon, acc, loc.time, battery(), now, out, scramble)
        if (store.send(p.toJson(g.id).put("slot", k))) {
            var alertOut = false
            store.updateTarget(store.deviceId, store.name, store.emoji) { t ->
                alertOut = out && !t.outAlerted
                t.copy(history = (t.history + p).takeLast(TargetState.MAX_HISTORY), outAlerted = out)
            }
            store.lastOk = now
            store.lastSlot = k
            store.error = null
            if (scramble) store.scramblePending = false
            // la cible découvre où sont les chasseurs au moment où elle se dévoile (approximativement)
            val hf = g.hunterFuzzM.toDouble()
            store.seenHunters = store.mates
                .filterValues { now - it.t < 15 * 60_000 && store.targets[it.id]?.caught != false }
                .mapValues { (_, m) ->
                    if (hf <= 0) m else randomInCircle(m.lat, m.lon, hf).let { (la, lo) ->
                        m.copy(lat = la, lon = lo, accuracy = max(m.accuracy, hf.toFloat()))
                    }
                }
            store.seenAt = now
            if (alertOut) Notifs.alert(
                this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_OUT, store.deviceId),
                "⚠ Vous êtes hors zone !", "Les ${Terms.of(g).hunters} sont prévenus. Revenez dans la zone de jeu."
            )
        } else {
            store.error = "Envoi impossible (réseau ?) — nouvel essai dans 30 s"
            retryAt = now + 30_000
        }
    }

    // ---------------- drapeaux ----------------

    /** Un drapeau toutes les flagMin minutes : atteint, le cercle s'élargit ; manqué, il se resserre. */
    private fun flagTick(g: Game, now: Long) {
        val k = g.flagIndex(now)
        if (k < 0) return
        val me = myFix
        if (k > store.flagIdx) {
            // le drapeau précédent n'a pas été atteint à temps : pénalité
            if (store.flagIdx >= 0 && !store.flagReached) {
                store.flagLevel = flagLevelAfter(store.flagLevel, reached = false)
                val c = store.flagCircle(g)
                Notifs.alert(
                    this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_FLAG, store.deviceId),
                    "🚩 Drapeau manqué !",
                    if (c > 0) "Pénalité : votre cercle perd un tiers, il passe à ±$c m." else "Pénalité : votre position est maintenant envoyée exacte !"
                )
                store.send(JSONObject().put("type", "flagmiss").put("game", g.id).put("circle", c), tries = 1)
            }
            if (me == null) return // nouveau drapeau dès qu'on a une position
            store.flagIdx = k
            store.flagReached = false
            store.flag = placeFlag(g, me, now)
            store.flagSince = now
            Notifs.alert(
                this, Notifs.Kind.INFO, Notifs.idFor(Notifs.P_FLAG, store.deviceId),
                "🚩 Nouveau drapeau !",
                "Atteignez-le avant ${Notifs.hhmm(g.flagTime(k + 1))}, sinon votre cercle se resserre."
            )
            return
        }
        val flag = store.flag ?: return
        if (store.flagReached || me == null) return
        if (me.accuracy <= 60 && distanceM(me.latitude, me.longitude, flag.first, flag.second) <= Game.FLAG_REACH) {
            var n = 0
            store.updateTarget(store.deviceId, store.name, store.emoji) { it.copy(flags = it.flags + 1).also { c -> n = c.flags } }
            store.flagLevel = flagLevelAfter(store.flagLevel, reached = true)
            val c = store.flagCircle(g)
            store.flagReached = true
            store.flag = null
            Notifs.alert(
                this, Notifs.Kind.INFO, Notifs.idFor(Notifs.P_FLAG, store.deviceId),
                "🚩 Drapeau atteint !",
                "Votre cercle passe à ±$c m. Prochain drapeau à ${Notifs.hhmm(g.flagTime(k + 1))}."
            )
            store.send(JSONObject().put("type", "flag").put("game", g.id).put("n", n).put("circle", c))
        }
    }

    /** Nouveau drapeau entre 300 et 800 m, dans la zone (celle à venir si elle rétrécit). */
    private fun placeFlag(g: Game, me: Location, now: Long): Pair<Double, Double> {
        val zone = g.nextZone(now)?.second ?: g.zoneAt(now)
        repeat(80) {
            val p = offsetM(me.latitude, me.longitude, 300 + Random.nextDouble() * 500, Random.nextDouble() * 2 * PI)
            if (zone == null || distanceM(p.first, p.second, zone.lat, zone.lon) <= zone.radius - 40) return p
        }
        return zone?.let { randomInCircle(it.lat, it.lon, it.radius * 0.8) }
            ?: offsetM(me.latitude, me.longitude, 500.0, Random.nextDouble() * 2 * PI)
    }

    // ---------------- battle royale ----------------

    private fun zoneTick(g: Game, now: Long) {
        if (!g.shrinks) return
        val st = g.zoneStage(now)
        val tm = Terms.of(g)
        if (st > store.zoneStage) {
            store.zoneStage = st
            store.zoneWarned = maxOf(store.zoneWarned, st)
            val z = g.zoneForStage(st)!!
            val out = store.role == Store.ROLE_TARGET && myFix?.let { !z.contains(it.latitude, it.longitude) } == true
            Notifs.alert(
                this, Notifs.Kind.URGENT, Notifs.idFor(Notifs.P_ZONE, "zone"),
                "⭕ La zone a rétréci" + if (st == Game.SHRINK_STAGES) " (zone finale)" else "",
                if (out) "Vous êtes dehors : rentrez vite, les ${tm.hunters} le verront !"
                else "Nouveau rayon : ${Notifs.km(z.radius.toDouble())}."
            )
        }
        val nz = g.nextZone(now) ?: return
        if (nz.first - now <= 2 * 60_000 && store.zoneWarned < st + 1) {
            store.zoneWarned = st + 1
            Notifs.alert(
                this, Notifs.Kind.INFO, Notifs.idFor(Notifs.P_ZONE, "zone"),
                "⭕ La zone rétrécit à ${Notifs.hhmm(nz.first)}",
                "Nouveau rayon : ${Notifs.km(nz.second.radius.toDouble())} (en pointillés sur la carte)."
            )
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
        // juste avant l'envoi commun : position fraîche pour la photo que prendront les cibles
        val next = g.slotTime(g.slotIndex(now) + 1)
        val preSlot = next - now in 0..45_000 && now - myLastPub > 60_000
        if (preSlot || (since >= 60_000 && moved >= 25) || since >= 5 * 60_000) {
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
        // dernier envoi prévu il y a plus de 10 min : chaque cible aurait dû l'envoyer
        val k = g.slotIndex(now - 10 * 60_000)
        if (k < 0) return
        val due = g.slotTime(k)
        for (t in store.targets.values) {
            if (t.caught || t.lostAlerted) continue
            val ref = maxOf(t.last?.sent ?: 0, t.skippedAt, g.firstPosAt)
            if (ref < due - 60_000) {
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
