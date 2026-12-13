# Third-Party Notices

Retra uses and/or interoperates with third-party open-source software. This notice is intended to make the most important ownership and licensing boundaries explicit. It does not replace the license files shipped by each dependency.

## mGBA

Retra's native emulator integration is built around the mGBA emulator core.

- Project: mGBA
- Upstream: https://github.com/mgba-emu/mgba
- Copyright: mGBA contributors, including Jeffrey Pfau
- License: Mozilla Public License 2.0 (MPL-2.0)
- Retra validated/pinned revision: `543a197582c30364584d773a974d7f991892fa43` (see `third_party/mgba.lock`)

When building or redistributing Retra with mGBA, retain the mGBA license and notices from the exact source revision used for the build. Retra does not claim ownership of mGBA.

## PokeDaisy (Nintendo DS backend)

Retra's Nintendo DS backend (`app/src/main/cpp/nds/`: the session, the melonDS and DSperate frontends, the OpenGL ES compositor, the battery-save writer, `dsperate.cmake` and `dsperate_android.h`) and the melonDS patches in `third_party/patches/melonds-pokedaisy*.patch` are derived from PokeDaisy.

- Project: PokeDaisy
- Upstream: https://pokedaisy.com — source: https://gitlab.com/pokedaisy/pokedaisy (Retra ported from commit `645a000e`)
- Copyright: (C) 2026 Lidor Itzhari
- License: GNU General Public License version 3, with an additional term under section 7(b): the attribution below must be preserved in the NOTICE file, in the README and on any credits / About screen.

> Based on PokeDaisy by Lidor Itzhari - https://pokedaisy.com

Retra keeps it in `NOTICE`, `README.md` and both About screens.

## melonDS (Nintendo DS core)

Retra's main Nintendo DS core is melonDS, compiled into `libemulator.so` for arm64-v8a and x86_64 (where it has a JIT recompiler), with PokeDaisy's patches applied (`tools/prepare_melonds.py`): its OpenGL renderer ported to OpenGL ES 3.2, frame skipping for frames nobody sees, ROMs as owned buffers, a plain `NDS::Current` and a savestate fix.

- Project: melonDS
- Upstream: https://github.com/melonDS-emu/melonDS
- Copyright: the melonDS team (Arisotura and contributors)
- License: GNU General Public License v3.0 or later (GPL-3.0-or-later)
- Retra pinned revision: tag 1.1, `b86390e4428bf38ce4c1ce0e9ca446d6d25955e8` (see `third_party/melonDS.lock`; fetch and patch with `tools/prepare_melonds.py`)
- Built with its bundled FatFs (ChaN, FatFs license), Teakra (MIT), xxHash (BSD-2-Clause), tiny-AES-c (The Unlicense), SHA-1 by Steve Reid (public domain) and Dolphin's ARM64 emitter (GPL-2.0-or-later). Its recorded microphone "blow" sample (`src/frontend/mic_blow.h`) is used for the DS microphone button.

melonDS is GPL-3.0. A Retra build that includes it is a combined work that must be distributed under GPL-3.0 terms (Retra's MPL-2.0 code permits this as a "Larger Work"), including offering the complete corresponding source. Retra does not claim ownership of melonDS.

## DSperate (lightweight Nintendo DS core)

Retra's second Nintendo DS core, for weaker devices and the one 32-bit (armeabi-v7a) phones run; built for arm64-v8a, armeabi-v7a and x86_64 (its core library only, never its frontends).

- Project: DSperate
- Upstream: https://github.com/beebono/DSperate
- Copyright: (C) 2026 DSperate contributors
- License: GNU General Public License v3.0 or later (GPL-3.0-or-later)
- Retra pinned revision: `ecb27c96a80dd2c4bf31a0316f9eef9354d73e04` (see `third_party/dsperate.lock`; fetch with `tools/prepare_dsperate.py`). Built unmodified: the few fixes the NDK's clang needs are applied to copies in the build directory by `app/src/main/cpp/nds/dsperate.cmake`.
- Bundled components: FreeBIOS, Copyright (c) 2013 Gilead Kutnick, BSD-2-Clause (`src/core/bios/LICENSE.freebios`); miniz, MIT (`src/core/cart/miniz/LICENSE`); tiny-AES-c, The Unlicense; DSi font tables with the Noto Sans (OFL-1.1) and WenQuanYi Micro Hei (GPL-3.0-or-later with font exception) notices under `src/core/io/dsi_font`.

## glslang and SPIRV-Cross (RetroArch .slang shaders)

Retra's optional `libretra_shaders` compiles imported RetroArch `.slang` shaders with glslang (Vulkan GLSL to SPIR-V) and converts them to OpenGL ES GLSL with SPIRV-Cross.

- Project: glslang (Khronos Group) — https://github.com/KhronosGroup/glslang
- License: BSD-3-Clause, BSD-2-Clause, MIT, Apache-2.0 and the other licenses listed in its `LICENSE.txt` and `LICENSES/` folder. Its generated parser (`glslang_tab.cpp`) carries the Bison skeleton's GPL-3.0 text with the Bison special exception, which allows distributing it as part of a larger work under that work's terms.
- Project: SPIRV-Cross (Khronos Group) — https://github.com/KhronosGroup/SPIRV-Cross
- License: Apache License 2.0
- Retra pinned revisions: Vulkan SDK 1.4.357.0 tags (see `third_party/shader-tools.lock`; fetch with `tools/prepare_shader_tools.py`)

Retain both projects' license files when redistributing builds that include `libretra_shaders`.

## RetroArch shaders

Retra can import shaders written for RetroArch (for example from https://github.com/libretro/slang-shaders and https://github.com/libretro/glsl-shaders). Retra does not bundle them; imported shaders keep their authors' licenses, which are stated in each shader file.

## Lucide icons (app interface)

The interface icons are from Lucide (https://lucide.dev), fetched through the Iconify API (https://iconify.design) by `tools/ui/build_icons.py` and stored in `app/src/main/assets/retra/icons.js`, and turned into vector drawables for the in-game menu by `tools/ui/build_menu_icons.py` (`app/src/main/res/drawable/ic_menu_*.xml`).

- License: ISC. Copyright (c) for portions of Lucide are held by Cole Bemis 2013-2022 as part of Feather (MIT). All other copyright (c) for Lucide are held by Lucide Contributors 2022.

## Source Serif 4 (titles)

Titles use Source Serif 4 by Adobe (https://github.com/adobe-fonts/source-serif), bundled as `app/src/main/assets/retra/assets/fonts/SourceSerif4Variable-Roman.woff2`.

- License: SIL Open Font License 1.1, full text in `app/src/main/assets/retra/assets/fonts/SourceSerif4-OFL.md`. Copyright 2014-2023 Adobe, with Reserved Font Name 'Source'.

## On-screen controller design

Retra's on-screen controller (`TouchPadView.kt`: one touch surface for every control, layout presets, button looks, fade when idle, misses passed to the DS touch screen, the in-place layout editor) follows the design of PokeDaisy's touch controls (see PokeDaisy above, GPL-3.0).

## Android / Jetpack / Material dependencies

Retra also depends on AndroidX, Material Components, Kotlin/coroutines, Room, DataStore, WebKit, and related Android build/runtime libraries. These packages retain their own copyright notices and licenses. Gradle resolves the exact dependency versions declared in `gradle/libs.versions.toml` and `app/build.gradle.kts`.

## User-supplied game content

Retra does not include commercial ROMs, BIOS images, game artwork, or other copyrighted game data. Those files remain the property of their respective rights holders. Users are responsible for using content they are legally permitted to use.
