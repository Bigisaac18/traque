package fr.traque

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Après un redémarrage du téléphone, reprend la partie en cours. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val store = Store(ctx)
        if (store.role == Store.ROLE_NONE || store.role == Store.ROLE_LOBBY || store.ended != null) return
        Notifs.createChannels(ctx)
        if (store.role == Store.ROLE_HUNTER) {
            // le chasseur reprend la réception tout de suite
            try {
                ctx.startForegroundService(
                    Intent(ctx, GameService::class.java).putExtra(GameService.EXTRA_FROM_BOOT, true)
                )
            } catch (e: Exception) {
                Notifs.resume(ctx)
            }
        } else {
            // Android interdit de relancer la localisation sans action de l'utilisateur
            Notifs.resume(ctx)
        }
    }
}
