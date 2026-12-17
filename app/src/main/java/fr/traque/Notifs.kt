package fr.traque

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Notifs {
    private const val CH_SERVICE = "service"

    /**
     * Chaque type d'alerte a sa propre vibration, pour savoir ce qui se passe
     * sans sortir le téléphone.
     */
    enum class Kind(val channel: String, val label: String, val pattern: LongArray) {
        POSITION("pos2", "Nouvelles positions", longArrayOf(0, 150, 120, 150)),          // 2 brèves
        MESSAGE("msg2", "Messages des chasseurs", longArrayOf(0, 70)),                   // 1 très brève
        INFO("info2", "Infos de partie (bonus, pouvoirs…)", longArrayOf(0, 350)),        // 1 moyenne
        URGENT("urgent2", "Alertes importantes (hors zone, fin…)", longArrayOf(0, 500, 200, 500, 200, 500)), // 3 longues
    }

    const val ID_SERVICE = 1
    const val ID_RESUME = 6
    const val ID_END = 5
    const val ID_MESSAGE = 4
    const val ID_BONUS = 7
    const val ID_START = 3

    fun idFor(prefix: Int, key: String) = prefix * 1000 + (key.hashCode() and 0x3ff)
    const val P_POSITION = 2
    const val P_LOST = 8
    const val P_OUT = 9
    const val P_CAUGHT = 10
    const val P_POWER = 11

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "Partie en cours", NotificationManager.IMPORTANCE_LOW))
        Kind.values().forEach { k ->
            nm.createNotificationChannel(
                NotificationChannel(k.channel, k.label, NotificationManager.IMPORTANCE_HIGH).apply {
                    enableVibration(true)
                    vibrationPattern = k.pattern
                }
            )
        }
        // anciens canaux des versions précédentes
        listOf("alert", "position").forEach { runCatching { nm.deleteNotificationChannel(it) } }
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun mapsIntent(p: Position, label: String) = Intent(
        Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(label)})")
    )

    fun service(ctx: Context, title: String, text: String): Notification =
        Notification.Builder(ctx, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(ctx))
            .build()

    fun update(ctx: Context, title: String, text: String) {
        ctx.getSystemService(NotificationManager::class.java).notify(ID_SERVICE, service(ctx, title, text))
    }

    fun alert(ctx: Context, kind: Kind, id: Int, title: String, text: String) {
        val n = Notification.Builder(ctx, kind.channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(id, n)
    }

    fun resume(ctx: Context) = alert(
        ctx, Kind.URGENT, ID_RESUME, "Partie de traque en cours",
        "Touchez pour reprendre la partie après le redémarrage du téléphone."
    )

    fun cancel(ctx: Context, id: Int) = ctx.getSystemService(NotificationManager::class.java).cancel(id)

    fun hhmm(t: Long): String = SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date(t))

    fun durationText(ms: Long): String {
        val min = (ms / 60_000).coerceAtLeast(0)
        return if (min < 60) "$min min" else "${min / 60} h ${"%02d".format(min % 60)}"
    }

    fun ago(t: Long): String {
        val ms = System.currentTimeMillis() - t
        return if (ms < 60_000) "à l'instant" else "il y a ${durationText(ms)}"
    }

    fun km(m: Double): String = if (m < 1000) "${m.toInt()} m" else "%.1f km".format(m / 1000)
}
