package com.novastats.app

import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.novastats.app.data.repository.UserImages
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.novastats.app.ui.onboarding.OnboardingFlow
import com.novastats.app.ui.theme.Nova
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.novastats.app.ui.navigation.NovaApp
import com.novastats.app.ui.theme.NovaStatsTheme
import com.novastats.app.ui.theme.NovaThemes

class MainActivity : ComponentActivity() {
    private var backgroundMonitoringGeneration = 0

    override fun onStart() {
        super.onStart()
        backgroundMonitoringGeneration++
        com.novastats.app.service.BackgroundMonitoringWakeLock.release("NovaStats au premier plan")
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        com.novastats.app.ui.navigation.PendingNav.handle(intent)
        handleSharedImage(intent)
    }

    /** Image partagée vers NovaStats → appliquée à l'artiste / l'album en attente (bouton 🌐). */
    private fun handleSharedImage(intent: android.content.Intent?) {
        if (intent?.action != android.content.Intent.ACTION_SEND) return
        val app = application as NovaStatsApp
        lifecycleScope.launch { UserImages.handleShare(app, intent)?.let { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show() } }
    }

    override fun onResume() {
        super.onResume()
        // 📲 Retour au premier plan : mesurer ce qui s'est passé pendant l'absence, AVANT toute relance.
        runCatching {
            val health = com.novastats.app.service.ServiceHealth.load(this)
            val gap = if (health.lastHeartbeat <= 0L) 0L else System.currentTimeMillis() - health.lastHeartbeat
            com.novastats.app.service.DetectionState.log(
                if (gap > 120_000L) "📲 Retour au premier plan — dernier signe de vie il y a ${gap / 1000}s"
                else "📲 Retour au premier plan"
            )
        }
        // L'app est visible : on peut toujours (re)lancer le service premier plan et réveiller le listener si besoin
        runCatching { com.novastats.app.service.Watchdog.check(this, "ouverture de l'app", fromForeground = true) }
        // Retour du navigateur après 🌐 : la dernière image téléchargée devient la photo / pochette en attente
        if (UserImages.pending(this) != null) {
            val app = application as NovaStatsApp
            lifecycleScope.launch { runCatching { UserImages.checkDownloaded(app) }.getOrNull()?.let { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show() } }
        }
    }

    /**
     * 📴 L'app passe en arrière-plan.
     *
     * C'est **l'instant exact** où le gel se produit. On programme une sonde à +90 s : elle écrira dans le journal
     * si le service est encore vivant, figé ou mort. Sans cette trace, un « trou » ne dit pas s'il vient du
     * système (process gelé) ou de l'app (service arrêté).
     */
    override fun onStop() {
        super.onStop()
        if (!isFinishing) {
            runCatching { com.novastats.app.service.DetectionState.log("📴 App en arrière-plan — sonde dans 90 s") }
            runCatching { com.novastats.app.service.ReviveAlarms.probe(this) }

            // Le verrou de lecture ne peut s'activer qu'après détection d'un titre. Celui-ci couvre aussi
            // l'attente du premier morceau, si l'utilisateur a activé le mode de surveillance renforcée.
            val attempt = ++backgroundMonitoringGeneration
            lifecycleScope.launch {
                val enabled = runCatching {
                    (application as NovaStatsApp).settings.backgroundMonitoringWakeLock.first()
                }.getOrDefault(false)
                val stillBackground = attempt == backgroundMonitoringGeneration &&
                    !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                if (stillBackground && enabled && com.novastats.app.service.NovaListenerService.isEnabled(this@MainActivity)) {
                    com.novastats.app.service.BackgroundMonitoringWakeLock.acquire(this@MainActivity)
                } else if (stillBackground) {
                    com.novastats.app.service.BackgroundMonitoringWakeLock.release("surveillance désactivée ou accès au listener absent")
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Splash « N animé » (Android 12+ : animated-vector ; avant : icône statique), enchaîne sur l'app / la bienvenue
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.novastats.app.ui.navigation.PendingNav.handle(intent)
        handleSharedImage(intent)
        val app = application as NovaStatsApp
        setContent {
            val themeId by app.settings.themeId.collectAsStateWithLifecycle(initialValue = NovaThemes.DEFAULT.id)
            val fontPct by app.settings.fontScalePct.collectAsStateWithLifecycle(initialValue = 100)
            // 🔠 Taille du texte : on multiplie le fontScale système → tous les sp de l'app suivent
            val base = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(base.density, base.fontScale * fontPct / 100f)
            ) {
            val firstLaunchDone by app.settings.firstLaunchDone.collectAsStateWithLifecycle<Boolean?>(initialValue = null)
            var onboardingJustFinished by remember { mutableStateOf(false) }
            // « Revoir l'introduction » : quand le drapeau repasse à vrai puis à faux, on ré-arme l'onboarding
            androidx.compose.runtime.LaunchedEffect(firstLaunchDone) { if (firstLaunchDone == true) onboardingJustFinished = false }
            val mode = when {
                firstLaunchDone == null -> 0
                firstLaunchDone == false && !onboardingJustFinished -> 1
                else -> 2
            }
            // Fin d'onboarding : le voile noir se dissout sur le vrai écran d'accueil (fondu 1,4 s)
            androidx.compose.animation.Crossfade(targetState = mode, animationSpec = androidx.compose.animation.core.tween(700), label = "root") { m ->
                when (m) {
                    0 -> NovaStatsTheme(theme = NovaThemes.byId(themeId)) { Box(Modifier.fillMaxSize().background(Nova.theme.background)) }
                    1 -> OnboardingFlow { onboardingJustFinished = true }
                    else -> NovaStatsTheme(theme = NovaThemes.byId(themeId)) { NovaApp() }
                }
            }
            }
        }
    }
}
