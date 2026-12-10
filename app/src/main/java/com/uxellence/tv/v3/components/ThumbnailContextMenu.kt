package com.uxellence.tv.v3.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay

/** Pozycja menu kontekstowego (data-driven — reużywalne dla różnych typów miniaturek). */
data class ThumbnailMenuItem(
    val label: String,
    val destructive: Boolean = false,
    val iconRes: Int? = null,   // opcjonalna ikonka przed labelem (np. plus)
    val onClick: () -> Unit
)

/** Gdzie menu względem kafla (Figma „Menu kontekstowe”: pod kaflem poziomym, obok plakatu Kino Play). */
enum class ContextMenuSide { BELOW, LEFT }

private val MENU_BG = Color(0xFFEEEEEE)
private val MENU_TEXT = Color(0xFF48227C)        // purple_basic
private val MENU_TEXT_DESTRUCTIVE = Color(0xFFDD1538) // red_base
private val MENU_FOCUS_PILL = Color(0xFF5FEDD4)  // aqua / container focused

/**
 * Floating menu kontekstowe przy miniaturce (wg Figmy „Menu kontekstowe” 4TBVNeUAPEE6ZKcuhxzlx4,
 * komponent context_menu z 📺 BOX_Design system): tło #EEEEEE r8 p8 gap8, pozycje 60 px r4
 * z tekstem wyśrodkowanym (Bold 24, #48227C), BEZ ikon, fokus = aqua pill, cień czarny 60%
 * 20/20 blur 48, karetka 40×24 nachodząca 6 px na body, szerokość wg treści.
 * Pozycja: [ContextMenuSide.BELOW] pod kaflem poziomym / kanałem, [ContextMenuSide.LEFT]
 * po lewej plakatu (Kino Play). Otwierane długim przytrzymaniem OK na kaflu.
 *
 * Nawigacja: UP/DOWN zmienia pozycję, OK wykonuje akcję i zamyka, BACK zamyka.
 * Wszystkie klawisze są konsumowane (nie przeciekają do gridu pod spodem).
 *
 * BELOW: środek karetki = anchorX + caretCenterX (zwykle środek kafla), anchorTopY = czubek karetki.
 * LEFT: anchorX = czubek karetki (prawa krawędź popupu), anchorTopY = górna krawędź body.
 * @param menuWidth ignorowane (szerokość wg treści) — zostawione dla zgodności wywołań.
 */
@Composable
fun ThumbnailContextMenu(
    items: List<ThumbnailMenuItem>,
    anchorX: Dp,
    anchorTopY: Dp,
    caretCenterX: Dp,
    menuWidth: Dp,
    onDismiss: () -> Unit,
    onNavigate: (dx: Int) -> Unit = {},  // lewo/prawo: przejście po kaflach gridu (menu zostaje)
    // false = menu pozycjonowane OBOK kafla (np. wiersze na zakładce Kino Play,
    // gdzie pod plakatem brak miejsca) — karetka wskazywałaby pustkę
    showCaret: Boolean = true,
    side: ContextMenuSide = ContextMenuSide.BELOW,
    sx: (Int) -> Dp,
    sy: (Int) -> Dp
) {
    var focusedIndex by remember { mutableStateOf(0) }
    var inputEnabled by remember { mutableStateOf(false) }  // gating — KeyUp z otwarcia nie klika
    val menuFocusRequester = remember { FocusRequester() }
    val maxVisible = 7  // powyżej tylu pozycji pokazujemy chevron + scroll

    // BACK zamyka menu (a NIE wychodzi z apki). BackHandler przechwytuje wstecz przez
    // OnBackPressedDispatcher — działa niezależnie od tego, czy fokus jest na menu i czy
    // onKeyEvent złapie BACK (na części urządzeń BACK idzie wprost do onBackPressed).
    // Licznik użyć dla podpowiedzi long-press (LongPressHint): otwarcie = użycie, chyba że
    // menu zamknięto Wstecz w ciągu hint_menu_quick_close_ms (1 s) od otwarcia.
    var closedByBack by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        LongPressHint.onMenuOpened()
        onDispose { LongPressHint.onMenuClosed(byBack = closedByBack) }
    }
    val dismissByBack = {
        closedByBack = true
        onDismiss()
    }
    BackHandler(enabled = true) { dismissByBack() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(210f)  // nad FullScreenPicker (200) i resztą UI
            .focusRequester(menuFocusRequester)
            .focusable()
            .onKeyEvent { event ->
                if (!inputEnabled) return@onKeyEvent true
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent true
                when (event.key) {
                    Key.DirectionUp -> {
                        if (focusedIndex > 0) focusedIndex--
                        true
                    }
                    Key.DirectionDown -> {
                        if (focusedIndex < items.lastIndex) focusedIndex++
                        true
                    }
                    Key.DirectionLeft -> {
                        // tylko świeże naciśnięcie — żeby trzymanie nie przeskakiwało lawinowo
                        if (event.nativeKeyEvent.repeatCount == 0) onNavigate(-1)
                        true
                    }
                    Key.DirectionRight -> {
                        if (event.nativeKeyEvent.repeatCount == 0) onNavigate(+1)
                        true
                    }
                    Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> {
                        // Tylko świeże naciśnięcie (repeatCount==0) — NIE trzymanie z otwarcia
                        // menu, żeby przytrzymany OK nie wybrał od razu 1. pozycji.
                        if (event.nativeKeyEvent.repeatCount == 0) {
                            val item = items.getOrNull(focusedIndex)
                            onDismiss()
                            item?.onClick?.invoke()
                        }
                        true
                    }
                    Key.Back, Key.Escape -> {
                        dismissByBack()
                        true
                    }
                    else -> true  // połknij wszystko inne — nic nie idzie do gridu
                }
            }
    ) {
        val edge = sx(24)
        // Popup ma szerokość wg treści (Figma: hug, np. 286 dla „Dodaj Do obejrzenia”),
        // więc pozycję liczymy po pomiarze:
        //  BELOW — karetka (40×24, ostrzem w górę) wyśrodkowana na anchorX+caretCenterX,
        //          jej czubek na anchorTopY; popup wyśrodkowany pod nią (przycięty do ekranu)
        //  LEFT  — popup PO LEWEJ kafla: anchorX = czubek karetki (ostrzem w prawo),
        //          anchorTopY = górna krawędź body; karetka na wysokości 1. pozycji
        Box(
            modifier = Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val x = when (side) {
                    ContextMenuSide.BELOW -> {
                        val centerX = (anchorX + caretCenterX).roundToPx()
                        (centerX - placeable.width / 2)
                            .coerceIn(edge.roundToPx(), (constraints.maxWidth - edge.roundToPx() - placeable.width).coerceAtLeast(edge.roundToPx()))
                    }
                    ContextMenuSide.LEFT -> (anchorX.roundToPx() - placeable.width).coerceAtLeast(edge.roundToPx())
                }
                val y = anchorTopY.roundToPx()
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
            }
        ) {
            val caretLong = sx(40)
            val caretShort = sy(24)
            val caretOverlap = sy(6)
            val bodyModifier = Modifier
                .width(IntrinsicSize.Max)
                .menuShadow(sx, sy)
                .clip(RoundedCornerShape(sx(8)))
                .background(MENU_BG)
                .padding(sx(8))
            val itemsColumn: @Composable () -> Unit = {
                Column(
                    modifier = bodyModifier,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(sy(8))
                ) {
                    // Okno maxVisible pozycji podążające za fokusem (zamiast scrolla)
                    val first = if (items.size > maxVisible) (focusedIndex - maxVisible + 1).coerceIn(0, items.size - maxVisible) else 0
                    items.subList(first, (first + maxVisible).coerceAtMost(items.size)).forEachIndexed { i, item ->
                        MenuItemRow(item, first + i == focusedIndex, sx, sy)
                    }
                    // Chevron ⌄ gdy lista się nie mieści
                    if (items.size > maxVisible) {
                        Text(text = "⌄", color = MENU_TEXT, fontSize = (24 * sx(1).value / 1).sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            when (side) {
                ContextMenuSide.BELOW -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (showCaret) Box(modifier = Modifier.size(caretLong, caretShort - caretOverlap)) {
                        Canvas(modifier = Modifier.size(caretLong, caretShort)) {
                            drawPath(Path().apply {
                                moveTo(size.width / 2f, 0f); lineTo(size.width, size.height); lineTo(0f, size.height); close()
                            }, MENU_BG)
                        }
                    }
                    itemsColumn()
                }
                ContextMenuSide.LEFT -> Row {
                    itemsColumn()
                    if (showCaret) Box(modifier = Modifier.width(caretShort - caretOverlap)) {
                        Canvas(
                            modifier = Modifier
                                .offset(x = -caretOverlap, y = sy(20))
                                .size(caretShort, caretLong)
                        ) {
                            drawPath(Path().apply {
                                moveTo(size.width, size.height / 2f); lineTo(0f, size.height); lineTo(0f, 0f); close()
                            }, MENU_BG)
                        }
                    }
                }
            }
        }

        // Inicjalizacja fokusa + gating (wzorzec PipDialogMenu): czekamy aż KeyUp z otwarcia
        // przeleci, zanim włączymy obsługę klawiszy menu.
        LaunchedEffect(Unit) {
            // Łap fokus NATYCHMIAST (bez clearFocus) — żeby trzymany OK nie przeciekł na
            // chipy Sortuj/Kategoria w luce bez fokusu. Gating ignoruje resztki z otwarcia.
            inputEnabled = false
            menuFocusRequester.requestFocus()
            delay(300)
            inputEnabled = true
        }
        // UWAGA: celowo NIE czyścimy fokusa przy zamknięciu — przywrócenie fokusa na kafel
        // robi grid (onDismiss requestFocus). clearFocus tutaj powodował mignięcie (fokus
        // skakał na przypadkowy element zanim grid ustawił go na właściwej miniaturce).
    }
}

@Composable
private fun MenuItemRow(item: ThumbnailMenuItem, isFocused: Boolean, sx: (Int) -> Dp, sy: (Int) -> Dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(sy(60))
            .clip(RoundedCornerShape(sx(4)))
            .background(if (isFocused) MENU_FOCUS_PILL else Color.Transparent)
            .padding(horizontal = sx(24)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = item.label,
            color = if (item.destructive) MENU_TEXT_DESTRUCTIVE else MENU_TEXT,
            fontSize = (24 * sx(1).value / 1).sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

/** Cień jak w Figmie (DROP_SHADOW czarny, offset 20/20, blur 48) — Compose shadow() nie ma offsetu. */
internal fun Modifier.menuShadow(sx: (Int) -> Dp, sy: (Int) -> Dp, alpha: Float = 0.6f): Modifier = this.drawBehind {
    val paint = android.graphics.Paint().apply {
        isAntiAlias = true
        color = 0xFFEEEEEE.toInt()  // kształt i tak przykryty przez body; cień liczony z alfy farby
        setShadowLayer(sx(48).toPx() / 2f, sx(20).toPx(), sy(20).toPx(), android.graphics.Color.argb((alpha * 255).toInt(), 0, 0, 0))
    }
    drawIntoCanvas { c ->
        c.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, sx(8).toPx(), sx(8).toPx(), paint)
    }
}
