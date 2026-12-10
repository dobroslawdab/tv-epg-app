package com.uxellence.tv.v3.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import com.uxellence.tv.v3.config.ConfigManager
import com.uxellence.tv.v3.demolive.DemoPlayerPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Podpowiedź „Przytrzymaj OK i sprawdź więcej opcji” z cappingiem (zasady od 2026-12-10).
 *
 * Zasady (parametry w [com.uxellence.tv.v3.config.AppConfig] `hint_*`, z BE/BO):
 * - Wyłączenie na stałe: po `hint_disable_after_uses` (2) użyciach menu kontekstowego w całej apce.
 *   Użycie = otwarcie menu long-pressem; NIE liczy się zamknięcie Wstecz w ciągu 1 s od otwarcia.
 * - Limity per profil: sesja max 1 (sesja = od wybudzenia do standby), dzień max 1, łącznie max 3.
 * - Przypomnienie: gdy limit łączny wyczerpany, a użyć < 2 → jedno wyświetlenie po 30 dniach od
 *   ostatniego; potem podpowiedź nie wraca.
 * - Moment: 1 s po zatrzymaniu fokusu na kaflu z menu kontekstowym. Nigdy przy szybkim przewijaniu
 *   (każdy ruch fokusu zeruje odliczanie) ani zaraz po starcie/wybudzeniu — dopiero po pierwszym
 *   ruchu fokusem przez użytkownika.
 * - Znika: Wstecz, wygaszacz ekranu, standby, przejście fokusem na inny element (bez auto-ukrycia).
 * - Zaliczenie: wyświetlenie liczy się do limitów, gdy dymek był widoczny min. 2 s.
 * - Rotacja zakładek: każde kolejne wyświetlenie w innej zakładce niż poprzednie.
 * - Pierwsze wyświetlenie: na pierwszym kaflu wiersza z treścią objętą menu kontekstowym.
 * - Nowy profil startuje z wyzerowanymi licznikami (liczniki trzymane per id profilu).
 *
 * Ekrany zgłaszają kafel z fokusem przez [LongPressHintTarget]; dymek rysuje [LongPressHintOverlay]
 * w miejscu, w którym otworzy się menu (te same współrzędne co ThumbnailContextMenu).
 * Użycia menu zlicza samo [ThumbnailContextMenu] ([onMenuOpened] / [onMenuClosed]).
 */
object LongPressHint {
    private const val TAG = "LongPressHint"
    private const val PREFS = "long_press_hint"
    private const val KEY_TIME_OFFSET = "dev_time_offset_ms"

    /**
     * Pozycja dymka (te same zasady co [ThumbnailContextMenu]):
     * BELOW — środek karetki = anchorX + caretCenterX, czubek karetki na anchorTopY;
     * LEFT — dymek po lewej kafla, anchorX = czubek karetki, anchorTopY = góra dymka.
     */
    data class Placement(
        val anchorX: Dp,
        val anchorTopY: Dp,
        val caretCenterX: Dp,
        val width: Dp = Dp.Unspecified,
        val side: ContextMenuSide = ContextMenuSide.BELOW
    )

    private data class Target(val key: String, val tab: String, val firstInRow: Boolean, val placement: Placement)

    /** Widoczny dymek (null = brak). Czytany przez [LongPressHintOverlay]. */
    var visible by mutableStateOf<Placement?>(null)
        private set

    /** Licznik do odświeżania etykiet w dev modalu „0”. */
    var revision by mutableStateOf(0)
        private set

    private lateinit var prefs: SharedPreferences
    private lateinit var profilePrefs: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pending: Job? = null
    private var countJob: Job? = null

    private var target: Target? = null
    private var shownAt = 0L
    private var shownTab = ""
    private var counted = false

    // Sesja (od wybudzenia do standby)
    private var sessionShown = 0
    private var movedSinceSessionStart = false
    private var lastReportedKey: String? = null
    private var hasReported = false  // pierwsze zgłoszenie w sesji to pozycja startowa, nie ruch

    private var menuOpenedAt = 0L

    private val cfg get() = ConfigManager.config

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        val app = context.applicationContext
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        profilePrefs = app.getSharedPreferences("slider_prefs", Context.MODE_PRIVATE)
        DemoPlayerPrefs.load(app)
        startSession("start aplikacji")
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_DREAMING_STARTED)
        }
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> hide("standby")
                    Intent.ACTION_DREAMING_STARTED -> hide("wygaszacz")
                    Intent.ACTION_SCREEN_ON -> startSession("wybudzenie")
                }
            }
        }, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun startSession(why: String) {
        hide(why)
        sessionShown = 0
        movedSinceSessionStart = false
        lastReportedKey = null
        hasReported = false
        Log.d(TAG, "Nowa sesja ($why)")
    }

    // ---------- czas (z przesunięciem do testów z dev modala) ----------
    private fun now() = System.currentTimeMillis() + prefs.getLong(KEY_TIME_OFFSET, 0L)
    private fun today() = TimeUnit.MILLISECONDS.toDays(now() + java.util.TimeZone.getDefault().getOffset(now()))

    // ---------- liczniki per profil ----------
    private fun profile() = profilePrefs.getString("selected_profile", "1") ?: "1"
    private fun k(name: String) = "p_${profile()}_$name"
    private val uses get() = prefs.getInt(k("uses"), 0)
    private val total get() = prefs.getInt(k("total"), 0)
    private val reminders get() = prefs.getInt(k("reminders"), 0)
    private val lastShownMs get() = prefs.getLong(k("last_ms"), 0L)
    private val lastTab get() = prefs.getString(k("last_tab"), null)
    private fun shownToday(): Int =
        if (prefs.getLong(k("day"), -1L) == today()) prefs.getInt(k("day_count"), 0) else 0

    /** Czy wolno pokazać podpowiedź na tym kaflu (bez warunku czasu zatrzymania). */
    private fun allowed(t: Target): Boolean {
        val c = cfg
        if (!c.hint_long_press_enabled || !DemoPlayerPrefs.longPressHintEnabled.value) return false
        if (!movedSinceSessionStart) return false
        if (uses >= c.hint_disable_after_uses) return false
        if (sessionShown >= c.hint_max_per_session) return false
        if (shownToday() >= c.hint_max_per_day) return false
        if (total == 0 && !t.firstInRow) return false
        if (c.hint_rotate_tabs && total > 0 && t.tab == lastTab) return false
        if (total < c.hint_max_total) return true
        // Limit łączny wyczerpany → przypomnienie po N dniach od ostatniego wyświetlenia
        val days = TimeUnit.MILLISECONDS.toDays(now() - lastShownMs)
        return reminders < c.hint_reminder_count && c.hint_reminder_after_days > 0 && days >= c.hint_reminder_after_days
    }

    /** Ekran zgłasza kafel z fokusem (key = null → fokus nie na kaflu z menu). */
    internal fun report(key: String?, tab: String, firstInRow: Boolean, placement: Placement?) {
        if (!::prefs.isInitialized) return
        if (!hasReported || key != lastReportedKey) {
            if (hasReported) movedSinceSessionStart = true
            hasReported = true
            lastReportedKey = key
        }
        val t = if (key != null && placement != null) Target(key, tab, firstInRow, placement) else null
        if (t?.key == target?.key && t != null) {
            target = t // ta sama pozycja, ew. nowe współrzędne
            if (visible != null) visible = t.placement
            return
        }
        hide(if (t == null) "fokus poza kaflem" else "fokus na innym kaflu")
        target = t
        if (t == null || !allowed(t)) return
        pending = scope.launch {
            delay(cfg.hint_show_delay_ms)
            if (target?.key != t.key || !allowed(t)) return@launch
            show(t)
        }
    }

    /** Ekran przestał zgłaszać swój kafel (opuścił kompozycję). */
    internal fun clear(key: String) {
        if (target?.key == key) {
            hide("kafel zniknął")
            target = null
        }
    }

    private fun show(t: Target) {
        visible = t.placement
        shownAt = SystemClock.elapsedRealtime()
        shownTab = t.tab
        counted = false
        Log.d(TAG, "Pokazana: ${t.key} (${t.tab}); total=$total, dziś=${shownToday()}, użycia=$uses")
        countJob = scope.launch {
            delay(cfg.hint_count_after_ms)
            if (visible != null) countDisplay()
        }
    }

    private fun countDisplay() {
        if (counted) return
        counted = true
        val wasReminder = total >= cfg.hint_max_total
        val day = today()
        val dayCount = shownToday() + 1
        prefs.edit()
            .putInt(k("total"), total + 1)
            .putInt(k("reminders"), reminders + if (wasReminder) 1 else 0)
            .putLong(k("last_ms"), now())
            .putString(k("last_tab"), shownTab)
            .putLong(k("day"), day)
            .putInt(k("day_count"), dayCount)
            .apply()
        sessionShown++
        revision++
        Log.d(TAG, "Zaliczona (${if (wasReminder) "przypomnienie" else "wyświetlenie"}) w $shownTab")
    }

    private fun hide(why: String) {
        pending?.cancel(); pending = null
        countJob?.cancel(); countJob = null
        if (visible != null) {
            val ms = SystemClock.elapsedRealtime() - shownAt
            if (ms >= cfg.hint_count_after_ms) countDisplay()
            Log.d(TAG, "Ukryta ($why) po $ms ms")
        }
        visible = null
    }

    /** Wstecz na pilocie (z MainActivity.dispatchKeyEvent, bez konsumowania). */
    fun onBackKey() {
        if (visible != null) hide("Wstecz")
    }

    // ---------- użycia menu kontekstowego (ThumbnailContextMenu) ----------
    internal fun onMenuOpened() {
        if (!::prefs.isInitialized) return
        hide("otwarte menu")
        menuOpenedAt = SystemClock.elapsedRealtime()
    }

    internal fun onMenuClosed(byBack: Boolean) {
        if (!::prefs.isInitialized || menuOpenedAt == 0L) return
        val ms = SystemClock.elapsedRealtime() - menuOpenedAt
        menuOpenedAt = 0L
        if (byBack && ms < cfg.hint_menu_quick_close_ms) {
            Log.d(TAG, "Menu zamknięte Wstecz po $ms ms — nie liczy się jako użycie")
            return
        }
        prefs.edit().putInt(k("uses"), uses + 1).apply()
        revision++
        Log.d(TAG, "Użycie menu: ${uses}/${cfg.hint_disable_after_uses}")
    }

    // ---------- dev modal „0” ----------
    fun debugLabel(): String {
        if (!::prefs.isInitialized) return "—"
        @Suppress("UNUSED_EXPRESSION") revision
        val off = TimeUnit.MILLISECONDS.toDays(prefs.getLong(KEY_TIME_OFFSET, 0L))
        return "profil ${profile()}: użycia $uses/${cfg.hint_disable_after_uses}, wyśw. $total/${cfg.hint_max_total}, " +
            "dziś ${shownToday()}, sesja $sessionShown, ost. ${lastTab ?: "—"}" + if (off > 0) ", zegar +$off dni" else ""
    }

    fun devReset() {
        val p = "p_${profile()}_"
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith(p) || it == KEY_TIME_OFFSET }.forEach { remove(it) } }.apply()
        startSession("reset z dev modala")
        movedSinceSessionStart = true
        revision++
    }

    fun devAddDays(days: Int) {
        prefs.edit().putLong(KEY_TIME_OFFSET, prefs.getLong(KEY_TIME_OFFSET, 0L) + TimeUnit.DAYS.toMillis(days.toLong())).apply()
        startSession("zegar +$days dni")
        movedSinceSessionStart = true
        revision++
    }
}

/**
 * Zgłoszenie kafla z fokusem, który ma menu kontekstowe. Wywołuj w ekranie z zakładką
 * (tab = sectionId) i współrzędnymi, w których otworzy się menu.
 * [key] = null → fokus nie stoi na kaflu z menu.
 */
@Composable
fun LongPressHintTarget(
    key: String?,
    tab: String,
    firstInRow: Boolean,
    placement: LongPressHint.Placement,
) {
    LaunchedEffect(key, tab, firstInRow, placement) {
        LongPressHint.report(key, tab, firstInRow, if (key != null) placement else null)
    }
    DisposableEffect(key) {
        onDispose { if (key != null) LongPressHint.clear(key) }
    }
}

/** Dymek podpowiedzi (v2) albo toast (v1) — rysowany raz, nad treścią ekranów. */
@Composable
fun LongPressHintOverlay(sx: (Int) -> Dp, sy: (Int) -> Dp) {
    val p = LongPressHint.visible ?: return
    val text = ConfigManager.config.hint_text
    if (!DemoPlayerPrefs.longPressHintBubble.value) {
        // v1: ten sam pasek powiadomień co komunikaty w demo live (stałe miejsce)
        com.uxellence.tv.v3.demolive.DemoInfoToast(
            text = text,
            onHidden = {},
            autoHideMs = Long.MAX_VALUE,
            sx = sx,
            sy = sy
        )
        return
    }
    // v2: tooltip wg Figmy „Menu kontekstowe” (komponent tooltip, Variant=remote):
    // box 297×128 #EEEEEE r8, 2 linie wyśrodkowane (Bold 24/32 #48227C), przycisk OK 48 px
    // #4F4F4F, cień czarny 80% 20/20 blur 48, karetka 40×20 (BELOW) / 20×40 (LEFT)
    val edge = sx(24)
    val parts = text.split(" OK ", limit = 2)
    Box(
        modifier = Modifier
            .zIndex(205f)
            .layout { measurable, constraints ->
                val pl = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val x = when (p.side) {
                    ContextMenuSide.BELOW -> ((p.anchorX + p.caretCenterX).roundToPx() - pl.width / 2)
                        .coerceIn(edge.roundToPx(), (constraints.maxWidth - edge.roundToPx() - pl.width).coerceAtLeast(edge.roundToPx()))
                    ContextMenuSide.LEFT -> (p.anchorX.roundToPx() - pl.width).coerceAtLeast(edge.roundToPx())
                }
                layout(constraints.maxWidth, constraints.maxHeight) { pl.place(x, p.anchorTopY.roundToPx()) }
            }
    ) {
        val box: @Composable () -> Unit = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(sx(297))
                    .menuShadow(sx, sy, alpha = 0.8f)
                    .background(Color(0xFFEEEEEE), RoundedCornerShape(sx(8)))
                    .padding(horizontal = sx(28), vertical = sy(24))
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(sx(8))) {
                    HintText(parts[0], sy)
                    if (parts.size == 2) {
                        Box(
                            modifier = Modifier
                                .size(sx(48))
                                .background(Color(0xFF4F4F4F), CircleShape)
                                .border(sx(1), Color(0xCC000000), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("OK", color = Color(0xFFEEEEEE), fontSize = sy(20).value.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
                if (parts.size == 2) HintText(parts[1], sy)
            }
        }
        val caretColor = Color(0xFFEEEEEE)
        when (p.side) {
            ContextMenuSide.BELOW -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(modifier = Modifier.size(sx(40), sy(20))) {
                    drawPath(Path().apply { moveTo(size.width / 2f, 0f); lineTo(size.width, size.height); lineTo(0f, size.height); close() }, caretColor)
                }
                box()
            }
            ContextMenuSide.LEFT -> Row {
                box()
                Canvas(modifier = Modifier.padding(top = sy(44)).size(sx(20), sy(40))) {
                    drawPath(Path().apply { moveTo(size.width, size.height / 2f); lineTo(0f, size.height); lineTo(0f, 0f); close() }, caretColor)
                }
            }
        }
    }
}

@Composable
private fun HintText(text: String, sy: (Int) -> Dp) {
    Text(
        text.trim(), color = Color(0xFF48227C), fontSize = sy(24).value.sp, fontWeight = FontWeight.Bold,
        lineHeight = sy(32).value.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center
    )
}
