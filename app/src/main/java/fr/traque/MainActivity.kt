package fr.traque

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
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

    // salon d'attente (avant le lancement, ou pour rejoindre une partie en cours)
    private lateinit var rulesView: View
    private lateinit var rulesMap: MapView
    private lateinit var lobbyTitle: TextView
    private lateinit var lobbyText: TextView
    private lateinit var roleTargetBtn: Button
    private lateinit var roleHunterBtn: Button
    private lateinit var playersText: TextView
    private lateinit var hostRules: LinearLayout
    private lateinit var rulesSummary: TextView
    private lateinit var launchBtn: Button
    private lateinit var advToggle: Button
    private lateinit var advPanel: LinearLayout
    private lateinit var zoneMapLabel: TextView
    private lateinit var rulesMapSlot: FrameLayout
    private lateinit var flagR0Row: View
    private lateinit var leaveBtn: Button
    private val termLabels = mutableListOf<Pair<TextView, (Terms) -> String>>()
    private var rulesMyLoc: MyLocationNewOverlay? = null
    private var zoneCenter: GeoPoint? = null
    private var zonePolygon: Polygon? = null

    // partie
    private lateinit var gameView: View
    private lateinit var cardTop: TextView
    private lateinit var headline: TextView
    private lateinit var statusText: TextView
    private lateinit var moreText: TextView
    private var detailsOpen = false
    private lateinit var gameBatteryBtn: TextView
    private lateinit var mainBtn: Button
    private lateinit var fabTarget: View
    private lateinit var map: MapView
    private lateinit var compass: CompassView
    private var myLoc: MyLocationNewOverlay? = null
    private lateinit var powersRow: LinearLayout
    private lateinit var scrambleBtn: Button
    private lateinit var skipBtn: Button
    private var mapSig = ""
    private var centeredOn = ""
    private var selectedTarget: String? = null

    // fin
    private lateinit var endView: View
    private lateinit var endTitle: TextView
    private lateinit var endHero: LinearLayout
    private lateinit var endEmoji: TextView
    private lateinit var endSub: TextView
    private lateinit var endSections: LinearLayout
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
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        store.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        handler.removeCallbacks(ticker)
        myLoc?.disableMyLocation()
        rulesMyLoc?.disableMyLocation()
        sensorManager?.unregisterListener(this)
        listOf(map, rulesMap, endMap).forEach { it.onPause() }
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        super.onBackPressed()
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
            setPadding(dp(20), dp(36), dp(20), dp(24))
        }
        logo = ImageView(this).apply { setImageResource(R.drawable.logo) }
        col.addView(logo, LinearLayout.LayoutParams(dp(84), dp(84)))
        col.addView(textView("Traque", 34f, pal.red, bold = true, center = true).apply { setPadding(0, dp(6), 0, 0) })
        col.addView(textView("La chasse à l'homme entre amis", 14f, pal.sub, center = true))

        // une seule carte : pseudo + code
        val box = cardBox().apply {
            setPadding(dp(16), dp(14), dp(16), dp(16))
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(26)
        }
        avatarView = textView(store.emoji, 28f, pal.text, center = true).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.chip) }
            setOnClickListener { pickAvatar() }
            contentDescription = "Changer d'avatar"
        }
        nameInput = input(store.name, "Votre pseudo", InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        box.addView(label("PSEUDO", 11.5f, top = 0).apply { letterSpacing = 0.08f; setTypeface(typeface, Typeface.BOLD) })
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(avatarView, LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginEnd = dp(12) })
            addView(nameInput, LinearLayout.LayoutParams(0, -2, 1f))
        })
        box.addView(View(this).apply { setBackgroundColor(pal.chip) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(12); bottomMargin = dp(10) })
        box.addView(label("CODE DE LA PARTIE", 11.5f, top = 0).apply { letterSpacing = 0.08f; setTypeface(typeface, Typeface.BOLD) })
        codeInput = input(store.code, "ex. LOUP-7342", InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS).apply {
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.06f
        }
        fun iconBtn(icon: String, desc: String, onClick: () -> Unit) = textView(icon, 20f, pal.text, center = true).apply {
            background = rounded(pal.chip, 14)
            contentDescription = desc
            setOnClickListener { onClick() }
            setOnLongClickListener { toast(desc); true }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) }
        }
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(codeInput, LinearLayout.LayoutParams(0, -2, 1f))
            addView(iconBtn("📷", "Scanner le QR code d'un ami") { scanQr() })
            addView(iconBtn("📤", "Inviter des amis") { if (saveCode()) showInvite() })
        })
        box.addView(label("Le même code pour tout le monde. Choisissez-le difficile à deviner.", 12f, top = 6))
        col.addView(box)

        col.addView(bigButton("✨  Créer une partie", pal.red) { onCreateClicked() }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(22)
        })
        col.addView(Button(this).apply {
            text = "🚪  Rejoindre une partie"
            isAllCaps = false
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.text)
            background = GradientDrawable().apply {
                setColor(pal.surface)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(2), pal.chip)
            }
            stateListAnimator = null
            setOnClickListener { onJoinClicked() }
            layoutParams = LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(10) }
        })
        homeBatteryBtn = Button(this).apply {
            text = "⚠  Autoriser le fonctionnement en arrière-plan"
            isAllCaps = false
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = rounded(pal.orange, 22)
            stateListAnimator = null
            minHeight = 0; minimumHeight = 0
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { askIgnoreBattery() }
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18) }
        }
        col.addView(homeBatteryBtn)
        col.addView(textView("❓  Comment jouer ?", 14f, pal.sub, bold = true, center = true).apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = rounded(Color.TRANSPARENT, 20)
            setOnClickListener { showHelp() }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
        return ScrollView(this).apply { isFillViewport = true; addView(col) }
    }

    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle("Comment jouer ?")
            .setMessage(
                "1. Tout le monde entre le même code de partie.\n\n" +
                    "2. Une personne appuie sur « Créer une partie » et choisit les règles " +
                    "(mode classique ou zombie, intervalle, zone…).\n\n" +
                    "3. Les autres appuient sur « Rejoindre une partie ». Dans le salon, chacun " +
                    "choisit son rôle : cible ou chasseur.\n\n" +
                    "4. L'organisateur lance la partie : elle démarre pour tout le monde en même temps. " +
                    "On peut aussi rejoindre une partie déjà commencée.\n\n" +
                    "🔒 Le téléphone peut rester verrouillé dans la poche : l'appli continue de tourner " +
                    "(une notification reste affichée). Si votre téléphone coupe quand même l'appli, " +
                    "mettez sa batterie sur « Aucune restriction » dans ses réglages."
            )
            .setPositiveButton("Compris", null)
            .show()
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
        withPermissions(required = false) { openLobby(host = true) }
    }

    private fun onJoinClicked() {
        if (!saveIdentity()) return
        withPermissions(required = false) { openLobby(host = false) }
    }

    /** Entre dans le salon : on y choisit son rôle en attendant le lancement. */
    @SuppressLint("MissingPermission")
    private fun openLobby(host: Boolean) {
        store.resetGame(Store.ROLE_LOBBY)
        store.wantRole = if (host && hasLoc()) Store.ROLE_TARGET else Store.ROLE_HUNTER
        resetMap()
        zoneCenter = null
        if (host) {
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
                            if (zoneCenter == null) ov.myLocation?.let {
                                zoneCenter = GeoPoint(it)
                                updateDraft()
                                drawRulesZone(fit = true)
                            }
                        }
                    }
                    rulesMap.overlays.add(ov)
                }
            }
            store.game = buildDraft(UUID.randomUUID().toString().take(8), System.currentTimeMillis())
            store.gamePublished = false
            drawRulesZone(fit = true)
        }
        startForegroundService(Intent(this, GameService::class.java))
        refresh()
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
        col.addView(textView("À scanner avec le bouton 📷 de l'appli, ou avec l'appareil photo d'un iPhone pour suivre la partie sur le web", 13f, pal.sub, center = true))
        AlertDialog.Builder(this)
            .setTitle("Inviter des joueurs")
            .setView(col)
            .setPositiveButton("Envoyer par message") { _, _ ->
                val txt = "Rejoins ma partie de Traque 🎯\nCode de la partie : $code\nPour suivre la partie sans l'appli (iPhone…) : ${Qr.link(code)}"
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

    /** Libellé qui suit le mode de jeu (cible/survivant, chasseur/zombie). */
    private fun termLabel(view: View, f: (Terms) -> String): View {
        val tv = (view as? TextView) ?: ((view as LinearLayout).getChildAt(0) as TextView)
        termLabels += tv to f
        return view
    }

    private fun roleButton(onClick: () -> Unit) = Button(this).apply {
        isAllCaps = false
        textSize = 16f
        stateListAnimator = null
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f).apply { setMargins(dp(3), 0, dp(3), 0) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildRules(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        lobbyTitle = title("Salon")
        col.addView(lobbyTitle)
        lobbyText = textView("", 14f, pal.text).apply {
            background = card(pal)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setLineSpacing(0f, 1.2f)
        }
        col.addView(lobbyText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // choix du rôle
        val roleCard = cardBox()
        roleCard.addView(label("Votre rôle", top = 2))
        roleTargetBtn = roleButton { chooseRole(Store.ROLE_TARGET) }
        roleHunterBtn = roleButton { chooseRole(Store.ROLE_HUNTER) }
        roleCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(roleTargetBtn)
            addView(roleHunterBtn)
        })
        col.addView(roleCard)

        // joueurs présents
        val pCard = cardBox()
        pCard.addView(label("Joueurs dans le salon", top = 2))
        playersText = textView("", 15f, pal.text).apply { setLineSpacing(0f, 1.25f) }
        pCard.addView(playersText)
        pCard.addView(smallButton("📤 Inviter des joueurs", pal.slate) { showInvite() }.apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(8) }
        })
        col.addView(pCard)

        // règles : modifiables par l'organisateur, résumées pour les autres
        rulesSummary = textView("", 14f, pal.text).apply {
            background = card(pal)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setLineSpacing(0f, 1.2f)
        }
        col.addView(rulesSummary, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        hostRules = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        hostRules.addView(label("Règles de la partie", 18f, top = 18, color = pal.text).apply { setTypeface(null, Typeface.BOLD) })
        val upd = { updateDraft() }
        // --- l'essentiel ---
        hostRules.addView(choiceRow("Mode de jeu",
            listOf("🎯 Classique" to 0, "🧟 Zombie" to 1), { if (store.ruleZombie) 1 else 0 },
            { store.ruleZombie = it == 1 }, upd))
        hostRules.addView(termLabel(label("", 12f, top = 4)) {
            if (it.zombie) "Les survivants mordus deviennent zombies. Les zombies gagnent s'ils mordent tout le monde, les survivants s'ils tiennent jusqu'à la fin."
            else "Les chasseurs doivent attraper toutes les cibles avant la fin."
        })
        hostRules.addView(choiceRow("Position envoyée toutes les (🎲 = au hasard)",
            listOf("2 min" to 202, "5 min" to 505, "10 min" to 1010, "🎲 2–6" to 206, "🎲 4–10" to 410),
            { store.ruleInterval * 100 + store.ruleIntervalMax },
            { store.ruleInterval = it / 100; store.ruleIntervalMax = it % 100 }, upd))
        hostRules.addView(choiceRow("Durée de la partie",
            listOf("Illimitée" to 0, "30 min" to 30, "1 h" to 60, "2 h" to 120, "3 h" to 180),
            { store.ruleDuration }, { store.ruleDuration = it }, upd))
        hostRules.addView(choiceRow("Zone de jeu (rayon)",
            listOf("Aucune" to 0, "500 m" to 500, "1 km" to 1000, "2 km" to 2000, "5 km" to 5000),
            { store.ruleZone }, { store.ruleZone = it }, { updateDraft(); drawRulesZone(fit = true) }))
        zoneMapLabel = label("Touchez la carte pour placer le centre de la zone (par défaut : votre position).", 12f, top = 6)
        hostRules.addView(zoneMapLabel)
        rulesMapSlot = FrameLayout(this)
        hostRules.addView(rulesMapSlot)

        // --- options avancées, repliées par défaut ---
        val adv = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        advToggle = Button(this).apply {
            isAllCaps = false
            textSize = 15f
            setTextColor(pal.text)
            background = rounded(pal.chip, 14)
            stateListAnimator = null
            setOnClickListener {
                adv.visibility = if (adv.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                refresh()
            }
            layoutParams = LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(16) }
        }
        advPanel = adv
        hostRules.addView(advToggle)
        adv.addView(termLabel(choiceRow("",
            listOf("Aucune" to 0, "5 min" to 5, "10 min" to 10, "15 min" to 15), { store.ruleHead }, { store.ruleHead = it }, upd)) {
            "⏳ Avance des ${it.targets} avant la 1re position"
        })
        adv.addView(choiceRow("🎯 Précision de la position envoyée",
            listOf("Exacte" to 0, "±100 m" to 100, "±300 m" to 300), { store.ruleFuzz }, { store.ruleFuzz = it }, upd))
        adv.addView(termLabel(choiceRow("",
            listOf("Exacte" to 0, "±150 m" to 150, "±300 m" to 300), { store.ruleHunterFuzz }, { store.ruleHunterFuzz = it }, upd)) {
            "👀 Position des ${it.hunters} vue par les ${it.targets}"
        })
        adv.addView(termLabel(choiceRow("",
            listOf("Aucun" to 0, "1 de chaque" to 1, "2 de chaque" to 2), { store.rulePowers }, { store.rulePowers = it }, upd)) {
            "🌫 Pouvoirs de chaque ${it.target} (brouiller / sauter un envoi)"
        })
        adv.addView(choiceRow("⭕ Zone qui rétrécit (battle royale) : rayon final",
            listOf("Non" to 0, "50 %" to 50, "25 %" to 25, "10 %" to 10), { store.ruleShrink }, { store.ruleShrink = it }, upd))
        adv.addView(label("Rétrécit en 5 fois pendant la partie (il faut une zone et une durée).", 12f, top = 4))
        adv.addView(termLabel(choiceRow("",
            listOf("Non" to 0, "10 min" to 10, "15 min" to 15, "30 min" to 30), { store.ruleFlag }, { store.ruleFlag = it }, upd)) {
            "🚩 Drapeaux : un nouveau toutes les"
        })
        flagR0Row = choiceRow("🚩 Cercle de flou au départ",
            listOf("300 m" to 300, "600 m" to 600, "1 km" to 1000), { store.ruleFlagR0 }, { store.ruleFlagR0 = it }, upd)
        adv.addView(flagR0Row)
        adv.addView(termLabel(label("", 12f, top = 4)) {
            "Chaque ${it.target} doit atteindre son drapeau avant l'arrivée du suivant. Raté : son cercle de flou perd " +
                "un tiers (600 → 400 → 200 → exact). Atteint : il regagne un tiers."
        })
        hostRules.addView(adv)

        rulesMap = MapUi.newMap(this, store.mapStyle, pal.dark)
        rulesMap.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                zoneCenter = p
                updateDraft()
                drawRulesZone(fit = false)
                return true
            }
            override fun longPressHelper(p: GeoPoint) = false
        }))
        rulesMap.setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(true); false }
        rulesMapSlot.addView(rulesMap, FrameLayout.LayoutParams(-1, dp(260)).apply { topMargin = dp(4) })
        col.addView(hostRules)

        col.addView(termLabel(Switch(this).apply {
            setTextColor(pal.text)
            isChecked = store.eco
            setPadding(0, dp(16), 0, 0)
            setOnCheckedChangeListener { _, c -> store.eco = c }
        }) { "Mode économie de batterie si je suis ${it.target} (position parfois moins précise)" })
        // boutons toujours visibles en bas de l'écran
        leaveBtn = bigButton("Quitter", pal.grey) { leaveLobby() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f).apply { marginEnd = dp(8) }
        }
        launchBtn = bigButton("🚀  Lancer la partie", pal.red) { onLaunchClicked() }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 2f)
        }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(pal.bg)
            setPadding(dp(16), dp(8), dp(16), dp(10))
            elevation = dp(8).toFloat()
            addView(leaveBtn)
            addView(launchBtn)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(this@MainActivity).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(bottom)
        }
    }

    /** La partie que prépare l'organisateur, avec les règles choisies. */
    private fun buildDraft(id: String, created: Long): Game {
        val r = store.ruleZone
        val c = zoneCenter
        return Game(
            id = id,
            start = 0,
            durationMin = store.ruleDuration,
            intervalMin = store.ruleInterval,
            fuzzM = store.ruleFuzz,
            bonus = 0,
            zone = if (r > 0 && c != null) Zone(c.latitude, c.longitude, r) else null,
            hostId = store.deviceId,
            hostName = store.name,
            headStartMin = store.ruleHead,
            powers = store.rulePowers,
            created = created,
            mode = if (store.ruleZombie) Game.MODE_ZOMBIE else Game.MODE_CLASSIC,
            intervalMax = store.ruleIntervalMax,
            shrinkPct = store.ruleShrink,
            hunterFuzzM = store.ruleHunterFuzz,
            flagMin = store.ruleFlag,
            flagR0 = store.ruleFlagR0,
        )
    }

    /** Règles modifiées : le brouillon est republié aux joueurs du salon. */
    private fun updateDraft() {
        val g = store.game ?: return
        if (store.role != Store.ROLE_LOBBY || !store.isHost || g.started) return
        store.game = buildDraft(g.id, g.created)
        store.gamePublished = false
        refresh()
    }

    private fun chooseRole(role: String) {
        if (role == Store.ROLE_TARGET && !hasLoc()) {
            withPermissions(required = true) {
                store.wantRole = role
                startForegroundService(Intent(this, GameService::class.java)) // avec la localisation, cette fois
                refresh()
            }
            return
        }
        store.wantRole = role
        refresh()
    }

    /** Joueurs présents dans le salon de cette partie (hors moi). */
    private fun lobbyPlayers(g: Game): List<Player> {
        val now = System.currentTimeMillis()
        return store.players.values.filter { it.game == g.id && it.id != store.deviceId && now - it.t < 3 * 60_000 }
    }

    private fun refreshLobby() {
        val g = store.game
        val tm = Terms.of(g)
        val host = store.isHost
        val me = store.deviceId
        termLabels.forEach { (tv, f) -> tv.text = f(tm) }

        lobbyTitle.text = if (g?.zombie == true) "🧟 Salon · mode zombie" else "🎯 Salon"
        val sb = SpannableStringBuilder()
        sb.append("Partie ").colored(store.code, pal.red)
        when {
            g == null -> sb.append("\n⏳ En attente de l'organisateur… Il doit créer la partie avec ce même code.")
            host -> sb.append("\nVous organisez la partie. Choisissez les règles, attendez les joueurs, puis lancez-la.")
            g.started -> sb.append("\n").colored("▶ La partie a commencé, vous la rejoignez…", pal.orange)
            else -> sb.append("\n⏳ ${g.hostName} prépare la partie. Choisissez votre rôle : la partie démarrera toute seule sur votre téléphone quand ${g.hostName} la lancera.")
        }
        lobbyText.text = sb

        val want = store.wantRole
        listOf(roleTargetBtn to Store.ROLE_TARGET, roleHunterBtn to Store.ROLE_HUNTER).forEach { (b, r) ->
            val sel = want == r
            b.text = "${tm.roleIcon(r)} ${tm.role(r).replaceFirstChar { it.uppercase() }}"
            b.background = rounded(if (sel) (if (r == Store.ROLE_TARGET) pal.red else pal.slate) else pal.chip, 14)
            b.setTextColor(if (sel) Color.WHITE else pal.text)
            b.setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
        }

        // joueurs : moi + ceux qui ont rejoint ce salon
        val ps = buildList {
            add(Player(me, store.name, store.emoji, want, System.currentTimeMillis(), g?.id ?: ""))
            if (g != null) addAll(if (g.started) g.roster.filter { it.id != me } + lobbyPlayers(g).filter { p -> g.roster.none { it.id == p.id } } else lobbyPlayers(g))
        }
        val pb = SpannableStringBuilder()
        for (r in listOf(Store.ROLE_TARGET, Store.ROLE_HUNTER)) {
            val list = ps.filter { it.role == r }
            if (pb.isNotEmpty()) pb.append("\n")
            pb.colored("${tm.roleIcon(r)} ${(if (r == Store.ROLE_TARGET) tm.targets else tm.hunters).replaceFirstChar { it.uppercase() }} (${list.size})", pal.sub)
            if (list.isEmpty()) pb.append("\n   personne pour l'instant")
            list.forEach { p ->
                pb.append("\n   ${p.emoji} ${p.name}")
                if (p.id == me) pb.append(" (vous)")
                if (g != null && p.id == g.hostId) pb.append(" 👑")
            }
        }
        playersText.text = pb

        hostRules.visibility = if (host && g?.started != true) View.VISIBLE else View.GONE
        rulesSummary.visibility = if (g != null && !host) View.VISIBLE else View.GONE
        if (g != null && !host) rulesSummary.text = rulesText(g)
        launchBtn.visibility = if (g != null && host) View.VISIBLE else View.GONE
        leaveBtn.text = if (host) "Annuler" else "Quitter le salon"
        val zoneOn = store.ruleZone > 0
        zoneMapLabel.visibility = if (zoneOn) View.VISIBLE else View.GONE
        rulesMapSlot.visibility = if (zoneOn) View.VISIBLE else View.GONE
        flagR0Row.visibility = if (store.ruleFlag > 0) View.VISIBLE else View.GONE
        // résumé des options avancées actives, sur le bouton qui les déplie
        val on = buildList {
            if (store.ruleHead > 0) add("avance ${store.ruleHead} min")
            if (store.ruleFuzz > 0) add("flou ±${store.ruleFuzz} m")
            if (store.rulePowers > 0) add("pouvoirs")
            if (store.ruleShrink > 0) add("battle royale")
            if (store.ruleFlag > 0) add("drapeaux")
        }
        val open = advPanel.visibility == View.VISIBLE
        advToggle.text = (if (open) "⚙  Options avancées  ▴" else "⚙  Options avancées  ▾") +
            if (!open && on.isNotEmpty()) "\n" + on.joinToString(" · ") else ""
        advToggle.textSize = if (!open && on.isNotEmpty()) 13f else 15f
        advToggle.layoutParams.height = dp(if (!open && on.isNotEmpty()) 60 else 52)
    }

    private fun onLaunchClicked() {
        val g = store.game ?: return
        val want = store.wantRole
        if (want == Store.ROLE_TARGET && !hasLoc()) return chooseRole(Store.ROLE_TARGET)
        if (!store.isHost) return // les autres entrent automatiquement quand l'organisateur lance
        if (store.ruleZone > 0 && zoneCenter == null) return toast("Touchez la carte pour placer la zone de jeu")
        if (store.ruleShrink > 0 && (store.ruleZone == 0 || store.ruleDuration == 0))
            return toast("La zone qui rétrécit demande une zone de jeu et une durée")
        val tm = Terms.of(g)
        val roster = lobbyPlayers(g).map { it.copy(game = g.id) } +
            Player(store.deviceId, store.name, store.emoji, want, System.currentTimeMillis(), g.id)
        val nT = roster.count { it.role == Store.ROLE_TARGET }
        val nH = roster.size - nT
        if (nT == 0) return toast("Il faut au moins un·e ${tm.target}")
        fun go() {
            val started = buildDraft(g.id, g.created).copy(start = System.currentTimeMillis(), roster = roster)
            store.game = started
            store.gamePublished = false
            store.enter(want, started)
            startGameScreen()
        }
        AlertDialog.Builder(this)
            .setTitle("Lancer la partie ?")
            .setMessage(
                "$nT ${if (nT > 1) tm.targets else tm.target} et $nH ${if (nH > 1) tm.hunters else tm.hunter}." +
                    (if (nH == 0) "\n\nAucun ${tm.hunter} pour l'instant : ils pourront rejoindre la partie en cours." else "") +
                    "\n\nLes retardataires pourront rejoindre la partie une fois lancée."
            )
            .setPositiveButton("Lancer") { _, _ -> go() }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun startGameScreen() {
        rulesMyLoc?.disableMyLocation()
        resetMap()
        startForegroundService(Intent(this, GameService::class.java)) // repart avec le bon type (localisation)
        setupMyLoc()
        refresh()
        maybeAskBattery()
    }

    private fun leaveLobby() {
        val g = store.game
        val host = store.isHost && g != null
        AlertDialog.Builder(this)
            .setMessage(if (host) "Annuler la partie ? Les joueurs du salon seront prévenus." else "Quitter le salon ?")
            .setPositiveButton(if (host) "Annuler la partie" else "Quitter") { _, _ ->
                val msg = if (host) End(g!!.id, "stopped", store.name, System.currentTimeMillis()).toJson()
                else JSONObject().put("type", "bye").put("game", g?.id ?: "")
                publish(msg) { }
                backHome()
            }
            .setNegativeButton("Rester", null)
            .show()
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

    // ---------------- partie ----------------

    /** Bouton rond posé sur la carte. */
    private fun fab(icon: String, hint: String, onClick: () -> Unit) = TextView(this).apply {
        text = icon
        textSize = 19f
        gravity = Gravity.CENTER
        setTextColor(pal.text)
        background = RippleDrawable(
            ColorStateList.valueOf(Color.argb(50, 128, 128, 128)),
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.surface) }, null,
        )
        elevation = dp(6).toFloat()
        contentDescription = hint
        setOnClickListener { onClick() }
        setOnLongClickListener { toast(hint); true }
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { topMargin = dp(10) }
    }

    private fun buildGame(): View {
        val root = FrameLayout(this)
        map = MapUi.newMap(this, store.mapStyle, pal.dark)
        root.addView(map)

        // --- carte d'infos flottante en haut ---
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), 0)
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(ColorUtils.setAlphaComponent(pal.surface, 245))
                cornerRadius = dp(22).toFloat()
            }
            elevation = dp(8).toFloat()
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { detailsOpen = !detailsOpen; refresh() }
        }
        cardTop = textView("", 12.5f, pal.sub)
        card.addView(cardTop)
        headline = textView("", 19f, pal.text, bold = true).apply { setPadding(0, dp(3), 0, dp(2)) }
        card.addView(headline)
        statusText = textView("", 14f, pal.text).apply {
            setLineSpacing(0f, 1.2f)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        card.addView(statusText)
        moreText = textView("", 12.5f, pal.sub, bold = true).apply { setPadding(0, dp(4), 0, 0) }
        card.addView(moreText)
        gameBatteryBtn = textView("⚠  Autoriser le fonctionnement en arrière-plan", 13f, Color.WHITE, bold = true).apply {
            background = rounded(pal.orange, 12)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { askIgnoreBattery() }
        }
        card.addView(gameBatteryBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        top.addView(card)
        compass = CompassView(this, pal).apply {
            setOnClickListener {
                val f = store.flag
                if (store.role == Store.ROLE_TARGET && f != null) map.controller.animateTo(GeoPoint(f.first, f.second))
                else centerOnTarget(cycle = false)
            }
        }
        top.addView(compass, LinearLayout.LayoutParams(dp(76), dp(88)).apply { gravity = Gravity.END; topMargin = dp(10) })
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // --- boutons ronds à droite + action principale en bas ---
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(22)) // laisse voir le crédit OpenStreetMap
        }
        val fabs = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fabTarget = fab("🎯", "Centrer sur la cible (toucher encore : la suivante)") { centerOnTarget(cycle = true) }
        fabs.addView(fabTarget)
        fabs.addView(fab("📍", "Ma position") { centerOnMe() })
        fabs.addView(fab("⭕", "Zone de jeu") { centerOnZone() })
        fabs.addView(fab("⋯", "Menu") { showMenu() })
        bottom.addView(fabs, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END; bottomMargin = dp(12) })

        scrambleBtn = smallButton("🌫 Brouiller", pal.slate) { useScramble() }
        skipBtn = smallButton("🙈 Sauter un envoi", pal.slate) { useSkip() }
        powersRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            addView(scrambleBtn)
            addView(skipBtn)
        }
        listOf(scrambleBtn, skipBtn).forEach { it.elevation = dp(4).toFloat() }
        bottom.addView(powersRow)
        mainBtn = bigButton("✋ Attrapé !", pal.red) {
            if (store.role == Store.ROLE_TARGET) caughtAsTarget() else caughtAsHunter()
        }.apply {
            textSize = 18f
            elevation = dp(6).toFloat()
            layoutParams = LinearLayout.LayoutParams(-1, dp(60)).apply { topMargin = dp(6) }
        }
        bottom.addView(mainBtn)
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        return root
    }

    private fun SpannableStringBuilder.colored(text: String, color: Int, bold: Boolean = true): SpannableStringBuilder {
        val s = length
        append(text)
        setSpan(ForegroundColorSpan(color), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (bold) setSpan(StyleSpan(Typeface.BOLD), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return this
    }

    private fun SpannableStringBuilder.bold(text: String): SpannableStringBuilder {
        val s = length
        append(text)
        setSpan(StyleSpan(Typeface.BOLD), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return this
    }

    private fun SpannableStringBuilder.small(text: String, color: Int): SpannableStringBuilder {
        val s = length
        append(text)
        setSpan(ForegroundColorSpan(color), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(android.text.style.RelativeSizeSpan(0.88f), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return this
    }

    /** Couleur lisible sur la carte d'infos (plus claire en thème sombre). */
    private fun light(c: Int): Int = if (!pal.dark) c else Color.rgb(
        (Color.red(c) + 255) / 2, (Color.green(c) + 255) / 2, (Color.blue(c) + 255) / 2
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
        val tm = Terms.of(g)
        val isTarget = role == Store.ROLE_TARGET
        val hl = SpannableStringBuilder()
        val sb = SpannableStringBuilder()
        fun line() = if (sb.isNotEmpty()) sb.append("\n") else sb

        cardTop.text = "${if (isTarget) tm.targetIcon else tm.hunterIcon} ${store.emoji} ${store.name} · " +
            "${(if (isTarget) tm.target else tm.hunter).replaceFirstChar { it.uppercase() }} · partie ${store.code}" +
            (g?.let { timeLeft(it) }?.let { "  ·  ⏱ $it" } ?: "")

        if (g == null) hl.append("En attente du lancement…")
        else if (isTarget) {
            val out = targets[store.deviceId]?.last?.outOfZone == true
            when {
                out -> hl.colored("⚠ Vous êtes hors zone !", light(pal.orange))
                now < g.firstPosAt -> hl.append("⏳ Fuyez ! 1re position dans ").colored(mmss(g.firstPosAt - now), light(pal.orange))
                else -> { hl.append("📡 "); appendNextPing(hl, g, now) }
            }
            if (store.lastOk > 0) line().append("📤 Dernier envoi à ${Notifs.hhmm(store.lastOk)}")
            if (out) line().append("Les ${tm.hunters} le savent : revenez dans la zone.")
            if (store.scramblePending) line().append("🌫 Votre prochaine position sera brouillée")
            if (store.skipPending) line().append("🙈 Votre prochain envoi sera sauté")
            if (g.flagMin > 0) {
                val k = g.flagIndex(now)
                val f = store.flag
                line().append("🚩 ")
                when {
                    k < 0 -> sb.append("1er drapeau à ${Notifs.hhmm(g.flagTime(0))}")
                    store.flagReached || f == null -> sb.append("Drapeau atteint ✓ · prochain à ${Notifs.hhmm(g.flagTime(k + 1))}")
                    else -> {
                        sb.append("Drapeau")
                        myLoc?.myLocation?.let { me -> sb.append(" à ").colored(Notifs.km(distanceM(me.latitude, me.longitude, f.first, f.second)), pal.text) }
                        val left = g.flagTime(k + 1) - now
                        sb.append(" · reste ").colored(mmss(left), light(if (left < 3 * 60_000) pal.red else pal.orange))
                    }
                }
                val c = store.flagCircle(g)
                line().append("🔵 Votre cercle : ").colored(if (c > 0) "±$c m" else "exact !", light(if (c < g.flagR0 / 2) pal.red else pal.orange))
                targets[store.deviceId]?.flags?.takeIf { it > 0 }?.let { sb.append(" · 🚩 $it atteint${if (it > 1) "s" else ""}") }
            }
            // les chasseurs, tels qu'ils étaient à mon dernier envoi
            val seen = store.seenHunters
            if (store.seenAt > 0) {
                line().append("👀 ")
                if (seen.isEmpty()) sb.append("Aucun ${tm.hunter} repéré à ${Notifs.hhmm(store.seenAt)}")
                else {
                    sb.append("${seen.size} ${if (seen.size > 1) tm.hunters else tm.hunter} vu${if (seen.size > 1) "s" else ""} à ${Notifs.hhmm(store.seenAt)}")
                    val mine = targets[store.deviceId]?.last
                    if (mine != null) seen.values.minOfOrNull { distanceM(mine.lat, mine.lon, it.lat, it.lon) }?.let {
                        sb.append(" · le plus proche à ~").colored(Notifs.km(it), light(if (it < 300) pal.red else pal.orange))
                    }
                }
            } else if (now >= g.firstPosAt) line().append("👀 Vous verrez les ${tm.hunters} à chaque envoi")
            appendZone(sb, g, now)
            val others = targets.values.count { it.id != store.deviceId && !it.caught }
            if (others > 0) line().append("👥 $others autre${if (others > 1) "s" else ""} ${if (others > 1) tm.targets else tm.target} en jeu")
        } else {
            if (now < g.firstPosAt) hl.append("⏳ Avance des ${tm.targets} : ").colored(mmss(g.firstPosAt - now), light(pal.orange))
            else { hl.append("📡 "); appendNextPing(hl, g, now) }
            if (targets.isEmpty()) line().append("${tm.targetIcon} Aucun·e ${tm.target} encore connecté·e")
            if (tm.zombie) {
                val alive = targets.values.count { !it.caught }
                val bit = targets.values.count { it.caught && !it.caughtBy.isNullOrEmpty() }
                line().append("🧍 $alive survivant${if (alive > 1) "s" else ""} · 🧟 $bit mordu${if (bit > 1) "s" else ""}")
            }
            for (t in targets.values.sortedBy { it.caught }) {
                line().colored("${t.emoji} ${t.name}", light(Palette.targetColor(t.id)))
                val p = t.last
                when {
                    t.caught -> sb.append(if (t.caughtBy.isNullOrEmpty()) " · a abandonné" else " · ${if (tm.zombie) "🧟" else "✋"} ${tm.caught} par ${t.caughtBy}")
                    p == null -> sb.append(" · pas encore de position")
                    else -> {
                        sb.append(" · ${Notifs.ago(p.fixTime)}")
                        distanceTo(p)?.let { sb.append(" · ").colored(Notifs.km(it), pal.text) }
                        sb.append(" · ±${p.accuracy.toInt()} m")
                        if (p.battery >= 0) sb.append(" · 🔋${p.battery} %")
                        if (p.scrambled) sb.append(" · 🌫")
                        if (t.flags > 0) sb.append(" · 🚩${t.flags}")
                        if (p.outOfZone) sb.append(" · ").colored("HORS ZONE", light(pal.orange))
                        val ref = maxOf(p.sent, t.skippedAt)
                        val dueK = g.slotIndex(now - 10 * 60_000)
                        if (dueK >= 0 && ref < g.slotTime(dueK) - 60_000)
                            sb.append(" · ").colored("⚠ muet depuis ${Notifs.durationText(now - ref)}", light(pal.orange))
                    }
                }
            }
            appendZone(sb, g, now)
        }
        store.error?.let { line().colored("⚠ $it", light(pal.orange)) }
        headline.text = hl
        statusText.text = sb
        statusText.visibility = if (sb.isEmpty()) View.GONE else View.VISIBLE
        // détails repliés : 3 lignes, toucher la carte pour tout voir
        val lines = sb.count { it == '\n' } + 1
        val folded = !detailsOpen && lines > 3
        statusText.maxLines = if (folded) 3 else Int.MAX_VALUE
        moreText.visibility = if (lines > 3) View.VISIBLE else View.GONE
        moreText.text = if (folded) "▾ Plus de détails" else "▴ Moins"

        val powers = isTarget && (g?.powers ?: 0) > 0
        powersRow.visibility = if (powers) View.VISIBLE else View.GONE
        fabTarget.visibility = if (isTarget) View.GONE else View.VISIBLE
        (fabTarget as TextView).text = tm.targetIcon
        mainBtn.text = if (isTarget) tm.caughtBtnTarget else tm.caughtBtnHunter
        scrambleBtn.text = "🌫 Brouiller (${store.scrambleLeft})"
        scrambleBtn.alpha = if (store.scrambleLeft > 0 && !store.scramblePending) 1f else 0.5f
        skipBtn.text = "🙈 Sauter un envoi (${store.skipLeft})"
        skipBtn.alpha = if (store.skipLeft > 0 && !store.skipPending) 1f else 0.5f

        MapUi.applyStyle(map, store.mapStyle, pal.dark)
        renderMap()
        updateCompass()
    }

    /** Prochain envoi commun : compte à rebours (fixe) ou fenêtre (au hasard). */
    private fun appendNextPing(sb: SpannableStringBuilder, g: Game, now: Long) {
        val (a, b) = g.nextWindow(now)
        when {
            // la cible ne sait pas quand sa position part : effet de surprise
            store.role == Store.ROLE_TARGET -> sb.append("Prochain envoi : ").colored("surprise 🎲", light(pal.orange))
            a == b && a > now -> sb.append("Prochaine position dans ").colored(mmss(a - now), light(pal.red))
            a == b -> sb.append("Positions en cours d'envoi…")
            now < a -> sb.append("Prochaine : ").colored("${Notifs.hhmm(a)} – ${Notifs.hhmm(b)}", light(pal.red))
            else -> sb.append("Prochaine : ").colored("imminente", light(pal.orange)).append(" (avant ${Notifs.hhmm(b)})")
        }
    }

    private fun appendZone(sb: SpannableStringBuilder, g: Game, now: Long) {
        if (!g.shrinks || now < g.start) return
        val nz = g.nextZone(now)
        if (sb.isNotEmpty()) sb.append("\n")
        sb.append("⭕ ")
        if (nz == null) sb.append("Zone finale (${Notifs.km(g.zoneAt(now)!!.radius.toDouble())})")
        else sb.append("La zone rétrécit dans ").colored(mmss(nz.first - now), light(if (nz.first - now < 120_000) pal.red else pal.orange))
            .append(" → ${Notifs.km(nz.second.radius.toDouble())}")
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
        val flag = store.flag.takeIf { store.role == Store.ROLE_TARGET && !store.flagReached }
        val show = (store.role == Store.ROLE_HUNTER || flag != null) && store.game != null
        compass.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        if (flag != null) {
            val me = myLoc?.myLocation
            if (me == null) {
                targetBearing = null
                compass.label = "🚩 ?"
            } else {
                val a = android.location.Location("").apply { latitude = me.latitude; longitude = me.longitude }
                val b = android.location.Location("").apply { latitude = flag.first; longitude = flag.second }
                targetBearing = a.bearingTo(b)
                compass.label = "🚩 ${Notifs.km(a.distanceTo(b).toDouble())}"
            }
            compass.color = pal.orange
            applyCompassAngle()
            return
        }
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
            role, g?.id, g?.zoneStage(System.currentTimeMillis()), store.flag, store.mapStyle,
            targets.values.joinToString { "${it.id}${it.last?.sent}${it.caught}" },
            mates.values.joinToString { it.id + it.t }, store.seenAt, System.currentTimeMillis() / 60_000,
        ).joinToString("|")
        if (sig == mapSig) return
        mapSig = sig

        MapUi.clearDynamic(map)
        val now0 = System.currentTimeMillis()
        g?.zoneAt(now0)?.let { map.overlays.add(MapUi.zoneCircle(this, map, it, pal.orange)) }
        g?.nextZone(now0)?.let { map.overlays.add(MapUi.nextZoneCircle(this, map, it.second, if (pal.dark) Color.WHITE else pal.text)) }
        if (role == Store.ROLE_TARGET && !store.flagReached) store.flag?.let { f ->
            map.overlays.add(MapUi.dot(this, map, GeoPoint(f.first, f.second), pal.orange, "🚩 Drapeau", "Votre drapeau : allez-y !"))
        }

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
        if (role == Store.ROLE_TARGET) {
            // la cible voit les chasseurs tels qu'ils étaient à son dernier envoi
            val at = store.seenAt
            store.seenHunters.values.forEach { m ->
                // position approximative : un cercle, le chasseur est quelque part dedans
                if (m.accuracy > 30) map.overlays.add(MapUi.fuzzyCircle(map, m.lat, m.lon, m.accuracy.toDouble(), Palette.hunterColor(m.id)))
                map.overlays.add(MapUi.dot(
                    this, map, GeoPoint(m.lat, m.lon), Palette.hunterColor(m.id),
                    "${m.emoji} ${m.name}", "${m.name} · vu à ${Notifs.hhmm(at)} (${Notifs.ago(at)})",
                ))
            }
        }
        val tmz = Terms.of(g)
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
                role == Store.ROLE_TARGET -> "Vue par les ${tmz.hunters} ${Notifs.hhmm(p.fixTime)}"
                t.caught -> "${t.emoji} ${t.name} ${if (tmz.zombie) "🧟" else "✋"}"
                else -> "${t.emoji} ${t.name} ${Notifs.hhmm(p.fixTime)}" + if (p.scrambled) " 🌫" else ""
            }
            map.overlays.add(MapUi.dot(this, map, pt, col, lbl, lbl))
        }
        // ma position au-dessus de tout
        myLoc?.let { map.overlays.remove(it); map.overlays.add(it) }
        map.invalidate()

        // cadrage une seule fois en début de partie : ensuite la carte ne bouge
        // plus toute seule (les boutons 🎯 📍 ⭕ servent à recentrer)
        val key = g?.id ?: ""
        if (key.isNotEmpty() && key != centeredOn) {
            val newest = visibleTargets.filter { !it.caught }.mapNotNull { it.last }.maxByOrNull { it.sent }
            val zone = g?.zoneAt(System.currentTimeMillis())
            if (newest != null) {
                centeredOn = key
                if (map.zoomLevelDouble < 14) map.controller.setZoom(16.0)
                map.controller.animateTo(GeoPoint(newest.lat, newest.lon))
            } else if (zone != null) {
                centeredOn = key
                MapUi.fitZone(map, zone)
            }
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
        if (store.role == Store.ROLE_NONE || store.role == Store.ROLE_LOBBY || !hasLoc()) return
        if (myLoc == null) {
            myLoc = MyLocationNewOverlay(GpsMyLocationProvider(this), map).also { ov ->
                map.overlays.add(ov)
                ov.runOnFirstFix {
                    runOnUiThread {
                        if (centeredOn.isEmpty()) ov.myLocation?.let {
                            centeredOn = store.game?.id ?: "me"
                            map.controller.setZoom(16.0); map.controller.animateTo(it)
                        }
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
        val z = store.game?.zoneAt(System.currentTimeMillis()) ?: return toast("Pas de zone de jeu dans cette partie")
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
        val tm = Terms.of(store.game)
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += "🗺  Fond de carte : ${MapUi.styleLabel(store.mapStyle)}" to { pickMapStyle() }
        items += "💡  Écran toujours allumé : ${if (store.keepScreenOn) "oui" else "non"}" to {
            store.keepScreenOn = !store.keepScreenOn
            toast(if (store.keepScreenOn) "L'écran restera allumé sur la carte" else "L'écran s'éteindra normalement")
        }
        items += "👥  Joueurs" to { showPlayers() }
        if (store.game != null) items += "📋  Règles de la partie" to { showRulesDialog() }
        items += "📤  Inviter des joueurs" to { showInvite() }
        if (!isTarget) items += "🧭  Ouvrir la ${tm.target} dans Maps" to { openExternalMaps() }
        items += when {
            store.isHost -> "🛑  Arrêter la partie (pour tous)" to { stopAsHost() }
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
        val tm = Terms.of(store.game)
        val sb = SpannableStringBuilder()
        val ts = targets.values.toList()
        sb.append("${tm.targetIcon} ${tm.targets.replaceFirstChar { it.uppercase() }}\n")
        if (ts.isEmpty()) sb.append("   personne pour l'instant\n")
        ts.forEach { t ->
            sb.append("   ").colored("${t.emoji} ${t.name}", Palette.targetColor(t.id))
            if (t.id == store.deviceId) sb.append(" (vous)")
            sb.append(when {
                t.caught && t.caughtBy.isNullOrEmpty() -> " · a abandonné"
                t.caught -> " · ${tm.caught} par ${t.caughtBy}"
                else -> t.last?.let { " · vue ${Notifs.ago(it.sent)}" } ?: ""
            }).append("\n")
        }
        val hunters = players.filter { it.role == Store.ROLE_HUNTER && it.id !in targets }
        sb.append("\n${tm.hunterIcon} ${tm.hunters.replaceFirstChar { it.uppercase() }}${if (tm.zombie) " de départ" else ""}\n")
        if (hunters.isEmpty()) sb.append("   personne pour l'instant\n")
        hunters.forEach { h ->
            sb.append("   ").colored("${h.emoji} ${h.name}", Palette.hunterColor(h.id))
            if (h.id == store.deviceId) sb.append(" (vous)")
            sb.append(" · actif ${Notifs.ago(maxOf(h.t, store.mates[h.id]?.t ?: 0))}\n")
        }
        AlertDialog.Builder(this).setTitle("Joueurs").setMessage(sb).setPositiveButton("OK", null).show()
    }

    private fun rulesText(g: Game): String {
        val tm = Terms.of(g)
        return buildString {
            append("Mode : ${if (g.zombie) "🧟 zombie (les survivants mordus deviennent zombies)" else "🎯 classique"}\n")
            append("Organisée par : ${g.hostName}")
            if (g.started) append(" (début à ${Notifs.hhmm(g.start)})")
            append(if (g.randomInterval) "\nPosition au hasard toutes les ${g.intervalMin} à ${g.intervalMax} min (en même temps pour tous)\n"
                else "\nPosition toutes les ${g.intervalMin} min (en même temps pour tous)\n")
            append("Avance des ${tm.targets} : ${if (g.headStartMin == 0) "aucune" else "${g.headStartMin} min"}\n")
            append("Durée : ${if (g.durationMin == 0) "illimitée" else Notifs.durationText(g.durationMin * 60_000L)}\n")
            append("Précision : ${if (g.fuzzM == 0) "exacte" else "floue (±${g.fuzzM} m)"}\n")
            append("Pouvoirs de chaque ${tm.target} : ${if (g.powers == 0) "aucun" else "${g.powers} brouillage(s) et ${g.powers} envoi(s) sauté(s)"}\n")
            append("Zone : ${g.zone?.let { "rayon ${Notifs.km(it.radius.toDouble())}" } ?: "aucune"}")
            if (g.shrinks) append(", rétrécit jusqu'à ${g.shrinkPct} % (battle royale)")
            append("\n")
            if (g.flagMin > 0) append("🚩 Un drapeau toutes les ${g.flagMin} min. Cercle de ±${g.flagR0} m au départ, −${g.flagR0 / Game.FLAG_STEPS} m par drapeau manqué, +${g.flagR0 / Game.FLAG_STEPS} m par drapeau atteint\n")
            append("Les ${tm.targets} voient les ${tm.hunters} à chaque envoi de leur position" +
                if (g.hunterFuzzM > 0) " (à ±${g.hunterFuzzM} m près)." else ".")
        }
    }

    private fun showRulesDialog() {
        val g = store.game ?: return
        AlertDialog.Builder(this).setTitle("Règles de la partie").setMessage(rulesText(g)).setPositiveButton("OK", null).show()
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
        val tm = Terms.of(g)
        val ts = store.targets.values.filter { !it.caught }
        if (ts.isEmpty()) return toast("Aucun·e ${tm.target} en jeu")
        fun confirm(t: TargetState) {
            AlertDialog.Builder(this)
                .setTitle("${t.emoji} ${t.name} ${if (tm.zombie) "est mordu·e" else "est attrapé·e"} ?")
                .setMessage(when {
                    ts.size == 1 -> "C'était ${if (tm.zombie) "le dernier survivant" else "la dernière cible"} : la partie s'arrête."
                    tm.zombie -> "${t.name} devient un zombie et chasse avec vous."
                    else -> "${t.name} sort de la partie, les autres cibles continuent."
                })
                .setPositiveButton(if (tm.zombie) "Oui, mordu·e !" else "Oui, attrapé·e !") { _, _ ->
                    publish(caughtMsg(g, t, store.name)) { ok ->
                        toast(if (ok) "Bravo ! Tout le monde est prévenu." else "Échec de l'envoi (réseau ?)")
                    }
                }
                .setNegativeButton("Annuler", null)
                .show()
        }
        if (ts.size == 1) confirm(ts[0])
        else AlertDialog.Builder(this)
            .setTitle(if (tm.zombie) "Qui avez-vous mordu ?" else "Quelle cible est attrapée ?")
            .setItems(ts.map { "${it.emoji} ${it.name}" }.toTypedArray()) { _, i -> confirm(ts[i]) }
            .show()
    }

    /** La cible déclare elle-même qu'elle a été attrapée. */
    private fun caughtAsTarget() {
        val g = store.game ?: return toast("La partie n'a pas encore commencé")
        val tm = Terms.of(g)
        val me = store.targets[store.deviceId] ?: TargetState(store.deviceId, store.name, store.emoji)
        val hunters = (g.roster.filter { it.role == Store.ROLE_HUNTER }.map { it.name } +
            store.players.values.filter { it.role == Store.ROLE_HUNTER }.map { it.name } +
            store.targets.values.filter { it.caught && !it.caughtBy.isNullOrEmpty() && it.id != store.deviceId }.map { it.name })
            .filter { it != store.name }.distinct()
        val choices = (hunters + "Je ne sais pas").toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(if (tm.zombie) "Qui vous a mordu·e ?" else "Qui vous a attrapé·e ?")
            .setItems(choices) { _, i ->
                val by = if (i == choices.lastIndex) "un ${tm.hunter}" else choices[i]
                val msg = caughtMsg(g, me, by)
                if (!g.zombie) {
                    endMyGame(msg, End(g.id, "caught", by, System.currentTimeMillis()))
                    return@setItems
                }
                // mode zombie : on devient zombie et la partie continue
                publish(msg) { ok -> if (!ok) toast("Réseau indisponible : les autres n'ont peut-être pas été prévenus") }
                store.updateTarget(store.deviceId, store.name, store.emoji) {
                    it.copy(caughtBy = by, caughtAt = System.currentTimeMillis())
                }
                store.scramblePending = false
                store.skipPending = false
                store.role = Store.ROLE_HUNTER
                resetMap()
                ensureService()
                setupMyLoc()
                toast("🧟 Vous êtes maintenant un zombie !")
                refresh()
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

    private fun useScramble() {
        if (store.game == null) return
        if (store.scramblePending) return toast("Le brouillage est déjà activé pour le prochain envoi")
        if (store.scrambleLeft <= 0) return toast("Plus de brouillage disponible")
        AlertDialog.Builder(this)
            .setTitle("🌫 Brouiller votre prochaine position ?")
            .setMessage("Elle sera envoyée avec une imprécision d'environ ${GameService.SCRAMBLE_M / 1000} km. Les ${Terms.of(store.game).hunters} verront qu'elle est brouillée.")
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
            .setMessage("Votre prochaine position arrivera ${g.intervalMin} min plus tard que prévu. Les ${Terms.of(g).hunters} sont prévenus que vous avez utilisé ce pouvoir.")
            .setPositiveButton("Sauter") { _, _ ->
                store.skipLeft = store.skipLeft - 1
                store.skipPending = true
                toast("Prochain envoi sauté")
            }
            .setNegativeButton("Annuler", null)
            .show()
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
            setPadding(dp(16), dp(20), dp(16), dp(16))
        }
        // bandeau de résultat
        endHero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(20), dp(18), dp(20))
        }
        endEmoji = textView("", 46f, Color.WHITE, center = true)
        endTitle = textView("", 23f, Color.WHITE, bold = true, center = true).apply { setPadding(0, dp(4), 0, 0) }
        endSub = textView("", 14f, Color.argb(225, 255, 255, 255), center = true).apply { setPadding(0, dp(6), 0, 0) }
        endHero.addView(textView("PARTIE TERMINÉE", 11.5f, Color.argb(200, 255, 255, 255), bold = true, center = true).apply { letterSpacing = 0.12f })
        endHero.addView(endEmoji)
        endHero.addView(endTitle)
        endHero.addView(endSub)
        col.addView(endHero, LinearLayout.LayoutParams(-1, -2))

        // carte arrondie
        endMap = MapUi.newMap(this, store.mapStyle, pal.dark)
        endMap.setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(true); false }
        val mapFrame = FrameLayout(this).apply {
            background = card(pal)
            clipToOutline = true
            elevation = dp(2).toFloat()
            addView(endMap, FrameLayout.LayoutParams(-1, -1))
        }
        col.addView(mapFrame, LinearLayout.LayoutParams(-1, dp(280)).apply { topMargin = dp(14) })

        endSections = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(endSections, LinearLayout.LayoutParams(-1, -2))

        val scroll = ScrollView(this).apply { addView(col) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
            setPadding(dp(16), 0, dp(16), dp(12))
            addView(bigButton("🏠  Retour à l'accueil", pal.red) { backHome() })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(bar, LinearLayout.LayoutParams(-1, -2))
        }
    }

    /** Une carte de l'écran de fin : titre + lignes. */
    private fun endSection(title: String, body: CharSequence) {
        val box = cardBox().apply { setPadding(dp(16), dp(12), dp(16), dp(14)) }
        box.addView(textView(title, 12f, pal.sub, bold = true).apply { letterSpacing = 0.08f })
        box.addView(textView("", 15.5f, pal.text).apply {
            text = body
            setLineSpacing(0f, 1.35f)
            setPadding(0, dp(6), 0, 0)
        })
        endSections.addView(box)
    }

    private fun refreshEnd() {
        val e = store.ended ?: return
        val g = store.game
        val targets = store.targets
        val isTarget = store.role == Store.ROLE_TARGET
        val tm = Terms.of(g)
        val survivorsLeft = targets.values.filter { !it.caught }
        // (emoji, titre, couleur du bandeau)
        val (emo, title, color) = when {
            e.reason == "quit" -> Triple("🏳", "Vous avez abandonné", pal.slate)
            e.reason == "caught" && isTarget -> Triple("✋", "Vous avez été attrapé·e !", pal.slate)
            e.reason == "caught" && tm.zombie -> Triple("🧟", "Victoire des zombies !", Color.parseColor("#2E7D32"))
            e.reason == "caught" -> Triple("🎉", "Toutes les cibles attrapées !", pal.red)
            e.reason == "time" && tm.zombie && survivorsLeft.isNotEmpty() -> Triple("🏆", "Les survivants ont gagné !", Color.parseColor("#1565C0"))
            e.reason == "time" && survivorsLeft.isNotEmpty() -> Triple("🏆", "Les cibles ont tenu !", Color.parseColor("#1565C0"))
            e.reason == "time" -> Triple("⏱", "Temps écoulé !", pal.orange)
            else -> Triple("🛑", "Partie arrêtée", pal.slate)
        }
        endHero.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(color, ColorUtils.blendARGB(color, Color.BLACK, 0.35f)),
        ).apply { cornerRadius = dp(22).toFloat() }
        endEmoji.text = emo
        endTitle.text = title
        val sub = mutableListOf<String>()
        when {
            e.reason == "caught" && isTarget -> sub += "Attrapé·e par ${e.by}"
            e.reason == "caught" && tm.zombie -> sub += "Tous les survivants ont été mordus"
            e.reason == "stopped" -> sub += "${e.by} a arrêté la partie"
            e.reason == "time" && survivorsLeft.isNotEmpty() ->
                sub += survivorsLeft.joinToString { "${it.emoji} ${it.name}" }
        }
        if (g != null) sub += "⏱ ${Notifs.durationText(e.at - g.start)} de jeu"
        endSub.text = sub.joinToString("\n")
        endSub.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE

        endSections.removeAllViews()
        if (g != null && tm.zombie) {
            val bitten = targets.values.filter { it.caught && !it.caughtBy.isNullOrEmpty() }.sortedBy { it.caughtAt }
            if (bitten.isNotEmpty()) {
                val sb = SpannableStringBuilder()
                bitten.groupingBy { it.caughtBy!! }.eachCount().maxByOrNull { it.value }?.let { (who, n) ->
                    sb.append("🏅 Meilleur zombie : ")
                    sb.bold("$who ($n morsure${if (n > 1) "s" else ""})")
                    sb.append("\n")
                }
                bitten.forEach { t ->
                    sb.append("${Notifs.hhmm(t.caughtAt)}  ")
                    sb.colored("${t.emoji} ${t.name}", Palette.targetColor(t.id))
                    sb.append(" ← ${t.caughtBy}\n")
                }
                endSection("🧟  CONTAMINATION", sb.trimEnd())
            }
        }
        if (g != null && targets.isNotEmpty()) {
            val sb = SpannableStringBuilder()
            targets.values.sortedByDescending { (if (it.caught) it.caughtAt else e.at) }.forEach { t ->
                val pts = t.history.map { it.lat to it.lon }
                val surv = (if (t.caught) t.caughtAt else e.at) - g.start
                sb.colored("${t.emoji} ${t.name}", light(Palette.targetColor(t.id)))
                sb.append(if (t.caught) "" else "  🏆")
                sb.append("\n")
                sb.small(buildString {
                    append(when {
                        t.caught && t.caughtBy.isNullOrEmpty() -> "Abandon après ${Notifs.durationText(surv)}"
                        t.caught -> "${tm.caught.replaceFirstChar { it.uppercase() }} par ${t.caughtBy} après ${Notifs.durationText(surv)}"
                        else -> "A tenu ${Notifs.durationText(surv)}"
                    })
                    append(" · 👣 ${Notifs.km(pathLength(pts))}")
                    if (t.flags > 0) append(" · 🚩 ${t.flags}")
                }, pal.sub)
                sb.append("\n")
            }
            endSection(if (tm.zombie) "🧍  SURVIVANTS DE DÉPART" else "${tm.targetIcon}  ${tm.targets.uppercase()}", sb.trimEnd())
        }
        val hunterTrails = store.trails.filterKeys { it !in targets }
        if (g != null && hunterTrails.isNotEmpty()) {
            val sb = SpannableStringBuilder()
            hunterTrails.entries.sortedByDescending { pathLength(it.value) }.forEachIndexed { i, (id, pts) ->
                val p = store.players[id] ?: store.mates[id]?.let { Player(it.id, it.name, it.emoji, Store.ROLE_HUNTER, it.t) }
                sb.append(if (i == 0 && hunterTrails.size > 1) "🥇 " else "")
                sb.colored("${p?.emoji ?: "🔎"} ${p?.name ?: "?"}", light(Palette.hunterColor(id)))
                sb.append("  ")
                sb.small("👣 ${Notifs.km(pathLength(pts))}", pal.sub)
                sb.append("\n")
            }
            endSection("${tm.hunterIcon}  ${tm.hunters.uppercase()} · DISTANCE PARCOURUE", sb.trimEnd())
        }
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
            role == Store.ROLE_LOBBY -> rulesView
            role != Store.ROLE_NONE -> gameView
            else -> homeView
        }
        if (screen !== currentScreen) {
            // arrivée dans la partie (lancée par l'organisateur) : carte et position à zéro
            if (screen === gameView && currentScreen === rulesView) {
                rulesMyLoc?.disableMyLocation()
                resetMap()
                setupMyLoc()
            }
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
            rulesView -> refreshLobby()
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
