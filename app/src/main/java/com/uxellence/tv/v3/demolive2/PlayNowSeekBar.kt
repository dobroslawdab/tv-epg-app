package com.uxellence.tv.v3.demolive2

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp

/**
 * PAS PRZEWIJANIA — 1:1 z launchera Play.
 *
 * Model osi (zmierzony na boxie, nie zgadywany):
 *  - bieżący blok ramówki zajmuje x = 325..1530,
 *  - kropki granic bloku leżą POZA tym zakresem, w przerwach: 290 i 1562,
 *    a pod nimi godziny startu/końca bloku,
 *  - ogon bloku poprzedniego to segment 0..258, głowa następnego 1598..1920.
 *
 * Weryfikacja mapowania: 10:58:42 w bloku 10:00-11:00 → 325 + 0.978*1205 = 1503
 * (playhead na zrzucie: 1501); 11:00:08 → 328 (zrzut: 326).
 *
 * Wypełnienie: JASNE (#DFDFDF) tylko do playheada, dalej wygaszone (#EEEEEE 40%) —
 * dotyczy też segmentów sąsiednich (ogon poprzedniego bloku jest jasny).
 * Pod jasną częścią poświata #5AECD3 o alfie 0.60 gasnąca do 0 na 68 px.
 */

/**
 * Jak pasek ma się zachować — ZMIERZONE na boxie, to nie jest nasza inwencja:
 *
 *  PLAYING       fokus na kontrolkach lub na pasku → wypełnienie do pozycji,
 *                bullet; poświata (parametr `glow`) i bąbelek z czasem
 *                TYLKO przy fokusie na pasku — świadome odejście od boxa
 *  POSITION_ONLY mini-EPG → wypełnienie i poświata zostają (pokazują, gdzie
 *                faktycznie jest odtwarzanie), ale BULLETA I BĄBELKA NIE MA
 *  DOTS_ONLY     karta pokazuje INNY program niż grany (poziom miniaturki /
 *                detal) → sam wygaszony tor i kropki granic, zero wypełnienia
 *
 * Weryfikacja: zrzut mini-EPG ma na wysokości paska tylko dwie 8-px kropki
 * (x≈300 i 1262) i jasny ogon 0..264 — żadnego szerokiego koła playheada
 * ani prostokąta bąbelka. Zrzut detalu programu z przyszłości ma WYŁĄCZNIE
 * dwie 12-px kropki (284-296, 1556-1568) i nic poza tym.
 */
enum class PnBarStyle { PLAYING, POSITION_ONLY, DOTS_ONLY }

/** Płynny ruch bulletu WEWNĄTRZ bloku (kroki przewijania). */
private const val HEAD_ANIM_MS = 250

/** Wejście/zejście poświaty przy zmianie fokusa paska. */
private const val GLOW_ANIM_MS = 150

/** Przejazd CAŁEJ taśmy przy zmianie programu. */
private const val TAPE_ANIM_MS = 320

/** Pozycja X playheada dla postępu w bloku (0..1), w px designu. */
private fun headXFor(progress: Float): Float =
    PN.SEG_CUR_START + progress.coerceIn(0f, 1f) * (PN.SEG_CUR_END - PN.SEG_CUR_START)

@Composable
fun PlayNowSeekBar(
    /** Górna krawędź paska w px designu — CONTROLS: 832, mini-EPG: 929. */
    trackTopPx: Int,
    /** Granice bloku w ZEGARZE ŚCIENNYM (patrz PnProgram). */
    blockStartWallMs: Long,
    blockEndWallMs: Long,
    /** Pozycja odtwarzania w zegarze ściennym. */
    positionWallMs: Long,
    /** Kursor przewijania — gdy != null, playhead i bąbelek idą za kursorem. */
    cursorWallMs: Long?,
    /** Live edge w zegarze ściennym — znacznik LIVE; null = nie pokazuj. */
    liveEdgeWallMs: Long? = null,
    /**
     * Poświata do live — TYLKO przy fokusie: w playerze gdy fokus stoi na pasku
     * (strefa SCRUB), w mini-EPG na zafokusowanym wierszu (jak v1).
     */
    glow: Boolean = true,
    /** Fokus na pasku (strefa SCRUB) — playhead na mint. */
    focused: Boolean,
    /** Wariant paska — patrz [PnBarStyle]. */
    style: PnBarStyle = PnBarStyle.PLAYING,
    sx: (Int) -> Dp,
    sy: (Int) -> Dp,
) {
    // PRZEJŚCIE MIĘDZY PROGRAMAMI = PRZEWINIĘCIE CAŁEJ TAŚMY.
    // Wcześniej animowany był sam bullet po nieruchomym pasku, a godziny
    // podmieniały się w miejscu — wyglądało to jak sprężyna. Teraz cała
    // zawartość paska (tor, kropki, godziny, wypełnienie, bullet) należy do
    // KONKRETNEGO bloku i przy zmianie bloku wjeżdża/wyjeżdża w bok, więc oś
    // czasu przesuwa się jak taśma. Bullet jedzie razem z nią.
    AnimatedContent(
        targetState = blockStartWallMs to blockEndWallMs,
        transitionSpec = {
            // Wstecz w czasie → taśma jedzie w PRAWO (nowa treść wjeżdża z lewej)
            val forward = targetState.first > initialState.first
            (slideInHorizontally(tween(TAPE_ANIM_MS)) { w -> if (forward) w else -w } +
                fadeIn(tween(TAPE_ANIM_MS / 2))).togetherWith(
                slideOutHorizontally(tween(TAPE_ANIM_MS)) { w -> if (forward) -w else w } +
                    fadeOut(tween(TAPE_ANIM_MS / 2))
            )
        },
        label = "seekBarTape",
        modifier = Modifier.fillMaxSize()
    ) { (blockStart, blockEnd) ->
        PnSeekBarContent(
            trackTopPx = trackTopPx,
            blockStartWallMs = blockStart,
            blockEndWallMs = blockEnd,
            positionWallMs = positionWallMs,
            cursorWallMs = cursorWallMs,
            liveEdgeWallMs = liveEdgeWallMs,
            glow = glow,
            focused = focused,
            style = style,
            sx = sx, sy = sy
        )
    }
}

/**
 * Zawartość paska dla JEDNEGO bloku ramówki. Wszystkie pozycje liczone względem
 * [blockStartWallMs]/[blockEndWallMs] przekazanych z klucza animacji — dzięki
 * temu wyjeżdżająca taśma zachowuje swoją własną oś, zamiast przeskakiwać na
 * nową w trakcie przejazdu.
 */
@Composable
private fun PnSeekBarContent(
    trackTopPx: Int,
    blockStartWallMs: Long,
    blockEndWallMs: Long,
    positionWallMs: Long,
    cursorWallMs: Long?,
    liveEdgeWallMs: Long?,
    glow: Boolean,
    focused: Boolean,
    style: PnBarStyle,
    sx: (Int) -> Dp,
    sy: (Int) -> Dp,
) {
    val span = (blockEndWallMs - blockStartWallMs).coerceAtLeast(1L)
    val headMs = cursorWallMs ?: positionWallMs
    val progress = ((headMs - blockStartWallMs).toFloat() / span).coerceIn(0f, 1f)
    // Animacja bulletu działa już TYLKO wewnątrz bloku (drobne kroki przewijania).
    // Przy zmianie bloku powstaje NOWA instancja tej funkcji, więc bullet startuje
    // od razu na swojej pozycji — ruch daje przejazd całej taśmy, nie bullet.
    val headX by animateFloatAsState(
        targetValue = headXFor(progress),
        animationSpec = tween(HEAD_ANIM_MS),
        label = "playheadX"
    )
    // Poświata wchodzi/schodzi płynnie razem z fokusem paska
    val glowAlpha by animateFloatAsState(
        targetValue = if (glow) PN.GLOW_ALPHA else 0f,
        animationSpec = tween(GLOW_ANIM_MS),
        label = "glowAlpha"
    )
    // Bąbelek z czasem pod bulletem — też TYLKO przy fokusie na pasku
    val bubbleAlpha by animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = tween(GLOW_ANIM_MS),
        label = "bubbleAlpha"
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val ux = sx(1).toPx()          // 1 px designu w px ekranu (poziomo)
            val uy = sy(1).toPx()
            fun dx(v: Float) = v * ux
            fun dy(v: Float) = v * uy

            val top = dy(trackTopPx.toFloat())
            val h = dy(PN.TRACK_H.toFloat())
            val r = h / 2f
            val head = dx(headX)

            val fills = style != PnBarStyle.DOTS_ONLY

            // ── poświata: ZAWSZE DO ZNACZNIKA LIVE, nie do playheada ──
            // Poświata oznacza "materiał dostępny do live", więc przy przewijaniu
            // stoi w miejscu, a rusza się tylko playhead. (Ta sama zasada co
            // w demolive V4 — tam zapisana jako uwaga z 2026-08-26.)
            val liveProgress = liveEdgeWallMs?.let {
                (it - blockStartWallMs).toFloat() / span
            }
            val glowToX = when {
                liveProgress == null -> head
                liveProgress < 0f -> 0f
                liveProgress > 1f -> dx(1920f)
                else -> dx(headXFor(liveProgress))
            }
            if (fills && glowAlpha > 0f && glowToX > 0f) {
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to PN_MINT.copy(alpha = glowAlpha),
                        1f to PN_MINT.copy(alpha = 0f),
                        startY = top + h,
                        endY = top + h + dy(PN.GLOW_H.toFloat())
                    ),
                    topLeft = Offset(0f, top + h),
                    size = Size(glowToX, dy(PN.GLOW_H.toFloat()))
                )
            }

            // ── segmenty toru: jasne do playheada, wygaszone dalej ──
            fun segment(fromPx: Float, toPx: Float) {
                if (toPx <= fromPx) return
                val a = dx(fromPx)
                val b = dx(toPx)
                val split = if (fills) head.coerceIn(a, b) else a
                if (split > a) drawRoundRectPart(a, split, top, h, r, PN_TRACK)
                if (b > split) drawRoundRectPart(split, b, top, h, r, PN_TRACK_DIM)
            }
            segment(0f, PN.SEG_PREV_END.toFloat())
            segment(PN.SEG_CUR_START.toFloat(), PN.SEG_CUR_END.toFloat())
            segment(PN.SEG_NEXT_START.toFloat(), 1920f)

            // ── kropki granic bloku ──
            val dotR = dx(PN.DOT_R.toFloat())
            drawCircle(PN_TEXT, dotR, Offset(dx(PN.DOT_PREV_CX.toFloat()), top + h / 2f))
            drawCircle(PN_TEXT, dotR, Offset(dx(PN.DOT_NEXT_CX.toFloat()), top + h / 2f))

            // ── znacznik LIVE: pionowa linia na pozycji live edge ──
            if (liveEdgeWallMs != null && style == PnBarStyle.PLAYING) {
                val p = ((liveEdgeWallMs - blockStartWallMs).toFloat() / span)
                if (p in 0f..1f) {
                    val lx = dx(headXFor(p))
                    drawRect(
                        color = PN_TEXT,
                        topLeft = Offset(
                            lx - dx(PN.LIVE_LINE_W / 2f),
                            dy((trackTopPx + PN.LIVE_LINE_TOP_OFFSET).toFloat())
                        ),
                        size = Size(
                            dx(PN.LIVE_LINE_W.toFloat()),
                            dy(PN.LIVE_LINE_LEN.toFloat())
                        )
                    )
                }
            }

            // ── playhead: TYLKO gdy pasek pokazuje granie (patrz PnBarStyle) ──
            if (style == PnBarStyle.PLAYING) {
                drawCircle(
                    color = if (focused) PN_MINT else PN_TEXT,
                    radius = dx(PN.HEAD_R.toFloat()),
                    center = Offset(head, top + h / 2f)
                )
            }
        }

        // ── godziny granic bloku (wyśrodkowane pod kropkami) ──
        PnCenteredLabel(
            text = pnClock(blockStartWallMs),
            centerXPx = PN.DOT_PREV_CX, topPx = trackTopPx + (PN.LABEL_TOP - PN.TRACK_TOP),
            sizePx = PN.LABEL_SIZE, color = PN_TEXT, sx = sx, sy = sy
        )
        PnCenteredLabel(
            text = pnClock(blockEndWallMs),
            centerXPx = PN.DOT_NEXT_CX, topPx = trackTopPx + (PN.LABEL_TOP - PN.TRACK_TOP),
            sizePx = PN.LABEL_SIZE, color = PN_TEXT, sx = sx, sy = sy
        )

        // ── plakietka LIVE nad linią ──
        if (liveEdgeWallMs != null && style == PnBarStyle.PLAYING) {
            val p = ((liveEdgeWallMs - blockStartWallMs).toFloat() / span)
            if (p in 0f..1f) {
                val lx = headXFor(p)
                Box(
                    modifier = Modifier
                        .offset(
                            x = sx((lx - PN.LIVE_W / 2f).toInt()),
                            y = sy(trackTopPx + (PN.LIVE_TOP - PN.TRACK_TOP))
                        )
                        .width(sx(PN.LIVE_W)).height(sy(PN.LIVE_H))
                        .background(PN_TEXT, RoundedCornerShape(sx(4))),
                    contentAlignment = androidx.compose.ui.Alignment.Center
                ) {
                    Text(
                        text = "LIVE",
                        color = PN_SCRIM,
                        fontSize = pnSp(PN.LIVE_SIZE, sy),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        // ── bąbelek z czasem playheada (prostokąt w kolorze podlania na poświacie) ──
        val bubbleTop = trackTopPx + (PN.BUBBLE_TOP - PN.TRACK_TOP)
        if (style == PnBarStyle.PLAYING && bubbleAlpha > 0f) Box(
            modifier = Modifier
                .alpha(bubbleAlpha)
                .offset(x = sx((headX - PN.BUBBLE_W / 2f).toInt()), y = sy(bubbleTop))
                .width(sx(PN.BUBBLE_W)).height(sy(PN.BUBBLE_H))
                .background(PN_SCRIM, RoundedCornerShape(sx(3))),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            Text(
                text = pnClock(headMs, withSeconds = true),
                color = PN_TEXT,
                fontSize = pnSp(PN.BUBBLE_SIZE, sy),
                fontWeight = FontWeight.Normal,
                maxLines = 1
            )
        }
    }
}

/** Fragment toru z zaokrąglonymi końcami (zaokrąglenie tylko na skrajach segmentu). */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRoundRectPart(
    left: Float, right: Float, top: Float, h: Float, r: Float, color: Color
) {
    val path = Path().apply {
        addRoundRect(
            RoundRect(
                left = left, top = top, right = right, bottom = top + h,
                cornerRadius = CornerRadius(r, r)
            )
        )
    }
    drawPath(path, color)
}

/** Tekst wyśrodkowany na zadanym X designu. */
@Composable
private fun PnCenteredLabel(
    text: String,
    centerXPx: Int,
    topPx: Int,
    sizePx: Int,
    color: Color,
    sx: (Int) -> Dp,
    sy: (Int) -> Dp,
) {
    // Szerokość "HH:mm" przy 26 px to ~64 px designu — wyśrodkowanie przez stałą
    // szerokość pudełka jest tu stabilniejsze niż mierzenie tekstu.
    val boxW = 80
    Box(
        modifier = Modifier
            .offset(x = sx(centerXPx - boxW / 2), y = sy(topPx))
            .width(sx(boxW)),
        contentAlignment = androidx.compose.ui.Alignment.Center
    ) {
        Text(text = text, color = color, fontSize = pnSp(sizePx, sy))
    }
}
