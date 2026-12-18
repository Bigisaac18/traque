package fr.traque

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Valeurs de référence pour la version web (web/test/core.test.js) :
 * la page doit calculer exactement la même chose que l'appli.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebVectorsTest {
    private val start = 1_700_000_000_000L
    private val g = Game(
        "ab12cd34", start, 120, 2, 0, 0, Zone(48.8566, 2.3522, 2000), "h", "H", 5, 0,
        intervalMax = 6, shrinkPct = 25,
    )

    @Test fun vectors() {
        val z5 = g.zoneForStage(5)!!
        val o = JSONObject()
            .put("hash", "ab12cd34".hashCode())
            .put("seeded", seeded(123456789L))
            .put("slots", org.json.JSONArray((0..5).map { g.slotTime(it) }))
            .put("shrink3", g.shrinkTime(3))
            .put("z5", JSONObject().put("lat", z5.lat).put("lon", z5.lon).put("r", z5.radius))
            .put("z2r", g.zoneForStage(2)!!.radius)
            .put("topic", Relay.topic(" loup-7342 "))
        File("build/web-vectors.json").writeText(o.toString(2))
        println(o.toString(2))
    }

    /** Un message chiffré par la page web se lit dans l'appli. */
    @Test fun decryptsWebMessage() {
        val blob = "bYjC4JgfFcWtEdJvDkxGvFmHbIVu+auQPfHrTq9nuPK9fXAHMejDj604tdN/HuXPv8afbORm6mPX"
        assertEquals("""{"type":"hello","from":"web"}""", Relay.decrypt("LOUP-7342", blob))
    }

    /** Et inversement (le JS déchiffre ce blob dans core.test.js). */
    @Test fun encryptsForWeb() {
        File("build/web-blob.txt").writeText(Relay.encrypt("LOUP-7342", """{"type":"pos","from":"android"}"""))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QrTest {
    @Test fun linkRoundTrip() {
        assertEquals("https://bigisaac18.github.io/traque/#LOUP-7342", Qr.content("LOUP-7342"))
        assertEquals("LOUP-7342", Qr.parse(Qr.content("LOUP-7342")))
        assertEquals("MA PARTIE", Qr.parse(Qr.link("MA PARTIE")))
    }
    @Test fun oldFormatsStillWork() {
        assertEquals("FORET", Qr.parse("TRAQUE:foret"))
        assertEquals("FORET", Qr.parse("foret"))
        assertEquals(null, Qr.parse("https://example.com/"))
    }
}
