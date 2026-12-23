# Save Slot

Save Slot is an Android app for researching, collecting and keeping notes on video games, built
around a tactile 3D cartridge-and-slot interface. It uses public data sources that need no personal
API keys: Wikidata, Wikipedia, Wikimedia Commons, the Libretro thumbnail archive, Steam, GOG, VNDB
and PCGamingWiki.

## Capabilities

- Ukrainian, portrait-only interface.
- Discovery rail, search by title, and filters by platform, genre and year range.
- Game pages with description, platforms, release year, genres, developers, publishers and series.
- Platform-specific box art and screenshots, resolved across several sources with fallbacks.
- Personal collection with play status, format, rating and ownership; notes that outlive removal
  from the collection.
- A 3D slot the game's cartridge is inserted into while its page is open, with haptic feedback.
- Offline use of everything already fetched: descriptions, covers and screenshots are cached.

## Project structure

- `android/` — the app (Kotlin, Jetpack Compose, Room, OkHttp, Coil, OpenGL ES 2). Build and
  architecture notes are in [`android/README.md`](android/README.md).
- `source-assets/` — the original FBX cartridge model and reference renders.
- `tools/` — scripts that extract geometry from the FBX and rebuild the bundled box-art index.
- `signing/` — the development keystore used for debug and release builds. It is a test key, not
  a production signing setup.

The first prototype was a WebView app; it was replaced by the native client and removed. It remains
in the git history.
