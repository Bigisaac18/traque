package fr.traque

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.util.UUID
import kotlin.math.max

class MainActivity : Activity() {
    private lateinit var store: Store

    private val red = Color.parseColor("#C62828")
    private val dark = Color.parseColor("#37474F")
    private val orange = Color.parseColor("#EF6C00")
    private val blue = Color.parseColor("#1565C0")
    private val grey = Color.parseColor("#9E9E9E")
    private val light = Color.parseColor("#E0E0E0")

    // accueil
    private lateinit var homeView: View
    private lateinit var nameInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var homeBatteryBtn: Button

    // règles (cible)
    private lateinit var rulesView: View
    private lateinit var rulesMap: MapView
    private var rulesMyLoc: MyLocationNewOverlay? = null
    private var zoneCenter: GeoPoint? = null
    private var zonePolygon: Polygon? = null
    private var showingRules = false

    // partie
    private lateinit var gameView: View
    private lateinit var statusText: TextView
    private lateinit var gameBatteryBtn: Button
    private lateinit var map: MapView
    private var myLoc: MyLocationNewOverlay? = null
    private lateinit var targetRow: LinearLayout
    private lateinit var hunterRow1: LinearLayout
    private lateinit var hunterRow2: LinearLayout
    private lateinit var bonusBtn: Button
    private var mapSig = ""
    private var centeredOn = ""

    // fin
    private lateinit var endView: View
    private lateinit var endTitle: TextView
    private lateinit var endText: TextView

    private var pendingAction: (() -> Unit)? = null
    private var pendingRequired = false

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 1_000) }
    }
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { refresh() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        Notifs.createChannels(this)
        Configuration.getInstance().apply {
            load(applicationContext, getSharedPreferences("osmdroid", MODE_PRIVATE))
            userAgentValue = packageName // exigé par la politique d'usage d'OpenStreetMap
            osmdroidBasePath = java.io.File(filesDir, "osmdroid")
            osmdroidTileCache = java.io.File(cacheDir, "osmdroid-tiles")
        }
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        rulesMap.onResume()
        store.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        handler.post(ticker)
        ensureService()
        setupMyLoc()
        rulesMyLoc?.enableMyLocation()
    }

    override fun onPause() {
        store.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        handler.removeCallbacks(ticker)
        myLoc?.disableMyLocation()
        rulesMyLoc?.disableMyLocation()
        map.onPause()
        rulesMap.onPause()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (showingRules && store.role == Store.ROLE_NONE) {
            closeRules()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun ensureService() {
        val role = store.role
        if (role == Store.ROLE_NONE || store.ended != null) return
        if (role == Store.ROLE_TARGET && !hasLoc()) return
        startForegroundService(Intent(this, GameService::class.java))
    }

    // =====================================================================
    // Construction de l'interface
    // =====================================================================

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun button(text: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 16f
        setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(color)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(10) }
    }

    private fun smallButton(text: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 12f
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(2), 0, dp(2), 0)
        setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(color)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(4), dp(2), dp(4), dp(2))
        views.forEach { addView(it) }
    }

    private fun label(text: String, size: Float = 14f, color: Int = Color.DKGRAY, top: Int = 16) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            setPadding(0, dp(top), 0, dp(4))
        }

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 30f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(red)
    }

    private fun newMap() = MapView(this).apply {
        setTileSource(TileSourceFactory.MAPNIK)
        setMultiTouchControls(true)
        zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        controller.setZoom(6.0)
        controller.setCenter(GeoPoint(46.6, 2.4)) // France, en attendant mieux
    }

    private fun buildUi(): View {
        homeView = buildHome()
        rulesView = buildRules()
        gameView = buildGame()
        endView = buildEnd()
        val container = FrameLayout(this)
        listOf(homeView, rulesView, gameView, endView).forEach { container.addView(it) }
        container.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        refresh()
        return container
    }

    // ---------------- accueil ----------------

    private fun buildHome(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        col.addView(title("Traque"))
        col.addView(label("Votre pseudo", top = 24))
        nameInput = EditText(this).apply {
            setText(store.name)
            hint = "ex. Léo"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            textSize = 20f
            isSingleLine = true
        }
        col.addView(nameInput)
        col.addView(label("Code de la partie (le même sur tous les téléphones)"))
        codeInput = EditText(this).apply {
            setText(store.code)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            textSize = 20f
            isSingleLine = true
        }
        col.addView(codeInput)
        col.addView(button("🎯  Je suis la cible (lancer la partie)", red) { onTargetClicked() })
        col.addView(button("🔎  Je suis chasseur (rejoindre)", dark) { onHunterClicked() })
        homeBatteryBtn = button("Autoriser le fonctionnement en arrière-plan", orange) { askIgnoreBattery() }
        col.addView(homeBatteryBtn)
        col.addView(label(
            "La cible choisit les règles et lance la partie. Les chasseurs peuvent rejoindre " +
                "avant ou pendant la partie.\n\nLe téléphone peut être verrouillé : l'appli continue " +
                "de tourner (une notification reste affichée). Si votre téléphone coupe quand même " +
                "l'appli, mettez la batterie de l'appli sur « Aucune restriction » dans ses réglages.",
            13f, Color.GRAY
        ))
        return ScrollView(this).apply { addView(col) }
    }

    private fun saveIdentity(): Boolean {
        val code = Relay.normalize(codeInput.text.toString())
        if (code.length < 3) { toast("Code trop court (3 caractères min.)"); return false }
        val name = nameInput.text.toString().trim().take(20)
        if (name.isEmpty()) { toast("Choisissez un pseudo"); return false }
        store.code = code
        store.name = name
        return true
    }

    private fun onTargetClicked() {
        if (!saveIdentity()) return
        withPermissions(required = true) { openRules() }
    }

    private fun onHunterClicked() {
        if (!saveIdentity()) return
        withPermissions(required = false) {
            store.resetGame(Store.ROLE_HUNTER)
            resetMap()
            startForegroundService(Intent(this, GameService::class.java))
            setupMyLoc()
            refresh()
            maybeAskBattery()
        }
    }

    // ---------------- règles ----------------

    private fun choiceRow(
        text: String, options: List<Pair<String, Int>>, get: () -> Int, set: (Int) -> Unit, after: () -> Unit = {},
    ): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(label(text, top = 12))
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btns = options.map { (t, _) ->
            Button(this).apply {
                this.text = t
                isAllCaps = false
                textSize = 13f
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(2), 0, dp(2), 0)
                layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
            }
        }
        fun paint() = btns.forEachIndexed { i, b ->
            val sel = options[i].second == get()
            b.backgroundTintList = ColorStateList.valueOf(if (sel) red else light)
            b.setTextColor(if (sel) Color.WHITE else Color.BLACK)
        }
        btns.forEachIndexed { i, b ->
            b.setOnClickListener { set(options[i].second); paint(); after() }
            r.addView(b)
        }
        paint()
        box.addView(r)
        return box
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildRules(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        col.addView(title("Règles"))
        col.addView(choiceRow("Position envoyée toutes les",
            listOf("2 min" to 2, "5 min" to 5, "10 min" to 10), { store.ruleInterval }, { store.ruleInterval = it }))
        col.addView(choiceRow("Durée de la partie",
            listOf("Illimitée" to 0, "30 min" to 30, "1 h" to 60, "2 h" to 120, "3 h" to 180),
            { store.ruleDuration }, { store.ruleDuration = it }))
        col.addView(choiceRow("Précision de la position envoyée",
            listOf("Exacte" to 0, "Floue ±100 m" to 100, "Floue ±300 m" to 300),
            { store.ruleFuzz }, { store.ruleFuzz = it }))
        col.addView(choiceRow("Positions bonus pour les chasseurs",
            listOf("Aucune" to 0, "1" to 1, "2" to 2, "3" to 3), { store.ruleBonus }, { store.ruleBonus = it }))
        col.addView(choiceRow("Zone de jeu (rayon)",
            listOf("Aucune" to 0, "500 m" to 500, "1 km" to 1000, "2 km" to 2000, "5 km" to 5000),
            { store.ruleZone }, { store.ruleZone = it }, { drawRulesZone(fit = true) }))
        col.addView(label("Touchez la carte pour placer le centre de la zone (par défaut : votre position).", 12f, Color.GRAY, 6))

        rulesMap = newMap()
        rulesMap.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                zoneCenter = p
                drawRulesZone(fit = false)
                return true
            }
            override fun longPressHelper(p: GeoPoint) = false
        }))
        rulesMap.setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(true); false }
        col.addView(rulesMap, LinearLayout.LayoutParams(-1, dp(300)))

        col.addView(Switch(this).apply {
            text = "Mode économie de batterie (position parfois moins précise)"
            isChecked = store.eco
            setPadding(0, dp(16), 0, 0)
            setOnCheckedChangeListener { _, c -> store.eco = c }
        })
        col.addView(button("Démarrer la partie", red) { startGame() })
        col.addView(button("Annuler", grey) { closeRules() })
        return ScrollView(this).apply { addView(col) }
    }

    @SuppressLint("MissingPermission")
    private fun openRules() {
        showingRules = true
        zoneCenter = null
        // centre la carte tout de suite sur la dernière position connue
        val lm = getSystemService(LocationManager::class.java)
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.let { zoneCenter = GeoPoint(it.latitude, it.longitude) }
        if (rulesMyLoc == null && hasLoc()) {
            rulesMyLoc = MyLocationNewOverlay(GpsMyLocationProvider(this), rulesMap).also { ov ->
                ov.enableMyLocation()
                ov.runOnFirstFix {
                    runOnUiThread {
                        if (zoneCenter == null) ov.myLocation?.let { zoneCenter = GeoPoint(it); drawRulesZone(fit = true) }
                    }
                }
                rulesMap.overlays.add(ov)
            }
        }
        drawRulesZone(fit = true)
        refresh()
    }

    private fun closeRules() {
        showingRules = false
        refresh()
    }

    private fun drawRulesZone(fit: Boolean) {
        zonePolygon?.let { rulesMap.overlays.remove(it) }
        zonePolygon = null
        val c = zoneCenter
        val r = store.ruleZone
        if (c != null && r > 0) {
            val z = Zone(c.latitude, c.longitude, r)
            zonePolygon = zoneCircle(rulesMap, z).also { rulesMap.overlays.add(it) }
            if (fit) fitZone(rulesMap, z)
        } else if (c != null && fit) {
            rulesMap.controller.setZoom(15.0)
            rulesMap.controller.setCenter(c)
        }
        rulesMap.invalidate()
    }

    private fun startGame() {
        val r = store.ruleZone
        val c = zoneCenter
        if (r > 0 && c == null) return toast("Touchez la carte pour placer la zone de jeu")
        val g = Game(
            id = UUID.randomUUID().toString().take(8),
            start = System.currentTimeMillis(),
            durationMin = store.ruleDuration,
            intervalMin = store.ruleInterval,
            fuzzM = store.ruleFuzz,
            bonus = store.ruleBonus,
            zone = if (r > 0 && c != null) Zone(c.latitude, c.longitude, r) else null,
            targetName = store.name,
        )
        store.resetGame(Store.ROLE_TARGET)
        store.game = g
        showingRules = false
        rulesMyLoc?.disableMyLocation()
        resetMap()
        startForegroundService(Intent(this, GameService::class.java))
        setupMyLoc()
        refresh()
        maybeAskBattery()
    }

    // ---------------- partie ----------------

    private fun buildGame(): View {
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            setBackgroundColor(dark)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setLineSpacing(0f, 1.2f)
            setOnClickListener { showRulesDialog() }
        }
        v.addView(statusText)
        gameBatteryBtn = Button(this).apply {
            text = "⚠ Autoriser le fonctionnement en arrière-plan"
            isAllCaps = false
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(orange)
            setOnClickListener { askIgnoreBattery() }
        }
        v.addView(gameBatteryBtn, LinearLayout.LayoutParams(-1, -2))

        map = newMap()
        v.addView(map, LinearLayout.LayoutParams(-1, 0, 1f))

        targetRow = row(
            smallButton("📍 Moi", blue) { centerOnMe() },
            smallButton("⭕ Zone", orange) { centerOnZone() },
            smallButton("✋ Attrapé !", red) { caught() },
            smallButton("Arrêter", grey) { stopAsTarget() },
        )
        bonusBtn = smallButton("⚡ Bonus", orange) { useBonus() }
        hunterRow1 = row(
            smallButton("🎯 Cible", red) { centerOnTarget() },
            smallButton("📍 Moi", blue) { centerOnMe() },
            smallButton("⭕ Zone", orange) { centerOnZone() },
            smallButton("🗺 Maps", dark) { openExternalMaps() },
        )
        hunterRow2 = row(
            bonusBtn,
            smallButton("💬 Message", blue) { sendMessage() },
            smallButton("✋ Attrapé !", red) { caught() },
            smallButton("Quitter", grey) { quitHunter() },
        )
        v.addView(targetRow)
        v.addView(hunterRow1)
        v.addView(hunterRow2)
        return v
    }

    private fun refreshGame() {
        val role = store.role
        val g = store.game
        val last = store.last
        val now = System.currentTimeMillis()
        val sb = StringBuilder()
        if (role == Store.ROLE_TARGET) {
            sb.append("🎯 Vous êtes la cible · partie ${store.code}")
            if (g != null) {
                val next = store.nextSendAt
                sb.append("\n📡 ")
                sb.append(if (next <= now || store.bonusPending) "Envoi de votre position…" else "Prochain envoi dans ${mmss(next - now)}")
                if (store.lastOk > 0) sb.append(" · dernier à ${Notifs.hhmm(store.lastOk)}")
                timeLeft(g)?.let { sb.append("\n⏱ $it") }
                if (g.bonus > 0) sb.append("\n⚡ Bonus restants aux chasseurs : ${max(0, g.bonus - store.bonusUsed)}")
                if (last?.outOfZone == true) sb.append("\n⚠ VOUS ÊTES HORS ZONE ! Les chasseurs le savent.")
            }
        } else {
            sb.append("🔎 ${store.name} · partie ${store.code}")
            if (g == null) {
                sb.append("\nEn attente que la cible lance la partie…")
            } else {
                if (last == null) {
                    sb.append("\n🎯 Pas encore de position de ${g.targetName}")
                } else {
                    sb.append("\n🎯 ${g.targetName} vue à ${Notifs.hhmm(last.fixTime)} (${Notifs.ago(last.fixTime)}) · ±${last.accuracy.toInt()} m")
                    if (last.battery >= 0) sb.append(" · 🔋 ${last.battery} %")
                    distanceTo(last)?.let { sb.append(" · à $it") }
                    if (last.outOfZone) sb.append("\n⚠ La cible est HORS ZONE !")
                }
                val ref = last?.sent ?: g.start
                val next = ref + g.intervalMs
                when {
                    now < next -> sb.append("\n⏱ Prochaine position ≈ ${Notifs.hhmm(next)}")
                    now - next > 10 * 60_000 -> sb.append("\n⚠ Pas de nouvelles depuis ${Notifs.durationText(now - ref)}")
                    else -> sb.append("\n⏱ Prochaine position imminente…")
                }
                timeLeft(g)?.let { sb.append(" · $it") }
                store.chats.lastOrNull()?.let { sb.append("\n💬 ${it.name} : ${it.text} (${Notifs.ago(it.t)})") }
            }
        }
        store.error?.let { sb.append("\n⚠ $it") }
        if (g != null) sb.append("\nⓘ Touchez ici pour voir les règles")
        statusText.text = sb

        targetRow.visibility = if (role == Store.ROLE_TARGET) View.VISIBLE else View.GONE
        hunterRow1.visibility = if (role == Store.ROLE_HUNTER) View.VISIBLE else View.GONE
        hunterRow2.visibility = hunterRow1.visibility
        val left = g?.let { max(0, it.bonus - store.bonusUsed) } ?: 0
        bonusBtn.text = "⚡ Bonus ($left)"
        bonusBtn.alpha = if (left > 0) 1f else 0.5f

        renderMap()
    }

    private fun mmss(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun timeLeft(g: Game): String? =
        if (g.durationMin == 0) null else "Reste ${Notifs.durationText(g.endsAt - System.currentTimeMillis())}"

    private fun distanceTo(p: Position): String? {
        val me = myLoc?.myLocation ?: return null
        val d = distanceM(me.latitude, me.longitude, p.lat, p.lon)
        return if (d < 1000) "${d.toInt()} m de vous" else "%.1f km de vous".format(d / 1000)
    }

    // ---------------- carte de la partie ----------------

    private fun renderMap() {
        val role = store.role
        val g = store.game
        val last = store.last
        val mates = store.mates
        val sig = listOf(
            role, g?.id, g?.zone, last?.sent,
            mates.values.joinToString { it.id + it.t }, System.currentTimeMillis() / 60_000,
        ).joinToString("|")
        if (sig == mapSig) return
        mapSig = sig

        map.overlays.removeAll { it !is MyLocationNewOverlay }
        g?.zone?.let { map.overlays.add(zoneCircle(map, it)) }

        if (role == Store.ROLE_HUNTER) {
            // trace de la cible
            val hist = store.history
            if (hist.size > 1) {
                map.overlays.add(Polyline(map).apply {
                    setPoints(hist.map { GeoPoint(it.lat, it.lon) })
                    outlinePaint.color = Color.argb(150, 198, 40, 40)
                    outlinePaint.strokeWidth = dp(3).toFloat()
                    setOnClickListener { _, _, _ -> false }
                })
                hist.dropLast(1).forEach { p ->
                    map.overlays.add(dotMarker(map, GeoPoint(p.lat, p.lon), red, null, "Cible à ${Notifs.hhmm(p.fixTime)}", small = true))
                }
            }
            // les autres chasseurs
            val now = System.currentTimeMillis()
            mates.values.forEach { m ->
                val fresh = now - m.t < 10 * 60_000
                map.overlays.add(dotMarker(
                    map, GeoPoint(m.lat, m.lon), if (fresh) blue else grey, m.name,
                    "${m.name} · ${Notifs.hhmm(m.t)} (${Notifs.ago(m.t)})",
                ))
            }
        }
        last?.let { p ->
            val pt = GeoPoint(p.lat, p.lon)
            map.overlays.add(Polygon(map).apply {
                points = Polygon.pointsAsCircle(pt, p.accuracy.toDouble().coerceAtLeast(5.0))
                fillPaint.color = Color.argb(40, 198, 40, 40)
                outlinePaint.color = Color.argb(140, 198, 40, 40)
                outlinePaint.strokeWidth = 2f
                setOnClickListener { _, _, _ -> false }
            })
            val lbl = if (role == Store.ROLE_TARGET) "Vu par les chasseurs ${Notifs.hhmm(p.fixTime)}"
                else "${g?.targetName ?: "Cible"} ${Notifs.hhmm(p.fixTime)}"
            map.overlays.add(dotMarker(map, pt, red, lbl, lbl))
        }
        // garder ma position au-dessus
        myLoc?.let { map.overlays.remove(it); map.overlays.add(it) }
        map.invalidate()

        // recentrage automatique à chaque nouvelle position / nouvelle partie
        val key = last?.sent?.toString() ?: g?.id ?: ""
        if (key.isNotEmpty() && key != centeredOn) {
            centeredOn = key
            if (last != null) {
                if (map.zoomLevelDouble < 14) map.controller.setZoom(16.0)
                map.controller.animateTo(GeoPoint(last.lat, last.lon))
            } else {
                g?.zone?.let { fitZone(map, it) }
            }
        }
    }

    private fun resetMap() {
        map.overlays.clear()
        myLoc?.disableMyLocation()
        myLoc = null
        mapSig = ""
        centeredOn = ""
    }

    private fun setupMyLoc() {
        if (store.role == Store.ROLE_NONE || !hasLoc()) return
        if (myLoc == null) {
            myLoc = MyLocationNewOverlay(GpsMyLocationProvider(this), map).also { ov ->
                map.overlays.add(ov)
                ov.runOnFirstFix {
                    runOnUiThread {
                        if (centeredOn.isEmpty() && store.last == null && store.game?.zone == null) {
                            ov.myLocation?.let { map.controller.setZoom(16.0); map.controller.animateTo(it) }
                        }
                    }
                }
            }
        }
        myLoc?.enableMyLocation()
    }

    private fun zoneCircle(m: MapView, z: Zone) = Polygon(m).apply {
        points = Polygon.pointsAsCircle(GeoPoint(z.lat, z.lon), z.radius.toDouble())
        fillPaint.color = Color.argb(22, 239, 108, 0)
        outlinePaint.color = orange
        outlinePaint.strokeWidth = dp(3).toFloat()
        setOnClickListener { _, _, _ -> false }
    }

    private fun fitZone(m: MapView, z: Zone) {
        val box = BoundingBox.fromGeoPoints(Polygon.pointsAsCircle(GeoPoint(z.lat, z.lon), z.radius * 1.15))
        if (m.width > 0 && m.height > 0) m.zoomToBoundingBox(box, false)
        else m.addOnFirstLayoutListener { _, _, _, _, _ -> m.zoomToBoundingBox(box, false) }
    }

    private fun dotMarker(m: MapView, p: GeoPoint, color: Int, label: String?, title: String, small: Boolean = false) =
        Marker(m).apply {
            position = p
            icon = dotIcon(color, label, small)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            this.title = title
        }

    /** Pastille de couleur, avec un nom à côté. */
    private fun dotIcon(color: Int, label: String?, small: Boolean): BitmapDrawable {
        val d = resources.displayMetrics.density
        val r = (if (small) 5f else 9f) * d
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * d; typeface = Typeface.DEFAULT_BOLD }
        val tw = label?.let { tp.measureText(it) + 6 * d } ?: 0f
        val half = r + 2 * d + tw
        val h = max(2 * (r + 2 * d), 20 * d)
        val bmp = Bitmap.createBitmap(max(1, (2 * half).toInt()), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = half
        val cy = h / 2
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE
        c.drawCircle(cx, cy, r + 2 * d, p)
        p.color = color
        c.drawCircle(cx, cy, r, p)
        if (label != null) {
            val x = cx + r + 4 * d
            val y = cy - (tp.descent() + tp.ascent()) / 2
            tp.style = Paint.Style.STROKE
            tp.strokeWidth = 4 * d
            tp.color = Color.WHITE
            c.drawText(label, x, y, tp)
            tp.style = Paint.Style.FILL
            tp.color = Color.BLACK
            c.drawText(label, x, y, tp)
        }
        return BitmapDrawable(resources, bmp)
    }

    private fun centerOnTarget() {
        val last = store.last ?: return toast("Pas encore de position de la cible")
        map.controller.animateTo(GeoPoint(last.lat, last.lon))
    }

    private fun centerOnZone() {
        val z = store.game?.zone ?: return toast("Pas de zone de jeu dans cette partie")
        fitZone(map, z)
    }

    private fun centerOnMe() {
        if (!hasLoc()) {
            withPermissions(required = false) {
                setupMyLoc()
                ensureService() // pour partager ma position avec les autres chasseurs
            }
            return
        }
        setupMyLoc()
        val me = myLoc?.myLocation ?: return toast("Recherche de votre position…")
        map.controller.animateTo(me)
    }

    private fun openExternalMaps() {
        val last = store.last ?: return toast("Pas encore de position de la cible")
        try { startActivity(Notifs.mapsIntent(last)) } catch (e: Exception) { toast("Aucune appli de carte installée") }
    }

    private fun showRulesDialog() {
        val g = store.game ?: return
        val msg = buildString {
            append("Cible : ${g.targetName}\n")
            append("Position toutes les ${g.intervalMin} min\n")
            append("Durée : ${if (g.durationMin == 0) "illimitée" else Notifs.durationText(g.durationMin * 60_000L)}")
            append(" (début à ${Notifs.hhmm(g.start)})\n")
            append("Précision : ${if (g.fuzzM == 0) "exacte" else "floue (±${g.fuzzM} m)"}\n")
            append("Bonus : ${g.bonus} (utilisés : ${store.bonusUsed})\n")
            append("Zone : ${g.zone?.let { if (it.radius >= 1000) "rayon ${it.radius / 1000} km" else "rayon ${it.radius} m" } ?: "aucune"}")
        }
        AlertDialog.Builder(this).setTitle("Règles de la partie").setMessage(msg).setPositiveButton("OK", null).show()
    }

    // ---------------- actions de jeu ----------------

    /** Envoie un message en arrière-plan puis lance [done] sur le thread UI. */
    private fun publish(o: JSONObject, done: (Boolean) -> Unit) {
        Thread {
            val ok = store.send(o, tries = 2)
            runOnUiThread { done(ok) }
        }.start()
    }

    private fun caught() {
        val g = store.game ?: return toast("La partie n'a pas encore commencé")
        AlertDialog.Builder(this)
            .setTitle("La cible est attrapée ?")
            .setMessage("La partie s'arrête pour tout le monde.")
            .setPositiveButton("Oui, attrapée !") { _, _ ->
                endGame(End(g.id, "caught", store.name, System.currentTimeMillis()))
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun stopAsTarget() {
        val g = store.game
        AlertDialog.Builder(this)
            .setMessage("Arrêter la partie ? Elle s'arrête pour tout le monde.")
            .setPositiveButton("Arrêter") { _, _ ->
                if (g == null) backHome() else endGame(End(g.id, "stopped", store.name, System.currentTimeMillis()))
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun endGame(end: End) {
        toast("Envoi aux autres joueurs…")
        publish(end.toJson()) { ok ->
            if (!ok) toast("Réseau indisponible : les autres n'ont peut-être pas été prévenus")
            stopService(Intent(this, GameService::class.java))
            store.ended = end
            refresh()
        }
    }

    private fun quitHunter() {
        AlertDialog.Builder(this)
            .setMessage("Quitter la partie sur ce téléphone ? Les autres continuent.")
            .setPositiveButton("Quitter") { _, _ -> backHome() }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun useBonus() {
        val g = store.game ?: return toast("La partie n'a pas encore commencé")
        val left = g.bonus - store.bonusUsed
        if (left <= 0) return toast("Plus de bonus disponible")
        AlertDialog.Builder(this)
            .setTitle("Utiliser un bonus ? ($left restant${if (left > 1) "s" else ""})")
            .setMessage("La cible devra envoyer sa position immédiatement. Le bonus est partagé entre tous les chasseurs.")
            .setPositiveButton("Utiliser") { _, _ ->
                publish(JSONObject().put("type", "bonus").put("game", g.id)) { ok ->
                    toast(if (ok) "Bonus envoyé ! Position dans un instant…" else "Échec de l'envoi (réseau ?)")
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun sendMessage() {
        val g = store.game ?: return toast("La partie n'a pas encore commencé")
        val quick = arrayOf(
            "Je la vois !", "Je suis sur sa trace", "Je bloque par ici", "Regroupement !",
            "J'ai besoin d'aide", "Fausse piste", "Autre…",
        )
        AlertDialog.Builder(this)
            .setTitle("Message aux chasseurs")
            .setItems(quick) { _, i ->
                if (i == quick.lastIndex) {
                    val input = EditText(this).apply { isSingleLine = true; hint = "Votre message" }
                    AlertDialog.Builder(this)
                        .setTitle("Message aux chasseurs")
                        .setView(input)
                        .setPositiveButton("Envoyer") { _, _ ->
                            val t = input.text.toString().trim().take(120)
                            if (t.isNotEmpty()) postChat(g, t)
                        }
                        .setNegativeButton("Annuler", null)
                        .show()
                } else postChat(g, quick[i])
            }
            .show()
    }

    private fun postChat(g: Game, text: String) {
        publish(Chat(store.deviceId, store.name, text, System.currentTimeMillis()).toJson(g.id)) { ok ->
            toast(if (ok) "Message envoyé" else "Échec de l'envoi (réseau ?)")
        }
    }

    private fun backHome() {
        stopService(Intent(this, GameService::class.java))
        store.resetGame(Store.ROLE_NONE)
        resetMap()
        refresh()
    }

    // ---------------- fin ----------------

    private fun buildEnd(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(64), dp(24), dp(24))
        }
        col.addView(TextView(this).apply { text = "Partie terminée"; textSize = 18f; setTextColor(Color.GRAY) })
        endTitle = TextView(this).apply {
            textSize = 30f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(red)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }
        col.addView(endTitle)
        endText = TextView(this).apply { textSize = 18f; gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }
        col.addView(endText)
        col.addView(button("Retour à l'accueil", dark) { backHome() })
        return ScrollView(this).apply { addView(col) }
    }

    private fun refreshEnd() {
        val e = store.ended ?: return
        val g = store.game
        val who = g?.targetName ?: "La cible"
        endTitle.text = when (e.reason) {
            "caught" -> "🎉 Cible attrapée !"
            "time" -> "⏱ Temps écoulé !"
            else -> "Partie arrêtée"
        }
        endText.text = buildString {
            append(when (e.reason) {
                "caught" -> "$who a été attrapée par ${e.by}."
                "time" -> "$who a survécu jusqu'au bout !"
                else -> "${e.by} a arrêté la partie."
            })
            g?.let { append("\n\nTemps de survie : ${Notifs.durationText(e.at - it.start)}") }
            if (g != null && g.bonus > 0) append("\nBonus utilisés : ${minOf(store.bonusUsed, g.bonus)} / ${g.bonus}")
        }
    }

    // =====================================================================
    // Affichage
    // =====================================================================

    private fun refresh() {
        val role = store.role
        val screen = when {
            role != Store.ROLE_NONE && store.ended != null -> endView
            role != Store.ROLE_NONE -> gameView
            showingRules -> rulesView
            else -> homeView
        }
        for (v in listOf(homeView, rulesView, gameView, endView)) {
            v.visibility = if (v === screen) View.VISIBLE else View.GONE
        }
        val ignoring = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        homeBatteryBtn.visibility = if (ignoring) View.GONE else View.VISIBLE
        gameBatteryBtn.visibility = if (ignoring) View.GONE else View.VISIBLE
        when (screen) {
            gameView -> refreshGame()
            endView -> refreshEnd()
        }
    }

    // =====================================================================
    // Permissions & batterie
    // =====================================================================

    private fun hasLoc() =
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    /** Demande localisation (+ notifications). [required] : la localisation est indispensable. */
    private fun withPermissions(required: Boolean, then: () -> Unit) {
        val needed = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return then()
        pendingAction = then
        pendingRequired = required
        requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, results: IntArray) {
        val action = pendingAction ?: return
        pendingAction = null
        if (pendingRequired && !hasLoc()) {
            Toast.makeText(this, "La localisation est nécessaire pour être la cible", Toast.LENGTH_LONG).show()
            return
        }
        action()
    }

    private fun maybeAskBattery() {
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) askIgnoreBattery()
    }

    @SuppressLint("BatteryLife")
    private fun askIgnoreBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
