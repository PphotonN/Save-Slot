# Save Slot — native Android client

A ground-up Kotlin/Compose rewrite of the original WebView prototype (removed; see git history). Same product: a game
research, collection and notes app built around a tactile 3D cartridge-and-slot interface, driven by
public data sources that need no personal API keys.

## Build

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleDebug          # development build, test-signed
./gradlew :app:assembleRelease        # R8-minified, ~1.9 MB
./gradlew :app:testDebugUnitTest      # unit tests
```

Requires JDK 17–21 (Gradle 8.14 does not run on JDK 25), compileSdk 36, minSdk 26. The release build is signed with the repository's
bundled development key (`../signing/save-slot-test.keystore`) — it is not a production
release-signing setup.

On Windows (PowerShell), point Gradle at a JDK 21 and the SDK, or put `sdk.dir` in
`local.properties`:

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.jdks\jdk-21.0.13.1+2"
$env:ANDROID_HOME = "$env:USERPROFILE\Android\Sdk"
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

If you build from WSL against a Windows drive, pass
`--project-cache-dir=$HOME/.cache/save-slot-gradle`; DrvFs cannot provide the file locks Gradle's
project cache needs.

## Architecture

Single Gradle module, layered by package. Dependencies point inward only: `ui` → `domain` ← `data`.

```
core/        text normalisation, title matching, HTTP+JSON plumbing
domain/      models, the discovery session
data/
  local/     Room database, DAOs, JSON payload (de)serialisation
  remote/    Wikidata, Wikipedia, Commons, and the eight artwork providers
  repository/ Game, Library, Taxonomy, Settings
render/      model loading, GLES2 program, slot scene, off-screen card previews
ui/          Compose theme, components, screens, view models, navigation
system/      haptics
di/          AppContainer — the whole dependency graph
```

**Presentation.** MVVM with unidirectional data flow: view models expose immutable state through
`StateFlow`, screens are functions of that state, and events go back as method calls. Type-safe
navigation routes via `kotlinx.serialization`.

**Dependency injection** is a hand-written `AppContainer`. Everything is constructor-injected and
lazily built, so one file describes the wiring and tests substitute fakes directly — a generated
graph would add a build step without buying much for a tree this shallow.

**Persistence** is Room. Game facts are stored as one JSON column per row because they are a
document always read whole, so new upstream fields do not force a migration; the columns that are
queried or sorted on (status, ownership, timestamps) are real columns. Settings live in DataStore.

**Networking** is OkHttp with `kotlinx.serialization`, parsed as `JsonElement` rather than into
strict classes: these are loosely typed MediaWiki and storefront endpoints whose response shapes
vary per entity. Each call takes its own timeout because the artwork providers race each other.

## The parts worth knowing about

**Artwork resolution** is the app's hard problem, and most of the data layer exists to serve it.
Eight sources are grouped into tiers; within a tier they run concurrently and the first acceptable
answer in tier order wins, so the release-accurate sources (the Libretro ROM archive, storefronts)
are consulted before wiki search, without serialising everything. A provider that fails twice in a
row is benched for a while so one dead host cannot cost every later lookup its full timeout.
Candidates are then filtered on aspect ratio — portrait is packaging, landscape is a screenshot —
and on filename heuristics that reject rating badges, logos, and artwork belonging to a *different*
platform release of the same game.

The dominant failure mode is matching the wrong entry in a series, so instalment numbers are
checked before any scoring: Roman numerals are normalised, and release years and hardware model
numbers ("Nintendo 64") are excluded so they do not read as sequels. Two strictnesses exist —
search results must name the game, whereas images embedded in an article need only not *contradict*
it, since the article is already about the right game.

Negative results are cached with a timestamp rather than permanently: an artwork miss is usually a
slow provider, not a genuine absence, so the chain retries after 90 seconds.

**3D rendering** uses GLES2 directly. The slot is a `GLSurfaceView` drawn on demand — it is idle
whenever nothing is animating, which is most of the time. Game cards do *not* each get a GL surface;
a single hidden pbuffer context renders each cover into a cached bitmap once, so a rail of
cartridges costs no more to scroll than a list of photos while still showing real geometry.

**Haptics** address the vibrator directly instead of going through a JavaScript bridge, using
composition primitives where the hardware has them (`CLICK` then `TICK` reads as a mechanical catch
engaging) and stepping down to waveforms and a plain duration on simpler devices.

## Differences from the WebView prototype

Behaviour is preserved, with these deliberate corrections:

- Article-embedded images are no longer required to repeat a numbered game's instalment digit in
  their filename, which had been discarding most valid screenshots for titles like *Silent Hill 2*.
- Libretro filename guesses now use the real No-Intro convention, moving a leading article before
  the subtitle (`Legend of Zelda, The - Ocarina of Time`) rather than appending it to the whole
  string, where it never matched a file.
- Vendor-prefixed platform names ("Sony PlayStation 2", "Microsoft Xbox 360") fold onto the same
  canonical platform, so a game's platform list no longer splits in two.
- Better artwork arriving after a game opens swaps the cartridge label instead of replaying the
  insert animation.

## Fixes since the first native build

- **Builds on a clean SDK.** `compileSdk 37` with AGP 8.13 looked for a platform named `android-37`,
  which current SDKs ship as `android-37.0`; the dependency set is pinned to API 36, so the app now
  compiles and targets 36.
- **Cancellation is honoured.** `runCatching` around suspending calls also caught
  `CancellationException`, so a cancelled discovery load went on to append to the selection that
  replaced it, and searches kept running after the query was cleared. Suspending code now uses
  `suspendRunCatching`, which rethrows only when the caller itself was cancelled — a request timeout
  is still an ordinary failure.
- **Search returned 3 games for titles on the discovery list.** Discovery looks seed titles up with
  a limit of 3 and that result was cached under the bare query, so a real search for "Silent Hill"
  got the same 3. The query cache key now includes the limit.
- **Wrong box art from storefronts.** Steam and GOG accepted any product whose name *contained* the
  title (16 points sufficed), putting *Silent Hill f* art on *Silent Hill*. A listing must now name
  the whole title, with only edition words ("Remastered", "GOTY") extra. Stored artwork chosen under
  the old rules is forgotten once on upgrade; collection, notes and ratings are kept.
- **Wikidata `mul` labels.** Many entities now carry their name only as a language-neutral `mul`
  label (the original PlayStation has no `en` label), so platforms silently vanished from games.
- **Game series are not games.** `GAME_CLASSES` contained "video game series" and a mistyped id
  (a Wikimedia category); franchises no longer appear as results.
- **Cached games are merged, not overwritten.** A search hit used to replace the stored record,
  losing resolved artwork, the chosen platform and the full description.
- **Collected games always open.** The detail screen read only the trimmed, clearable cache; it
  now falls back to the collection and history snapshots, which are also kept up to date as better
  artwork and descriptions arrive.
- **Full description on the detail page** for games first seen on the rail (rails fetch 700 chars).
- **Discovery shows games as they are found** instead of after the whole batch; reaching the end of
  the rail mid-load no longer stalls pagination; a refresh stops the previous selection's lookups.
- **Slot:** a late cover can no longer re-seat a cartridge that was just ejected; the view model no
  longer holds the activity (leaked on rotation).
- **Layout:** the app is portrait-only; light status-bar icons regardless of the system theme; the
  stage compacts while the keyboard is open and on short windows (split screen, and large screens
  where Android 16 ignores the orientation lock).

## Second pass: research, backlog and the physical slot

Research data:
- **Trailers.** Steam store trailers stream in the app (Media3, HLS/DASH); YouTube videos Wikidata
  links to a game (P1651) open in YouTube, and a YouTube search is always offered. Video is never
  cached: no cache data source is configured and the player is released with its dialog.
- **Descriptions.** The game page fetches the whole Wikipedia lead (not 1800 chars cut with "..."),
  keeps paragraphs, prefers Ukrainian unless the article is a stub, and falls back to the Steam store
  description. Descriptions cached truncated are fetched again.
- **On-device translation.** English descriptions get "Перекласти українською" (ML Kit, offline
  after a one-time ~30 MB model download; text never leaves the phone). The translation is stored
  with the game and is dropped automatically if the description changes.
- **Screenshots.** Steam screenshots are requested with `filters=screenshots` (the full app card
  timed out on mobile networks), the gallery no longer skips a source that is cooling down, and the
  game page gives sources 1.75× the rail's timeouts.
- **Offline backlog.** Covers and screenshots of kept games (collected or annotated) are copied to
  `files/artwork-vault`, outside the evictable cache, and served by a Coil interceptor; the vault
  follows the library and drops files no kept game uses. The browsing cache grew to 256 MB.
- The genre tags for LGBT characters are not shown.

Backlog:
- **Collection as shelves** grouped by status (playing, replaying, backlog, paused, completed,
  100%, dropped) with a summary line; filters narrow the shelves.
- **Notes outlive the collection.** Removing a game keeps its notes (the row stays as notes-only,
  `inCollection = false`, Room auto-migration 1→2); adding a note no longer adds the game to the
  collection; deleting a note asks first.
- The rating field accepts "7.", "7,5"; unsaved edits are no longer reset when a note is added.
- The search tab keeps its query and results across Back.

The slot:
- **Lighting and materials** rewritten as physically based shading in linear light: GGX specular,
  Fresnel, warm key / cool fill / rim point lights with falloff, an analytic studio environment with
  a softbox the glossy plastic reflects, gold contacts as real metal, a laminated label with its own
  clear-coat highlight, ACES tone mapping. Cached cartridge renders are invalidated (render v5).
- **Pull to eject:** drag the cartridge up against a rubber-band resistance; past the detent (haptic
  tick) letting go ejects it, earlier it springs back into the slot. A tap nudges it; TalkBack keeps
  an "eject" action. Leaving a game page by any route ejects the cartridge.
- **Sounds:** synthesised slide, latch and spring-eject (`res/raw`), switchable in settings and
  silent when the phone is on silent or vibrate.
- The stage is slim on tabs while the slot is empty, and folds while a game page is scrolled.
- Release builds ship arm64-v8a only (the translator adds ~16 MB of native code per ABI).

The WebView prototype was removed from the repository.

## Third pass: polish

- **The game page edits in place.** Shelf status is one tap on a chip, and rating (a slider in half
  points), format, "played on" and ownership save the moment they change: no Save button, nothing
  to lose by leaving. `LibraryRepository.editEntry` serialises the edits and reads the row afresh
  each time, so two quick taps never overwrite each other.
- **Screenshots open full screen**, with swiping between them and pinch or double-tap zoom.
- **Empty facts are hidden** on the dossier instead of showing a row of dashes.
- **The cartridge is larger in the slot**: the camera is framed closer (28.5° instead of 34°) and
  the stage is taller, so the label reads at a glance.
- **Recent searches.** The empty search tab offers the last eight searches that were submitted
  or led to a game; typing alone records nothing.
- **Search finds words anywhere in a title.** Alongside the prefix search, a full-text search
  over video games only (`haswbstatement:P31=…`) runs, and its order lifts well-known games among
  equally matching titles. "zelda" now finds Breath of the Wild, not just games named "Zelda…".
- **Many more covers.** Wikipedia's `pageimages` returns only free images unless asked for
  `pilicense=any`, and almost every game cover on English Wikipedia is non-free. Media rules
  version 3 forgets cached "no cover" verdicts so those games are looked up again.
- Settings show how much space the offline artwork takes; card titles always take two lines, so
  the year lines sit level across a row and a shelf.

## Fourth pass: redesign

- **Visual language.** Near-black studio palette with an amber "power LED" accent, three OFL fonts
  bundled in `res/font` (Unbounded for display, Manrope for text, JetBrains Mono for printed labels;
  variable, subset to Latin + Cyrillic). Tabs float under a transparent status bar with a soft scrim;
  navigation is a floating plastic dock whose current tab is lit by an LED strip.
- **3D cartridges everywhere.** Every card is an offscreen GL render of the real cartridge model at a
  three-quarter angle (MSAA, cached on disk, `CartridgeDiskCache.RENDER_VERSION = 6`). Cards press in
  with a spring tilt and rise onto the rail when their render lands; while it renders, a breathing
  silhouette holds the place.
- **Slot.** `GLTextureView` replaces `GLSurfaceView`: the scene renders into a TextureView on its own
  EGL thread (MSAA 4x, on-demand), so the stage can be clipped, scaled and folded like any view. On
  opening a game the cartridge slides in and the camera zooms until it nearly fills the screen width,
  with the whole label in frame. Scrolling the page folds the stage to a strip; scrolling back up
  unfolds it. Back ejects the cartridge first, then closes the page.
- **Faster first screen.** The home picks are written to `discover-snapshot.jsonl` and shown at once on
  the next launch while fresh picks load behind them. Covers are decoded at the size they are drawn
  (512 px for cards, 1024 px for the slot label). If a cover is not on disk within 600 ms the cartridge
  goes in with the placeholder label and is relabelled when the cover arrives.
- **Content.** Home: library stats, "playing now", a backlog pick with "insert" and "another", the
  picks rail and recently opened games. Game page: platform and developer eyebrow, status and rating
  badges, clickable genres and dossier names (search for them), expandable description, research links
  (Wikipedia uk/en, Steam, HowLongToBeat, PCGamingWiki, YouTube, Wikidata). Search: series ideas and
  genre chips when idle. Collection: per-shelf counts, average rating, rating or year under each
  cartridge, a "find a game" button when empty.

## Fifth pass: slot, materials, artwork accuracy

- **Slot framing.** The close-up now holds the cartridge at about three-quarters of the screen width,
  seated in the slot (`CLOSE_FRAME_*`, `STAGE_ASPECT = 0.84`). The stage runs up under the status bar
  to the screen edge; the projection is squeezed into the part below it (`topInsetFraction`), and
  folding pivots on that line.
- **No more flicker.** Clip planes hug the scene (near = 0.45 × distance) and the EGL configs ask for
  24-bit depth first: with near = 1 and 16-bit depth, surfaces in the slot's throat z-fought with the
  plastic in front of them during the insert.
- **Idle motion.** A seated cartridge no longer floats on its own; the whole console turns slowly as
  on a display stand, and stops (and stops rendering) once the stage is folded under the page.
- **Materials.** Plastic gets a fine EDM stipple (bumped normal and roughness) and slow finish drift.
  The label is a printed sticker: paper-white border, ink limited to print gamut, paper fibre,
  rubbed edges, a hairline shadow at its edge and an orange-peel laminate. `uDetail` scales the
  micro-detail down for small card renders.
- **Label layout.** `LabelArt` fits covers to the label's 0.745 proportions: close shapes are trimmed,
  square (PlayStation, PC jewel case) and landscape (SNES, N64) boxes are shown whole over a blurred
  enlargement of themselves, instead of being stretched.
- **Cards.** Rendered face on; they lean with their list's scroll velocity and swing back on an
  under-damped spring (`CartridgeSway`), with a sheen crossing the face.
- **Artwork accuracy.** Commons category files must name the game and no other instalment; photos of
  shelves, file-format examples and wordmarks are filtered out. Wikipedia lead images may be near
  square. New source: lead images of the game's article in ten other Wikipedias via sitelinks.
  Article screenshots rank above Commons. Soundtracks, films, books and similar are no longer
  treated as games. `MEDIA_RULES_VERSION = 4` forgets artwork resolved under the old rules.
- **Smoothness.** Repository search, enrichment and media resolution run on `Dispatchers.Default`
  (they ran regex matching on the main thread); fonts are preloaded off the main thread; the release
  APK carries `profileinstaller`, so library baseline profiles are compiled on a sideloaded install.

## Sixth pass: smoothness

- **Detail page.** The stage lies over the list; the list's first item is a hole of the stage's
  full height, and scrolling it away is what folds the stage. Only the stage re-lays-out while
  folding (before, every fold step re-measured the whole page). Folded, the stage is just a bar with
  Back and, once the hero has scrolled under it, the game's title. A fold left halfway settles to
  the nearer end. The backdrop is laid out at full height so its shaders are built once.
- **Idle turn at 30 fps.** When only the display-stand turn is moving, the GL thread draws every
  33 ms (`requestRenderDelayed`), halving GPU work on a page left open.
- **Cards.** A cartridge already in memory is shown in the card's first frame, without the fade
  and pop (scrolling back no longer replays them); `ImageBitmap` wrappers are reused so a re-read
  is equal to what is shown. Decoded and rendered cartridges call `prepareToDraw()` so the GPU
  upload happens before the first frame that needs it. Only silhouettes that are waiting on a search
  run an infinite animation. Lazy items have `contentType`. The `cartridge-gl` thread runs at
  background priority.
- `<profileable android:shell="true"/>` lets `am profile` sample the release build.

## Seventh pass: the new cartridge model

- **Model.** `source-assets/cartridge 2.fbx` replaces the first export. `tools/fbx_extract.py` now
  writes straight to `app/src/main/assets/cartridge-slot-model.json` (run it from the repository
  root with no arguments; an optional third argument sets the crease angle, default 50°).
- **Smooth shading.** Normals are rebuilt on export instead of taken from the FBX: each corner
  averages the faces around it that lie within the crease angle, weighted by area and corner angle.
  Flat faces stay flat to their edges and bevels and chamfers shade as one continuous curve, so the
  faceted stripes of the old export are gone. Sharper creases (90° corners) stay crisp.
- **Hierarchy.** The contacts are a separate object parented to the cartridge, so an object's role
  now comes from its top-level parent (the hierarchy with the `boxart` label is the cartridge). They
  move with it when it is ejected.
- **Label.** The label is now exactly 3:4 (75 × 100 mm), and the label layout and sticker edge wear
  follow it. Card previews are re-rendered once (`RENDER_VERSION` 8).

## Eighth pass: the right box on the label

- **Bundled archive index.** `assets/libretro-index.bin` lists the box art and screenshots the
  Libretro archive has for 37 systems (names only, 1 MB; rebuild with
  `python tools/build_libretro_index.py`). The app used to fetch these listings from GitHub at run
  time: megabytes each, 60 requests an hour, so a search with a platform filter timed out and showed
  other systems' covers. A lookup is now local plus one image request.
- **Matching** (`LibretroIndex`): full name first, then only safe looser readings; when several
  games could fit, no box rather than a wrong one. Western first prints come before Japanese ones.
- **Platform filter.** Search results are shown as their release on the chosen platform.
- **No more non-covers.** Unverified images are never shown, box art is not taken from Commons
  searches, and a Commons image must be named as a cover. Shelf and history games without a cover are
  looked up in the background after launch.
- **Label layout** (`LabelArt`): covers fill the label at any proportions; plain margins, platform
  spines (Game Boy, GBA, DS, N64) and banners (PS2, GameCube, SNES) are found by shape and cut off.

## Tests

`./gradlew :app:testDebugUnitTest` covers the pure logic that is most likely to regress silently:
title and instalment matching, platform canonicalisation, artwork filename heuristics, title repair,
and Libretro archive-name matching.
