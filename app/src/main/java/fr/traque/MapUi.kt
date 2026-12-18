package fr.traque

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import kotlin.math.max

/** Tout ce qui touche à la carte : fonds de carte, pastilles, zone, trajets. */
object MapUi {
    /**
     * Plan sombre : la carte OpenStreetMap habituelle, couleurs inversées puis teintes
     * remises dans le bon sens (l'eau reste bleue). Aucun service ni clé en plus.
     */
    private val DARK_FILTER: ColorMatrixColorFilter = run {
        val invert = ColorMatrix(floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ))
        val hue180 = ColorMatrix(floatArrayOf(
            -0.574f, 1.430f, 0.144f, 0f, 0f,
            0.426f, 0.430f, 0.144f, 0f, 0f,
            0.426f, 1.430f, -0.856f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
        // un peu moins de contraste, et pas de noir pur : les routes ressortent mieux
        val dim = ColorMatrix(floatArrayOf(
            0.82f, 0f, 0f, 0f, 30f,
            0f, 0.82f, 0f, 0f, 30f,
            0f, 0f, 0.82f, 0f, 34f,
            0f, 0f, 0f, 1f, 0f,
        ))
        invert.postConcat(hue180)
        invert.postConcat(dim)
        ColorMatrixColorFilter(invert)
    }

    private val ESRI_SATELLITE = object : OnlineTileSourceBase(
        "EsriSatellite", 0, 19, 256, "",
        arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"),
        "© Esri, Maxar, Earthstar Geographics",
    ) {
        override fun getTileURLString(idx: Long) =
            baseUrl + "${MapTileIndex.getZoom(idx)}/${MapTileIndex.getY(idx)}/${MapTileIndex.getX(idx)}"
    }

    val STYLES = listOf("auto" to "Automatique (suit le thème)", "standard" to "Plan", "dark" to "Plan sombre", "satellite" to "Satellite")

    fun styleLabel(s: String) = STYLES.firstOrNull { it.first == s }?.second ?: s

    private fun resolve(style: String, dark: Boolean) =
        if (style == "auto") (if (dark) "dark" else "standard") else style

    private fun source(style: String, dark: Boolean): ITileSource =
        if (resolve(style, dark) == "satellite") ESRI_SATELLITE else TileSourceFactory.MAPNIK

    fun newMap(ctx: Context, style: String, dark: Boolean) = MapView(ctx).apply {
        setMultiTouchControls(true)
        zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        isTilesScaledToDpi = true
        controller.setZoom(6.0)
        controller.setCenter(GeoPoint(46.6, 2.4)) // France, en attendant mieux
        overlays.add(CopyrightOverlay(ctx).apply { setTextSize(9) })
        applyStyle(this, style, dark)
    }

    fun applyStyle(map: MapView, style: String, dark: Boolean) {
        val s = source(style, dark)
        if (map.tileProvider.tileSource.name() != s.name()) map.setTileSource(s)
        val filter = if (resolve(style, dark) == "dark") DARK_FILTER else null
        if (map.tag !== filter) {
            map.tag = filter
            map.overlayManager.tilesOverlay.setColorFilter(filter)
            map.invalidate()
        }
    }

    /** Retire tout sauf « ma position », le copyright et la gestion des touchers. */
    fun clearDynamic(map: MapView) {
        map.overlays.removeAll { it !is MyLocationNewOverlay && it !is CopyrightOverlay && it !is MapEventsOverlay }
    }

    fun zoneCircle(ctx: Context, map: MapView, z: Zone, color: Int) = Polygon(map).apply {
        points = Polygon.pointsAsCircle(GeoPoint(z.lat, z.lon), z.radius.toDouble())
        fillPaint.color = Color.argb(22, Color.red(color), Color.green(color), Color.blue(color))
        outlinePaint.color = color
        outlinePaint.strokeWidth = ctx.dp(3).toFloat()
        setOnClickListener { _, _, _ -> false }
    }

    /** Prochaine zone (battle royale) : contour en pointillés. */
    fun nextZoneCircle(ctx: Context, map: MapView, z: Zone, color: Int) = Polygon(map).apply {
        points = Polygon.pointsAsCircle(GeoPoint(z.lat, z.lon), z.radius.toDouble())
        fillPaint.color = Color.TRANSPARENT
        outlinePaint.color = color
        outlinePaint.strokeWidth = ctx.dp(2).toFloat()
        outlinePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(ctx.dp(8).toFloat(), ctx.dp(6).toFloat()), 0f)
        setOnClickListener { _, _, _ -> false }
    }

    /** Cercle flou (position approximative), sans point exact. */
    fun fuzzyCircle(map: MapView, lat: Double, lon: Double, r: Double, color: Int) = Polygon(map).apply {
        points = Polygon.pointsAsCircle(GeoPoint(lat, lon), r.coerceAtLeast(5.0))
        fillPaint.color = Color.argb(55, Color.red(color), Color.green(color), Color.blue(color))
        outlinePaint.color = Color.argb(200, Color.red(color), Color.green(color), Color.blue(color))
        outlinePaint.strokeWidth = 3f
        setOnClickListener { _, _, _ -> false }
    }

    fun accuracyCircle(map: MapView, p: Position, color: Int) = Polygon(map).apply {
        points = Polygon.pointsAsCircle(GeoPoint(p.lat, p.lon), p.accuracy.toDouble().coerceAtLeast(5.0))
        fillPaint.color = Color.argb(40, Color.red(color), Color.green(color), Color.blue(color))
        outlinePaint.color = Color.argb(140, Color.red(color), Color.green(color), Color.blue(color))
        outlinePaint.strokeWidth = 2f
        setOnClickListener { _, _, _ -> false }
    }

    fun trail(ctx: Context, map: MapView, pts: List<GeoPoint>, color: Int, alpha: Int = 170) = Polyline(map).apply {
        setPoints(pts)
        outlinePaint.color = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
        outlinePaint.strokeWidth = ctx.dp(3).toFloat()
        outlinePaint.strokeCap = Paint.Cap.ROUND
        setOnClickListener { _, _, _ -> false }
    }

    fun fitZone(map: MapView, z: Zone) =
        fit(map, BoundingBox.fromGeoPoints(Polygon.pointsAsCircle(GeoPoint(z.lat, z.lon), z.radius * 1.15)))

    fun fitPoints(map: MapView, pts: List<GeoPoint>) {
        if (pts.isEmpty()) return
        if (pts.size == 1) {
            map.controller.setZoom(16.0)
            map.controller.setCenter(pts[0])
            return
        }
        fit(map, BoundingBox.fromGeoPoints(pts).increaseByScale(1.3f))
    }

    private fun fit(map: MapView, box: BoundingBox) {
        if (map.width > 0 && map.height > 0) map.zoomToBoundingBox(box, false)
        else map.addOnFirstLayoutListener { _, _, _, _, _ -> map.zoomToBoundingBox(box, false) }
    }

    fun dot(ctx: Context, map: MapView, p: GeoPoint, color: Int, label: String?, title: String, small: Boolean = false) =
        Marker(map).apply {
            position = p
            icon = dotIcon(ctx, color, label, small)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            this.title = title
        }

    /** Pastille de couleur avec un nom à côté (lisible sur tous les fonds de carte). */
    private fun dotIcon(ctx: Context, color: Int, label: String?, small: Boolean): BitmapDrawable {
        val d = ctx.resources.displayMetrics.density
        val r = (if (small) 5f else 9f) * d
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13 * d; typeface = Typeface.DEFAULT_BOLD }
        val tw = label?.let { tp.measureText(it) + 10 * d } ?: 0f
        val half = r + 2 * d + tw
        val h = max(2 * (r + 2 * d), 24 * d)
        val bmp = Bitmap.createBitmap(max(1, (2 * half).toInt()), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = half
        val cy = h / 2
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (label != null) {
            // étiquette arrondie
            val x0 = cx + r + 3 * d
            p.color = Color.argb(225, 255, 255, 255)
            c.drawRoundRect(x0, cy - 10 * d, x0 + tw - 2 * d, cy + 10 * d, 8 * d, 8 * d, p)
            tp.color = Color.BLACK
            c.drawText(label, x0 + 4 * d, cy - (tp.descent() + tp.ascent()) / 2, tp)
        }
        p.color = Color.WHITE
        c.drawCircle(cx, cy, r + 2 * d, p)
        p.color = color
        c.drawCircle(cx, cy, r, p)
        return BitmapDrawable(ctx.resources, bmp)
    }
}
