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
    private const val CH_ALERT = "alert"
    const val ID_SERVICE = 1
    const val ID_POSITION = 2
    const val ID_ALERT = 3
    const val ID_MESSAGE = 4
    const val ID_END = 5
    const val ID_RESUME = 6
    const val ID_BONUS = 7
    const val ID_LOST = 8
    const val ID_OUT = 9

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "Partie en cours", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Alertes de la partie", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun mapsIntent(p: Position) = Intent(
        Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(Cible)")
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

    fun alert(ctx: Context, id: Int, title: String, text: String) {
        val n = Notification.Builder(ctx, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(id, n)
    }

    fun newPosition(ctx: Context, p: Position) = alert(
        ctx, ID_POSITION,
        if (p.outOfZone) "⚠ Nouvelle position : la cible est HORS ZONE" else "Nouvelle position de la cible",
        "${hhmm(p.fixTime)} · ±${p.accuracy.toInt()} m — toucher pour voir la carte",
    )

    fun resume(ctx: Context) = alert(
        ctx, ID_RESUME, "Partie de traque en cours", "Touchez pour reprendre la partie après le redémarrage du téléphone."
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
}
