# Performance Patterns — zasady płynności (Compose for TV)

**Status**: ✅ wdrożone w v5.22.0 (etap 1 audytu z `docs/AUDYT_WYDAJNOSCI_2026-10-26.md`)
**Pełny audyt** (z numerami linii, planem etapów 2 i 3, listą „czego nie ruszać”):
`docs/AUDYT_WYDAJNOSCI_2026-10-26.md`

Każda reguła poniżej była w kodzie złamana i kosztowała realne klatki na boxie.
Nie cofaj ich „przy okazji” refaktoru — jeśli coś wygląda na nadmiarowe, przeczytaj **Why**.

---

## 1. Stan scrolla czytaj przez `derivedStateOf`, nie w kompozycji

```kotlin
// ❌ każda widoczna karta rekomponuje się w KAŻDEJ klatce przewijania
return lazyListState.firstVisibleItemIndex +
    if (lazyListState.firstVisibleItemScrollOffset > half) 1 else 0

// ✅ rekompozycja tylko gdy zmieni się WYNIK (raz na pół karty)
val idx = remember(lazyListState, half) {
    derivedStateOf { lazyListState.firstVisibleItemIndex + if (lazyListState.firstVisibleItemScrollOffset > half) 1 else 0 }
}
return idx.value
```

**Why**: `firstVisibleItemScrollOffset` zmienia się co klatkę. `rememberHorizontalEffectiveFocusIndex`
jest wołane w 11 wierszach — jedna funkcja decydowała o płynności LEWO/PRAWO wszędzie.
Lint: `FrequentlyChangingValue`.

## 2. Animowane przesunięcia przez `Modifier.offset { }` (lambda)

```kotlin
// ❌ wartość animacji czytana w kompozycji → rodzic (cały layout wierszy) rekomponuje się co klatkę
Box(Modifier.offset(y = channelYOffset))

// ✅ czytana w fazie layoutu — ta sama animacja, zero rekompozycji
Box(Modifier.offset { IntOffset(0, channelYOffset.roundToPx()) })
```

Dotyczy wszystkiego z `animateDpAsState`: `miniaturesYOffset`, `channelYOffset`, `glowYOffset`,
`textYOffset`, `sliderYOffset`, `channelsOffsetY`… Stałe offsety (`sx(380)`) mogą zostać w wersji
bez lambdy. Lint: `UseOfNonLambdaOffsetOverload`.

## 3. `FocusRequester()` zapasowy — tylko przez `rememberFallbackFocusRequester()`

```kotlin
// ❌ nowy obiekt przy każdej rekompozycji → podmiana węzła modyfikatora
val fr = channelFocusRequesters[Pair(row, col)] ?: FocusRequester()
// ✅
val fr = channelFocusRequesters[Pair(row, col)] ?: rememberFallbackFocusRequester()
```

Lint: `RememberInComposition`. Funkcja jest w `TopMenuScreen2.kt` obok
`rememberHorizontalEffectiveFocusIndex`.

## 4. Pętle auto-resetu wierszy: animuj tylko sąsiadów fokusu

`animateScrollToItem` jest **suspend** — w pętli po wszystkich wierszach animacje (~300 ms)
wykonują się jedna po drugiej, także dla wierszy 2000 px poza ekranem. Reguła:
`abs(rowIndex - focusedRowIndex) <= 1` → `animateScrollToItem`, reszta → `scrollToItem`.
Przy powrocie do menu animuje tylko wiersz z fokusem. Warunek `rowIndex != focusedRowIndex`
i guard `restorationInProgress` (TELEWIZJA) zostają — to część wzorca restauracji fokusu.

## 5. Cache w pamięci procesu NIGDY nie zapamiętuje pustego wyniku

`VodDataCache.initialize` parsuje assety na IO i bumpuje `assetsVersion`. Sekcja zmontowana
wcześniej (wolny box) dostaje pustą listę. Jeśli cache ją zapamięta — puste wiersze do restartu.

- `MojeContentCache.getContentForChannel`: pusty wynik → `return` bez zapisu
- `SectionGridCache.getOrCompute(key, cacheResult = lista.isNotEmpty())`
- `KinoPlayGridCache`: `assetsVersion` jest częścią klucza
- każdy `remember { ...gridContent... }` sekcji ma `assetsVersion` w kluczach

Nowy cache sekcji = te same trzy zasady.

## 6. Inicjalizacja aplikacji: trzy punkty wejścia, nie jeden

`MainActivity` **nie jest startowana przez nikogo** (`exported=false`, 0 referencji). Realne
wejścia: `LauncherActivity` (box, HOME) i `EpgActivity` (app drawer). Wszystko, co wołasz
w `MainActivity.onCreate` (init `RentalManager`/`WatchlistManager`/`DemoRecordingScheduler`,
pre-warm cache'y), MUSI być też w tamtych dwóch. Incydent: wypożyczenia i „Do obejrzenia”
ginęły po restarcie boxa.

## 7. Logi: nigdy w ciele composable, w `onFocused`, per klawisz ani per element listy

Każdy `Log.d` w gorącej ścieżce to alokacja stringa + IPC do logd na wątku UI. Usunięte
w v5.22.0: log przed sprawdzeniem `ACTION_DOWN` (KeyUp + auto-repeat), log w ciele wiersza,
`onFocused` CategoryIcon, EPG per program / per kanał, usługa dostępności per klawisz,
`FrameCaptureManager` per klatka, Ktor `LogLevel.INFO` w Gemini (URL z kluczem API).
Logi diagnostyczne wzorców (fokus TELEWIZJA, update flow, HOME) zostają — są rzadkie.

## 8. Usługa dostępności: tylko to, co potrzebne do HOME

HOME idzie przez `flagRequestFilterKeyEvents` + `onKeyEvent`. `accessibilityEventTypes` NIE
bierze w tym udziału — `typeAllMask` z `notificationTimeout=0` dostarczało każde zdarzenie
z całego Androida na wątek UI naszego procesu. Config: `typeWindowStateChanged`, timeout 100.
Reszta wzorca: `HOME_BUTTON_NAVIGATION_PATTERN.md`.

## 9. Ekstrakcja klatek (`FrameCaptureManager`): jedna naraz i przerywalna

- `extractionLock` w companion: jeden `MediaMetadataRetriever` naraz w procesie (karta SD
  jest wspólna z odtwarzaniem; 15 równoległych retrieverów = zacięcia playera)
- `released` (`@Volatile`): `release()` przerywa pętlę; `quitSafely()` dokańczał cały Runnable
  (minuty po BACK)
- `DemoLive2Screen` pauzuje player przy `ON_STOP` tak samo jak v1 (dwie aktywności w back
  stacku launchera)

## 10. Martwe duże assety nie jadą w APK

`epg.xml` + `epg_backup_old.xml` (2 × 10 MB w APK) miały 0 referencji — EPG idzie z
`https://epg.ovh/pltv.gz` do Room. Przed dodaniem pliku > 1 MB do `assets/` sprawdź, kto go czyta.
**Uwaga build**: po usunięciu assetów przyrostowy `assembleDebug` zostawia dziury w zipie
(APK nie maleje) — rozmiar sprawdzaj po `./gradlew clean assembleDebug`.

---

## Co zostało na etapy 2–3 (sekcja 8 audytu)

Pasek postępu slidera V2 (`drawBehind` + jawny `isPaused`), leniwy ExoPlayer w
`CollectionSliderCard`, parsowanie JSON kanałów do cache na IO, tick playera 1 s, buildType
`boxtest` (bez `debuggable`), okno wierszy ±2–3, martwy kod sliderów V1/V3, R8.
