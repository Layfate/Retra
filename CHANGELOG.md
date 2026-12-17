## Retra v1.5.2 — HD for Game Boy and GBA, Save game in the menu

- **HD is the default for Game Boy and GBA**: a new HD shader (Settings > Display > Shader) draws every game pixel crisp at the screen's full resolution, all the same size, and blends only the one-screen-pixel seam between them. No uneven pixels, no shimmer while scrolling, no blur and nothing redrawn. It is light on the GPU and looks the same with Smooth pixels on or off. If you already picked a shader (or Off), your choice stays. DS games keep their own picture.
- **Save game in the in-game menu**: the two buttons at the bottom are now Save game (saves to the Quick slot at once) and Close game. Reset game moved into the menu list under System, still with its confirmation.
- **Play / Resume label fixed**: after adding the missing ROM with "Add ROM to Play", or importing saves, the game page now shows Play or Resume right away instead of after restarting Retra.
- **Smoother D-pad highlight**: a pressed direction glows brightest at the arm's tip and fades toward the centre, and fades out softly when you let go. Presses still register instantly.
- **Cleaner A/B and X/Y**: the inner ring is gone, so each face button is a single circle.

## Retra v1.5.1 — DSperate by default, saves that follow you between DS cores

- **DSperate is now the default DS core**: Settings > Nintendo DS > Emulator "Automatic" picks DSperate, whose game speed is the most accurate, and uses melonDS only on phones DSperate cannot run on. melonDS stays available for HD 3D.
- **Switching DS cores no longer restarts your game**: both cores always shared the same battery save (.sav), but a save state (resume, quick save, slots) only loads on the core that made it, so after switching cores a resumed game started over from the title screen. Now a game whose resume state or chosen slot was made by the other core opens on that core, and a message says so, so you continue exactly where you were.
- **Moving a game to the chosen core**: save in the game, then Reset. The game restarts on the chosen core (DSperate by default) from the same .sav; its next resume state is that core's.
- **Automatic HD for melonDS**: the new default renderer picks 2×, 3× or 4× from the phone's screen resolution and memory (native 1× on low-memory phones). 4×, 3×, 2× and native 1× can still be chosen per game. DSperate always draws at the DS's own resolution.
- **Smooth pixels is on by default** (Settings > Display). If you turned it off yourself, it stays off.
- **New D-pad**: a see-through dark cross with rounded arm ends, a soft light edge and a white line on each arm. The pressed highlight is clean: the drop shadow that showed through the see-through body as a dark smudge is gone, and pressed arms light up with their line brightened.

## Retra v1.5.0 — Exact DS Speed Mode and smoother DS frame pacing

- **New Speed Mode steps**: 0.25×, 0.5×, 1×, 1.5×, 2×, 3×, 4×, 8× and 16× (0.2× is now 0.25×). Speeds such as 0.25× and 1.5× are labelled exactly instead of rounded.
- **DS speeds follow the display**: on 60 and 120 Hz screens, slow motion and fast-forward now start every frame on a display refresh, as 1× already did, using a fixed whole-number schedule (1.5× runs 1 then 2 frames per refresh, 0.25× one frame every 4). Pictures arrive evenly instead of drifting against the screen, and the speed never drifts over time. Every frame still runs its CPUs, timers, sound and input in full; frames that are not shown only skip drawing.
- **Falls back when the phone can't keep up**: if the phone cannot hold the chosen speed, or a refresh's frames do not finish with time left for the GPU, Speed Mode runs on its wall-clock timing for that speed, as before. Changing speed resynchronizes the timing at once. 90 Hz screens and 1× are unchanged.
- **Measured speed**: the in-game menu and the DS Performance overlay show the speed the game really reaches at every setting, not the one selected.
- **Exact audio at every speed**: 1.5× and 3× audio used to run at 2× and 4×, and 0.25× was stretched 5 times; audio now matches the game's speed exactly. Fast-forward audio still never slows the game.
- **DS rewind holds the full 15 seconds** (before, often only 5) and each snapshot is smaller and quicker: only the DS's real RAM is stored, written straight into recycled buffers, and rewinding with CPU boost on restores the machine exactly.
- **Fewer DS frame spikes**: saving a rewind snapshot no longer resets the JIT or the clock with CPU boost on, and melonDS's 3D thread runs at a higher priority inside Android's performance session.
- New tools: `tools/ds-host-bench` (DS frame, rewind and per-speed benchmarks on a PC) and `tools/ds-speed-sim` (Speed Mode pacing on a simulated 60/90/120 Hz screen).

## Retra v1.4.1 — Browse UI fixes

- **Game details page fixed**: the developer, publisher, status and platform icons and the Add to library, Import ROM, Download and Play buttons were drawn as huge black shapes; they are small line icons again, and Play has a filled triangle.
- **Information list readable again**: each row shows a small label above its value (Source, Developer, File…) instead of running them together, and the Website row has an arrow.
- **Source page header**: Search, grid/list view and the menu sit in one rounded pill on the right, like the Library header, instead of stacking down the side; long source names are shortened with "…".

## Retra v1.4.0 — New Retra interface and on-screen controller

- **New look**: warm light and dark themes (Settings > Appearance: Light, Dark or System), rounded cards, Lucide icons and a floating bar with Library, History and Browse, and Settings beside it. The Mihon-style pages, theme presets and the "RC" avatar are gone.
- **One Settings page**: everything on a single searchable page, grouped as Appearance, On-screen controls, Gameplay, Display, Sound, Nintendo DS (melonDS), Game Boy and GBA (mGBA), Library, Backup and storage, and About.
- **New on-screen controller**, after PokeDaisy's: one surface handles every finger, so the D-pad, buttons and the DS touch screen never interfere; a finger can slide from A to B; a touch that misses the buttons goes to the DS touch screen. Settings for layout (Classic, Beside the game, Compact, Thumb rest, Left-handed), button style (Glass, Solid, Outline), size, opacity, fade when idle, 8-way D-pad and extra buttons (Speed, Quick save, Quick load, Screenshot).
- **Edit layout on the game screen**: from the in-game menu, drag buttons to move them, drag the dot or pinch to resize, hide the ones you do not use, then Done. Portrait and landscape, and DS and Game Boy/GBA, keep their own layouts. The old Screen Editor is gone.
- **Screen size** setting: Fit, Compact or Fill the screen.
- **A/B (and X/Y on the DS) move as one group** in Edit layout: they keep their formation and move, resize and hide together. All face buttons are one size, and the D-pad and face buttons shrink to fit narrow phones instead of overlapping. In landscape they sit beside the picture when there is room.
- **New D-pad**: one cross with softly rounded corners and a small dimple in the middle; pressed arms light up as one clean shape (no overlapping square on diagonals). Bolder A/B/X/Y/L/R letters, and Lucide icons on Menu, Speed, Quick save, Quick load and Screenshot.
- **Faster, more accurate DS Speed Mode**: only a slice's last frame is drawn, and DS Speed Mode now draws at most 60 frames a second (30 once the phone itself is the limit) instead of up to 120, which left 120 Hz phones far below the selected speed. It also runs at 95% of what the phone can hold instead of 88%.
- **Softer, smoother vibration**: the D-pad tick defaults to 5% (the slider now goes down to 5%), on a gentler scale. Phones with a modern haptic motor play the system's crisp tick instead of a short buzz.
- **New in-game menu**: the game's title, quick tiles for Save, Load, Rewind, Speed, Screenshot and Cheats, icon rows grouped as Nintendo DS, Game and Link, and Reset and Close game at the bottom. Close lid and Blow into microphone are gone from the DS menu.
- **Statistics** reorganized: numbers above their labels, Nintendo DS counted under Systems, and Most played rows laid out properly.
- **Titles** use Source Serif 4 at a regular weight; long game titles wrap instead of running off the screen. Header buttons are all the same size, and In library and Resume are the same width.
- The game page menu has Edit name and Change cover; Change background is gone (backgrounds chosen before still show).
- **DS renderer per game**: in a melonDS game, Settings > Nintendo DS > Renderer for this game picks HD 2× OpenGL (default) or Native 1× software; the choice is kept for that game.
- **DS Performance overlay measures more**: display-present p95/p99 frame intervals, long gaps (hitches) sorted by cause (a rewind capture, an emulated frame over budget, or presentation), and an estimate of input latency from a touch to the first frame that reads it, its GL draw and its display present. `tools/ds-benchmark/ds_benchmark.py` now reads SurfaceFlinger present times of the game surface (gfxinfo stays as a secondary UI number), with warm-up, labelled renderers and scenes, repeats and medians.

## Retra v1.3.5 — Rebuilt Nintendo DS, ROM hack updates that keep your save

- **Rebuilt Nintendo DS backend**, based on PokeDaisy's DS cores (Based on PokeDaisy by Lidor Itzhari - https://pokedaisy.com). The old DS code is gone; emulation, rendering, sound and timing are new:
  - melonDS with PokeDaisy's patches: OpenGL ES 3.2 renderer, the ARM64 JIT with fast memory on by default (turned off by itself where it cannot work), and frames nobody sees (Speed Mode, catch-up) run the full game but skip drawing.
  - HD frames go straight from the DS core to the screen on the GPU instead of being copied back through the app every frame. Shaders still apply.
  - The sound thread never waits for a DS frame to finish, which removes a cause of stutter and crackle.
  - New lightweight core, **DSperate**, for weaker phones; 32-bit (armeabi-v7a) phones can now play DS games on it. Choose it in Settings > Advanced > Nintendo DS > **DS core** (Automatic, melonDS or DSperate).
  - In-game saves are written in the background in one safe step, and a game closed while saving gets a moment to finish. Loading a state or rewinding keeps your newest in-game save.
  - Save states record which core and game made them, so a mismatched state is refused instead of breaking the game. Save states from older Retra versions still load on melonDS.
- **ROM hack updates keep your save**: adding a newer version of a game already in the library (for example *Pokemon Radical Red v4.1* after *v4.0*) replaces the old version and keeps its save, save states, playtime, favorites, categories and cover. Versions are recognized by name (version tags removed) and the ROM header, so different hacks of the same base game stay separate, and an older version is never put over a newer one. The previous save is copied to Backups first.
- **Importing shows progress**: a card with a spinner appears in the Library while a ROM is copied and checked, so large DS games no longer seem to be missing until they finish.
- **Auto-rotate only in games**: the Home page, Library and Settings stay in portrait; the Screen orientation setting applies while a game (or the Screen Editor) is on screen.
- **DS buttons are one diamond**: in the Screen Editor, A/B and X/Y move, resize, hide and come back together, and in games X/Y always sits beside A/B.
- Credits for melonDS, DSperate and PokeDaisy on the About screens, in `NOTICE` and in `THIRD_PARTY_NOTICES.md`.
- `versionName 1.3.5`, `versionCode 464`.

## Retra v1.3.0 — Smooth, responsive DS with clean sound

- Smoother Nintendo DS on 60 Hz and 120 Hz screens: at normal speed each DS frame now starts on a screen refresh, so every frame stays on screen for exactly the same time. The small hitch about every 6 seconds (the DS's 59.83 fps drifting against a 60 Hz screen) is gone. The game runs 0.29% faster (60 fps), which cannot be seen, and its sound is played 0.29% faster to match. 90 and 144 Hz screens and Speed Mode keep the DS's own clock.
- More responsive controls: on-screen buttons, the D-pad and the DS touch screen receive touches the moment they happen instead of once per screen refresh, and DS frames go to the GPU as soon as they are done instead of waiting for the interface thread. Games should react about one to two refreshes sooner.
- Cleaner DS sound: the playback rate follows how full the audio buffer is (at most ±0.5%, too little to hear), so small timing differences between the DS and the phone no longer empty or overflow the buffer and cause gaps or crackle. After a gap, sound restarts with half the buffer instead of waiting for all of it.
- One high-quality resampler for DS sound at every speed. Speed Mode sound is cleaner, and a new **Speed Mode sound** setting can keep the original pitch while fast-forwarding instead of making it higher.
- Loading a DS state or rewinding no longer causes a burst of catch-up frames or old sound.
- New **Performance overlay** for DS (DS settings): real speed, frame cost, catch-up frames, pacing, audio buffer and gaps, to see what a phone can hold.
- DS controller default at full size: the D-pad and X/Y/A/B at 100%, the menu button centred above them, Select and Start centred at the bottom; landscape puts the menu at the top centre. The shared DS controller layout is reset once so the new default appears; DS screen size and per-game layouts are kept.
- Full screen stays full screen: the status bar and navigation bar are hidden again after rotating, after the in-game menu or a dialog, after the notification shade or recents, and when coming back from another app. The in-game menu opens without bringing them back.
- `versionName 1.3.0`, `versionCode 463`.

## Retra v1.2.5 — DraStic-style DS controller, HD by default

- New Nintendo DS controller in the style of DraStic: a grey cross D-pad, grey round X, Y, A and B in a diamond (X top, Y left, A right, B bottom), small rectangular Start and Select, and a round menu button. GB, GBC and GBA games keep the Retra controller.
- Portrait DS: the two screens stay at the top, L, Select, Start and R sit in a row right under them, the D-pad and the face buttons below, and the menu button at the bottom centre.
- Landscape DS: L and R in the top corners, the D-pad and the face buttons centred in the side zones. With Large + small, Start/Select and the menu use the empty corners beside the small screen.
- The Screen Editor shows the same DS controller and default positions, and its layout styles keep X/Y/A/B in the diamond. The shared DS controller layout is reset once so the new default appears; DS screen size and per-game layouts are kept.
- DS games always render in HD: 3D at 2× (512×384 per screen) on the GPU. The Native / 2× / 3× / 4× resolution choice is gone from Settings, the Display page and the in-game menu. 2× is sharp on phone screens and leaves headroom for a steady frame rate and clean sound (Auto used to pick 3× on flagships, more than twice the work per frame). Phones without OpenGL ES 3 and low-RAM (Android Go) phones still play at native resolution.
- Steadier DS at normal speed: the DS emulation thread runs at display priority, so a busy phone delays DS frames (and their sound) less often.
- `versionName 1.2.5`, `versionCode 462`.

## Retra v1.2.0 — Clean DS sound, accurate DS Speed Mode, silent buttons

- Nintendo DS sound no longer stops and stutters. The DS sound chip was set up before Android reported its real output clock, so the first DS game after opening Retra mixed at 44.1 kHz into a 48 kHz stream: about 8% of the audio was missing, the buffer ran dry every second or so and playback stopped and restarted (and the pitch was slightly high). The DS now follows the device's output clock.
- Steadier DS at normal speed: a slow frame (a heavy 3D scene, a JIT compile) is no longer dropped. The game catches up by running the next frames without drawing them (at most two in a row), so it keeps real time and its sound stays continuous. DS games also start with a little more audio buffered (64 ms instead of 32 ms) to absorb uneven frames; GB/GBC/GBA keep the low-latency buffer.
- DS fast-forward sound: melonDS's own sound buffer holds only ~43 ms, and a fast-forward batch of several DS frames overwrote part of it before Retra read it, which made Speed Mode crackle. Every frame's sound is now collected as soon as it ends. Fast-forwarded sound is compressed with a band-limited filter instead of a plain average, so sound effects and music stay clean at any speed (folded-back noise is about 85 dB lower than before).
- DS sound is mixed at full 16-bit instead of the original DS's 10-bit truncation, which removes hiss and grit from quiet sounds and fades. The game's mix, pitch and timing are unchanged.
- Accurate DS Speed Mode: a DS frame costs many times a GBA frame, so most phones cannot run DS games at 8× or 16×. DS Speed Mode now runs at the speed you chose when the phone can hold it, and otherwise at the fastest speed the phone holds steadily (never below 1×), measured as you play. Batches stay short so the picture stays smooth and the controls responsive, and the sound is compressed by the speed the game really runs at, so it no longer breaks up. GB/GBC/GBA Speed Mode is unchanged.
- The in-game menu shows the speed a DS game really reaches, for example "Currently 8× · this phone reaches 3.2×".
- Faster DS Speed Mode in HD: with 3× or 4× HD, 3D is drawn at 2× while fast-forwarding and returns to your resolution at normal speed (the picture keeps its size). A fast-forward batch also makes the GPU context current once instead of once per frame.
- On-screen buttons are silent: A, B, X, Y, L, R, Start, Select and the menu buttons no longer play a click sound, and the "Button sounds" setting is gone. The D-pad keeps its vibration tick (without sound); D-pad vibration and its strength stay in Settings → Sound & haptics.
- `versionName 1.2.0`, `versionCode 461`.

## Retra v1.1.3 — Smoother DS, easier resolution, DS rewind and cheat actions

- Smoother Nintendo DS: touching the DS touch screen no longer blocks the interface for up to a frame. Touches are handed to the next emulated frame without waiting on the core, and a tap shorter than one frame still registers.
- Smoother HD DS: the HD frame is read back from the GPU through pixel buffer objects instead of a synchronous `glReadPixels`, so the emulation thread no longer waits for the GPU. Readback stays direct (no added latency); when frames keep running over budget, Retra switches that session to pipelined readback (the previous frame is shown, about 16 ms later, and the GPU never stalls the CPU). Fast-forward always pipelines.
- Faster DS fast-forward: hidden fast-forward frames skip the HD compose and readback; only the frame that is shown is copied out.
- Resolution: a new **Auto (recommended)** choice, now the default, picks 2× HD on most phones, 3× HD on recent flagships (media performance class 13+ with 8 GB RAM) and Native on low-RAM phones. A resolution you already chose is kept. The picker explains every option, and **Nintendo DS resolution** is also in Settings → Display (as well as Advanced and the in-game menu).
- Rewind now works in DS games: a state is captured once a second (up to about 112 MB of RAM), so 5, 10 and 15 second rewinds are available like GB/GBA.
- DS in-game menu: Link remote and Link local are hidden, since link cable emulation is GB/GBC/GBA only.
- DS cheats: Action Replay DS codes paste more easily. A pair written without a space (`94000130FCFF0000`) is accepted and label lines such as `Max money` are skipped; a line mixing a code with other text is still rejected, so half a code is never applied.
- Cheats (GB/GBC/GBA and DS): touch and hold a cheat to **Rename**, **Edit code** or **Delete** it.
- Controller: new filled Quick save (floppy disk), Quick load (open folder) and Fast forward icons from Material Symbols Rounded (Apache-2.0, via Iconify / icones), in the game controls and the Screen Editor.
- `versionName 1.1.3`, `versionCode 460`.

## Retra v1.1.2 — HD Nintendo DS

- Nintendo DS in HD: 3D is drawn on the GPU at 2×, 3× or 4× the DS resolution (512×384 up to 1024×768 per screen) instead of the original 256×192, so 3D games look sharp on modern screens. The default is 2× HD. Choose it in Settings → Advanced → Nintendo DS → Resolution, or from the in-game menu (Resolution), which switches while you play. "Native" keeps the original software renderer.
- Smoother DS gameplay: in HD the 3D work moves from the CPU to the GPU, so DS games hold full speed more easily on the same 60/120 Hz presentation as GB/GBA.
- HD runs melonDS's own OpenGL renderer on OpenGL ES 3 through a small compatibility layer; melonDS's sources stay unmodified. It needs OpenGL ES 3.2 (or `GL_EXT_draw_buffers_indexed`); other phones keep playing at native resolution and the in-game Resolution menu says so. In the Large + small layout 3× and 4× run at 2×, because that frame is three screens wide.
- Threaded 3D now applies to the Native resolution only.
- CI compiles every translated DS shader as GLSL ES 3.00 with glslang (`tools/ds-gles-shaders/check.sh`).
- `versionName 1.1.2`, `versionCode 459`.

## Retra v1.1.1 — Gentler haptics default and clearer DS cheats

- Controller haptics: the default D-pad vibration strength is now 30% (was 75% in v1.1.0). A strength you already set in Settings → Sound & haptics is kept.
- Cheats: in a Nintendo DS game the cheat type reads "Action Replay DS" instead of offering the GB/GBA formats (GameShark, Code Breaker…), which DS does not use. Tapping it explains the format: pairs of 8-digit hex values per line, for example `94000130 FCFF0000`. DS cheats run on melonDS's Action Replay engine every frame.
- Extension repository: the Roms Games DS catalog no longer hangs the weekly rebuild. Two DS releases share their first 128 id characters, which made unique-id generation loop forever; the DS extensions (PokéHarbor DS, PokeMundo DS, PokéCoders DS, PokéMerald DS, Operation iDroid DS, Roms Games DS) are now published.
- `versionName 1.1.1`, `versionCode 458`.

## Retra v1.1.0 — Nintendo DS, a GBA/DS Screen Editor and stronger haptics

- Nintendo DS: DS games (`.nds`, `.dsi`, `.srl`, or zipped) run on melonDS 1.1 with its JIT on arm64-v8a and x86_64 phones; 32-bit builds report DS as unsupported. Screen layouts per orientation (Stacked, Side by side, One screen, Large + small), Swap screens, screen gap, the touch screen, X/Y buttons, Close lid and Blow into microphone in the in-game menu. Settings → Advanced → Nintendo DS holds layouts, threaded 3D, JIT, fast memory and audio interpolation. melonDS is GPL-3.0; see `THIRD_PARTY_NOTICES.md`.
- Screen Editor: one editor for both systems with a **GBA | DS** switch. The DS has its own saved layout (portrait and landscape), shows both DS screens of the chosen layout, and never falls back to the GBA layout. Opened from a running game, the editor edits that game's system. Layout profiles keep holding the GB/GBC/GBA layout.
- Screen Editor: X and Y move and resize like A/B — as one group, or as separate X and Y buttons once the group is removed. Without a saved position they sit above A/B as before.
- Screen Editor: **Layout styles** applies a Lemuroid-style, DraStic-style, RetroArch-style or the Retra layout in one tap, and **Import RetroArch overlay (.cfg)** reads button positions from RetroArch overlay files (normalized and pixel overlays, `overlay_rect`, portrait/landscape overlays).
- Screen Editor: Grid, Layout styles and the system switch share one toolbar; Add control is grouped into Buttons, Combos & turbo and Shortcuts.
- Controller haptics: D-pad ticks are stronger (20–32 ms pulses from amplitude 140 up to the full motor, default strength 75%) because short faint pulses could not be felt on many phones. Each direction change gets its own tick (24 ms limit) and the tick fires before the key update, so it lands with the press.
- Extensions: Nintendo DS catalogs as separate extensions — PokéHarbor DS, PokeMundo DS, PokéCoders DS, PokéMerald DS, Operation iDroid DS and Roms Games DS (official releases with box art). They are separate (`org.retra.<site>-ds`) so the existing GB/GBC/GBA extensions keep working on older Retra versions. Browse accepts NDS catalogs and downloads.
- Downloads: website downloads of DS games larger than 128 MiB no longer stop with "Download too large".
- Library: changing a cover rebuilds the detail background from the new cover (unless you picked your own background), and large phone photos are down-sampled instead of failing silently.
- `versionName 1.1.0`, `versionCode 457`.

## Retra v1.0.5 — Per-site extensions, redesigned Settings, reliable Drive backups

- Extensions: each website is now its own extension (Operation iDroid, PokéHarbor, PokeMundo, PokéCoders, PokéMerald, GameBrew, FE Universe, Roms Games, Romhacking.net, Hackdex, RHDI, PokéCommunity), published as `extensions/packages/<site>.json` with IDs `org.retra.<site>`. Install only the sites you want; their GB/GBC/GBA sources then appear in Sources. Source IDs are unchanged.
- Extensions: once a refreshed repository no longer lists the all-in-one Retra Sources bundle (`org.retra.romhackplaza`), Retra uninstalls it and opens Extensions. Library games, downloads and pins saved from the bundle resolve to the same source in the per-site extension. Browse re-checks repositories in the background when they were last checked over 6 hours ago.
- Settings: grouped home (General, Playing, Library & system) with renamed pages: Display, Sound & haptics, Controls, Gameplay and a new Library page (cover art, ROM patching, app folder). Interface font moved into Appearance.
- Settings: retired My Boy-era options, each pinned to its modern value: Frameskip (0), Hardware rendering (on), Sound frequency (44.1 kHz), CPU profile (Automatic), Link sync check (4), Speed optimization (on) and Mosaic effect (on). Full screen and Immersive mode are one "Immersive fullscreen" toggle.
- Settings: new "Mute while fast-forwarding" and "Back up on Wi-Fi only".
- Statistics: a "Most played" header with the game's cover over a blurred copy of the art, 2x2 overview tiles with a completion bar, play sessions, a systems bar, and ranked Most played rows with cover art and playtime bars.
- Google Drive: uploads are resumable and chunked (4 MiB) with retries, so backups larger than 5 MB no longer fail on the single-request upload. Each backup carries a content fingerprint that ignores timestamps; unchanged data is not uploaded again. Only the 10 newest automatic backups per device are kept (manual backups stay). Automatic backups wait 30 s for a quiet moment, wait for a network (or Wi-Fi), retry transient failures, and show "waiting" instead of an error. Restore lists the device and asks for confirmation; dismissing the chooser no longer leaves Drive busy. Drive errors such as a full Drive read as plain messages.
- Updates: a newer GitHub release opens a full-screen "New version available!" page with the release notes rendered from Markdown and Download / Not now actions. An automatic check that failed offline runs again when Wi-Fi or mobile data returns.
- Controller: a light controller face with embossed gray labels and new D-pad artwork for each direction. Vibration belongs to the D-pad only (a tick on press and on each direction change) with an adjustable strength; buttons click.
- Dialogs: every dialog shares one Material card, title, body text and flat text buttons (Cancel / OK on the right, secondary actions on the left). Option lists are plain radio and checkbox rows. Dialogs use a solid scrim instead of a live blur and scroll in a single area with a fixed title and action bar.
- Text fields: no glow ring outside a focused field; the field's own border shows focus.
- Browse: the pinned source header always covers the status bar. It re-reads the page padding when Android's insets change after the page opens, and a strip above it hides games scrolling past.
- Docs: the `docs/` folder is one developer guide (`docs/README.md`); release notes live in this changelog and on GitHub Releases. README and Troubleshooting rewritten for the current app.
- `versionName 1.0.5`, `versionCode 456`.

## Retra v1.0.4 — More sources, felt haptics, unified controller

- Extension repo: Retra Sources 6.0 adds PokéMerald (GBA/GBC, WordPress API), GameBrew (GBA hacks and translations, MediaWiki API), FE Universe (completed FE6/FE7/FE8-based Fire Emblem hacks, Discourse JSON), and website sources RHDI and PokéCommunity. Live build: PokéMerald 169, GameBrew 80, FE Universe 251 games, with artwork.
- Extension repo: every source shows its website's own logo. Romhacking.net and Hackdex replace the generated cartridge placeholders; logos the builder cannot fetch live in `tools/extension-repo/icons/`. Catalog text decodes `&hellip;`.
- Browse: the last-used source sits under a "Last used" heading above Pinned.
- Display: the UI uses the panel's 120 Hz mode on 4 GiB+ phones (a "6 GB" phone reports ~5.5 GiB and was capped at 90 Hz). Moderate heat steps the UI to 90 Hz (60 Hz on 4–6 GiB). Sheet and switch transitions animate only transform, opacity and colour.
- Controller: one glyph set (24-unit grid, 2.4 stroke, round caps, #F7F9FC) and one face palette (fill #5C11171D, 1.5dp #CCFFFFFF border, pressed #7545525A) for every on-screen control. New Quick load (history arrow), Quick save, Fast forward, Screenshot and D-pad glyphs; lettered buttons share sans-serif-medium. The Screen Editor mirrors the same artwork.
- Controller haptics: the D-pad ticks lightly on press and on each direction change (its own 40 ms limit, independent of A/B), never while a direction is held or on release; sound plays on the first press only.
- Controller haptics are felt on every phone: one 14 ms pulse at a light fixed strength on the vibrator (game/media usage, `VIBRATE` permission) replaces `CLOCK_TICK` / `SEGMENT_FREQUENT_TICK`, which many phones (Xiaomi/HyperOS among them) played too faintly or not at all and which the system Touch feedback setting muted. The view haptic remains as a fallback.
- Controller sound: a bundled 18 ms click on the media stream (SoundPool) replaces the system key-click, which was silent with Touch sounds off or the ringer on silent. It loads when controls are bound, so the first press clicks.
- Extension repo builder: a site that is unreachable during a rebuild republishes its previous catalog and logo instead of failing every source; the libretro box-art index is retried.
- `versionName 1.0.4`, `versionCode 455`.

## Retra v1.0.3 — One-tap ROM hack downloads and RetroArch shaders

- Browse: Download resolves the file behind a ROM hack page (`WebsiteDownloadResolver`): ranks the page's download buttons, follows MediaFire (including dkey pages), MEGA (API + AES-CTR decryption), Google Drive, GitHub releases and direct links, probes each candidate and falls back to mirrors. Catalogs of commercial ("official") games keep opening the website.
- Browse: downloads in progress show in the Downloads tab and on the game page with an in-place, compositor-driven progress bar; native progress reports are throttled to ~5/s and applied once per frame.
- Library: installed catalog games open the Library ROM page (Resume, Recent saves); Import ROM and Download are hidden for installed games.
- Video shaders: import RetroArch `.slangp` / `.glslp` presets from a `.zip`, a folder or a single `.slang` / `.glsl` file. Multi-pass renderer (`RetroArchShaderRenderer`) with aliases, PassOutput/PassFeedback, OriginalHistory/Prev, LUTs, float/sRGB framebuffers, mipmapped inputs and parameters. Slang is converted with glslang + SPIRV-Cross (`libretra_shaders`, pinned in `third_party/shader-tools.lock`, fetched by `tools/prepare_shader_tools.py`), with a text converter fallback. The GL view requests OpenGL ES 3 when available.
- History: games added from Browse show their source cover art (catalog cover via `RetraBrowse.loadCover`) instead of a blank placeholder.
- Shader picker: packs are grouped with a search field and Remove; shader pickers moved to `ShaderImportLaunchers`.
- Release signing: new release key (v1.0.2 key was lost), so v1.0.3 needs a backup / uninstall / restore. `app/build.gradle.kts` signs release builds from a properties file named by `retra.signing` in the git-ignored `local.properties`.
- `versionName 1.0.3`, `versionCode 454`.

## Retra v1.0.2 — Downloads tab and more sources

- Browse: new Downloads tab lists ROMs and patches downloaded in Retra (play, open details, remove, clear all); history is kept in the Browse store (`downloadlog`, newest 200).
- Scrolling: drop blur(0px) backdrop filters on cards, rows and buttons when Translucent is off (and on repeated list items always on Android); reserve cover-art GPU layers only in multi-select; content-visibility on catalog cards. Median frame on a 120 Hz phone: 65 ms -> 10 ms while swiping a source grid.
- Translucent mode: the main top bar, source page header and Browse/Library tab rows paint the shell's layered background (sized to the shell, offset to their position) instead of flat --m3-surface, so they match the page.
- Translucent on Android: drop the 18px backdrop blur from .icon-btn, .back-btn, .small-icon-btn, .modal-btn and .search-panel (they sit on opaque bars/rows). Browse list: 23 ms -> 10-11 ms median.
- Light mode: .rom-action tiles use theme ink for border/fill/label instead of white at 3%; Browse details drop the hero text-shadow on the title and meta lines.
- README: screenshots and a measured performance section.
- Browse/Library: sticky tab rows pin at the very top (top:-10px), so content no longer shows through main's top padding.
- Browse: the source page header, search field and Popular / Latest / Filter chips stay pinned while scrolling (`#catalogTop`, sticky with main's top padding measured at runtime).
- Browse: the Search tab is replaced by Downloads; game search across all sources now runs from the Sources search field.
- Game details: "Download on website" is now "Download"; the File row explains that the page opens inside Retra.
- Website sources: an empty catalog shows Open <site>, and a search without matches offers Search <site> for the query.
- Extension repo: Retra Sources 5.0 (Roms Games, PokéHarbor, PokeMundo, PokéCoders, Operation iDroid, Romhacking.net, Hackdex) replaces Romhack Plaza.
- `versionName 1.0.2`, `versionCode 453`.

## Retra v1.0.1 — Smoothness and polish

- Browse game/extension details: the Information list runs edge to edge like Settings detail pages.
- Web fonts load from `font-loader.js` instead of a render-blocking `<link>`, so the first screen paints immediately.
- Removed the forced `LAYER_TYPE_HARDWARE` on the interface WebView (extra offscreen composite per frame).
- Scroll tracking no longer toggles a class on `<html>` (whole-document style recalc at scroll start/stop).
- `setUiPreference` saves with `apply()` instead of a blocking `commit()`.
- Update check and Help Center link point to `Layfate/Retra` (the old `lascent/Retra` URL returned 404).
- `versionName 1.0.1`, `versionCode 452`.

## v1.0.4 — SmoothTurbo frame/audio hardening

- Promoted the hardened SmoothTurbo pipeline to the v1.0.4 stable release metadata (`versionName 1.0.4`, `versionCode 451`).
- Expanded `GameplayFrameMailbox` to four permanently preallocated pixel buffers: producer, pending, rendering, and spare.
- Removed normal per-frame mailbox result allocation by reusing producer `PublishResult` and GL `RenderFrame` holders.
- Preserved latest-frame-only presentation: stale pending frames are recycled, and an unexpected pool starvation condition drops the visual publish instead of allocating a framebuffer during a GPU stall.
- Hardened `GameplayFramePresenter` with reusable posted Runnables, CAS-based generation coalescing, direct Choreographer rescheduling from the VSync callback, and per-session generation reset.
- Speed changes now reset frame pacing, cumulative turbo timing, fractional slice planning, and audio transform state before the first frame at the new multiplier.
- Kept native speed-aware 32-tap FIR turbo audio so only wall-clock PCM crosses JNI at 2×/4×/8×/16×.
- Retained the stable 60/120 Hz gameplay presentation policy while emulation throughput remains independent from display presentation.
- Added v1.0.4 release notes, architecture documentation, and regression guards for release metadata and SmoothTurbo hardening.
- Refreshed README branding with the Retra logo, linked downloads directly to the v1.0.4 release, modernized `.gitignore`, and updated troubleshooting for the current Data and Storage, Google Drive, Single-Pak, and SmoothTurbo behavior.
- Gameplay **Import save** now accepts both `.sav` and `.srm` battery saves, while preserving strict per-ROM filename matching, save-size validation, automatic backup, and canonical `.sav` storage.

## v1.0.3 — Latest-frame GPU presentation architecture

- Reworked gameplay video into a producer/consumer pipeline: mGBA publishes completed frames into a triple-buffer `GameplayFrameMailbox`, while the OpenGL render thread consumes only the newest pending frame.
- Normal gameplay now uses the pass-through `ShaderGameView` GPU surface even when GLSL shaders are Off; the legacy `ImageView` path remains only as an OEM compatibility fallback.
- Stale fast-forward frames are recycled instead of queued, preventing visible catch-up bursts and the dragging/low-FPS feel caused by presentation backlog.
- Speed Mode keeps exact cumulative 2×/4×/8×/16× timing while visible presentation uses one stable 60 or 120 Hz cadence for the session.
- Removed active 144/165 Hz turbo mode switching and automatic Speed Mode renderer-frameskip escalation; the user's Frameskip setting remains authoritative.
- Fast-forward audio stays independent from video presentation, and the emulation worker yields display priority to Android's RenderThread.
- Preserved the architecture/haptics refactor: `ControllerFeedbackManager`, `GameplayInputState`, and `RetraModels` remain the authoritative owners for feedback, input state, and shared domain models.

## v1.0.3 — Architecture and smooth controller feedback pass

- Moved shared ROM/import models out of `MainActivity` into `RetraModels.kt`, reducing Activity-domain coupling and keeping `MainActivity` below 1,500 lines.
- Added `ControllerFeedbackManager` as the single owner of controller sound and haptic policy; pointer ownership remains in `GameplayTouchController`.
- Moved shared D-pad/key-hold/generation bookkeeping into `GameplayInputState`, further reducing mutable gameplay state owned directly by `MainActivity`.
- Added optional **Controller haptics** under Sound, independent from Controller sound.
- All D-pad, A/B, L/R, Start/Select, Menu, speed, save/load, screenshot, and combo controls use the same light system-tuned tick profile with short anti-buzz/anti-stack rate limits.
- Haptics respect Android's global touch-feedback preference and use system feedback APIs instead of raw vibrator pulses.
- Added current architecture and controller-feedback documentation plus stricter architecture regression guardrails.

## v1.0.3 — Native gameplay L/R curve parity fix

- Applied the restored asymmetric **L** and **R** shoulder-button curves to the actual Android gameplay overlay, not only the Screen Editor preview.
- Added dedicated left/right shoulder drawables so **Start/Select** keep their original pill shape.
- Kept the existing 72×30dp shoulder size, transparency, border thickness, pressed-state styling, and Screen Editor parity.

## v1.0.3 — Fast-forward audio continuity fix

- Removed the automatic throughput fallback that could mute all PCM during 4×, 8×, or 16× fast-forward on constrained devices.
- Fast-forward audio now stays enabled at every supported speed; performance fallback sheds renderer work instead of sacrificing sound.
- Turbo speed changes use a shorter 16 ms playback prebuffer so audio resumes more quickly after entering or changing fast-forward speed.
- Preserved the lightweight integer-averaging turbo transform and dedicated audio-writer thread to keep high-speed audio inexpensive and gameplay pacing smooth.

## v1.0.3 — Screen Editor shoulder-button curve restore

- Restored the previous curved shape for the Screen Editor **L** and **R** shoulder buttons instead of the flatter full-pill parity version.
- Kept the current parity sizing, opacity, borders, and label treatment, while bringing back the older asymmetric shoulder-button silhouette.
- Updated the **Add Control** shoulder preview to match the restored curved look.

## v1.0.3 — Screen Editor / gameplay controller visual parity

- Made the Screen Editor controller preview use the same native gameplay control geometry, corner radii, translucency, border weights, and button typography as the Android emulator overlay.
- Matched the exact gameplay D-pad chevron artwork, Menu icon, Quick Load, Quick Save, Fast Forward, and Screenshot vector styling instead of editor-specific substitutes.
- Kept native sizes in sync: L/R 72×30, Menu 42 inside a 44 wrapper, D-pad 44×44 in a 150×150 group, Start/Select 50×24, grouped A/B 54×54, utility controls 44×44, combo controls 56×56, and Turbo A/B 122×58.
- Removed editor-only gradients, inner decorations, and light-theme recoloring from controller faces so the Screen Editor visually matches what appears during gameplay.
- Updated restored-control thumbnails in Add Control so D-pad, L/R, and Start/Select preview the real gameplay shapes instead of generic cross/circle/SS placeholders.

## v1.0.3 — Multi-select More menu polish

- Enlarged the multi-select **Remove from Library** popup action for easier tapping.
- Refined the popup card with a softer rounded container, stronger spacing, and a cleaner highlighted icon tile.
- Increased the title/subtitle readability so the action looks more polished and clearer in the Library multi-select menu.

## v1.0.3 — Multi-select action icons cleanup

- Removed the visible text labels from the Library multi-select action bar so Categories, Favourite, and More show as icon-only actions.
- Increased the action icon size for better tap clarity and visual balance.
- Replaced the Categories action icon with a cleaner four-tile categories/collection glyph.

## v1.0.3 — Multi-select cover-only curved highlight

- Changed Library multi-select highlighting so the selected border hugs only the ROM cover artwork instead of wrapping the title block.
- Replaced the WebView-sensitive shadow/outline effect with a real 3 px accent border on the cover image or fallback artwork, making selection visible on more Android WebView versions.
- Added a smoother 16 px selected-cover curve in Compact Grid while keeping the title completely outside the highlight.
- Cards without artwork keep the same cover-only selection treatment through the fallback cover placeholder.

## v1.0.3 — Library multi-select visual and touch smoothness hotfix

- Replaced the selected-ROM outline with a paint-contained inset highlight so every selected card stays visibly highlighted after selecting multiple ROMs, including cards without cover artwork.
- Added touch/pen pointer-up selection so additional ROMs toggle before Android WebView dispatches the synthetic click.
- Added a lightweight pressed state and faster selection/check transitions for more responsive multi-select feedback.
- Avoids rebuilding the complete valid-ROM Set on every additional tap and defers Favourite/Unfavourite accessory bookkeeping until the next animation frame.
- Preserves scrolling gestures, long-press entry into selection mode, keyboard selection, and click suppression.

## v1.0.3

- Local GBA Single-Pak / Multiboot support.
- Added two-player Local Single-Pak / Multiboot using one cartridge-host core and one BIOS-only receiving GBA core.
- Player 2 boots from a user-selected 16 KiB GBA BIOS with no cartridge attached, then joins the same mGBA lockstep SIO cable used by normal Local Link.
- Retra automatically holds Start + Select during the receiving GBA BIOS boot and releases them after startup so compatible games can enter their Single-Pak transfer flow.
- Normal Multi-Pak Local Link remains unchanged. Remote Link remains Multi-Pak-only, and GBA Wireless Adapter / RFU emulation is still not supported.

## v1.0.3 — Gameplay smoothness and performance pass

- Added adaptive native-speed frame pacing that learns Android scheduler oversleep while keeping the precision spin window strictly bounded.
- Re-anchors timing after a substantial one-off hitch so GC/audio/OS stalls are not followed by visible back-to-back catch-up frames.
- Android Performance Hint sessions now report the full emulation-thread frame cost, including PCM draining/resampling and adaptive gameplay bookkeeping.
- Reuses steady-state audio output packets to reduce ShortArray allocation/GC pressure during long gameplay sessions.
- Recycles expired rewind-state buffers so the 5/10/15-second rewind ring no longer performs a large native allocation/free cycle every capture once warmed up.
- Added dedicated regression guards for the gameplay timing, audio-packet reuse, full-workload performance hints, and rewind-buffer reuse paths.

## v1.0.3 — Unified controller feedback
- Unified D-pad, A/B, L/R, Start/Select, combo/turbo, Menu, Screenshot, Quick Save/Load, and Speed controls on one controller-feedback profile.
- D-pad rolling still gives feedback only on real direction changes, while rapid multi-touch feedback is rate-limited to stay smooth instead of buzzing or stacking loud clicks.

## v1.0.3 — Soft controller feedback tuning
- Action buttons keep a subtle tap feel, while rapid D-pad jitter and multi-touch chords are prevented from stacking harsh click sounds.

## v1.0.3 — Library title and options cleanup
- Capped Compact Grid ROM titles at two lines, including 5–6 items-per-row layouts, so long names stay compact and consistent.
- Merged the separate Library Sort and Display header controls into one icon-only Library Options button; Sort and Display remain available as tabs in the same sheet.

## v1.0.3 — Google Drive Kotlin compile hotfix
- Moved **Restore from Google Drive** into the Google Drive section directly below **Backup Now**, keeping local backup/restore actions separate.

- Fixed `CloudSyncCoordinator.kt` to construct `ClearTokenRequest` through the public `ClearTokenRequest.builder()` factory instead of directly invoking the inaccessible nested Builder constructor.
- Preserves the real Google Drive API backup/restore path and all v1.0.3 features.

## v1.0.3 — Inter default, language selector, dense-title wrapping

- Switched Retra's default interface font from Poppins to Inter while keeping Poppins, Manrope, and DM Sans selectable.
- Added a one-time migration so installs carrying the old implicit Poppins default move to Inter without repeatedly overriding later user choices.
- Added Settings → Language directly below Fonts with English, Tiếng Việt, and Bahasa Indonesia.
- Added persistent Vietnamese and Indonesian localization for the main Web UI and core native gameplay-menu actions; language is stored in portable `ui_language` settings so backup/restore preserves it.
- Compact Library grid titles now wrap downward for long ROM names instead of being forced into a single ellipsis line, with denser typography at 5–6 items per row.
- Preserved ROM/user-provided titles and category data from automatic translation.

## v1.0.3 — Real Google Drive API backup/restore

- Replaced Google Drive folder-picker backup/restore with Google Identity Services authorization and Drive REST API v3.
- Cloud snapshots now live in `My Drive/Retra Backups`, with exact-folder reuse and automatic creation when needed.
- Added immediate Backup Now, direct Drive restore listing/download, transfer progress, connected-account status, last-success timestamps, and clearer errors.
- Added pre-upload/pre-restore backup validation and immutable cloud snapshots so a failed upload cannot replace the previous good backup.
- Added fresh-install protection: Retra checks cloud snapshots before allowing an empty local installation to create a cloud backup.
- Kept Android's document/folder pickers only for local backup/export/import flows.
- Added Google Drive setup documentation (now in [`docs/README.md`](docs/README.md#google-drive-setup)) with required Google Cloud, OAuth, package-name, and signing-certificate setup.

## v1.0.3 — ROM title editing and storage polish

- Added **Edit name** to the ROM detail three-dot menu beside Change background and Change Cover.
- ROM title changes persist in the native Room library index and legacy title metadata without renaming the ROM file.
- Renamed titles stay consistent across Library, ROM details, History, backup/restore, and Google Drive sync.
- Includes the v1.0.2 controller 10/10, 105% landscape layout, rewind, save-import, and Google Drive restore fixes.
- Bumped Android release metadata to `versionName 1.0.3` / `versionCode 450`.

## v1.0.2 — All-ROM Smooth Consistent-Speed Hotfix
- Fast-forward timing now uses a shared exact emulated-time contract: 2×/4×/8×/16× target the same multiplier for every ROM relative to its own 1× timing.
- Turbo renderer work is budgeted immediately to the useful 60–120 Hz presentation range (for example 8× uses renderer frameskip 3 at a 120 Hz budget), while CPU/timers/input/game logic still execute every emulated frame.

- Fixed adaptive turbo fallback halving fresh visual states by doubling native batches.
- 4x/8x/16x now keep their normal short batches even when throughput protection is active.
- 8x/16x keep fractional high-refresh VSync synchronization during quality fallback instead of dropping to ~60 fresh states/s.
- Throughput fallback now requires about one second below 88% of target, preventing brief Android scheduling jitter from degrading light ROMs such as FireRed.
- Recovery is faster once throughput returns to at least 96% of target.
- Automatic renderer frameskip is much milder and reserved for sustained severe misses; turbo audio is muted only at deeper utilization drops.
- Selected 2x/4x/8x/16x emulation clocks are unchanged.

## v1.0.2 — All-ROM Consistent Fast-Forward
- Uses one cumulative timing governor for 2x, 4x, 8x and 16x across normal ROMs and ROM hacks.
- Adds measured throughput adaptation at every turbo multiplier.
- Heavy ROMs can temporarily use larger native batches (up to 16 frames) and adaptive renderer skipping before speed is sacrificed.
- Preserves turbo audio unless a severe measured throughput miss threatens the selected multiplier.
- Retains 8x/16x high-refresh VSync-aligned presentation.

### Turbo video + audio 10/10 pass
- Generalized fractional VSync-aligned batching to both 8x and 16x, allowing 8x to feed fresh states to 144/165 Hz panels while preserving the exact cumulative emulation-speed target.
- Publishes a completed turbo frame before audio/performance bookkeeping so ready images are less likely to miss the next VSync.
- Replaced turbo resample-then-average audio with one native speed-aware 32-tap band-limited FIR pass and low-latency AudioTrack output.
- Keeps 8x/16x audio enabled by default, coalesces small PCM packets, and only mutes/drains audio after a measured severe throughput miss to protect game speed.
- Added dedicated regression coverage for the new high-refresh and turbo-audio paths.

### My Boy-style 8×/16× throughput correction
- Reworked 8× to run 4 core frames per native batch and 16× to run 8, cutting JNI/locking overhead while keeping input sampled every emulated frame.
- Moved extreme-turbo PCM discard inside the same native batch so 8×/16× bypass the expensive 16-tap audio resampler/conditioner and avoid a second JNI hop.
- Explicitly disables mGBA video/audio sync for the direct-core frontend so Retra alone controls wall-clock pacing.
- Keeps Android presentation independent on continuous VSync, always displaying the newest completed frame instead of throttling emulation to screen refresh.
- Added real throughput monitoring; extra mGBA renderer frameskip is applied only when a ROM/device is measurably below the selected 8×/16× target.
- Added Android 12+ PerformanceHintManager workload hints for the long-lived mGBA worker.
- Full regression + release gate: 325/325 tests passing.

### True 16x turbo follow-up
- Rebuilt 8x/16x pacing around a cumulative throughput governor so 16x is not slowed by scheduler oversleep.
- Added 8-frame native 16x batches, an 8192-frame audio ring, and turbo-only mGBA renderer frameskip.
- Kept visible extreme-turbo presentation independent at a stable 60 Hz using the newest completed frame.
# Changelog

- Statistics → Playtime by ROM now uses each ROM’s persisted cover artwork and refreshes immediately after a cover change.
### Extreme 8×/16× turbo rendering hardening
- Batched each short turbo slice behind one native JNI call instead of crossing Kotlin/JNI once per hidden emulated frame.
- Kept input sampling on every emulated frame inside the native batch while converting only the final frame when a display update is actually due.
- Drains and speed-transforms mGBA audio once per safe short slice; the native 4096-frame ring and four-frame slice cap keep audio bounded while reducing resampler/JNI overhead.
- High turbo dynamically lowers the emulation worker's Android scheduler priority so the UI, RenderThread, GL thread, and audio writer are not starved by near-continuous 8×/16× CPU work.
- Removed turbo busy-spin precision waits at 4×+ so CPU time is available for presentation and audio instead of being burned between deadlines.
- On 120 Hz panels, 8×/16× now use a stable 60 Hz presentation cadence (an exact divisor of 120 Hz) while the core continues advancing at the requested turbo speed.
- Normal 1× emulation cadence and accuracy remain unchanged.

### Professional built-in shader pack
- Added nine curated GPU shader presets: GBA Color Corrected, Sharp, Smooth, Pixel Perfect, LCD Grid, LCD Response, Scanlines, CRT Lite, and Retro Warm.
- Added Low/Medium GPU-impact labels and per-preset descriptions in Video settings while keeping Off as the zero-cost default renderer.
- Preserved custom GLSL installation and automatic fallback to Off if a shader fails to compile.
- Cached OpenGL shader attribute/uniform locations and avoided redundant texture-filter state changes to reduce per-frame shader overhead.
- Kept shader rendering opt-in and presentation-bound so fast-forward hidden core frames do not waste GPU shader work.

### Screen Editor drag smoothness hardening
- Reworked live controller dragging so only the active control is moved per animation frame instead of recalculating every controller.
- Reworked direct screen dragging so the frame follows the finger without re-running full responsive layout/resize-handle geometry until release.
- Removed expensive selection shadows during active drag and kept persistence outside the live pointer loop for lighter, more professional movement.
- Renamed the visible **Better Fit** preset to **Best Fit** while preserving the internal `betterfit` key for existing saved layouts.

### Screen Editor responsive layout hardening
- Added a **Best Fit** screen-size preset matched to the supplied landscape reference: full usable height at the GBA 3:2 aspect with balanced controller zones.
- The emulator screen itself can now be dragged directly to reposition it; custom coordinates stay normalized so the layout remains responsive across device sizes.
- Screen dragging, edge resizing, and resize-handle scaling are coalesced to animation frames to reduce WebView jank.
- The screen resize handle now chooses an adaptive corner and keeps the opposite corner anchored for more natural expand/minimize behavior.

### Fast-forward smoothness hardening
- Reworked 2×/4×/8×/16× execution into short paced turbo slices instead of one large burst per normal GBA frame.
- Added a native no-video frame path so intermediate turbo frames skip JNI pixel conversion while still processing core input and audio.
- Caps Android framebuffer publication to the useful 60/90/120 Hz presentation cadence, reducing wasted work and improving frame pacing on high-refresh displays.
- Keeps normal-speed emulation timing unchanged.

## v1.0.2 — 2026-09-13 — Update checking and reinstall recovery

- Fixed GitHub Actions Android 17 provisioning by installing the published `platforms;android-37.0` SDK package into the runner SDK root while keeping app `compileSdk`/`targetSdk` at API 37.
- Hardened automatic Google Drive recovery: debounced/coalesced background protection, last-backup status, urgent foreground-exit flush, and an explicit Restore from Google Drive action.
- Added remote-first clean-reinstall recovery so freshly generated empty metadata cannot overwrite an existing cloud library/settings copy.
- Cloud downloads now rehydrate Room library/statistics and portable settings immediately, including missing-ROM placeholders.
- Narrowed Android Auto Backup/device-transfer rules to portable Retra data to reduce quota pressure.

- Added an in-app **Check for updates** action to both About entry points with current-version status and a Retra-styled update prompt.
- Added automatic background checks against the official `lascent/Retra` GitHub Releases feed with a six-hour success cooldown, bounded timeouts, and no gameplay-thread network work.
- Update actions open only official HTTPS GitHub release/APK URLs; Android still owns the user-confirmed installation flow.
- Enabled Android's `hasFragileUserData` uninstall prompt so supported Android builds can offer **Keep app data** when Retra is uninstalled.
- Retained Android Auto Backup/device-transfer support for app data while continuing to exclude managed ROM content and transient save working files from cloud/device backup payloads.
- Bumped Android release metadata to `versionName 1.0.2` / `versionCode 449`.

### Backup restore accuracy hardening
- Restored library entries now survive even when their ROM files are absent, retaining the original ROM identity, favorites, categories, playtime and save-state linkage.
- Missing ROMs appear as `ROM file required` placeholders and reconnect automatically to the same `romId` when the matching SHA-256 ROM is imported.
- Portable play-history metadata now restores Started/Recently Played statistics and History alongside save/battery-state counts.
- Restored global settings and per-ROM `Config` data continue to use the existing portable settings/config restore path.

### v1.0.1 performance hardening
- Triple-buffered gameplay presentation keeps Bitmap/GL upload work off the emulator frame lock.
- High-frequency range previews persist preferences only on final commit.
- Serialized storage maintenance now runs at Android background priority during gameplay.
- Added dedicated regression coverage and performance-hardening documentation.

## v1.0.1 — 2026-09-13 — Backup, restore, storage, and audio polish

### Appearance — reference-driven Light mode
- Updated every Appearance palette with a dedicated Light variant based on the supplied Mihon light-theme references while preserving Retra's own layout and branding.
- Light/System mode now carries the selected palette through the app background, surfaces, navigation, Settings cards, accents, switches, and selected-mode segment instead of using one generic light scheme.
- Theme preview cards now switch to light previews whenever Light mode (or System resolving to light) is active.
- Added a matching Light variant for Retra's Aurora Mint palette and regression coverage for all light themes.

### Controller responsiveness and input latency
- Added pointer-owned, drift-tolerant low-latency touch handling for A/B and other native gameplay buttons.
- Added native rising-edge input latching so sub-frame taps cannot disappear between mGBA input polls.
- Explicitly enabled split multi-touch for the gameplay viewport/A-B group and hardened lifecycle stuck-key cleanup.
- Suppressed duplicate Android-side key transitions and unnecessary all-key release traffic.

### Release hardening: portable BIOS state, slider hot paths, reproducible mGBA and device tests

- Kept BIOS paths, enable/boot state, and last BIOS label device-local so `.retra` restore cannot enable a BIOS file that was intentionally excluded from the backup.
- Added specialized rate-limited native handling for controller opacity, frameskip, volume, and Link sync sliders; portable metadata is refreshed once at the final committed value instead of throughout the drag.
- Locked native builds to mGBA commit `543a197582c30364584d773a974d7f991892fa43`, added `tools/prepare_mgba.py`, and made CMake reject wrong/dirty/unverifiable mGBA source trees.
- Expanded Android instrumentation coverage for portable preference safety, atomic file operations, IME window policy/adaptive display selection, alongside the existing ROM identity/migration tests.
- Added a physical-device validation matrix for Google Drive, Wi-Fi Link, Bluetooth Link, IME, foldables/resizing, and 60/90/120 Hz behavior.

### Adaptive Android bottom safe areas

- Centralized Android system-bar and display-cutout handling through `WebUiInsetsManager` and native `WindowInsetsCompat`.
- Normal Retra Web UI now renders edge-to-edge while consuming the real device safe area exactly once.
- Removed the viewport-size navigation-height guess that could create artificial bottom gaps on emulators and phones.
- Fixed Library / History / More bottom navigation spacing for gesture, 2-button/legacy where available, and 3-button navigation.
- Moved the ROM category sheet Close / Save footer outside the scrolling body and made only that footer consume the bottom system inset.
- Centralized WebView safe-area CSS variables for top/right/bottom/left cutout handling, rotation, tablets, and landscape.
- Removed duplicated Settings detail-page bottom inset while retaining normal design-only scroll tail spacing.

- Added an ~18 Hz DC blocker after Retra's existing band-limited sample-rate conversion to remove sub-audible offset without cutting musical bass.
- Added gentle 22% mGBA-style single-pole smoothing to reduce gritty/harsh high-frequency character while preserving detail; this is intentionally far lighter than mGBA libretro's 60% default filter strength.
- Added 1% PCM headroom before the final saturating PCM16 handoff to Android.
- Kept mGBA's original mixer, game pitch, tempo, stereo image, speed synchronization, AudioTrack writer, and adaptive underrun handling unchanged.
- Added regression coverage for DC removal, smoothing strength, post-resampler placement, and output headroom.

### Backup UI alignment / fixed action bar

- Vertically centered the Create backup / Restore backup icons and copy in their action rows.
- Made the Create backup action a true fixed bottom bar so it does not move with checklist scrolling.
- Added bottom scroll clearance so the final backup option remains fully visible above the fixed action.

### Data and Storage backup / restore

- Added **Data and Storage** directly below **Color Style** in the More panel.
- Added selective portable backups for game saves, save states, cheats, library metadata, controller layouts, artwork, and app settings.
- Backups use a single `Retra_yyyyMMdd_HHmm.retra` file and Android's normal save picker so users can choose any supported destination.
- Added validated restore with path-traversal protection, size/entry limits, portable-setting filtering, and library metadata recovery for ROMs already known to Retra.
- ROM and BIOS files are intentionally excluded from `.retra` backups.

### Built-in Retra app folder

- Added a Retra `DocumentsProvider` so Android Files can show Retra as its own storage location.
- `Open app folder` now opens the Retra root directly instead of launching `ACTION_OPEN_DOCUMENT_TREE`.
- Removed the repeated `Use this folder` requirement from Retra's normal save/settings workflow.
- Saves and settings continue to use Retra-owned persistent storage; explicit import/export and Drive folder selection still use SAF where appropriate.

### Authentic audio and A/B alignment

- Fixed normal-speed game music pitch/tempo/tone by resampling mGBA's real dynamic core audio rate to the Android output rate with mGBA's windowed-sinc resampler.
- Aligned the default grouped A and B gameplay buttons to the same vertical centerline.
- Updated the Screen Editor preview so A no longer sits lower than B.
- Preserved the existing A/B group size and saved layout coordinates to avoid shifting user layouts.

All notable Retra changes are documented here. Public release numbering follows Semantic Versioning beginning with `v1.0.0`.

## v1.0.0 — 2026-09-12
### Authentic background-music output pass
- Route high-quality audio through the Android device-native output clock when appropriate, so mGBA's sinc resampler performs the explicit conversion directly instead of relying on an extra OS resample.
- Add bounded adaptive prebuffer/AudioTrack sizing after real underruns, with gradual recovery to the normal low-latency targets after stable playback.
- Preserve the original-game audio goal: no EQ, bass boost, widening, normalization, or other enhancement DSP.

**First stable public release.**

### Added

- Persistent ROM identity based on stable content hashes and permanent `romId` records.
- GB/GBC/GBA library support through the mGBA integration, with Retra primarily focused on GBA workflows.
- Battery saves, save states, automatic resume, cheats, ROM patching, BIOS support, per-ROM layouts, artwork, and statistics.
- GBA Local Link plus Wi-Fi and Bluetooth Remote Link for supported normal Link Cable flows.
- Remote Link state-hash verification, host-authoritative recovery, jitter-aware input delay, validated input packets, and connection-health metrics.
- Screen Editor with independent portrait/landscape controller and emulator-screen layouts.
- Adaptive resize handles, keyboard nudging/resizing, and frame-coalesced pointer editing.
- Appearance themes, Color Style presets, translucent UI mode, controller opacity, and font controls.
- Optional GLSL shaders and advanced emulation/display settings.
- Google Drive API sync with conflict-safe behavior plus Android folder fallback.
- Automatic artwork with Wi-Fi-only mode and persistent manual-artwork precedence.
- ZIP/`.mgba` artwork title recovery from the inner playable ROM entry.
- Adaptive 60/90/120 Hz interface presentation without changing native emulator timing.

### Changed

- Refactored `MainActivity` into focused controllers and repositories.
- Split the Web UI into bounded JavaScript and CSS feature modules.
- Bounded network/background executor growth for lower-memory devices.
- Cached frame-skip state outside the emulation hot path.
- Unified touch targets, focus treatment, modal sizing, notices, and reduced-motion behavior.
- Improved Library multi-select responsiveness, popup placement, category handling, and artwork refresh behavior.
- Improved Settings safe-area handling and Home navigation warm-return performance.
- Improved audio/runtime behavior across normal speed, fast-forward, and slow-motion modes.
- Reworked Android audio output around a dedicated audio-priority writer, short startup pre-buffer, underrun recovery, and clean speed-transition flushing to reduce static/crackle without blocking the emulator frame loop.

### Security and release hardening

- Serves the packaged Web UI from the AndroidX `WebViewAssetLoader` HTTPS origin.
- Disables cleartext traffic and universal file URL access.
- Includes regression tests, JavaScript syntax checks, release validation, Kotlin/JVM compile checks, Android lint, and CI quality gates.
- Pins the native build to NDK r28 and links for 16 KB page-size compatibility.
- Includes MPL-2.0 licensing and third-party notices.

### Known limitations

- GBA Single-Pak/Multiboot is not supported.
- GBA Wireless Adapter/RFU emulation is not supported.
- Full APK/AAB assembly requires a compatible validated mGBA source checkout under `third_party/mgba` or an explicitly configured source path.

---

# Development History

The entries below organize Retra's pre-1.0 development milestones into a clean `0.x` version sequence. These are development milestones leading to the first stable `v1.0.0` release.

## v0.9.12 — Final library polish and release hardening

- Finalized the solid Refresh Library popup and readability fixes.
- Completed final Screen Editor gesture, touch-target, keyboard-editing, Remote Link health, and release-gate hardening.

## v0.9.11 — MainActivity architecture refactor

- Reduced `MainActivity.kt` to a focused coordinator by extracting gameplay, multiplayer, layout, audio, settings, ROM, session, and persistence responsibilities.
- Restored compile-safe layout/configuration references after the refactor.

## v0.9.10 — GBA multiplayer recovery hardening

- Focused multiplayer support on GBA Local Link, Wi-Fi Remote Link, and Bluetooth Remote Link.
- Added automatic Link Cable eligibility checks and stronger Remote Link desync recovery.
- Kept Single-Pak/Multiboot and Wireless Adapter/RFU outside the supported scope.

## v0.9.9 — Shaders, Drive sync, and slow motion

- Added optional custom GLSL ES 2.0 shader installation.
- Added Google Drive REST sync with integrity checks and conflict-safe behavior.
- Added 0.2× and 0.5× slow-motion modes alongside existing normal/turbo speeds.

## v0.9.8 — Adaptive gameplay presentation

- Added Android VSync presentation for completed emulator frames.
- Added adaptive 60/90/120 Hz presentation without changing game or audio timing.

## v0.9.7 — Artwork and Settings reliability

- Improved manual and automatic artwork refresh behavior.
- Improved bottom safe-area scrolling for Settings detail pages.

## v0.9.6 — Architecture and maintainability pass

- Extracted long-lived storage, save/state, asset, statistics, WebView, and Remote Link responsibilities into focused components.
- Split large Web UI files into bounded feature modules and added architecture regression tests.

## v0.9.5 — Responsive ROM detail spacing

- Refined ROM detail top spacing across compact and larger Android screens.

## v0.9.4 — Category selection flow polish

- Made category saving automatically close Library multi-select mode after a successful update.

## v0.9.3 — Solid multi-select menu background

- Improved the Remove from Library popup background and readability over Library content.

## v0.9.2 — Multi-select popup placement refinement

- Improved popup positioning around the More action and compact phone safe areas.

## v0.9.1 — Android navigation-safe Settings

- Added native navigation-bar inset handling so final Settings rows remain reachable above gesture/3-button navigation.

## v0.9.0 — Menu close auto-save and exit

- Connected in-game Menu → Close to Retra's complete safe shutdown pipeline.
- Added automatic resume-state writing and atomic battery-save commit before returning to the Library.

## v0.8.9 — Multi-select popup positioning

- Moved Remove from Library into a clearer responsive position above the More action.

## v0.8.8 — Performance architecture and high-refresh UI

- Added adaptive display-performance ownership for 60/90/120 Hz UI presentation.
- Added warm-WebView return behavior and centralized background task executors.

## v0.8.7 — Unified dialog polish

- Standardized modal/dialog styling, spacing, inputs, and action treatment across the Retra UI.

## v0.8.6 — Automatic artwork

- Added optimized automatic artwork matching and persistent artwork handling.

## v0.8.5 — Library multi-select responsiveness

- Removed delayed selection behavior after long-press and improved selected-card rendering.
- Improved the multi-select More popup for compact displays.

## v0.8.4 — Pokémon Flash 1M compatibility

- Improved GBA ROM-hack Flash 1M / 128 KiB savedata compatibility.

## v0.8.3 — mGBA save autodetection fix

- Restored mGBA's per-cartridge savedata autodetection for modified GBA ROMs.

## v0.8.2 — Library multi-select polish

- Improved multi-select actions, Favourite/Unfavourite flow, and targeted ROM-card updates.

## v0.8.1 — GBA ROM-hack compatibility

- Fixed compatibility issues caused by overriding mGBA's automatic save-memory selection.

## v0.8.0 — Persistent ROM data foundation

- Introduced permanent ROM identities and persistent per-game data organization.
- Established the storage model that allows compatible user data to survive normal ROM file lifecycle changes.

For developer documentation, see [`docs/README.md`](docs/README.md).

### Audio distortion hardening
- Replaced Retra's final mGBA-to-Android utility sinc conversion with a normalized 16-tap/1024-phase band-limited converter.
- Added explicit PCM16 saturation to prevent peak overflow/wrap distortion.
- Added anti-alias filtering for downsampling and a bit-transparent exact-rate bypass.
- Added regression coverage for resampler normalization, clipping safety, and exact-rate behavior.

## Scroll smoothness / responsiveness (10/10 pass)
- Added passive native-scroll coordination and scroll-idle background scheduling.
- Reduced Android WebView scroll-time blur/raster work.
- Expanded off-screen list/card rendering containment and earlier Home virtualization.
- Added lazy/async low-priority statistics artwork decoding.
- Fixed built-in shader selection on devices that destroy hidden GLSurfaceView contexts: presets now compile lazily when gameplay is visible, retry with a GLES2 compatibility path, and reserve file import for custom shaders only.

### 16x frame-pacing refinement
- Added display-synchronized fractional 16x batching to remove fixed-batch beat/judder on 120/144/165 Hz panels without changing emulation speed.
- Added VSync phase anchoring, adaptive renderer fallback/recovery, and high-refresh extreme-turbo mode selection.

