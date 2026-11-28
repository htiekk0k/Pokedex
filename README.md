# Pokédex (personal Android app)

A fan-made Pokédex for Android: search, voice search, scan card names with the camera, look up Pokémon from Google Lens / Circle to Search, read entries aloud, and view stats, learnsets, evolutions and Smogon sets under the rules of any generation (I–IX).

## Get the APK

Every push to `main` builds the app on GitHub Actions and publishes it under **Releases**.
On your phone open this repository → **Releases** → latest build → tap **Pokedex.apk** → install
(allow "install unknown apps" for your browser the first time). New builds install over the old one and keep your saved data.

After that, update from inside the app: **Settings → App updates → Check for updates** (it also checks once a day and shows a banner).

## How it finds Pokémon (no AI service needed)

- **Search** by name or number, filter by type.
- **Say it**: phone speech recognition.
- **Share a screenshot** to the app: on-device text recognition (ML Kit) reads the Pokémon name written on it.
- **Identify with Lens**: take or pick a photo, it opens in Google Lens; copy the name and come back (or select it → **Pokédex**).

## Data sources

- [PokéAPI](https://pokeapi.co): Pokédex entries, stats, abilities, learnsets, evolution chains (with per-generation history).
- [Pokémon Showdown](https://play.pokemonshowdown.com) data: species list, forms, move details.
- [data.pkmn.cc](https://data.pkmn.cc): Smogon University sets (copyright Smogon and its contributors; personal use).

Everything you open is cached on the phone and works offline afterwards.

## Documentation

See [`docs/`](docs/README.md): Software Requirements Specification, use case, activity, sequence, state and component diagrams.

## Project layout

- `app/src/main/java/.../MainActivity.java`: Android shell (WebView, text-to-speech, voice, camera + OCR, share intents)
- `app/src/main/java/.../NetCache.java`: download + offline cache
- `app/src/main/assets/www/`: the app's screens (HTML/CSS/JS)
- `.github/workflows/build.yml`: builds and releases the APK
- `docs/`: SRS and UML diagrams

## Signing

Releases are signed with a private key. Only an encrypted copy is in the repo (`app/signing/release.keystore.enc`); GitHub Actions unlocks it with the `SIGNING_PASSWORD` secret (Settings → Secrets and variables → Actions). Every build is checked to be signed with that key, and its SHA-256 is published next to the APK so the in-app updater can verify the download.

## Tests

`tests/` holds screen tests (Playwright, with sample data in `tests/fixtures`) and data tests; `app/src/test/` holds JUnit tests for the on-disk cache. GitHub Actions runs them all before every build. To run the screen tests locally: `cd tests && npm install && npx playwright install chromium && npm test`.

Pokémon and related names are trademarks of Nintendo, Creatures Inc. and GAME FREAK inc. This project is not affiliated with them.
