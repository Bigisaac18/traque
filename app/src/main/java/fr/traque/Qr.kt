package fr.traque

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

object Qr {
    private const val PREFIX = "TRAQUE:"

    fun content(code: String) = PREFIX + code

    /** Lit un QR code scanné : "TRAQUE:CODE" (ou directement un code). */
    fun parse(s: String?): String? {
        val t = s?.trim() ?: return null
        val code = if (t.startsWith(PREFIX, ignoreCase = true)) t.substring(PREFIX.length) else t
        return Relay.normalize(code).takeIf { it.length in 3..30 }
    }

    fun bitmap(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size) { i -> if (m[i % size, i / size]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}
