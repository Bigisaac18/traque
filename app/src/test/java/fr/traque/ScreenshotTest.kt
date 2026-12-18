package fr.traque

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import org.robolectric.RuntimeEnvironment
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/** Rendu des écrans principaux en PNG (vérification visuelle, pas un vrai test). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
class ScreenshotTest {
    private val out = File(System.getProperty("shots.dir") ?: "build/shots").apply { mkdirs() }

    private fun shoot(name: String, setup: (Store) -> Unit, after: (MainActivity) -> Unit = {}) {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("traque", Context.MODE_PRIVATE).edit().clear().commit()
        val store = Store(ctx)
        store.name = "Léo"; store.code = "FORET"; store.emoji = "🦊"
        setup(store)
        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val a = ctl.get()
        after(a)
        shadowOf(Looper.getMainLooper()).idle()
        val root: View = a.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        FileOutputStream(File(out, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        ctl.pause().stop().destroy()
    }

    private fun game(store: Store, host: String = "zz", zombie: Boolean = false) = Game(
        "g1", System.currentTimeMillis() - 40 * 60_000, 120, 5, 0, 2,
        Zone(48.8566, 2.3522, 1000), host, "Léa", 5, 1,
        mode = if (zombie) Game.MODE_ZOMBIE else Game.MODE_CLASSIC,
    ).also { store.game = it }

    private fun pos(lat: Double, lon: Double, minAgo: Int, out: Boolean = false) =
        System.currentTimeMillis().let { Position(lat, lon, 25f, it - minAgo * 60_000L, 64, it - minAgo * 60_000L, out) }

    @Test fun home() = shoot("1_accueil", {})

    @Test fun hunter() = shoot("3_chasseur", { s ->
        s.role = Store.ROLE_HUNTER
        val g = game(s)
        s.targets = mapOf(
            "t1" to TargetState("t1", "Léa", "🐯", listOf(pos(48.853, 2.349, 14), pos(48.855, 2.351, 9), pos(48.857, 2.353, 4))),
            "t2" to TargetState("t2", "Tom", "🐸", listOf(pos(48.860, 2.345, 3, out = true))),
        )
        s.mates = mapOf("m1" to Mate("m1", "Max", "🐺", 48.858, 2.356, 10f, System.currentTimeMillis() - 60_000))
        s.players = mapOf("m1" to Player("m1", "Max", "🐺", Store.ROLE_HUNTER, System.currentTimeMillis()))
        g.hashCode()
    })

    @Test @Config(qualifiers = "+night") fun hunterDark() {
        hunter()
        File(out, "3_chasseur.png").renameTo(File(out, "6_chasseur_sombre.png"))
    }

    @Test fun target() = shoot("4_cible", { s ->
        s.role = Store.ROLE_TARGET
        game(s, host = s.deviceId)
        s.scrambleLeft = 1; s.skipLeft = 1
        s.targets = mapOf(s.deviceId to TargetState(s.deviceId, "Léo", "🦊", listOf(pos(48.856, 2.352, 2))))
        s.nextSendAt = System.currentTimeMillis() + 3 * 60_000 + 12_000
        s.lastOk = System.currentTimeMillis() - 2 * 60_000
    })

    @Test fun lobbyHost() = shoot("2_salon_orga", { s ->
        s.role = Store.ROLE_LOBBY
        s.wantRole = Store.ROLE_TARGET
        s.ruleZombie = true
        s.game = Game("g1", 0, 60, 5, 0, 0, null, s.deviceId, "Léo", 5, 1, System.currentTimeMillis(), Game.MODE_ZOMBIE)
        val now = System.currentTimeMillis()
        s.players = mapOf(
            "m1" to Player("m1", "Max", "🐺", Store.ROLE_HUNTER, now, "g1"),
            "t2" to Player("t2", "Tom", "🐸", Store.ROLE_TARGET, now, "g1"),
            "t3" to Player("t3", "Inès", "🦉", Store.ROLE_TARGET, now, "g1"),
        )
    })

    @Test fun lobbyGuest() = shoot("2b_salon_invite", { s ->
        s.role = Store.ROLE_LOBBY
        s.wantRole = Store.ROLE_HUNTER
        s.game = Game("g1", 0, 60, 5, 100, 0, Zone(48.8566, 2.3522, 1000), "zz", "Léa", 10, 1, System.currentTimeMillis())
        s.players = mapOf("zz" to Player("zz", "Léa", "🐯", Store.ROLE_TARGET, System.currentTimeMillis(), "g1"))
    })

    @Test fun targetZombie() = shoot("4b_survivant", { s ->
        s.role = Store.ROLE_TARGET
        game(s, zombie = true)
        val now = System.currentTimeMillis()
        s.targets = mapOf(
            s.deviceId to TargetState(s.deviceId, "Léo", "🦊", listOf(pos(48.856, 2.352, 2))),
            "t2" to TargetState("t2", "Tom", "🐸", caughtBy = "Max", caughtAt = now - 600_000),
        )
        s.seenHunters = mapOf(
            "m1" to Mate("m1", "Max", "🐺", 48.858, 2.356, 10f, now - 120_000),
            "t2" to Mate("t2", "Tom", "🐸", 48.853, 2.349, 10f, now - 150_000),
        )
        s.seenAt = now - 2 * 60_000
        s.nextSendAt = now + 3 * 60_000
        s.lastOk = now - 2 * 60_000
    })

    @Test fun targetFlagShrink() = shoot("4c_cible_drapeau_zone", { s ->
        s.role = Store.ROLE_TARGET
        val now = System.currentTimeMillis()
        val g = Game("g2", now - 50 * 60_000, 120, 2, 0, 0, Zone(48.8566, 2.3522, 1500), "zz", "Léa", 0, 1,
            intervalMax = 6, shrinkPct = 25, hunterFuzzM = 150, flagMin = 20)
        s.game = g
        s.targets = mapOf(s.deviceId to TargetState(s.deviceId, "Léo", "🦊", listOf(pos(48.856, 2.352, 2)), flags = 2))
        s.flag = 48.8605 to 2.3555
        s.flagIdx = g.flagIndex(now)
        s.flagLevel = 1
        s.seenHunters = mapOf("m1" to Mate("m1", "Max", "🐺", 48.8585, 2.3465, 150f, now - 120_000))
        s.seenAt = now - 2 * 60_000
        s.lastOk = now - 2 * 60_000
    })

    @Test fun hunterRandom() = shoot("3b_chasseur_hasard", { s ->
        s.role = Store.ROLE_HUNTER
        val now = System.currentTimeMillis()
        s.game = Game("g2", now - 50 * 60_000, 120, 2, 0, 0, Zone(48.8566, 2.3522, 1500), "zz", "Léa", 0, 1,
            intervalMax = 6, shrinkPct = 25)
        s.targets = mapOf(
            "t1" to TargetState("t1", "Léa", "🐯", listOf(pos(48.853, 2.349, 6), pos(48.855, 2.351, 2)), flags = 1),
            "t2" to TargetState("t2", "Tom", "🐸", listOf(pos(48.860, 2.345, 2))),
        )
    })

    @Test fun endZombie() = shoot("5b_fin_zombie", { s ->
        s.role = Store.ROLE_HUNTER
        val g = game(s, zombie = true)
        val now = System.currentTimeMillis()
        s.targets = mapOf(
            "t1" to TargetState("t1", "Léa", "🐯", listOf(pos(48.853, 2.349, 30), pos(48.857, 2.353, 10)), caughtBy = "Max", caughtAt = now - 1_500_000),
            "t2" to TargetState("t2", "Tom", "🐸", listOf(pos(48.860, 2.345, 20)), caughtBy = "Léa", caughtAt = now - 600_000),
            "t3" to TargetState("t3", "Inès", "🦉", listOf(pos(48.851, 2.358, 15)), caughtBy = "Max", caughtAt = now - 60_000),
        )
        s.ended = End(g.id, "caught", "Max", now)
    })

    @Test fun end() = shoot("5_fin", { s ->
        s.role = Store.ROLE_HUNTER
        val g = game(s)
        s.targets = mapOf(
            "t1" to TargetState("t1", "Léa", "🐯", listOf(pos(48.853, 2.349, 30), pos(48.855, 2.351, 20), pos(48.857, 2.353, 10)),
                caughtBy = "Max", caughtAt = System.currentTimeMillis()),
        )
        s.trails = mapOf(s.deviceId to listOf(48.850 to 2.346, 48.854 to 2.350, 48.857 to 2.353), "m1" to listOf(48.860 to 2.360, 48.857 to 2.354))
        s.players = mapOf(
            "m1" to Player("m1", "Max", "🐺", Store.ROLE_HUNTER, System.currentTimeMillis()),
            s.deviceId to Player(s.deviceId, "Léo", "🦊", Store.ROLE_HUNTER, System.currentTimeMillis()),
        )
        s.ended = End(g.id, "caught", "Max", System.currentTimeMillis())
    })
}
