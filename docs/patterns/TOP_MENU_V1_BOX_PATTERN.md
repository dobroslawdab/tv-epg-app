# Top menu: wersja 1 wg Figmy BOX (2026-12-10)

Menu główne zostaje na **wersji 1** (`MENU_VARIANTS[0]`, `FocusType.FLOATING_INDICATOR`).
Przełączanie klawiszem „4” jest wyłączone (klawisz konsumowany, zapisany w prefs wariant ignorowany).
Kod wariantów 2–4 został w pliku, ale nie da się ich włączyć z pilota.

Wygląd przeniesiony 1:1 z `~/BOX_strona_glowna` (`ui/topmenu/TopMenu.kt`), Figma
`V8SEPANRvdB8sTO1hDmm1d`, komponent „🟡 Top menu” (instancja 5074:14117).

| Element | Było | Jest (Figma BOX) |
|---|---|---|
| Pasek | rozciągnięty między marginesami 54/60, tło #3C2A54, elevation 8 | 1700×112, wyśrodkowany z zegarem (gap 16), tło #EEEEEE 10 %, cień 20/40 blur 40 czarny 20 % (rysowany tylko poza paskiem) |
| Odstęp między przyciskami | 20 | 24 |
| Fokus | ring 4 px aqua | ring 8 px aqua na zewnątrz (profil: do środka, Figma 3756:64527) |
| Selected (fokus w treści) | ring biały | ring 4 px #EEEEEE 80 % |
| Podpisy pod fokusem | aqua, 15 px pod, tylko profil/Konto/Ustawienia | #EEEEEE Manrope Medium 24/32, 28 px pod; także Szukaj i „Zarządzaj punktami”/„Zarządzaj pakietami”; „Ustawienia systemowe” |
| Profil | tło czarne 40 %, „P” Bold 36 biały | tło #EEEEEE 20 %, „P” Manrope Medium 48 w kolorze profile-5 #E2AE29 |
| Ikony | Material Search/Person/Settings (32) | wektory z Figmy `box_ic_search/account/settings` 48 |
| Zegar | Bold 32 | pole 84×40, Manrope Bold 32/48 +2 % |
| Poświata | brak (wyłączona) | elipsa aqua 30 % → 0 nad paskiem, jak `_Gradient_glow` w BOX |

Świadomie bez zmian: kolejność zakładek (w Figmie BOX: Start, Telewizja, Moje, KINO PLAY…;
u nas Start, Moje, Telewizja, Kino Play…) i podpisy zakładek — zmiana kolejności rusza
pozycje w `MenuPositions` i nawigację sekcji.

Punkt przywracania: tag `v5.22.0-pre-menu-v1`.
