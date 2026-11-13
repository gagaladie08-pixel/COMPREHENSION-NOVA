package com.novastats.app.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log

/**
 * ⏰ Réveils de secours de la détection.
 *
 * Le chien de garde ([Watchdog]) tournait uniquement via WorkManager, or WorkManager est **différé** en veille
 * (Doze) et en « app standby » : c'est-à-dire exactement quand l'app est en arrière-plan, donc quand HiOS la gèle.
 * Une alarme `setAndAllowWhileIdle` traverse Doze : elle ne garantit pas la seconde, mais elle garantit que le
 * contrôle aura bien lieu (toutes les 15 min environ), même app fermée.
 *
 * Utilisée pour trois choses :
 *  - reprise **2 s après** un balayage de l'app des récents ([AFTER_SWIPE_MS]) : c'est le scénario le plus courant ;
 *  - relance périodique de secours ([PERIOD_MS]), en complément du Watchdog ;
 *  - filet de sécurité quand le service premier plan est détruit.
 */
object ReviveAlarms {
    private const val TAG = "NovaReviveAlarms"
    const val ACTION_REVIVE = "com.novastats.app.action.REVIVE"

    /** Contrôle périodique (aligné sur le Watchdog). */
    const val PERIOD_MS = 15 * 60_000L

    /** Après un balayage des récents : on repart vite, avant que le système ne tue définitivement le process. */
    const val AFTER_SWIPE_MS = 2_000L

    private const val REQUEST_CODE = 7331

    fun schedule(context: Context, delayMs: Long = PERIOD_MS) {
        val am = runCatching { context.getSystemService(AlarmManager::class.java) }.getOrNull() ?: return
        val at = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(1_000L)
        runCatching { am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pendingIntent(context)) }
            .onFailure { Log.w(TAG, "Programmation du réveil impossible", it) }
    }

    fun cancel(context: Context) {
        runCatching { context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(context)) }
    }

    /** Réveil suivant : à appeler après chaque contrôle pour entretenir la chaîne. */
    fun chain(context: Context) = schedule(context, PERIOD_MS)

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, ReviveReceiver::class.java).setAction(ACTION_REVIVE)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

/**
 * Reçoit le réveil programmé par [ReviveAlarms] : vérifie la santé du service, rebranche le listener si besoin,
 * relance le service premier plan, puis reprogramme le réveil suivant.
 *
 * Ne fait rien de coûteux : c'est un contrôle, pas un calcul.
 */
class ReviveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ReviveAlarms.ACTION_REVIVE) return
        runCatching { DetectionState.bind(context) }
        runCatching { Watchdog.check(context, "réveil programmé") }
            .onFailure { Log.w("NovaRevive", "Contrôle impossible", it) }
        // Filet : si le listener est vivant mais que le service premier plan a été tué, on le relance.
        runCatching { NovaKeepAliveService.start(context) }
        // Entretient la chaîne de réveils (l'alarme est à usage unique).
        ReviveAlarms.chain(context)
    }
}
