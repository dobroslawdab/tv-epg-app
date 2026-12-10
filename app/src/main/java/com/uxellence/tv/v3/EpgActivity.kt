package com.uxellence.tv.v3

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import com.uxellence.tv.v3.channels.ChannelManager
import java.util.*

/**
 * EpgActivity - Entry point when app is launched from Android TV app drawer
 *
 * Purpose: Handles regular app launch (CATEGORY_LAUNCHER) when user opens the app
 * from the TV's app drawer/grid.
 *
 * Behavior:
 * - Starts navigation at SPLASH screen (normal startup flow)
 * - Follows startup mode preference: EPG Day Test or TopMenuScreen2
 * - Shows What's New screen on updates (if applicable)
 * - Same initialization as MainActivity (VodDataCache, ChannelManager, Polish locale)
 *
 * Startup Flow:
 * 1. SPLASH (2 seconds)
 * 2. WHATS_NEW (if update detected)
 * 3. STARTUP_MODE_SELECTION (if first install)
 * 4. EPG_DAY or TOP_MENU2 (based on user preference)
 *
 * User Experience:
 * - App drawer → EpgActivity → SPLASH → ... → EPG Day Test (with overlay)
 * - HOME button → LauncherActivity → TopMenuScreen2 (if app set as launcher)
 *
 * Technical Notes:
 * - Intent filter in AndroidManifest.xml includes CATEGORY_LAUNCHER
 * - launchMode="singleTask" ensures only one instance exists
 * - Regular app launch behavior (not launcher mode)
 *
 * @see LauncherActivity for HOME button entry point
 * @see MainActivity for development/testing entry point
 */
class EpgActivity : ComponentActivity() {
    // State to trigger HOME button navigation
    private val homePressedTrigger = mutableStateOf(0)

    // BroadcastReceiver for HOME button events from AccessibilityService
    private val homeButtonReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == HomeButtonAccessibilityService.HOME_PRESSED_ACTION) {
                android.util.Log.d("EPG_HOME", "HOME from AccessibilityService - navigating to START")
                homePressedTrigger.value++
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Force Polish locale for the entire application
        setAppLocale(this, "pl")

        // Initialize VOD data cache once at startup (avoids repeated I/O)
        VodDataCache.initialize(this)
        // Wypożyczenia i "Do obejrzenia" — init był tylko w MainActivity, której
        // nikt nie startuje; wejście z app drawera idzie przez tę aktywność
        com.uxellence.tv.v3.rental.RentalManager.init(this)
        com.uxellence.tv.v3.watchlist.WatchlistManager.init(this)

        // Initialize ChannelManager with TV channels database
        ChannelManager.initialize(this)
        // Podpowiedź long-press: liczniki per profil + sesja (wybudzenie → standby)
        com.uxellence.tv.v3.components.LongPressHint.init(this)
        // Pre-warm jak w MainActivity (slidery APLIKACJE/ODKRYWAJ, katalog Supabase)
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            com.uxellence.tv.v3.aplikacje.AplikacjeBannerCache.ensureLoaded()
        }
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            com.uxellence.tv.v3.repository.OdkrywajSliderCache.ensureLoaded()
        }
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            VodDataCache.initializeFromSupabase(this@EpgActivity)
        }

        // Zlecone nagrania z makiety demo live (flow "Nagrywanie serii") —
        // init tutaj (EpgActivity to realny entry point), żeby MOJE → Nagrania
        // widziało zlecenia bez otwierania demo
        com.uxellence.tv.v3.demolive.DemoRecordingScheduler.init(this)

        // Register BroadcastReceiver for HOME button events from AccessibilityService
        val filter = IntentFilter(HomeButtonAccessibilityService.HOME_PRESSED_ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(homeButtonReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(homeButtonReceiver, filter)
        }

        // Start at SPLASH screen - follows normal startup flow
        setContent {
            TvRoot(
                startScreen = NavigationScreen.SPLASH,
                homePressedTrigger = homePressedTrigger.value
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(homeButtonReceiver)
        } catch (e: IllegalArgumentException) {
            // Receiver not registered - safe to ignore
        }
    }

    /** Podpowiedź long-press znika po Wstecz — tylko obserwacja, BACK NIE jest konsumowany. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_DOWN) {
            com.uxellence.tv.v3.components.LongPressHint.onBackKey()
        }
        return super.dispatchKeyEvent(event)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(setAppLocale(newBase, "pl"))
    }

    private fun setAppLocale(context: Context, languageCode: String): Context {
        val locale = Locale(languageCode, "PL")
        Locale.setDefault(locale)

        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)

        return context.createConfigurationContext(config)
    }
}
