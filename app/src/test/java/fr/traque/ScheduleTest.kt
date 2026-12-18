package fr.traque

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Le calendrier des envois et la zone doivent être identiques sur tous les téléphones. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScheduleTest {
    private val start = 1_700_000_000_000L
    private fun game(min: Int, max: Int, shrink: Int = 0) = Game(
        "abc12345", start, 120, min, 0, 0, Zone(48.8566, 2.3522, 2000), "h", "H", 5, 0,
        intervalMax = max, shrinkPct = shrink,
    )

    @Test fun fixedInterval() {
        val g = game(5, 5)
        assertEquals(start + 5 * 60_000, g.slotTime(0))
        assertEquals(start + 20 * 60_000, g.slotTime(3))
        assertEquals(-1, g.slotIndex(start + 4 * 60_000))
        assertEquals(3, g.slotIndex(start + 20 * 60_000))
        assertEquals(3, g.slotIndex(start + 24 * 60_000))
    }

    @Test fun randomIntervalIsSharedAndInRange() {
        val a = game(2, 6)
        // un autre téléphone qui reçoit la même partie (via JSON) calcule le même calendrier
        val b = Game.fromJson(a.toJson())
        for (k in 1..40) {
            assertEquals(a.slotTime(k), b.slotTime(k))
            val gap = a.slotTime(k) - a.slotTime(k - 1)
            assertTrue("écart $gap", gap in 2 * 60_000..6 * 60_000)
            assertEquals(k, a.slotIndex(a.slotTime(k)))
            assertEquals(k - 1, a.slotIndex(a.slotTime(k) - 1))
        }
        val gaps = (1..40).map { a.slotTime(it) - a.slotTime(it - 1) }.toSet()
        assertTrue("les écarts doivent varier", gaps.size > 10)
        val (lo, hi) = a.nextWindow(a.slotTime(5) + 1000)
        assertEquals(a.slotTime(5) + 2 * 60_000, lo)
        assertEquals(a.slotTime(5) + 6 * 60_000, hi)
        assertTrue(a.slotTime(6) in lo..hi)
    }

    @Test fun shrinkingZoneStaysInside() {
        val g = game(5, 5, shrink = 25)
        assertTrue(g.shrinks)
        assertEquals(0, g.zoneStage(start))
        var prev = g.zoneForStage(0)!!
        for (st in 1..Game.SHRINK_STAGES) {
            val z = g.zoneForStage(st)!!
            assertTrue(z.radius < prev.radius)
            // chaque zone est entièrement dans la précédente
            assertTrue(distanceM(z.lat, z.lon, prev.lat, prev.lon) + z.radius <= prev.radius + 1)
            prev = z
        }
        assertEquals(500, prev.radius)
        assertEquals(Game.SHRINK_STAGES, g.zoneStage(g.endsAt - 1))
        assertEquals(g.zoneForStage(2), Game.fromJson(g.toJson()).zoneForStage(2))
    }

    @Test fun flagsEveryPeriodAndPenalty() {
        val g = game(5, 5).copy(flagMin = 15)
        assertEquals(-1, g.flagIndex(g.firstPosAt - 1))
        assertEquals(0, g.flagIndex(g.firstPosAt))
        assertEquals(1, g.flagIndex(g.firstPosAt + 15 * 60_000))
        assertEquals(g.firstPosAt + 30 * 60_000, g.flagTime(2))
        assertEquals(600, flagCircle(600, 0))
        var lv = 0
        lv = flagLevelAfter(lv, reached = false); assertEquals(400, flagCircle(600, lv))
        lv = flagLevelAfter(lv, reached = false); assertEquals(200, flagCircle(600, lv))
        lv = flagLevelAfter(lv, reached = false); assertEquals(0, flagCircle(600, lv))
        lv = flagLevelAfter(lv, reached = false); assertEquals(0, flagCircle(600, lv))
        lv = flagLevelAfter(lv, reached = true); assertEquals(200, flagCircle(600, lv))
        assertEquals(1000, flagCircle(1000, 0))
        assertEquals(666, flagCircle(1000, 1))
        val g2 = Game.fromJson(g.copy(flagR0 = 300).toJson())
        assertEquals(300, g2.flagR0)
    }
}
