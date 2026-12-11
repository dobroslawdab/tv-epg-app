# Zakładka MOJE wg Figmy BOX (9001:50200)

Figma: `0cGF7np5FFB8v6b3F6enoZ` → sekcja „UI” (node 9001:50200), ekrany 00–09.
Punkt przywracania: tag `v5.22.0-pre-moje-figma`.

Układ wierszy = wariant 4 nagrań (już istniał), więc zmiana jest wyłącznie wizualna.
Wariant 4 jest teraz domyślny (`VersionTracker.getNagraniaVersion` → "v4");
dev menu „0” nadal przełącza 1–4.

| Element | Przed | Figma BOX |
|---|---|---|
| Wiersz w fokusie | Y 360 | Y 280 (`MOJE_FIXED_FOCUS_Y` 260 + padding 20) |
| Rozstaw wierszy | 256 | 232 (208 + 24); nagłówek 104 |
| Kafel kategorii | 240×216, bez tła, ring 6 px w środku, kanciasty | 240×208, tło #00000033, radius 12, ikona 48, aqua ring 8 px NA ZEWNĄTRZ |
| X kafla / treści | 80 / 380 | 98 / 418 |
| Nagłówek „Moje nagrania” | Medium 32, x 120 | Manrope Bold 32/48, x 98, pt 24 |
| content_card | numer 1 px / 20, logo 64 | numer 2 px #EEEEEE66 / Medium 24 / h 40, logo 80, tytuł 1 linia od x 96 |
| channel_list_card | tło 10% czerni, odstęp 12 | tło #00000099, odstęp 20 |
| Zarządzaj + panel | x 400, odstęp 40, panel #1A0C2C r 32 | x 418, szer. 1320, odstęp 20, panel #00000033 r 12 |
| Bannery pustych list | x 380 → 80 od prawej | x 418, 1320×208, teksty z kropką, „KINIE PLAY” |
| Pakiet | grafika logo | „Optymalny” Manrope Bold 48 na #00000033 |
| Etykiety | SERIE / ZAPLANOWANE | Serie / Zaplanowane (klucze wierszy bez zmian) |

## Czcionka Manrope — naprawa
`res/font/manrope_*.ttf` były stronami HTML (zepsute pobranie), więc `ManropeFamily`
spadała na Roboto w całej apce (menu, wyszukiwarka, klawiatura). Podmienione na
prawdziwe pliki z BOX_strona_glowna. Cała zakładka MOJE dostaje Manrope przez
`LocalTextStyle` w `MojeChannelRowsLayout`.

## Czego Figma nie pokazuje (zostało jak było)
Fokus na treści (powiększenie miniatury, opis nad wierszem), plakaty „Wypożyczone”
gdy są wypożyczenia (wtedy wiersz ma dawną wysokość pionową).
