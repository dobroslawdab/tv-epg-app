# Audyt wydajności i porządków — TV_componenty (2026-10-26)

Tryb: **tylko odczyt**. Żaden plik źródłowy nie został zmieniony. Niezacommitowane zmiany
w `demolive2/` (DemoLive2Screen, PlayNowOverlay, PlayNowSeekBar — LEWO z pauzy na pasek,
poświata tylko przy fokusie) są nietknięte.

Stan wyjściowy, zweryfikowany:
- `./gradlew assembleDebug` — OK, 0 warningów kompilatora. Wersja 5.20.2 (vc 80).
- `./gradlew :app:lintDebug` — 74 błędy, 432 warningi, 134 hinty (raport:
  `app/build/reports/lint-results-debug.html`). "BUILD FAILED" to tylko `abortOnError` linta,
  nie błąd kompilacji.
- APK debug: **60,0 MB**, z czego **20 MB to dwa martwe pliki** `assets/epg.xml` i
  `assets/epg_backup_old.xml` (identyczne, 67 MB każdy, 0 referencji w kodzie).
- Na box trafia **debug APK** (`scripts/wgraj_na_box.sh`, flow update) — `debuggable=true`,
  bez R8.

Ścieżki w tym dokumencie są względem `app/src/main/java/com/uxellence/tv/v3/`, chyba że
podano inaczej. Numery linii zweryfikowane grepem na stanie z 2026-10-26.

---

## 0. TL;DR — co realnie da płynność (kolejność wg zysk/ryzyko)

| # | Co | Gdzie | Zysk | Ryzyko |
|---|----|-------|------|--------|
| 1 | Build na box **bez `debuggable`** (nowy buildType `boxtest`: jak debug, ale `isDebuggable=false`) | `app/build.gradle.kts` | ART włącza pełne optymalizacje — odczuwalne wszędzie | NISKIE |
| 2 | `rememberHorizontalEffectiveFocusIndex` → `derivedStateOf` | `TopMenuScreen2.kt:18862` | koniec rekompozycji całego wiersza w każdej klatce LEWO/PRAWO (11 wierszy naraz) | NISKIE, mechaniczne |
| 3 | Pasek postępu slidera V2 przez `drawBehind` + lambda | `TopMenuScreen2.kt:16597–16631, 16800` | koniec **60 rekompozycji/s** całego slidera na ODKRYWAJ/APLIKACJE | NISKIE |
| 4 | `Modifier.offset { IntOffset(...) }` zamiast `offset(y = animowanyDp)` | 28 miejsc w `TopMenuScreen2.kt` | animacje UP/DOWN bez rekompozycji rodzica (26 wierszy KINO PLAY) | NISKIE, mechaniczne |
| 5 | `animateScrollToItem(0)` → `scrollToItem(0)` w pętlach auto-resetu wierszy poza ekranem | 8 miejsc (sekcja 2.3) | koniec sekwencyjnych, niewidocznych animacji przy UP/DOWN | NISKIE |
| 6 | Usunąć `.haze(hazeState)` (żaden wariant menu nie używa bluru) | `TopMenuScreen2.kt:2129` | jeden pełnoekranowy offscreen pass mniej na klatkę | NISKIE |
| 7 | ExoPlayer w `CollectionSliderCard` tworzony leniwie (po fokusie), nie per karta | `TopMenuScreen2.kt:19502` | kilka instancji ExoPlayera mniej na TELEWIZJA | NISKIE–ŚREDNIE |
| 8 | Usunąć martwe `epg.xml` + `epg_backup_old.xml` | `app/src/main/assets/` | −20 MB APK, szybszy update i instalacja | NISKIE |
| 9 | Serializacja + anulowanie ekstrakcji klatek (`FrameCaptureManager`) | `epg/FrameCaptureManager.kt`, `demolive/DemoFilmstripProvider.kt` | koniec dławienia karty SD podczas odtwarzania nagrań | NISKIE |
| 10 | Usługa dostępności: `typeAllMask` → jeden typ, timeout 0 → 100, bez logu per klawisz | `res/xml/accessibility_service_config.xml`, `HomeButtonAccessibilityService.kt:45–54` | koniec IPC na wątku UI za każde zdarzenie w systemie | NISKIE |
| 11 | Parsowanie JSON kanałów/pakietów raz, do cache w pamięci (dziś przy każdym wejściu na zakładkę, na Main) | sekcja 4.8, 4.9 | koniec ~100–300 ms zacięcia przy wejściu na TELEWIZJA/MOJE/ODKRYWAJ | NISKIE |
| 12 | Renderować tylko wiersze w oknie ±2–3 od fokusa (dziś wszystkie 12–26 wierszy sekcji naraz) | layouty wierszy (sekcja 2.4 / 3.1) | mniej AsyncImage, animacji i layoutu na każde UP/DOWN | ŚREDNIE — osobny etap |

## 0b. Błędy poprawności znalezione przy okazji (warto naprawić niezależnie od wydajności)

1. **Na boxie nie ładują się wypożyczenia i „Do obejrzenia”.** `RentalManager.init` i
   `WatchlistManager.init` są wołane tylko w `MainActivity.kt:56–57`, a `MainActivity`
   nie jest startowana przez nikogo (`exported=false`, 0 referencji `MainActivity::class`).
   Box wchodzi przez `LauncherActivity`, app drawer przez `EpgActivity` — obie pomijają te
   inicjalizacje oraz pre-warm `AplikacjeBannerCache`/`OdkrywajSliderCache`/
   `VodDataCache.initializeFromSupabase` (`MainActivity.kt:79–89`).
   Fix: wspólna funkcja bootstrapu wołana z trzech aktywności. Ryzyko NISKIE.
2. **Cache'e zapamiętują puste listy na cały proces**, gdy sekcja zmontuje się przed końcem
   parsowania assetów na IO (`assetsVersion`):
   - `MojeContentCache.kt:112–146` (linia 145 zapisuje `emptyList()`), klucz `remember`
     w `TopMenuScreen2.kt:6778` bez `assetsVersion`;
   - `SectionGridCache` dla WIDEO (`TopMenuScreen2.kt:21697–21741`, stały klucz);
   - `KinoPlayGridCache` (`TopMenuScreen2.kt:15124–15138`, klucz bez `assetsVersion`).
   Objaw na wolnym boxie: puste wiersze MOJE/WIDEO/KINO PLAY do restartu.
3. **`GlobalScope.launch` na `Dispatchers.Default` woła `requestFocus()` i pisze do stanu
   Compose** z wątku tła (`TopMenuScreen2.kt:10517`, `:10585`). Fix: `coroutineScope.launch`
   (parametr już jest w `handleMojeChannelsNavigation`). Dwie linie.
4. **Podwójne odświeżanie EPG na starcie**: `EpgRepository.startBackgroundRefresh`
   (`repository/EpgRepository.kt:513–545`) nie ma blokady in-flight; TvRoot i ODKRYWAJ
   wołają je w tej samej sekwencji → 2× pobranie 7 MB i 2× parse 67 MB XML. Fix: `refreshJob?.isActive`.
5. **HOME na boxie odpala nawigację dwa razy** (onNewIntent + broadcast z usługi dostępności),
   `LauncherActivity.kt:62, :154`. Fix: debounce 300 ms.
6. **`DemoLive2Screen` nie pauzuje playera przy ON_STOP** (v1 ma to w
   `demolive/DemoLiveScreen.kt:2029–2054` z opisem dlaczego) — drugi dekoder i I/O karty w tle.
7. Lint `NewApi`: `epg/FrameCaptureManager.kt:78` (PixelCopy, API 24) i
   `demolive/DemoChannelPlayerController.kt:80` (`getContentLengthLong`, API 24) przy minSdk 23 —
   na boxach (Android 11) nie wystąpi, ale to crash na API 23.
8. Lint `MissingPermission`: `search/AudioRecorder.kt:70` używa `AudioRecord` bez
   `RECORD_AUDIO` (uprawnienie usunięte z manifestu) — ścieżka martwa, ale crash jeśli ktoś ją włączy.

---

## 1. Build, APK, repo

### 1.1 Debug APK na boxie (największa pojedyncza dźwignia)
Deploy (`scripts/wgraj_na_box.sh`, `UpdateManager`) używa `app-debug.apk`. `debuggable=true`
wyłącza część optymalizacji ART i dokłada koszty debuggera; Google wprost zaleca mierzenie
wydajności wyłącznie na `debuggable=false`. Proponowany, bezpieczny wariant (bez R8, więc
bez ryzyka z Gson/Retrofit/refleksją):

```kotlin
buildTypes {
  create("boxtest") {
    initWith(getByName("debug"))
    isDebuggable = false
    signingConfig = signingConfigs.getByName("debug")
    matchingFallbacks += listOf("debug")
  }
}
```
Potem `./gradlew assembleBoxtest` i wgranie `app-boxtest.apk`. Ryzyko: NISKIE (ten sam kod,
ta sama sygnatura debug → `adb install -r` nadpisze; logcat nadal działa). Sprawdzić na boxie
A/B przed zmianą skryptów. R8/minify na release to osobny, późniejszy krok (proguard-rules.pro jest
pusty — Gson modele w `search/` wymagałyby reguł).

### 1.2 Rozmiar APK (60 MB)
| Element | Rozmiar w APK | Uwaga |
|---|---|---|
| `assets/epg.xml` | 10,0 MB (67 MB raw) | 0 referencji w kodzie; jedyny używany parser to `parseUrlWindowForTopChannels` ze zdalnego `pltv.gz` |
| `assets/epg_backup_old.xml` | 10,0 MB | identyczny CRC co wyżej |
| `classes*.dex` (19 plików) | ~30 MB | debug, bez shrinkera; `material-icons-extended` dokłada tysiące klas, a kod używa **31 ikon** (wszystkie z zestawu podstawowego → można zostać przy `material-icons-core`) |
| `res/drawable/bud_1.jpg` | 834 KB | 0 referencji |
| `assets/remote_hint.{json,lottie,png}`, `seriale_playnow.csv`, `mae.webm`, `television.lottie`, `tv_channels.json` | ~2,1 MB | 0 trafień nazw w `*.kt` (hipoteza: martwe; sprawdzić `grep -rn remote_hint` po całym repo przed usunięciem) |
| 31 zasobów `UnusedResources` wg linta | — | lista w raporcie linta (kolekcja_1–6, pakiet_*, ic_shortcut_*, logo_*, …) |

### 1.3 Konfiguracja Gradle
- `android.enableJetifier=true` w `gradle.properties` — brak zależności support-lib → można
  wyłączyć (szybszy build, zero wpływu na runtime).
- `gradle-wrapper.properties`: **Gradle 9.0-milestone-1** — build na wersji milestone; stabilny
  9.0 jest dostępny. Zmiana tylko po sprawdzeniu, że AGP 8.13.2 na nim buduje.
- Brak `Application` class, brak własnego `ImageLoader` Coil (domyślny jest OK), brak
  `stability config` Compose (strong skipping jest domyślnie włączony w Kotlin 2.0.21 — dobrze).
- `TMDB_API_KEY` ma zahardkodowany domyślny klucz w `app/build.gradle.kts`.

### 1.4 Higiena repo (nie wpływa na runtime)
- W katalogu głównym 9 plików `*_backup*.kt` / `TopMenuScreen5_backup.kt` / `FIX_MOJE_APP_ICONS_CODE.kt`
  (ten ostatni jest **śledzony** w git) i 6 starych APK — gitignore je pomija, ale zaśmiecają
  wyszukiwanie w IDE i `grep`. Skill version-control-workflow mówi wprost: backupy = git.
- `admin-panel/node_modules` 472 MB (poza gitem), 8 nowych `admin-panel/check_*.js` niezacommitowanych.
- `docs/patterns/img`, `docs/patterns/video` (8,5 MB) niezacommitowane.
- `CLAUDE.md:227` odwołuje się do `epg.xml` jako do źródła danych — nieaktualne.

### 1.5 Lint — statystyka istotna dla wydajności
| Reguła | Ile | Znaczenie |
|---|---|---|
| `FrequentlyChangingValue` | 40 (29 w TopMenuScreen2) | odczyt `firstVisibleItemIndex/ScrollOffset` w kompozycji → rekompozycja przy scrollu |
| `RememberInComposition` | 66 (54 w TopMenuScreen2) | `?: FocusRequester()` bez `remember` → nowy obiekt i podmiana węzła modyfikatora przy każdej rekompozycji |
| `AutoboxingStateCreation` | 134 | `mutableStateOf(0)` zamiast `mutableIntStateOf` — drobne alokacje |
| `UseOfNonLambdaOffsetOverload` | 55 | `offset(y = stan)` zamiast `offset { }` — patrz 3.5 |
| `RememberReturnType` | 2 | `remember { DemoPlayerPrefs.load(context) }` zwraca Unit (`DemoLiveScreen.kt:618`, `DemoVodPlayerScreen.kt:71`) — działa, ale lint to błąd; `LaunchedEffect(Unit)`/`SideEffect` jest właściwe |
| `StaticFieldLeak` | 1 | `repository/RecordingRepository.kt:47` trzyma `Context` w singletonie — użyć `applicationContext` |
| `UnspecifiedRegisterReceiverFlag` | 2 | `EpgActivity.kt:82`, `LauncherActivity.kt:103` |

---

## 2. TopMenuScreen2.kt — linie 1–12500 (sekcje MOJE / START / TELEWIZJA / ODKRYWAJ / APLIKACJE)

### 2.1 WYSOKA — synchroniczne parsowanie ~430 KB JSON na Main przy każdym wejściu na zakładkę
`:5838–5844` (`TelewizjaChannelsScreen`), `:6595–6596` (`MojeChannelsScreen`), `:8675–8676`
(`NewStartScreenContent`); loadery `:772–840`. `assets.open().readText()` + `org.json` dla
`lista_kanalow.json` (126 KB), `filmy_i_seriale.json` (127 KB), `dok.json` (130 KB),
`sport.json`, `dladzieci.json` — w `remember {}`, ale `FullPageContent` (`:4183–4196`)
świadomie montuje sekcję od nowa, więc `remember` nie chroni.
**Fix:** obiekt-cache w pamięci procesu, ładowany raz na IO (np. w `VodDataCache.initialize`).

### 2.2 WYSOKA — `rememberHorizontalEffectiveFocusIndex` w każdym itemie LazyRow
Wywołania `:4907/:4916`, `:9895/:9907`, `:12236/:12241` (+ 5 w drugiej połowie pliku);
definicja `:18862–18876` czyta `firstVisibleItemScrollOffset` w kompozycji → każda widoczna karta
rekomponuje się ~12–18× na jedno przewinięcie. Dodatkowo `?: FocusRequester()` alokuje nowy
FocusRequester przy każdej rekompozycji (`:4910–4913`, `:9898–9901`, `:12239`).
**Fix (jedna funkcja, 11 miejsc naprawionych):**
```kotlin
val state = remember(lazyListState, itemPlusGapPx) {
  derivedStateOf {
    lazyListState.firstVisibleItemIndex +
      if (lazyListState.firstVisibleItemScrollOffset > itemPlusGapPx / 2) 1 else 0
  }
}
return state.value
```
oraz `val fallbackFr = remember { FocusRequester() }` w itemach.

### 2.3 WYSOKA — auto-reset: sekwencyjne `animateScrollToItem(0)` dla wszystkich wierszy
`:6415–6425` (TELEWIZJA), `:5545–5556` (ODKRYWAJ), `:6875–6886` (MOJE), `:7103–7114`
(APLIKACJE), `:4550–4561`, `:7294–7305`, `:10550–10558`, `:11290–11297`, `:8724–8733`.
Jedna korutyna, animacje jedna po drugiej (~300 ms każda) dla wierszy poza ekranem.
**Fix:** `scrollToItem(0)` (natychmiastowe). Pętla nadal pomija `focusedRowIndex`, więc
restauracja fokusu TELEWIZJA (`:6380–6395`) jest nietknięta.

### 2.4 WYSOKA — wszystkie wiersze sekcji komponowane naraz
`MojeChannelRowsLayout :9444–9480`, `StartChannelRowsLayout :8882–8920`,
`AplikacjeChannelRowsLayout :12043+`, `OdkrywajChannelRowsLayout :12440+` (14 wierszy).
Każdy wiersz = `Box.offset(y = animateDpAsState)` + LazyRow z ~6 kartami AsyncImage, także 2000 px
poza ekranem. **Fix:** okno `abs(rowIndex - focusedRowIndex) <= 2–3`, poza oknem `Spacer`
o tej samej wysokości. Ryzyko ŚREDNIE (restauracja fokusu po powrocie z detalu, `requestFocus`
po `delay(50)` zakłada podpięty FocusRequester) — osobny etap z testem na emulatorze.

### 2.5 WYSOKA — `GlobalScope.launch` (`:10517`, `:10585`) — patrz 0b.3.

### 2.6 ŚREDNIA — `.haze(hazeState)` na całej treści (`:2129`)
`MENU_VARIANTS :230–299` → `backgroundType` to tylko SOLID/TRANSPARENT; `useBlur` (`:2973`)
zawsze `false`. Haze 1.0.0 nagrywa treść do osobnej GraphicsLayer przy każdym rysowaniu.
**Fix:** warunkowo tylko dla `BackgroundType.BLUR`, albo usunąć razem z `hazeState` (`:1740`, `:2382`).

### 2.7 ŚREDNIA — zegar w `TopMenuBar2` tyka co sekundę z nanosekundową precyzją
`:2689–2695` → rekompozycja paska menu 60×/min. **Fix:** `LocalTime.now().truncatedTo(MINUTES)`
+ `delay(60_000 - now % 60_000)`.

### 2.8 ŚREDNIA — ODKRYWAJ `gridContent` przeliczany 2–3× przy wejściu
`:5364–5408` — `remember(supabaseInitialized, assetsVersion, terazWTvPrograms)`; każde
przeliczenie = `PaketRepository.loadAll` (bez cache, Main) + 9× `shuffled()` pełnej listy VOD →
wszystkie karty dostają nową treść i Coil ładuje od nowa. **Fix:** cache `PaketRepository`,
osobny `remember(terazWTvPrograms)` dla wiersza „Teraz w Mojej TV”.

### 2.9 ŚREDNIA — `Log.d` w gorących ścieżkach
`:11248` (log **przed** sprawdzeniem `ACTION_DOWN` — także KeyUp i auto-repeat), `:10081`
(ciało composable wiersza), `:6530`, `:5649`, `:7512` (każda zmiana fokusu);
`utils/EpgAdapter.kt:88–100` (5 logów per kanał).

### 2.10 ŚREDNIA — `LaunchedEffect(kategorieEpgLazyListState?.firstVisibleItemIndex)` (`:6463`)
unieważnia scope całego `TelewizjaChannelsScreen` przy każdym przewinięciu wiersza 1.
**Fix:** `LaunchedEffect(Unit) { snapshotFlow { ... }.collect { } }`.

### 2.11 NISKA — EPG „bieżące programy” pobierane 2–3× (`:5726`, `:5806`, `:5253`).
### 2.12 NISKA — pełnoekranowy loader na 50 ms w chwili montażu sekcji (`:1644–1712`, `:2290–2316`).

---

## 3. TopMenuScreen2.kt — linie 12500–24827 (TELEWIZJA / KINO PLAY / WIDEO / slidery / karty)

### 3.1 WYSOKA — brak pionowej „lazy”: wszystkie kanały naraz
`VodChannelRows :18458` (26 kanałów KINO PLAY → ~150–200 AsyncImage przy wejściu),
`TelewizjaChannelRowsLayout :13446` (12), `OdkrywajChannelRowsLayout :12440+` (14),
`WideoChannelRowsLayout :22282` (8). Ten sam fix co 2.4.

### 3.2 WYSOKA — auto-rotacja slidera V2: zapis stanu co 16 ms rekomponuje cały slider
`VodHeroSliderV2 :16597–16631` (`internalProgress` co `delay(16)`), odczyt `:16800`
(`.fillMaxWidth(progress)` w inline Box → scope = cała funkcja). Aktywne na ODKRYWAJ
(`enableAutoRotate = focusedRowIndex == 0`, `:12732` — także gdy fokus jest w top menu) i
APLIKACJE (`:23206`). W pauzie polling co 100 ms (`:16603`).
**Fix:** `SlideProgressBar(progress: () -> Float)` z `Modifier.drawBehind { drawRect(size = Size(size.width * progress(), size.height)) }`.
Uwaga: `isPaused = pauseUntilTime > System.currentTimeMillis()` (`:16533`) nie jest reaktywne i
dziś „działa” tylko dzięki tym rekompozycjom — po zmianie ustawiać jawny stan `isPaused` w pętli.

### 3.3 WYSOKA — ExoPlayer per karta w `CollectionSliderCard` (`:19502`)
Każda skomponowana karta (widoczne + prefetch) buduje pełny ExoPlayer od razu, release przy
dispose (`:19560`); przy przewijaniu build/release w pętli. Używane w TELEWIZJA „Kategorie EPG”
(`:14140`) i ODKRYWAJ (`:12927`). **Fix:** `mutableStateOf<ExoPlayer?>(null)`, tworzenie w
`LaunchedEffect(isFocused)` po istniejącym `delay(1000)` (`:19534`), release w `else` i `DisposableEffect`.

### 3.4 ŚREDNIA/WYSOKA — `rememberHorizontalEffectiveFocusIndex` (definicja `:18862–18876`;
wywołania `:13219, :14334, :18658, :22465, :22563`) — fix jak w 2.2.

### 3.5 ŚREDNIA — `Modifier.offset(y = animowanyDp)` → rekompozycja rodzica w każdej klatce
28 miejsc, m.in. `:13460→13470`, `:18486→18498`, `:22289→22296`, `miniaturesYOffset`
`:12709/:13772/:18652/:22455`, `sliderYOffset :15814→15834`, `:22256`, `:23149/:23165`,
`textYOffset/glowYOffset :12582/12589, 13521/13526, 18563/18568, 22332/22337`.
**Fix:** `Modifier.offset { IntOffset(0, channelYOffset.roundToPx()) }`.

### 3.6 ŚREDNIA — pętla trailera V4 budzi się co 100 ms bez końca (`VodHeroSliderV4 :17165–17177`)
Po `showTrailer = true` dalej kręci się 10×/s; efekt ma 6 kluczy i loguje restart (`:17147`).
**Fix:** jednorazowy blok `delay(delayMs); showTrailer = true` — restart efektu po kluczach
obsługuje zmiany, reset slajdu robi `LaunchedEffect(currentSlide)` (`:17225`).

### 3.7 ŚREDNIA — parsowanie dat i alokacja listy 20 kanałów w kompozycji każdej karty EPG
`CollectionSliderCard :19467–19490` (`Instant.parse` ×2, `DateTimeFormatter.ofPattern`,
`split`), `:19508`, `getTvChannelByEpgId` (`:19708` → funkcja `:875` buduje `listOf(TvChannel×20)`
przy każdym wywołaniu). **Fix:** `remember(vodContent.link) { ... }`, lista jako stała pliku.

### 3.8 NISKA/ŚREDNIA — `Log.d` w `onFocused` (`:13378, :14604, :15568, :18837`), na każdy
UP/DOWN (`:20964, :21018`), w ciele composable (`:17433` `SliderV4Card`).

### 3.9 NISKA — `FocusRequester()`/`Pair` per element przy każdej rekompozycji
(`:13127, :14243, :18676, :22485`, atrapy `:13234–13238`, `:14349–14353`).

### 3.10 NISKA — Coil: `.size(Size.ORIGINAL)` w `SliderMaxCard :19268–19271` (pełny bitmap do
kontenera 1028×742); karty WIDEO pobierają `dstw=1920&dsth=1080` do kart 368×208 (`:18991`).

### 3.11 NISKA — `LaunchedEffect(focusedRowIndex, focusedColIndex, isInitialized)` iteruje 26
LazyListState także przy LEWO/PRAWO (`:15442–15456`, `:21804`, `:23365`) — usunąć `focusedColIndex` z kluczy.

### 3.12 Martwy kod (zerowy koszt runtime, ale zawiera pętle `while(true)` i ExoPlayer-per-card,
o które ktoś znów zapyta): `VodHeroSlider` (`:15905–16236`, pętla `:16015` ma stale closure
`isFocused`), `VodHeroSliderV3` (`:16837–17101`), `SliderMiniatureCard` (`:19105–19241`),
prawdopodobnie `EpgCollectionSliderCard` (`:19946`), `StartUnifiedChannelRow` (`:8926`).

---

## 4. Warstwa danych, cache, start

### 4.1 WYSOKA — `epg.xml` + `epg_backup_old.xml` — patrz 1.2. Martwe też `XmlTvParser.parseGz/parseAssetXml` (`epg/XmlTvParser.kt:25–32`).
### 4.2 WYSOKA — `MojeContentCache` cache'uje puste listy — patrz 0b.2.
### 4.3 WYSOKA — `SectionGridCache("WIDEO_gridContent")` — patrz 0b.2.
### 4.4 ŚREDNIA — `KinoPlayGridCache` bez `assetsVersion` w kluczu — patrz 0b.2.

### 4.5 WYSOKA — `SearchScreen` parsuje 29 plików JSON (~3,8 MB) na Main przy każdym wejściu
`search/SearchScreen.kt:189–201` → `loadVodContentFromAssets` (`version001/Version001Screen.kt:124–183`)
bez `withContext(IO)`; do tego `SupabaseMoviesRepository.fetchAllMovies()` (`:191`) pobiera całą
tabelę ponownie, choć `VodDataCache` już ją ma. **Fix:** `VodDataCache.getVodContentList()`.

### 4.6 WYSOKA (jeśli START jest osiągalny) — `SliderMixScreen.kt:165–166` to samo parsowanie
w `remember` na Main. Łańcuch: `TopMenuScreen2.kt:8620 ← 8799 ← 7222 ← 4313`. Hipoteza: brak
pozycji menu mapującej na `"START"` — wtedy koszt tylko w dev-menu (`MainActivity.kt:1736`).

### 4.7 ŚREDNIA — podwójny refresh EPG na starcie — patrz 0b.4.

### 4.8 ŚREDNIA — `PaketRepository.loadAll` (`pakiety/PaketRepository.kt:54–71`) bez cache,
nowy `Json {}` i parse 80 KB na Main przy każdym wywołaniu: `TopMenuScreen2.kt:5373, 6604, 23242`,
`MojeContentCache.kt:37–38` (przy każdym `getContent`), `MainActivity.kt:370`.
**Fix:** `@Volatile private var cache` — wzorzec z `RecordingsRepository.kt:56–75`.

### 4.9 ŚREDNIA — TELEWIZJA: 5 parsów `org.json` na Main przy każdym wejściu — patrz 2.1;
dodatkowo `ChannelGridScreen.kt:108–114` parsuje `lista_kanalow.json` ponownie.

### 4.10 ŚREDNIA — EPG „ostatnie 24h”: 4 identyczne zapytania + `Log.d` per program
`repository/EpgRepository.kt:135, 197, 261, 355` (4× `SELECT *` tego samego okna),
`:170` i `:234` logują **każdy** program (tysiące linii logcat).
Indeksy Room (`database/EpgEntities.kt:21–28`) i wsadowe inserty są OK — nie ruszać.

### 4.11 ŚREDNIA — `UpdateManager.downloadApk` skacze na Main co 8 KB
(`update/UpdateManager.kt:132–140`) — ~7 300 `withContext(Main)` na 60 MB. **Fix:** raportować
tylko gdy zmieni się `%`. Nie dotyka trzech warstw obrony z `UPDATE_FLOW_PATTERN.md`.

### 4.12 ŚREDNIA — logi z sekretami i martwe ElevenLabs
`search/GeminiService.kt:32–35` (`LogLevel.INFO` → URL z `key=` w logcat), `:262`, `:273`
(pełne body); `search/ElevenLabsSpeechHelper.kt` nie ma callera, `:199–215` kopiuje WAV na
`/sdcard/Download`, `ElevenLabsApi.kt:81–102` nowy OkHttp+Retrofit per instancja. Jeśli ElevenLabs
nie wraca: usunąć klasę i zależności `okhttp/logging-interceptor/retrofit/converter-gson/gson`
(mniejszy dex).

### 4.13 NISKA — klienci HTTP per wywołanie, bez timeoutów
`config/ConfigManager.kt:72, 95`, `channels/ChannelManager.kt:208–217` (nowy Ktor co 120 s w
pollingu tokenu, na Main), `aplikacje/AplikacjeBannerCache.kt:42–53`. Żaden Ktor nie ma `HttpTimeout`.
`URL.openConnection()` bez `connectTimeout/readTimeout`: `demolive/DemoChannelPlayerController.kt:79–81`,
`demolive/DemoVodPlayerScreen.kt:124–126`, `demolive/DemoLiveScreen.kt:749`.

### 4.14 Mapa „kto czyta który asset”
| Asset | Funkcja | Kiedy / wątek |
|---|---|---|
| `epg.xml`, `epg_backup_old.xml` | nikt | — |
| `vod_data.json` + 28 paczek WIDEO (~3,8 MB) | `Version001Screen.kt:124` | IO raz w `VodDataCache.initialize`; **Main**: `SearchScreen.kt:196` (każde wejście), `SliderMixScreen.kt:166`, `SliderScreen.kt:54`, `SliderComponent.kt:60`, `LargeSliderComponent.kt:60`, `SectionWrapper.kt:209`, `ChanneleScreen.kt:96` |
| `kino_play.json` (1,3 MB) | `VodDataCache.kt:402`; `ChanneleScreen.kt:65` | IO raz; dev-ekran na Main |
| `lista_kanalow.json` (126 KB) | `TopMenuScreen2.kt:809`, `ChannelGridScreen.kt:114` | Main, każde wejście TELEWIZJA/MOJE/START |
| `filmy_i_seriale.json`, `dladzieci.json`, `sport.json`, `dok.json` | `TopMenuScreen2.kt:774` | Main, każde wejście TELEWIZJA |
| `pakiety_dom.json` (80 KB) | `PaketRepository.kt:55` | Main, bez cache, 5 miejsc |
| `nagrania.json` | `RecordingsRepository.kt:62` | raz (cache w obiekcie) |
| `tv_channels_with_streams.json` (2,8 KB) | `ChannelManager.kt:132`, `EpgAdapter.kt:601` | `onCreate` Main (mały) |
| `pilot.png`, `domek2.png` | `epg/TopMenuOverlay.kt:118, 202` | Main w `remember` (93 KB — OK) |
| zdalny `https://epg.ovh/pltv.gz` (7,2 MB) | `XmlTvParser.parseUrlWindowForTopChannels` → Room | strumieniowo, IO, TTL 6 h — poprawne |

---

## 5. Playery (demolive, demolive2, vodplayer, trailer, kanały)

### 5.1 WYSOKA — równoległa ekstrakcja klatek z K plików naraz, z tej samej karty SD co odtwarzanie
`demolive/DemoFilmstripProvider.kt:16` (`List(schedule.items.size) { FrameCaptureManager() }`),
`:23–43` (wszystkie naraz); `epg/FrameCaptureManager.kt:40–41` (własny HandlerThread per instancja),
`:251–302` (pętla: dla programu 1 h = 360× `getFrameAtTime` na pliku ~1 GB).
**Fix:** `companion object { private val extractionLock = Any() }` + `synchronized` wokół
retrievera; w `startExtraction` zacząć od materiału aktualnie granego.

### 5.2 WYSOKA — `FrameCaptureManager.release()` nie przerywa trwającej ekstrakcji
`:314–318` (`quitSafely()` dokańcza bieżący Runnable = cała ekstrakcja). Po BACK / zmianie kanału
w v2 (`demolive2/DemoLive2Screen.kt:126, :137–142`) stare wątki mielą minutami, dokładając
bitmapy do wyczyszczonego ring buffera. **Fix:** `@Volatile var released`, sprawdzany w pętli (6 linii).

### 5.3 WYSOKA — `DemoLive2Screen` bez pauzy przy ON_STOP — patrz 0b.6. To samo, niżej
priorytetowo: `LiveScreen.kt:106/157`, `SliderMixScreen.kt:69–77`.

### 5.4 ŚREDNIA — klatki taśmy dekodowane w pełnej rozdzielczości i potem skalowane
`epg/FrameCaptureManager.kt:265–272` (pełna klatka 1080p ≈ 8 MB → `createScaledBitmap` do 208×116),
`demolive/RecordedChannelLoader.kt:90–93`. **Fix:** `getScaledFrameAtTime` na API ≥ 27 (boxy = 30).

### 5.5 ŚREDNIA — budżet RAM na bitmapy taśmy rośnie liniowo z liczbą programów
Per program ~19 MB (ring 120 + LRU 80 × 96 KB); kanał z 15 programami → do ~290 MB; brak `largeHeap`.
**Fix:** przy `diskCacheDir` `ramSpacingMs` 30 s → 120 s, `diskLru` → ~24, opcjonalnie `RGB_565`
przy `decodeFile` (`:120`, `:227`). `diskLru` bez `recycle()` zostaje (bitmapa może być na ekranie).

### 5.6 ŚREDNIA — tick pozycji rekomponuje cały ekran playera
v2: `demolive2/DemoLive2Screen.kt:293–299` (5×/s, `liveEdgeMs` zmienia się zawsze → scope całego
ekranu także przy schowanej nakładce). v1: `demolive/DemoLiveScreen.kt:2061–2096` (2×/s, 4 stany,
nowy `Instant` → `DemoEpgLayer` z LazyRows). **Fix:** 1 s tick przy schowanym UI, zapis tylko
przy zmianie ≥ 200 ms; kwantowanie do sekundy poza `PLAYER_UI/STRIP`.

### 5.7 ŚREDNIA — v1 trzyma wiele ExoPlayerów w `pause()` (dekodery HW zajęte)
`demolive/DemoLiveScreen.kt:561, :589` — **Fix:** `stop()`; `seekToLiveEdge` z IDLE robi
`prepare()` (`DemoChannelPlayerController.kt:169–173`), `blackCover` maskuje re-prepare.

### 5.8 ŚREDNIA — `YouTubeTrailerPlayer.kt:178–180`: `update { setVideoTextureView }` przy
każdej rekompozycji; ExoPlayer 2.19.1 nie ma short-circuitu (zweryfikowane w bytecode) → nowy
`Surface` i `setOutputSurface` na kodeku. **Fix:** usunąć `update` w gałęzi TextureView
(fabryka `:172–173` już wiąże; `key(streamUrl)` odtwarza oba przy zmianie).

### 5.9 ŚREDNIA — v1 startuje ekstrakcję natychmiast po `prepare()` (`DemoLiveScreen.kt:558, :1820`);
v2 świadomie odroczyła do pierwszego przewijania (`DemoLive2Screen.kt:274–280`). Przenieść wzorzec v2 do v1.

### 5.10 ŚREDNIA — `RecordedChannelLoader.loadAll` (I/O karty FUSE) w `remember {}` na Main
(`DemoLive2Screen.kt:97`, `DemoLiveScreen.kt:343`). Fix przez `produceState` + IO; w v2 ŚREDNIE
ryzyko (łańcuch `remember(channel.id)` zakłada synchroniczną listę).

### 5.11 NISKA — `TextureView.getBitmap()` na Main co 3 s podczas live (`DemoLiveScreen.kt:116–117`, `:2077–2081`).
### 5.12 NISKA — `PlayNowSeekBar.kt:216–221, :334–346`: `Brush` + do 6 `Path` per klatka (stany czytane w DrawScope — poprawnie odizolowane, tylko churn).
### 5.13 NISKA — Ktor per poll tokenu co 120 s na Main (`channels/ChannelManager.kt:208`, `SupabaseLiveChannelsRepository.kt:91–98`) → `by lazy` singleton.
### 5.14 NISKA — dekodowanie JPG w `framesAround` na Main przy każdym kroku kursora (`DemoLive2Screen.kt:208–215`, v1 `:718–729`) — 7–9 dekodów z FUSE na LEWO/PRAWO.
### 5.15 Logi per klatka: `FrameCaptureManager.kt:300`, `:86`; w kompozycji `YouTubeTrailerPlayer.kt:105, :113`.

---

## 6. Aktywności, fokus, EPG, gridy, tło

### 6.1 WYSOKA — usługa dostępności dostaje wszystkie zdarzenia w systemie
`res/xml/accessibility_service_config.xml`: `typeAllMask`, `notificationTimeout="0"`,
`canRetrieveWindowContent="true"`; serwis w procesie apki, callbacki na Main;
`HomeButtonAccessibilityService.kt:45–54` loguje każdy klawisz systemowy (down+up) przed
sprawdzeniem HOME. HOME idzie przez `flagRequestFilterKeyEvents` + `onKeyEvent`, więc typy zdarzeń
są zbędne. **Fix:** jeden typ (`typeWindowStateChanged`), timeout 100, bez
`canRetrieveWindowContent`, log tylko w gałęzi HOME. Serwis jako całość zostaje
(HOME_BUTTON_NAVIGATION_PATTERN.md).

### 6.2 WYSOKA — brak inicjalizacji na boxie — patrz 0b.1.

### 6.3 ŚREDNIA — EPG_DAY: `debugLogChannelIds()` + N sekwencyjnych zapytań Room per kanał
`epg/EpgDayScreen.kt:314`, `:321–326`; `repository/EpgRepository.kt:685–693`.

### 6.4 ŚREDNIA — EPG_DAY: każdy LEWO/PRAWO synchronizuje scroll wszystkich wierszy + log per kanał
`epg/EpgDayScreen.kt:493–518`, `:522–556` (logi `:509, :513, :516, :542, :545, :550, :553`),
`handleNavigation :735–835`. Minimalnie: wyciąć logi; dalej: w trybie `!isExpanded` tylko wiersz z fokusem.

### 6.5 ŚREDNIA — tło radialne rysowane dwa razy
Root `MainActivity.kt:648` (`figmaRadialBackground`) + duplikaty na rootach: `ShortcutScreen.kt:90`,
`ChanneleScreen.kt:186`, `LauncherSetupScreen.kt:81`, `StartupModeSelectionScreen.kt:79`,
`ComponentShowcaseScreen.kt:262`, `LiveScreen.kt:166`, `VideoSliderScreen.kt:125`,
`version001/Version001Screen.kt:273`. Usunąć z ekranów, zostawić w roocie.

### 6.6 ŚREDNIA — `FrameCaptureManager` w EPG_DAY: PixelCopy co 5 s przez cały live
(`epg/EpgDayScreen.kt:188, :992–1015`; stałe `FrameCaptureManager.kt:27–31`). Pokrętła:
interwał 5 s → 10 s, `MAX_FRAMES` 120 → 60. Zmierzyć na boxie.

### 6.7 ŚREDNIA (hipoteza) — `::sx`/`::sy` tworzone przy każdej rekompozycji `TvRoot`
(`MainActivity.kt:955, 985, 1010, 1042, 1135, 1165, 1599, 1642, 1683, 1700, 1712`) → ekrany
dostają „inne” lambdy i nie skipują. `TvRoot` rekomponuje się m.in. przy każdym `%` pobierania
APK. **Fix:** `val sx = remember(scaleX) { { px: Int -> (px * scaleX).dp } }` raz na górze.

### 6.8 ŚREDNIA — synchroniczne parsowanie przed `setContent`
`LauncherActivity.kt:77` → `ChannelManager.initialize` (`channels/ChannelManager.kt:121–151`,
w tym `loadCachedRemoteChannels :261–273` — JSON z prefs o nieznanym rozmiarze),
`:80` → `ConfigManager.initialize` (`config/ConfigManager.kt:43–61`). Przenieść cache zdalnej
listy i config na IO z publikacją na Main (`_channelsVersion`/`_configState` już są obserwowalne).

### 6.9 NISKA — HOME ×2 — patrz 0b.5.

### 6.10 NISKA — gridy bez `key`: `ChannelGridScreen.kt:318`, `SeriesEpisodesGridScreen.kt:379`,
`RecordingsGridScreen.kt:532`, `OlympicsEventScreen.kt:262`, `AppsGridScreen.kt:105`,
`epg/EpgDayScreen.kt:1270, :1304`, `epg/EpgScreen.kt:239`. Wzorzec: `KinoGridScreen.kt:725`.
Pułapka: duplikaty id → crash „key already used”.

### 6.11 NISKA — zegary: `PureDigitalClock` (`components/ExtractedMenuComponents.kt:239/252`,
`epg/TopMenuOverlay.kt:428/441`) — martwe / niekomponowane; realnie działa tylko `TimeLabel`
(`moviedetail/MovieDetailScreen.kt:965`, `SimpleDateFormat` co sekundę → `remember`).

### 6.12 NISKA — poświaty jako duże bitmapy: `slide_glow_left.png` 1151×675 (~3 MB RAM),
`glow_bottom.png` 1784×897 (~6,4 MB RAM), w `res/drawable` (mdpi → skalowane przy dekodzie).
Przenieść do `drawable-nodpi`, zmniejszyć o połowę (miękkie poświaty, `FillBounds`).

### 6.13 NISKA — `Log.d` per klawisz: `epg/EpgDayScreen.kt` (77), `epg/BackNavigationController.kt:52–72`,
`epg/EpgNavigationController.kt:52–84`, `pip/PipDialogController.kt:64–116`.
`utils/KeyEventManager|KeyEventDebugTools|KeyEventPatterns` i `components/UnifiedTvFocusManager|
UnifiedFocusSystem|NavigationManager|ExtractedMenuComponents` — martwe, zerowy koszt.

### 6.14 Start aplikacji na boxie (HOME → pierwszy ekran)
1. HOME → `LauncherActivity` (`singleTask`, `CATEGORY_HOME`); SPLASH pominięty.
2. `onCreate :70–112`, na Main przed `setContent`: `setAppLocale`; `VodDataCache.initialize`
   (IO: `vod_data.json` + `kino_play.json`, bump `assetsVersion`); `ChannelManager.initialize`
   **synchronicznie** (prefs tokenu, asset 2,8 KB, cache listy Supabase z prefs);
   `ConfigManager.initialize` **synchronicznie**; 2× `lifecycleScope.launch` (config, kanały +
   polling tokenu co 120 s); `registerReceiver`; `setContent { TvRoot(TOP_MENU2) }`.
3. `TvRoot` (`MainActivity.kt:347+`): `EpgRepository.getInstance`, `UpdateManager`, pusty
   fallback `BackHandler` (celowy), `startBackgroundRefresh()` (IO), `cleanupDownloadedApk()`
   (Main, `File.exists/delete`), po 2 s `checkForUpdate`, pętla 30 min.
4. Root `Box` z `figmaRadialBackground` → `topMenuMovable()` → `TopMenuScreen2`.
5. Z app drawera: `EpgActivity` → ta sama inicjalizacja (+ `DemoRecordingScheduler.init`,
   bez `ConfigManager` i pollingu tokenu) → SPLASH → 2 s → WHATS_NEW / LAUNCHER_SETUP / … / TOP_MENU2.
Żadne Room ani sieć nie są dotykane synchronicznie na Main; blokujące I/O przed pierwszą klatką
to parsowanie z 6.8 i pierwsze otwarcia plików SharedPreferences.

---

## 7. Czego NIE ruszać (świadome obejścia, potwierdzone w kodzie / docs / skillach)

- `delay(50)` przed `requestFocus()` po collapse (`TopMenuScreen2.kt:10448, 10518, 10586`),
  `delay(50)` po `animateScrollToItem` w `handleVodNavigation` (`:21092, :21134`), `delay(150)`
  (`:15313`), `delay(100)` auto-fokus konta (`:24190`) — Issue #10, EXPANDABLE_CHANNELS_PATTERN.
- Pętle retry restauracji fokusu TELEWIZJA (`:6356–6400`, `:6436–6446`); `kategorieEpgLive()`
  (`:6213–6240`) — obejście stale val; `LaunchedEffect(terazWTvIsEmpty)` + fokus na kontenerze
  (`:6052–6093`, `:5581–5593`) — „focus the container, not the item”.
- `FullPageContent` bez keep-alive sekcji (`:4183–4196`) — niewidoczne sekcje kradły fokus.
  Dlatego fixem jest cache danych, nie utrzymywanie kompozycji.
- Wzorzec „focus window” — prawdziwy `FocusRequester` tylko dla `Pair(row, 0)` /
  `effectiveFocusIndex`, reszta atrapy (`:9866–9880`, `:12199`, `:13234`, `:14349`) —
  prealokacja dla wszystkich kolumn testowana i odrzucona (Issue #10).
- `remember(channels, mojeNagraniaShortcuts.size)` (`:6804–6818`); pętla `delay(16)` czekająca
  na `isScrollInProgress` (`:11166–11180`, `:14155–14165`) — celowe „settle”.
- `graphicsLayer` skala w `ContentCard` (`:18913–18920`) — to już optymalizacja.
- Flagi skip-first-fire (`didHomeFocusInitialFire :1452`, `didOdkrywajRefocusInitialFire :5583`,
  `didSliderRefocusInitialFire :16562`, `didKinoRefocusInitialFire :15351`).
- `key(vodContent.id)` wokół `YouTubeTrailerPlayer` (`:19006`); `PlayerView.isFocusable=false`
  + `FOCUS_BLOCK_DESCENDANTS` (`:19642–19646`); `VodDataCache.overlayActive` jako klucz trailera
  (`:17144`); `suppressTrailerAfterOverlayBack` (`:17218`); mapowanie `sliderRowIndex` (`:15269–15296`).
- `produceState` + `KinoPlayGridCache` (`:15125–15205`) — już zoptymalizowane (poza kluczem, 0b.2).
- Trzy warstwy obrony update flow (`UpdateManager.kt:141–165, 194–236`, `UpdateDialog.kt:192–243`,
  `MainActivity.kt:520–532`) — UPDATE_FLOW_PATTERN.md.
- `VodDataCache.initialize` na IO + `assetsVersion` (`VodDataCache.kt:163–213`) — fix ANR na MIBOX.
- `EpgRepository.isCacheExpired` horyzont danych (`:654–670`), okno „dziś+jutro” (`:526–528`).
- `RecordingsRepository` stała lista bez `shuffled()`; `DeviceSessionManager` in-memory;
  `MojeContentCache`: „Wypożyczone”, „Do obejrzenia”, „ZAPLANOWANE” bez cache.
- TextureView zamiast PlayerView/SurfaceView (`DemoVideoView`, `PnVideoView`); `blackCover`;
  `LaunchedEffect(playerRef) { attach }` (`DemoLiveScreen.kt:2424–2431`); `rememberUpdatedState`
  dla `keyHandler` (`:2127`, `DemoLive2Screen.kt:674–678`); `delay(1_500)` + `seekToLiveEdge`
  (`DemoLive2Screen.kt:252–265`), `delay(1_600)` `pendingSeekMs` (`:283–290`); `SeekParameters.EXACT`;
  `STATE_IDLE → prepare()` + watchdog (`DemoLiveScreen.kt:473–496`); BACK wyłącznie przez `BackHandler`.
- `PlayerView` (SurfaceView) w `VodPlayerScreen.kt:425–448` — wyjątek, bo PixelCopy.
- `diskLru` bez `recycle()` (`FrameCaptureManager.kt:48–51`).
- `MainActivity.kt:361` pusty `BackHandler` w `TvRoot` (dwufazowy BACK boxa); `movableContentOf`
  TopMenu pod overlayami (`:666–737`); HOME zrywa PIP (`:578–603`); `HomeButtonAccessibilityService`
  jako warstwa zapasowa; polling tokenu w Launcherze (`LauncherActivity.kt:84–95`).
- Delegacja `BackNavigationController`/`EpgNavigationController`/`ZappingBarController`/
  `TimeshiftController` (focus-architect).

---

## 8. Proponowany plan wdrożenia (bezpieczny, etapami)

Zgodnie z regułą projektu: najpierw wersjonowanie, każdy etap = osobne atomowe commity +
build + test na emulatorze Television_1080p (`-no-snapshot`) + tag.

**Etap 0 — zabezpieczenie stanu.** Zacommitować obecne zmiany w `demolive2/` (osobny commit,
to Twoja praca w toku). Tag `v5.20.2` już istnieje? — sprawdzić `git tag | tail`; jeśli nie, dodać.

**Etap 1 — zmiany mechaniczne, zero ryzyka wizualnego (jeden dzień):**
1. `GlobalScope` → `coroutineScope` (2 linie).
2. `derivedStateOf` w `rememberHorizontalEffectiveFocusIndex` + `remember { FocusRequester() }` w itemach.
3. `Modifier.offset { }` w 28 miejscach.
4. `scrollToItem(0)` w pętlach auto-resetu.
5. `.haze` warunkowo / usunięte.
6. Zegar do pełnej minuty.
7. Logi: `:11248`, `:10081`, `onFocused`, `EpgRepository.kt:170/234`, `FrameCaptureManager.kt:300`,
   `EpgDayScreen` pętle, `HomeButtonAccessibilityService`, `GeminiService LogLevel.NONE`.
8. Usługa dostępności: config.
9. `released` flag + `synchronized` w `FrameCaptureManager`; ON_STOP w `DemoLive2Screen`.
10. `update {}` z `YouTubeTrailerPlayer`.
11. Usunięcie `epg.xml`, `epg_backup_old.xml`, `bud_1.jpg`; `CLAUDE.md:227`.
12. Bootstrap inicjalizacji w trzech aktywnościach (0b.1).
13. Klucze cache z `assetsVersion` (0b.2); guard in-flight EPG (0b.4); cache `PaketRepository`.
Test: wejście na każdą zakładkę, LEWO/PRAWO/GÓRA/DÓŁ w MOJE/TELEWIZJA/KINO PLAY/ODKRYWAJ,
powrót z detalu filmu, demolive/demolive2 przewijanie i BACK, HOME na emulatorze.

**Etap 2 — zmiany ze średnim ryzykiem, każda osobno:**
- pasek postępu slidera V2 (`drawBehind` + jawny `isPaused`);
- ExoPlayer leniwy w `CollectionSliderCard`;
- parsowanie JSON kanałów do cache na IO (TELEWIZJA/MOJE/START) i `SearchScreen` z `VodDataCache`;
- tick playera 1 s przy schowanym UI (v1 i v2);
- `stop()` zamiast `pause()` dla barkerów v1; odroczona ekstrakcja w v1;
- `getScaledFrameAtTime`, mniejszy budżet RAM taśmy;
- buildType `boxtest` i test A/B na boxie.

**Etap 3 — strukturalne (osobna sesja, z pattern-docem przed zmianą):**
- okno wierszy ±2–3 w layoutach sekcji (2.4 / 3.1);
- usunięcie martwego kodu (slidery V1/V3, `SliderMiniatureCard`, ElevenLabs, utils/KeyEvent*,
  components/Unified*, backupy w katalogu głównym);
- R8 na release (po regułach dla Gson), `material-icons-core` zamiast `extended`, jetifier off.
