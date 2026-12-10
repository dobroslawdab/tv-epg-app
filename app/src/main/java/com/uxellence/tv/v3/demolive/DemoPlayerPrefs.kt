package com.uxellence.tv.v3.demolive

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * Trwały przełącznik wyglądu paska przycisków playera w demo (klawisz "3"):
 *  - false = pasek tekstowy,
 *  - true  = pasek ikonowy wg Figmy (DOMYŚLNY od 2026-08-04).
 *
 * Compose-observable [mutableStateOf] (każdy odczyt `.value` w scope Composable
 * subskrybuje recompose) + backing SharedPreferences, więc wybór przeżywa nawigację
 * (wyjście/powrót do demo) ORAZ restart aplikacji — aż do ponownego "3".
 *
 * Wzorzec jak RentalManager (object z publicznym MutableState bez `private`).
 *
 * ⚠️ Zmiana domyślnej wartości NIE dotknie urządzeń, które już raz przełączyły
 * klawiszem "3" (mają zapisany stan w SharedPreferences) — tylko świeże instalacje
 * i te, które nigdy nie dotknęły przełącznika.
 */
object DemoPlayerPrefs {
    private const val PREFS = "demo_player_prefs"
    private const val KEY_FIGMA_BUTTONS = "use_figma_buttons"
    private const val KEY_HINT_BUBBLE = "long_press_hint_bubble_v2"  // v2: nowe klucze → nowe domyślne (2026-12-10)
    private const val KEY_HINT_ENABLED = "long_press_hint_enabled_v2"
    private const val KEY_PLAYER_VERSION = "player_version"
    private const val KEY_SEEKBAR_VERSION = "seekbar_version"

    // Default true: pasek IKONOWY wg Figmy (decyzja 2026-08-04)
    val useFigmaButtons = mutableStateOf(true)
    // Klawisz "0" NA PLAYERZE demo: wersja playera (badanie A/B/C)
    //  1 = obecny (opis pod przyciskami)
    //  2 = jak 1, ale zamiast bloku opisu ikonka ⓘ "Zobacz opis"
    //  3 = player wg Figmy 5530-5203: pasek EPG + ikonowe kontrolki,
    //      poziomy kontrolki→pasek→miniaturka, wyżej/niżej widok 3 kanałów
    //  4 = prototyp player-scrub (makieta "Nowy player – scrubb preview 2026"):
    //      pełny layout 1:1 — karta TERAZ OGLĄDASZ z fokusem na całej grupie
    //      + strzałkami, 7 kontrolek z labelami, timeline z bąbelkiem i LIVE,
    //      taśma slotów 291.6/486. Patrz DemoPlayerV4.kt
    val playerVersion = mutableStateOf(1)
    // Dev menu "0" na demo: wersja PASKA PRZEWIJANIA (scrub)
    //  1 = filmstrip 7 klatek (obecny, Figma 5530-5395)
    //  2 = taśma scrub wg prototypu player-scrub (pełna taśma miniatur +
    //      duży podgląd kursora w białej ramce + tytuł pod taśmą)
    val seekBarVersion = mutableStateOf(1)
    // Dawny klawisz "8" (A/B: tytuły nad taśmą ⇄ kafelek "Przechodzisz do…")
    // USUNIĘTY 2026-07-14 — obowiązuje tryb połączony (oba naraz, DemoFilmstrip)
    // Podpowiedź long-press na miniaturkach (Kino Play):
    //  - false = v1: ciemny toast-pigułka pod kaflem (Figma 4100-1747)
    //  - true  = v2: biały dymek z karetką i badge OK
    val longPressHintBubble = mutableStateOf(true)
    // Czy podpowiedź long-press w ogóle się pokazuje (dev modal "0", 3 stany:
    // Wyłączona → Toast v1 → Dymek v2). Od 2026-12-10 DOMYŚLNIE WŁĄCZONA (dymek) z cappingiem
    // wg zasad (components/LongPressHint.kt); wcześniej domyślnie wyłączona (decyzja 2026-08-04).
    val longPressHintEnabled = mutableStateOf(true)
    private var loaded = false

    /** Wczytaj zapamiętany stan (idempotentne — robi to tylko raz na proces). */
    fun load(context: Context) {
        if (loaded) return
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        useFigmaButtons.value = prefs.getBoolean(KEY_FIGMA_BUTTONS, true)
        longPressHintBubble.value = prefs.getBoolean(KEY_HINT_BUBBLE, true)
        longPressHintEnabled.value = prefs.getBoolean(KEY_HINT_ENABLED, true)
        playerVersion.value = prefs.getInt(KEY_PLAYER_VERSION, 1)
        seekBarVersion.value = prefs.getInt(KEY_SEEKBAR_VERSION, 1)
        loaded = true
    }

    /**
     * Cykl podpowiedzi long-press (dev modal "0"):
     * Wyłączona → Toast v1 → Dymek v2 → Wyłączona…
     * @return etykieta nowego stanu (do wyświetlenia w modalu)
     */
    fun cycleLongPressHint(context: Context): String {
        val (enabled, bubble) = when {
            !longPressHintEnabled.value -> true to false          // → Toast v1
            !longPressHintBubble.value -> true to true            // → Dymek v2
            else -> false to false                                 // → Wyłączona
        }
        longPressHintEnabled.value = enabled
        longPressHintBubble.value = bubble
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HINT_ENABLED, enabled)
            .putBoolean(KEY_HINT_BUBBLE, bubble)
            .apply()
        return longPressHintLabel()
    }

    /** Etykieta bieżącego stanu podpowiedzi long-press (dev modal "0"). */
    fun longPressHintLabel(): String = when {
        !longPressHintEnabled.value -> "Wyłączona"
        !longPressHintBubble.value -> "v1: toast (Figma 4100-1747)"
        else -> "v2: dymek przy kaflu (domyślny)"
    }

    /** Cykl wersji playera 1→2→3→4→1 (dev menu "0" na playerze demo). */
    fun cyclePlayerVersion(context: Context): Int {
        val next = (playerVersion.value % 4) + 1
        playerVersion.value = next
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_PLAYER_VERSION, next).apply()
        return next
    }

    /** Cykl wersji paska przewijania 1⇄2 (dev menu "0" na demo). */
    fun cycleSeekBarVersion(context: Context): Int {
        val next = if (seekBarVersion.value == 1) 2 else 1
        seekBarVersion.value = next
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_SEEKBAR_VERSION, next).apply()
        return next
    }

    /** Etykieta bieżącej wersji paska przewijania (dev menu "0"). */
    fun seekBarLabel(): String = when (seekBarVersion.value) {
        2 -> "v2: taśma scrub (prototyp)"
        else -> "v1: filmstrip 7 klatek"
    }

    /** Etykieta bieżącej wersji playera (dev menu "0"). */
    fun playerVersionLabel(): String = when (playerVersion.value) {
        2 -> "2: ikonka ⓘ zamiast opisu"
        3 -> "3: pasek EPG + kontrolki (Figma)"
        4 -> "4: prototyp player-scrub (1:1)"
        else -> "1: obecny (opis pod przyciskami)"
    }

    /** Przełącz i zapisz. Zwraca nowy stan. */
    fun toggle(context: Context): Boolean {
        val newValue = !useFigmaButtons.value
        useFigmaButtons.value = newValue
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_FIGMA_BUTTONS, newValue).apply()
        return newValue
    }
}
