package fr.traque

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.integration.android.IntentIntegrator
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.util.UUID
import kotlin.math.max

class MainActivity : Activity(), SensorEventListener {
    private lateinit var store: Store
    private lateinit var pal: Palette

    // accueil
    private lateinit var homeView: View
    private lateinit var logo: ImageView
    private lateinit var avatarView: TextView
    private lateinit var nameInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var homeBatteryBtn: Button

    // règles (cible qui crée la partie)
    private lateinit var rulesView: View
    private lateinit var rulesMap: MapView
    private lateinit var lobbyText: TextView
    private var rulesMyLoc: MyLocationNewOverlay? = null
    private var zoneCenter: GeoPoint? = null
    private var zonePolygon: Polygon? = null
    private var showingRules = false
    @Volatile private var lobbyRunning = false

    // partie
    private lateinit var gameView: View
    private lateinit var statusText: TextView
    private lateinit var gameBatteryBtn: Button
    private lateinit var map: MapView
    private lateinit var compass: CompassView
    private var myLoc: MyLocationNewOverlay? = null
    private lateinit var targetRow1: LinearLayout
    private lateinit var targetRow2: LinearLayout
    private lateinit var hunterRow1: LinearLayout
    private lateinit var hunterRow2: LinearLayout
    private lateinit var bonusBtn: Button
    private lateinit var scrambleBtn: Button
    private lateinit var skipBtn: Button
    private var mapSig = ""
    private var centeredOn = ""
    private var selectedTarget: String? = null

    // fin
    private lateinit var endView: View
    private lateinit var endTitle: TextView
    private lateinit var endText: TextView
    private lateinit var endMap: MapView
    private var endSig = ""

    // boussole
    private var sensorManager: SensorManager? = null
    private var azimuth: Float? = null
    private var targetBearing: Float? = null

    private var pendingAction: (() -> Unit)? = null
    private var pendingRequired = false
    private var currentScreen: View? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 1_000) }
    }
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { refresh() }
    }

    // =====================================================================
    // Cycle de vie
    // =====================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        pal = Palette.of(this)
        Notifs.createChannels(this)
        Configuration.getInstance().apply {
            load(applicationContext, getSharedPreferences("osmdroid", MODE_PRIVATE))
            userAgentValue = packageName // exigé par la politique d'usage d'OpenStreetMap
            osmdroidBasePath = java.io.File(filesDir, "osmdroid")
            osmdroidTileCache = java.io.File(cacheDir, "osmdroid-tiles")
        }
        sensorManager = getSystemService(SensorManager::class.java)
        setContentView(buildUi())
        if (store.role == Store.ROLE_NONE) animateLogo()
    }

    override fun onResume() {
        super.onResume()
        listOf(map, rulesMap, endMap).forEach { it.onResume() }
        store.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        handler.post(ticker)
        ensureService()
        setupMyLoc()
        rulesMyLoc?.enableMyLocation()
        if (showingRules) startLobby()
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        store.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        handler.removeCallbacks(ticker)
        myLoc?.disableMyLocation()
        rulesMyLoc?.disableMyLocation()
        lobbyRunning = false
        sensorManager?.unregisterListener(this)
        listOf(map, rulesMap, endMap).forEach { it.onPause() }
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (showingRules && store.role == Store.ROLE_NONE) closeRules()
        else {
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

    private fun label(text: String, size: Float = 14f, top: Int = 14, color: Int = pal.sub) =
        textView(text, size, color).apply { setPadding(0, dp(top), 0, dp(4)) }

    private fun title(text: String) = textView(text, 30f, pal.red, bold = true)

    private fun cardBox() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = card(pal)
        elevation = dp(2).toFloat()
        setPadding(dp(16), dp(10), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
    }

    private fun input(text: String, hint: String, caps: Int) = EditText(this).apply {
        setText(text)
        this.hint = hint
        inputType = InputType.TYPE_CLASS_TEXT or caps
        textSize = 20f
        isSingleLine = true
        setTextColor(pal.text)
        setHintTextColor(pal.sub)
    }

    private fun buildUi(): View {
        homeView = buildHome()
        rulesView = buildRules()
        gameView = buildGame()
        endView = buildEnd()
        val container = FrameLayout(this).apply { setBackgroundColor(pal.bg) }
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
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        logo = ImageView(this).apply { setImageResource(R.drawable.logo) }
        col.addView(logo, LinearLayout.LayoutParams(dp(110), dp(110)))
        col.addView(textView("Traque", 38f, pal.red, bold = true, center = true).apply { setPadding(0, dp(8), 0, 0) })
        col.addView(textView("La chasse à l'homme entre amis", 15f, pal.sub, center = true))

        // identité
        val who = cardBox()
        who.addView(label("Vous", top = 2))
        avatarView = textView(store.emoji, 30f, pal.text, center = true).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.chip) }
            setOnClickListener { pickAvatar() }
        }
        nameInput = input(store.name, "Votre pseudo", InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        who.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(avatarView, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(12) })
            addView(nameInput, LinearLayout.LayoutParams(0, -2, 1f))
        })
        col.addView(who)

        // code de partie
        val codeCard = cardBox()
        codeCard.addView(label("Code de la partie (le même pour tout le monde)", top = 2))
        codeInput = input(store.code, "ex. FORET", InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        val scanBtn = smallButton("📷", pal.slate) { scanQr() }.apply {
            textSize = 20f
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(6) }
        }
        val shareBtn = smallButton("📤", pal.slate) { if (saveCode()) showInvite() }.apply {
            textSize = 20f
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(6) }
        }
        codeCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(codeInput, LinearLayout.LayoutParams(0, -2, 1f))
            addView(scanBtn)
            addView(shareBtn)
        })
        col.addView(codeCard)

        col.addView(View(this), LinearLayout.LayoutParams(1, dp(8)))
        col.addView(bigButton("🎯  Créer une partie (je suis la cible)", pal.red) { onCreateClicked() })
        col.addView(bigButton("🏃  Rejoindre comme cible", pal.redDark) { onJoinTargetClicked() })
        col.addView(bigButton("🔎  Rejoindre comme chasseur", pal.slate) { onHunterClicked() })
        homeBatteryBtn = bigButton("🔋  Autoriser le fonctionnement en arrière-plan", pal.orange) { askIgnoreBattery() }
        col.addView(homeBatteryBtn)
        col.addView(label(
            "Une cible crée la partie et choisit les règles. D'autres cibles et les chasseurs " +
                "la rejoignent avec le même code, avant ou pendant la partie.\n\n" +
                "Le téléphone peut être verrouillé : l'appli continue de tourner (une notification " +
                "reste affichée). Si votre téléphone coupe quand même l'appli, mettez la batterie " +
                "de l'appli sur « Aucune restriction » dans ses réglages.",
            13f, top = 18
        ))
        return ScrollView(this).apply { addView(col) }
    }

    private fun animateLogo() {
        logo.scaleX = 0.4f
        logo.scaleY = 0.4f
        logo.alpha = 0f
        logo.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(700)
            .setInterpolator(OvershootInterpolator(2f)).start()
    }

    private fun pickAvatar() {
        val list = Palette.EMOJIS.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Choisissez votre avatar")
            .setItems(list) { _, i ->
                store.emoji = list[i]
                avatarView.text = list[i]
            }
            .show()
    }

    private fun saveCode(): Boolean {
        val code = Relay.normalize(codeInput.text.toString())
        if (code.length < 3) { toast("Code trop court (3 caractères min.)"); return false }
        store.code = code
        codeInput.setText(code)
        return true
    }

    private fun saveIdentity(): Boolean {
        if (!saveCode()) return false
        val name = nameInput.text.toString().trim().take(20)
        if (name.isEmpty()) { toast("Choisissez un pseudo"); return false }
        store.name = name
        return true
    }

    private fun onCreateClicked() {
        if (!saveIdentity()) return
        withPermissions(required = true) { openRules() }
    }

    private fun onJoinTargetClicked() {
        if (!saveIdentity()) return
        withPermissions(required = true) { startRole(Store.ROLE_TARGET) }
    }

    private fun onHunterClicked() {
        if (!saveIdentity()) return
        withPermissions(required = false) { startRole(Store.ROLE_HUNTER) }
    }

    private fun startRole(role: String) {
        store.resetGame(role)
        resetMap()
        startForegroundService(Intent(this, GameService::class.java))
        setupMyLoc()
        refresh()
        maybeAskBattery()
    }

    // ---------------- invitation / QR ----------------

    private fun showInvite() {
        val code = store.code
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
        }
        val size = dp(240)
        col.addView(ImageView(this).apply { setImageBitmap(Qr.bitmap(Qr.content(code), size)) }, LinearLayout.LayoutParams(size, size))
        col.addView(textView(code, 28f, pal.text, bold = true, center = true).apply { setPadding(0, dp(12), 0, 0) })
        col.addView(textView("À scanner avec le bouton 📷 de l'appli", 13f, pal.sub, center = true))
        AlertDialog.Builder(this)
            .setTitle("Inviter des joueurs")
            .setView(col)
            .setPositiveButton("Envoyer par message") { _, _ ->
                val txt = "Rejoins ma partie de Traque 🎯\nCode de la partie : $code"
                startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, txt), "Inviter"
                ))
            }
            .setNegativeButton("Fermer", null)
            .show()
    }

    private fun scanQr() {
        IntentIntegrator(this)
            .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
            .setPrompt("Scannez le QR code de la partie")
            .setBeepEnabled(false)
            .setOrientationLocked(false)
            .initiateScan()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val r = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (r != null) {
            val code = Qr.parse(r.contents)
            if (code != null) {
                codeInput.setText(code)
                store.code = code
                toast("Code de la partie : $code")
            } else if (r.contents != null) toast("Ce QR code n'est pas une partie de Traque")
            return
        }
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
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
                minHeight = 0
                minimumHeight = 0
                stateListAnimator = null
                setPadding(dp(2), 0, dp(2), 0)
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
            }
        }
        fun paint() = btns.forEachIndexed { i, b ->
            val sel = options[i].second == get()
            b.background = rounded(if (sel) pal.red else pal.chip, 12)
            b.setTextColor(if (sel) Color.WHITE else pal.text)
            b.setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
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
        col.addView(title("Règles de la partie"))
        lobbyText = textView("", 14f, pal.text).apply {
            background = card(pal)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { showInvite() }
        }
        col.addView(lobbyText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        col.addView(choiceRow("Position envoyée toutes les",
            listOf("2 min" to 2, "5 min" to 5, "10 min" to 10), { store.ruleInterval }, { store.ruleInterval = it }))
        col.addView(choiceRow("Avance des cibles avant la 1re position",
            listOf("Aucune" to 0, "5 min" to 5, "10 min" to 10, "15 min" to 15), { store.ruleHead }, { store.ruleHead = it }))
        col.addView(choiceRow("Durée de la partie",
            listOf("Illimitée" to 0, "30 min" to 30, "1 h" to 60, "2 h" to 120, "3 h" to 180),
            { store.ruleDuration }, { store.ruleDuration = it }))
        col.addView(choiceRow("Précision de la position envoyée",
            listOf("Exacte" to 0, "±100 m" to 100, "±300 m" to 300), { store.ruleFuzz }, { store.ruleFuzz = it }))
        col.addView(choiceRow("Positions bonus pour les chasseurs",
            listOf("Aucune" to 0, "1" to 1, "2" to 2, "3" to 3), { store.ruleBonus }, { store.ruleBonus = it }))
        col.addView(choiceRow("Pouvoirs de chaque cible (brouiller / sauter un envoi)",
            listOf("Aucun" to 0, "1 de chaque" to 1, "2 de chaque" to 2), { store.rulePowers }, { store.rulePowers = it }))
        col.addView(choiceRow("Zone de jeu (rayon)",
            listOf("Aucune" to 0, "500 m" to 500, "1 km" to 1000, "2 km" to 2000, "5 km" to 5000),
            { store.ruleZone }, { store.ruleZone = it }, { drawRulesZone(fit = true) }))
        col.addView(label("Touchez la carte pour placer le centre de la zone (par défaut : votre position).", 12f, top = 6))

        rulesMap = MapUi.newMap(this, store.mapStyle, pal.dark)
        rulesMap.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                zoneCenter = p
                drawRulesZone(fit = false)
                return true
            }
            override fun longPressHelper(p: GeoPoint) = false
        }))
        rulesMap.setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(true); false }
        col.addView(rulesMap, LinearLayout.LayoutParams(-1, dp(300)).apply { topMargin = dp(4) })

        col.addView(Switch(this).apply {
            text = "Mode économie de batterie (position parfois moins précise)"
            setTextColor(pal.text)
            isChecked = store.eco
            setPadding(0, dp(16), 0, 0)
            setOnCheckedChangeListener { _, c -> store.eco = c }
        })
        col.addView(bigButton("Démarrer la partie", pal.red) { startGame() })
        col.addView(bigButton("Annuler", pal.grey) { closeRules() })
        return ScrollView(this).apply { addView(col) }
    }

    @SuppressLint("MissingPermission")
    private fun openRules() {
        showingRules = true
        zoneCenter = null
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
        lobbyText.text = "👥 Recherche des joueurs connectés…"
        drawRulesZone(fit = true)
        startLobby()
        refresh()
    }

    private fun closeRules() {
        showingRules = false
        lobbyRunning = false
        refresh()
    }

    /** Pendant le choix des règles : qui a déjà rejoint avec ce code ? */
    private fun startLobby() {
        if (lobbyRunning) return
        lobbyRunning = true
        val code = store.code
        val me = store.deviceId
        Thread {
            while (lobbyRunning) {
                val players = linkedMapOf<String, Player>()
                runCatching {
                    Relay.poll(code, "15m").forEach { (_, o) ->
                        if (o.optString("type") == "hello" && o.optString("from") != me) {
                            val p = Player.fromJson(o)
                            players[p.id] = p
                        }
                    }
                }
                runOnUiThread {
                    if (lobbyRunning) lobbyText.text = if (players.isEmpty())
                        "👥 Personne n'a encore rejoint « $code ».\n📤 Touchez ici pour inviter des joueurs."
                    else "👥 Déjà connectés :\n" + players.values.joinToString("\n") {
                        "${it.emoji} ${it.name} (${if (it.role == Store.ROLE_TARGET) "cible" else "chasseur"})"
                    } + "\n📤 Touchez ici pour en inviter d'autres."
                }
                try { Thread.sleep(10_000) } catch (_: InterruptedException) { break }
            }
        }.start()
    }

    private fun drawRulesZone(fit: Boolean) {
        zonePolygon?.let { rulesMap.overlays.remove(it) }
        zonePolygon = null
        val c = zoneCenter
        val r = store.ruleZone
        if (c != null && r > 0) {
            val z = Zone(c.latitude, c.longitude, r)
            zonePolygon = MapUi.zoneCircle(this, rulesMap, z, pal.orange).also { rulesMap.overlays.add(it) }
            if (fit) MapUi.fitZone(rulesMap, z)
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
            hostId = store.deviceId,
            hostName = store.name,
            headStartMin = store.ruleHead,
            powers = store.rulePowers,
        )
        store.resetGame(Store.ROLE_TARGET)
        store.game = g
        store.scrambleLeft = g.powers
        store.skipLeft = g.powers
        store.updateTarget(store.deviceId, store.name, store.emoji) { it }
        showingRules = false
        lobbyRunning = false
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
            setBackgroundColor(pal.bar)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setLineSpacing(0f, 1.2f)
            setOnClickListener { showRulesDialog() }
        }
        v.addView(statusText)
        gameBatteryBtn = Button(this).apply {
            text = "⚠ Autoriser le fonctionnement en arrière-plan"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(pal.orange, 0)
            setOnClickListener { askIgnoreBattery() }
        }
        v.addView(gameBatteryBtn, LinearLayout.LayoutParams(-1, -2))

        val mapBox = FrameLayout(this)
        map = MapUi.newMap(this, store.mapStyle, pal.dark)
        mapBox.addView(map)
        compass = CompassView(this, pal).apply { setOnClickListener { centerOnTarget(cycle = false) } }
        mapBox.addView(compass, FrameLayout.LayoutParams(dp(84), dp(98), Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(10), dp(10), 0)
        })
        v.addView(mapBox, LinearLayout.LayoutParams(-1, 0, 1f))

        val menu = { smallButton("⋯", pal.slate) { showMenu() }.apply { textSize = 20f } }
        targetRow1 = hRow(
            smallButton("📍 Moi", pal.blue) { centerOnMe() },
            smallButton("⭕ Zone", pal.orange) { centerOnZone() },
            smallButton("✋ Attrapé·e", pal.red) { caughtAsTarget() },
            menu(),
        )
        scrambleBtn = smallButton("🌫 Brouiller", pal.slate) { useScramble() }
        skipBtn = smallButton("🙈 Sauter un envoi", pal.slate) { useSkip() }
        targetRow2 = hRow(scrambleBtn, skipBtn)
        bonusBtn = smallButton("⚡ Bonus", pal.orange) { useBonus() }
        hunterRow1 = hRow(
            smallButton("🎯 Cible", pal.red) { centerOnTarget(cycle = true) },
            smallButton("📍 Moi", pal.blue) { centerOnMe() },
            smallButton("⭕ Zone", pal.orange) { centerOnZone() },
            menu(),
        )
        hunterRow2 = hRow(
            bonusBtn,
            smallButton("💬 Message", pal.blue) { sendMessage() },
            smallButton("✋ Attrapé !", pal.red) { caughtAsHunter() },
        )
        listOf(targetRow2, targetRow1, hunterRow2, hunterRow1).forEach {
            it.setBackgroundColor(pal.bg)
            v.addView(it)
        }
        v.setPadding(0, 0, 0, dp(4))
        return v
    }

    private fun SpannableStringBuilder.colored(text: String, color: Int, bold: Boolean = true): SpannableStringBuilder {
        val s = length
        append(text)
        setSpan(ForegroundColorSpan(color), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (bold) setSpan(StyleSpan(Typeface.BOLD), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return this
    }

    private fun light(c: Int): Int = Color.rgb(
        (Color.red(c) + 255 * 2) / 3, (Color.green(c) + 255 * 2) / 3, (Color.blue(c) + 255 * 2) / 3
    )

    private fun mmss(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) Notifs.durationText(ms) else "%d:%02d".format(s / 60, s % 60)
    }

    private fun refreshGame() {
        val role = store.role
        val g = store.game
        val now = System.currentTimeMillis()
        val targets = store.targets
        val sb = SpannableStringBuilder()

        if (role == Store.ROLE_TARGET) {
            sb.append("🎯 ${store.emoji} ${store.name} · cible · partie ${store.code}")
            if (g == null) sb.append("\nEn attente que la partie soit lancée…")
            else {
                if (now < g.firstPosAt) {
                    sb.append("\n⏳ Avance : ").colored(mmss(g.firstPosAt - now), light(pal.orange))
                        .append(" avant votre 1re position. Fuyez !")
                } else {
                    val next = store.nextSendAt
                    sb.append("\n📡 ")
                    if (next <= now || store.bonusPending) sb.append("Envoi de votre position…")
                    else sb.append("Prochain envoi dans ").colored(mmss(next - now), Color.WHITE)
                    if (store.lastOk > 0) sb.append(" · dernier à ${Notifs.hhmm(store.lastOk)}")
                }
                if (store.scramblePending) sb.append("\n🌫 Votre prochaine position sera brouillée")
                if (store.skipPending) sb.append("\n🙈 Envoi sauté en cours…")
                timeLeft(g)?.let { sb.append("\n⏱ $it") }
                if (g.bonus > 0) sb.append("\n⚡ Bonus restants aux chasseurs : ${max(0, g.bonus - store.bonusUsed)}")
                val hunters = store.players.values.count { it.role == Store.ROLE_HUNTER && now - it.t < 15 * 60_000 }
                val others = targets.values.count { it.id != store.deviceId && !it.caught }
                sb.append("\n👥 $hunters chasseur${if (hunters > 1) "s" else ""}")
                if (others > 0) sb.append(" · $others autre${if (others > 1) "s" else ""} cible${if (others > 1) "s" else ""}")
                if (targets[store.deviceId]?.last?.outOfZone == true)
                    sb.append("\n").colored("⚠ VOUS ÊTES HORS ZONE ! Les chasseurs le savent.", light(pal.orange))
            }
        } else {
            sb.append("🔎 ${store.emoji} ${store.name} · partie ${store.code}")
            if (g == null) sb.append("\nEn attente qu'une cible lance la partie…")
            else {
                if (now < g.firstPosAt) {
                    sb.append("\n⏳ Les cibles ont de l'avance : 1re position dans ")
                        .colored(mmss(g.firstPosAt - now), light(pal.orange))
                }
                if (targets.isEmpty()) sb.append("\n🎯 Aucune cible encore connectée")
                for (t in targets.values.sortedBy { it.caught }) {
                    sb.append("\n").colored("${t.emoji} ${t.name}", light(Palette.targetColor(t.id)))
                    val p = t.last
                    when {
                        t.caught -> sb.append(if (t.caughtBy.isNullOrEmpty()) " · a abandonné" else " · ✋ attrapée par ${t.caughtBy}")
                        p == null -> sb.append(" · pas encore de position")
                        else -> {
                            sb.append(" · ${Notifs.hhmm(p.fixTime)} (${Notifs.ago(p.fixTime)}) · ±${p.accuracy.toInt()} m")
                            if (p.battery >= 0) sb.append(" · 🔋${p.battery} %")
                            distanceTo(p)?.let { sb.append(" · ${Notifs.km(it)}") }
                            if (p.scrambled) sb.append(" · 🌫 brouillée")
                            if (p.outOfZone) sb.append(" · ").colored("HORS ZONE", light(pal.orange))
                            val ref = maxOf(p.sent, t.skippedAt)
                            if (now - ref > g.intervalMs + 10 * 60_000)
                                sb.append(" · ").colored("⚠ pas de nouvelles depuis ${Notifs.durationText(now - ref)}", light(pal.orange))
                        }
                    }
                }
                if (now >= g.firstPosAt) {
                    val nexts = targets.values.filter { !it.caught }
                        .map { maxOf(it.last?.sent ?: g.firstPosAt, it.skippedAt) + g.intervalMs }
                    nexts.minOrNull()?.let { n ->
                        sb.append(if (n > now) "\n⏱ Prochaine position ≈ ${Notifs.hhmm(n)}" else "\n⏱ Prochaine position imminente…")
                    }
                }
                timeLeft(g)?.let { sb.append(if (now >= g.firstPosAt) " · $it" else "\n⏱ $it") }
                store.chats.lastOrNull()?.let {
                    sb.append("\n💬 ").colored("${it.emoji} ${it.name}", light(Palette.hunterColor(it.from)))
                        .append(" : ${it.text} (${Notifs.ago(it.t)})")
                }
            }
        }
        store.error?.let { sb.append("\n").colored("⚠ $it", light(pal.orange)) }
        statusText.text = sb

        val isTarget = role == Store.ROLE_TARGET
        targetRow1.visibility = if (isTarget) View.VISIBLE else View.GONE
        targetRow2.visibility = if (isTarget && (g?.powers ?: 0) > 0) View.VISIBLE else View.GONE
        hunterRow1.visibility = if (!isTarget) View.VISIBLE else View.GONE
        hunterRow2.visibility = hunterRow1.visibility
        val left = g?.let { max(0, it.bonus - store.bonusUsed) } ?: 0
        bonusBtn.text = "⚡ Bonus ($left)"
        bonusBtn.alpha = if (left > 0 && g != null && now >= g.firstPosAt) 1f else 0.45f
        scrambleBtn.text = "🌫 Brouiller (${store.scrambleLeft})"
        scrambleBtn.alpha = if (store.scrambleLeft > 0 && !store.scramblePending) 1f else 0.45f
        skipBtn.text = "🙈 Sauter un envoi (${store.skipLeft})"
        skipBtn.alpha = if (store.skipLeft > 0 && !store.skipPending) 1f else 0.45f

        MapUi.applyStyle(map, store.mapStyle, pal.dark)
        renderMap()
        updateCompass()
    }

    private fun timeLeft(g: Game): String? =
        if (g.durationMin == 0) null else "Reste ${Notifs.durationText(g.endsAt - System.currentTimeMillis())}"

    private fun distanceTo(p: Position): Double? {
        val me = myLoc?.myLocation ?: return null
        return distanceM(me.latitude, me.longitude, p.lat, p.lon)
    }

    // ---------------- boussole ----------------

    /** Cible suivie par la boussole et le bouton « Cible ». */
    private fun focusTarget(): TargetState? {
        val ts = store.targets.values.filter { !it.caught && it.last != null }
        return ts.firstOrNull { it.id == selectedTarget } ?: ts.maxByOrNull { it.last!!.sent }
    }

    private fun updateCompass() {
        val show = store.role == Store.ROLE_HUNTER && store.game != null
        compass.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val t = focusTarget()
        val p = t?.last
        val me = myLoc?.myLocation
        if (t == null || p == null) {
            targetBearing = null
            compass.label = "Pas de cible"
        } else if (me == null) {
            targetBearing = null
            compass.label = "${t.emoji} ?"
        } else {
            val a = android.location.Location("").apply { latitude = me.latitude; longitude = me.longitude }
            val b = android.location.Location("").apply { latitude = p.lat; longitude = p.lon }
            targetBearing = a.bearingTo(b)
            compass.label = "${t.emoji} ${Notifs.km(a.distanceTo(b).toDouble())}"
        }
        compass.color = t?.let { Palette.targetColor(it.id) } ?: pal.red
        applyCompassAngle()
    }

    private fun applyCompassAngle() {
        val b = targetBearing
        val az = azimuth
        compass.angle = if (b == null) null else b - (az ?: 0f)
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        val rot = FloatArray(9)
        val ori = FloatArray(3)
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        SensorManager.getOrientation(rot, ori)
        val deg = Math.toDegrees(ori[0].toDouble()).toFloat()
        val cur = azimuth
        // lissage (en tenant compte du passage 359° → 0°)
        azimuth = if (cur == null) deg else {
            var diff = deg - cur
            if (diff > 180) diff -= 360
            if (diff < -180) diff += 360
            cur + diff * 0.2f
        }
        if (compass.visibility == View.VISIBLE) applyCompassAngle()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------------- carte de la partie ----------------

    private fun renderMap() {
        val role = store.role
        val g = store.game
        val targets = store.targets
        val mates = store.mates
        val sig = listOf(
            role, g?.id, g?.zone, store.mapStyle,
            targets.values.joinToString { "${it.id}${it.last?.sent}${it.caught}" },
            mates.values.joinToString { it.id + it.t }, System.currentTimeMillis() / 60_000,
        ).joinToString("|")
        if (sig == mapSig) return
        mapSig = sig

        MapUi.clearDynamic(map)
        g?.zone?.let { map.overlays.add(MapUi.zoneCircle(this, map, it, pal.orange)) }

        val visibleTargets = if (role == Store.ROLE_TARGET) targets.values.filter { it.id == store.deviceId } else targets.values
        val now = System.currentTimeMillis()
        if (role == Store.ROLE_HUNTER) {
            // les autres chasseurs, chacun sa couleur
            mates.values.forEach { m ->
                val fresh = now - m.t < 10 * 60_000
                map.overlays.add(MapUi.dot(
                    this, map, GeoPoint(m.lat, m.lon), if (fresh) Palette.hunterColor(m.id) else pal.grey,
                    "${m.emoji} ${m.name}", "${m.name} · ${Notifs.hhmm(m.t)} (${Notifs.ago(m.t)})",
                ))
            }
        }
        for (t in visibleTargets) {
            val col = if (t.caught) pal.grey else Palette.targetColor(t.id)
            val hist = t.history
            if (role == Store.ROLE_HUNTER && hist.size > 1) {
                val recent = hist.takeLast(30)
                map.overlays.add(MapUi.trail(this, map, recent.map { GeoPoint(it.lat, it.lon) }, col, 140))
                recent.dropLast(1).forEach { p ->
                    map.overlays.add(MapUi.dot(this, map, GeoPoint(p.lat, p.lon), col, null, "${t.name} à ${Notifs.hhmm(p.fixTime)}", small = true))
                }
            }
            val p = t.last ?: continue
            val pt = GeoPoint(p.lat, p.lon)
            if (!t.caught) map.overlays.add(MapUi.accuracyCircle(map, p, col))
            val lbl = when {
                role == Store.ROLE_TARGET -> "Vue par les chasseurs ${Notifs.hhmm(p.fixTime)}"
                t.caught -> "${t.emoji} ${t.name} ✋"
                else -> "${t.emoji} ${t.name} ${Notifs.hhmm(p.fixTime)}" + if (p.scrambled) " 🌫" else ""
            }
            map.overlays.add(MapUi.dot(this, map, pt, col, lbl, lbl))
        }
        // ma position au-dessus de tout
        myLoc?.let { map.overlays.remove(it); map.overlays.add(it) }
        map.invalidate()

        // recentrage automatique à chaque nouvelle position / nouvelle partie
        val newest = visibleTargets.filter { !it.caught }.mapNotNull { it.last }.maxByOrNull { it.sent }
        val key = newest?.sent?.toString() ?: g?.id ?: ""
        if (key.isNotEmpty() && key != centeredOn) {
            centeredOn = key
            if (newest != null) {
                if (map.zoomLevelDouble < 14) map.controller.setZoom(16.0)
                map.controller.animateTo(GeoPoint(newest.lat, newest.lon))
            } else g?.zone?.let { MapUi.fitZone(map, it) }
        }
    }

    private fun resetMap() {
        MapUi.clearDynamic(map)
        myLoc?.let { it.disableMyLocation(); map.overlays.remove(it) }
        myLoc = null
        mapSig = ""
        centeredOn = ""
        endSig = ""
        selectedTarget = null
    }

    private fun setupMyLoc() {
        if (store.role == Store.ROLE_NONE || !hasLoc()) return
        if (myLoc == null) {
            myLoc = MyLocationNewOverlay(GpsMyLocationProvider(this), map).also { ov ->
                map.overlays.add(ov)
                ov.runOnFirstFix {
                    runOnUiThread {
                        if (centeredOn.isEmpty()) ov.myLocation?.let { map.controller.setZoom(16.0); map.controller.animateTo(it) }
                    }
                }
            }
        }
        myLoc?.enableMyLocation()
    }

    private fun centerOnTarget(cycle: Boolean) {
        val ts = store.targets.values.filter { !it.caught && it.last != null }.sortedBy { it.name }
        if (ts.isEmpty()) return toast("Pas encore de position de cible")
        val cur = focusTarget()
        val t = if (cycle && ts.size > 1 && cur != null && mapCenteredOn(cur)) ts[(ts.indexOf(cur) + 1) % ts.size] else cur ?: ts[0]
        selectedTarget = t.id
        val p = t.last!!
        map.controller.animateTo(GeoPoint(p.lat, p.lon))
        if (ts.size > 1) toast("${t.emoji} ${t.name}")
        updateCompass()
    }

    private fun mapCenteredOn(t: TargetState): Boolean {
        val p = t.last ?: return false
        val c = map.mapCenter
        return distanceM(c.latitude, c.longitude, p.lat, p.lon) < 30
    }

    private fun centerOnZone() {
        val z = store.game?.zone ?: return toast("Pas de zone de jeu dans cette partie")
        MapUi.fitZone(map, z)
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

    // ---------------- menu « ⋯ » ----------------

    private fun showMenu() {
        val isTarget = store.role == Store.ROLE_TARGET
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += "🗺  Fond de carte : ${MapUi.styleLabel(store.mapStyle)}" to { pickMapStyle() }
        items += "💡  Écran toujours allumé : ${if (store.keepScreenOn) "oui" else "non"}" to {
            store.keepScreenOn = !store.keepScreenOn
            toast(if (store.keepScreenOn) "L'écran restera allumé sur la carte" else "L'écran s'éteindra normalement")
        }
        items += "👥  Joueurs" to { showPlayers() }
        if (store.game != null) items += "📋  Règles de la partie" to { showRulesDialog() }
        items += "📤  Inviter des joueurs" to { showInvite() }
        if (!isTarget) items += "🧭  Ouvrir la cible dans Maps" to { openExternalMaps() }
        items += when {
            isTarget && store.isHost -> "🛑  Arrêter la partie (pour tous)" to { stopAsHost() }
            isTarget -> "🏳  Abandonner" to { quitAsTarget() }
            else -> "🚪  Quitter la partie" to { quitHunter() }
        }
        AlertDialog.Builder(this)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun pickMapStyle() {
        val styles = MapUi.STYLES
        AlertDialog.Builder(this)
            .setTitle("Fond de carte")
            .setSingleChoiceItems(styles.map { it.second }.toTypedArray(), styles.indexOfFirst { it.first == store.mapStyle }) { d, i ->
                store.mapStyle = styles[i].first
                listOf(map, rulesMap, endMap).forEach { MapUi.applyStyle(it, store.mapStyle, pal.dark) }
                d.dismiss()
            }
            .show()
    }

    private fun showPlayers() {
        val now = System.currentTimeMillis()
        val targets = store.targets
        val players = store.players.values.filter { now - it.t < 30 * 60_000 || it.id in targets }
        val sb = SpannableStringBuilder()
        val ts = targets.values.toList()
        sb.append("🎯 Cibles\n")
        if (ts.isEmpty()) sb.append("   aucune pour l'instant\n")
        ts.forEach { t ->
            sb.append("   ").colored("${t.emoji} ${t.name}", Palette.targetColor(t.id))
            if (t.id == store.deviceId) sb.append(" (vous)")
            sb.append(when {
                t.caught && t.caughtBy.isNullOrEmpty() -> " · a abandonné"
                t.caught -> " · attrapée par ${t.caughtBy}"
                else -> t.last?.let { " · vue ${Notifs.ago(it.sent)}" } ?: ""
            }).append("\n")
        }
        val hunters = players.filter { it.role == Store.ROLE_HUNTER }
        sb.append("\n🔎 Chasseurs\n")
        if (hunters.isEmpty()) sb.append("   aucun pour l'instant\n")
        hunters.forEach { h ->
            sb.append("   ").colored("${h.emoji} ${h.name}", Palette.hunterColor(h.id))
            if (h.id == store.deviceId) sb.append(" (vous)")
            sb.append(" · actif ${Notifs.ago(maxOf(h.t, store.mates[h.id]?.t ?: 0))}\n")
        }
        AlertDialog.Builder(this).setTitle("Joueurs").setMessage(sb).setPositiveButton("OK", null).show()
    }

    private fun showRulesDialog() {
        val g = store.game ?: return
        val msg = buildString {
            append("Créée par : ${g.hostName} (début à ${Notifs.hhmm(g.start)})\n")
            append("Position toutes les ${g.intervalMin} min\n")
            append("Avance des cibles : ${if (g.headStartMin == 0) "aucune" else "${g.headStartMin} min"}\n")
            append("Durée : ${if (g.durationMin == 0) "illimitée" else Notifs.durationText(g.durationMin * 60_000L)}\n")
            append("Précision : ${if (g.fuzzM == 0) "exacte" else "floue (±${g.fuzzM} m)"}\n")
            append("Bonus des chasseurs : ${g.bonus} (utilisés : ${minOf(store.bonusUsed, g.bonus)})\n")
            append("Pouvoirs de chaque cible : ${if (g.powers == 0) "aucun" else "${g.powers} brouillage(s) et ${g.powers} envoi(s) sauté(s)"}\n")
            append("Zone : ${g.zone?.let { if (it.radius >= 1000) "rayon ${it.radius / 1000} km" else "rayon ${it.radius} m" } ?: "aucune"}")
        }
        AlertDialog.Builder(this).setTitle("Règles de la partie").setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun openExternalMaps() {
        val t = focusTarget() ?: return toast("Pas encore de position de cible")
        try { startActivity(Notifs.mapsIntent(t.last!!, t.name)) } catch (e: Exception) { toast("Aucune appli de carte installée") }
    }

    // ---------------- actions de jeu ----------------

    /** Envoie un message en arrière-plan puis lance [done] sur le thread UI. */
    private fun publish(o: JSONObject, done: (Boolean) -> Unit) {
        Thread {
            val ok = store.send(o, tries = 2)
            runOnUiThread { done(ok) }
        }.start()
    }

    private fun caughtMsg(g: Game, t: TargetState, by: String, quit: Boolean = false) = JSONObject()
        .put("type", "caught").put("game", g.id).put("target", t.id).put("tname", t.name).put("temo", t.emoji)
        .put("by", by).put("at", System.currentTimeMillis()).put("quit", quit)

    /** Un chasseur déclare une cible attrapée. */
    private fun caughtAsHunter() {
        val g = store.game ?: return toast("La partie n'a pas encore commencé")
        val ts = store.targets.values.filter { !it.caught }
        if (ts.isEmpty()) return toast("Aucune cible en jeu")
        fun confirm(t: TargetState) {
            AlertDialog.Builder(this)
                .setTitle("${t.emoji} ${t.name} est attrapée ?")
                .setMessage(if (ts.size > 1) "Elle sort de la partie, les autres cibles continuent." else "C'était la dernière cible : la partie s'arrête.")
                .setPositiveButton("Oui, attrapée !") { _, _ ->
                    publish(caughtMsg(g, t, store.name)) { ok ->
                        toast(if (ok) "Bravo ! Tout le monde est prévenu." else "Échec de l'envoi (réseau ?)")
                    }
                }
                .setNegativeButton("Annuler", null)
                .show()
        }
        if (ts.size == 1) confirm(ts[0])
        else AlertDialog.Builder(this)
            .setTitle("Quelle cible est attrapée ?")
            .setItems(ts.map { "${it.emoji} ${it.name}" }.toTypedArray()) { _, i -> confirm(ts[i]) }
            .show()
    }

    /** La cible déclare elle-même qu'elle a été attrapée. */
    private fun caughtAsTarget() {
        val g = store.game ?: return toast("La partie n'a pas encore commencé")
        val me = store.targets[store.deviceId] ?: TargetState(store.deviceId, store.name, store.emoji)
        val hunters = store.players.values.filter { it.role == Store.ROLE_HUNTER }.map { it.name }.distinct()
        val choices = (hunters + "Je ne sais pas").toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Qui vous a attrapé·e ?")
            .setItems(choices) { _, i ->
                val by = if (i == choices.lastIndex) "un chasseur" else choices[i]
                endMyGame(caughtMsg(g, me, by), End(g.id, "caught", by, System.currentTimeMillis()))
            }
            .show()
    }

    private fun stopAsHost() {
        val g = store.game
        AlertDialog.Builder(this)
            .setMessage("Arrêter la partie ? Elle s'arrête pour tout le monde.")
            .setPositiveButton("Arrêter") { _, _ ->
                if (g == null) backHome()
                else {
                    val end = End(g.id, "stopped", store.name, System.currentTimeMillis())
                    endMyGame(end.toJson(), end)
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun quitAsTarget() {
        val g = store.game
        AlertDialog.Builder(this)
            .setMessage("Abandonner ? Vous sortez de la partie, les autres continuent.")
            .setPositiveButton("Abandonner") { _, _ ->
                if (g == null) backHome()
                else {
                    val me = store.targets[store.deviceId] ?: TargetState(store.deviceId, store.name, store.emoji)
                    endMyGame(caughtMsg(g, me, "", quit = true), End(g.id, "quit", "", System.currentTimeMillis()))
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    /** Prévient les autres, puis termine la partie sur ce téléphone. */
    private fun endMyGame(msg: JSONObject, end: End) {
        toast("Envoi aux autres joueurs…")
        publish(msg) { ok ->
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
        if (System.currentTimeMillis() < g.firstPosAt) return toast("Les cibles ont encore de l'avance : patience !")
        val left = g.bonus - store.bonusUsed
        if (left <= 0) return toast("Plus de bonus disponible")
        AlertDialog.Builder(this)
            .setTitle("Utiliser un bonus ? ($left restant${if (left > 1) "s" else ""})")
            .setMessage("Toutes les cibles devront envoyer leur position immédiatement. Le bonus est partagé entre tous les chasseurs.")
            .setPositiveButton("Utiliser") { _, _ ->
                publish(JSONObject().put("type", "bonus").put("game", g.id)) { ok ->
                    toast(if (ok) "Bonus envoyé ! Positions dans un instant…" else "Échec de l'envoi (réseau ?)")
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun useScramble() {
        if (store.game == null) return
        if (store.scramblePending) return toast("Le brouillage est déjà activé pour le prochain envoi")
        if (store.scrambleLeft <= 0) return toast("Plus de brouillage disponible")
        AlertDialog.Builder(this)
            .setTitle("🌫 Brouiller votre prochaine position ?")
            .setMessage("Elle sera envoyée avec une imprécision d'environ ${GameService.SCRAMBLE_M / 1000} km. Les chasseurs verront qu'elle est brouillée.")
            .setPositiveButton("Brouiller") { _, _ ->
                store.scrambleLeft = store.scrambleLeft - 1
                store.scramblePending = true
                toast("Prochaine position brouillée")
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun useSkip() {
        val g = store.game ?: return
        if (store.skipPending) return toast("Déjà en cours")
        if (store.skipLeft <= 0) return toast("Plus d'envoi sauté disponible")
        AlertDialog.Builder(this)
            .setTitle("🙈 Sauter votre prochain envoi ?")
            .setMessage("Votre prochaine position arrivera ${g.intervalMin} min plus tard que prévu. Les chasseurs sont prévenus que vous avez utilisé ce pouvoir.")
            .setPositiveButton("Sauter") { _, _ ->
                store.skipLeft = store.skipLeft - 1
                store.skipPending = true
                toast("Prochain envoi sauté")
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
        publish(Chat(store.deviceId, store.name, store.emoji, text, System.currentTimeMillis()).toJson(g.id)) { ok ->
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

    @SuppressLint("ClickableViewAccessibility")
    private fun buildEnd(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(36), dp(18), dp(24))
        }
        col.addView(textView("Partie terminée", 16f, pal.sub, center = true))
        endTitle = textView("", 30f, pal.red, bold = true, center = true).apply { setPadding(0, dp(8), 0, dp(8)) }
        col.addView(endTitle)
        endMap = MapUi.newMap(this, store.mapStyle, pal.dark)
        endMap.setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(true); false }
        col.addView(endMap, LinearLayout.LayoutParams(-1, dp(320)).apply { topMargin = dp(8) })
        endText = textView("", 16f, pal.text).apply {
            background = card(pal)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setLineSpacing(0f, 1.3f)
        }
        col.addView(endText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        col.addView(bigButton("Retour à l'accueil", pal.slate) { backHome() })
        return ScrollView(this).apply { addView(col) }
    }

    private fun refreshEnd() {
        val e = store.ended ?: return
        val g = store.game
        val targets = store.targets
        val isTarget = store.role == Store.ROLE_TARGET
        endTitle.text = when {
            e.reason == "quit" -> "🏳 Vous avez abandonné"
            e.reason == "caught" && isTarget -> "✋ Vous avez été attrapé·e !"
            e.reason == "caught" -> "🎉 Toutes les cibles attrapées !"
            e.reason == "time" -> "⏱ Temps écoulé !"
            else -> "Partie arrêtée"
        }
        val sb = SpannableStringBuilder()
        when {
            e.reason == "caught" && isTarget -> sb.append("Attrapé·e par ${e.by}.")
            e.reason == "stopped" -> sb.append("${e.by} a arrêté la partie.")
            e.reason == "time" -> {
                val survivors = targets.values.filter { !it.caught }
                if (survivors.isNotEmpty()) sb.append("Survivant·e·s : ${survivors.joinToString { "${it.emoji} ${it.name}" }} 🏆")
            }
        }
        if (g != null) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append("🎯 Cibles\n")
            targets.values.forEach { t ->
                val pts = t.history.map { it.lat to it.lon }
                val surv = (if (t.caught) t.caughtAt else e.at) - g.start
                sb.colored("${t.emoji} ${t.name}", Palette.targetColor(t.id))
                sb.append(" — ${Notifs.km(pathLength(pts))} · ")
                sb.append(when {
                    t.caught && t.caughtBy.isNullOrEmpty() -> "a abandonné après ${Notifs.durationText(surv)}"
                    t.caught -> "attrapée par ${t.caughtBy} après ${Notifs.durationText(surv)}"
                    else -> "a tenu ${Notifs.durationText(surv)}"
                }).append("\n")
            }
            val hunterTrails = store.trails.filterKeys { it !in targets }
            if (hunterTrails.isNotEmpty()) {
                sb.append("\n🔎 Chasseurs (distance parcourue)\n")
                hunterTrails.entries.sortedByDescending { pathLength(it.value) }.forEach { (id, pts) ->
                    val p = store.players[id] ?: store.mates[id]?.let { Player(it.id, it.name, it.emoji, Store.ROLE_HUNTER, it.t) }
                    sb.colored("${p?.emoji ?: "🔎"} ${p?.name ?: "?"}", Palette.hunterColor(id))
                    sb.append(" — ${Notifs.km(pathLength(pts))}\n")
                }
            }
            if (g.bonus > 0) sb.append("\n⚡ Bonus utilisés : ${minOf(store.bonusUsed, g.bonus)} / ${g.bonus}")
            sb.append("\n⏱ Durée de la partie : ${Notifs.durationText(e.at - g.start)}")
        }
        endText.text = sb.trimEnd()
        renderEndMap()
    }

    /** Carte récapitulative : trajets complets des cibles et des chasseurs. */
    private fun renderEndMap() {
        val g = store.game
        val targets = store.targets
        val trails = store.trails
        val sig = "${g?.id}|${targets.size}|${trails.values.sumOf { it.size }}|${store.mapStyle}"
        if (sig == endSig) return
        endSig = sig
        MapUi.applyStyle(endMap, store.mapStyle, pal.dark)
        MapUi.clearDynamic(endMap)
        val all = mutableListOf<GeoPoint>()
        g?.zone?.let { endMap.overlays.add(MapUi.zoneCircle(this, endMap, it, pal.orange)) }
        trails.filterKeys { it !in targets }.forEach { (id, pts) ->
            val gp = pts.map { GeoPoint(it.first, it.second) }
            all += gp
            val col = Palette.hunterColor(id)
            if (gp.size > 1) endMap.overlays.add(MapUi.trail(this, endMap, gp, col))
            gp.lastOrNull()?.let { pt ->
                val p = store.players[id]
                val name = p?.let { "${it.emoji} ${it.name}" }
                val nearTarget = targets.values.any { t ->
                    t.last?.let { distanceM(it.lat, it.lon, pt.latitude, pt.longitude) < 150 } == true
                }
                endMap.overlays.add(MapUi.dot(this, endMap, pt, col, if (nearTarget) null else name, name ?: ""))
            }
        }
        targets.values.forEach { t ->
            val gp = t.history.map { GeoPoint(it.lat, it.lon) }
            all += gp
            val col = Palette.targetColor(t.id)
            if (gp.size > 1) endMap.overlays.add(MapUi.trail(this, endMap, gp, col, 220))
            gp.lastOrNull()?.let { endMap.overlays.add(MapUi.dot(this, endMap, it, col, "${t.emoji} ${t.name}", t.name)) }
        }
        endMap.invalidate()
        if (all.isNotEmpty()) MapUi.fitPoints(endMap, all) else g?.zone?.let { MapUi.fitZone(endMap, it) }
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
        if (screen !== currentScreen) {
            currentScreen = screen
            for (v in listOf(homeView, rulesView, gameView, endView)) {
                v.visibility = if (v === screen) View.VISIBLE else View.GONE
            }
            screen.alpha = 0f
            screen.animate().alpha(1f).setDuration(220).start()
        }
        val ignoring = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        homeBatteryBtn.visibility = if (ignoring) View.GONE else View.VISIBLE
        gameBatteryBtn.visibility = if (ignoring) View.GONE else View.VISIBLE
        if (screen === gameView && store.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
            Toast.makeText(this, "La localisation est nécessaire pour être une cible", Toast.LENGTH_LONG).show()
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
