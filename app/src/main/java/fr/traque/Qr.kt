package fr.traque

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

object Qr {
    private const val PREFIX = "TRAQUE:"
    /** La version web : un iPhone ouvre ce lien directement avec l'appareil photo. */
    const val WEB_URL = "https://bigisaac18.github.io/traque/"

    fun link(code: String) = WEB_URL + "#" + java.net.URLEncoder.encode(code, "UTF-8").replace("+", "%20")

    fun content(code: String) = link(code)

    /** Lit un QR code scanné : lien de la page web, "TRAQUE:CODE" (ancien format) ou directement un code. */
    fun parse(s: String?): String? {
        val t = s?.trim() ?: return null
        val code = when {
            t.startsWith("http", ignoreCase = true) -> {
                if (!t.contains("/traque", ignoreCase = true) || !t.contains('#')) return null
                java.net.URLDecoder.decode(t.substringAfter('#'), "UTF-8")
            }
            t.startsWith(PREFIX, ignoreCase = true) -> t.substring(PREFIX.length)
            else -> t
        }
        return Relay.normalize(code).takeIf { it.length in 3..30 }
    }

    fun bitmap(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size) { i -> if (m[i % size, i / size]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}
