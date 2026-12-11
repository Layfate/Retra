# Native third-party sources

Retra is pinned to one validated mGBA source revision for reproducible native builds.
The lock file is `third_party/mgba.lock`.

Prepare the preferred project-local checkout with:

```bash
python3 tools/prepare_mgba.py
```

Retra currently requires:

`543a197582c30364584d773a974d7f991892fa43`

CMake still accepts the legacy sibling `../mgba/` directory or an explicit
`RETRA_MGBA_SOURCE_DIR`, but it verifies that the checkout resolves to the exact locked
commit and has no tracked local modifications. A verified source archive may provide a
`.retra-mgba-revision` marker containing the same full SHA.

Do not update `mgba.lock` casually. A revision change requires battery-save, save-state,
GB/GBC/GBA, audio, BIOS, Local Link and Remote Link validation before it becomes Retra's
new lock.

## Licensing

mGBA is a separate upstream project distributed under the Mozilla Public License 2.0
(MPL-2.0). Keep the upstream `LICENSE` file and notices with the exact mGBA revision used
for builds and redistribution. See the repository-root `THIRD_PARTY_NOTICES.md`.

# RetroArch shader tools (glslang + SPIRV-Cross)

`libretra_shaders` converts RetroArch `.slang` shaders to OpenGL ES GLSL at import time, the
same way RetroArch's GL core driver does. Its sources are pinned in
`third_party/shader-tools.lock` (Vulkan SDK 1.4.357.0 tags) and fetched with:

```bash
python3 tools/prepare_shader_tools.py
```

The script uses a sparse checkout (upstream test fixtures are large and exceed Windows path
limits). The library is optional: without the checkout CMake skips it, and Retra falls back to
its built-in text converter, which handles far fewer slang shaders. Release builds should
include it.

# melonDS (Nintendo DS core)

DS games run on melonDS, pinned in `third_party/melonDS.lock` (tag 1.1), with PokeDaisy's patches
from `third_party/patches/` applied. Fetch and patch it with:

```bash
python3 tools/prepare_melonds.py
```

The script resets the checkout to the locked revision and applies the patches again, so it is safe
to re-run. CMake refuses an unpatched checkout. It builds melonDS only for arm64-v8a and x86_64,
where melonDS has a JIT recompiler. melonDS is GPL-3.0; see the repository-root
`THIRD_PARTY_NOTICES.md` and `NOTICE`.

# DSperate (lightweight Nintendo DS core)

DSperate is pinned in `third_party/dsperate.lock` and fetched with:

```bash
python3 tools/prepare_dsperate.py
```

CMake builds it for arm64-v8a, armeabi-v7a and x86_64 (`app/src/main/cpp/nds/dsperate.cmake`), so
32-bit phones play DS games on it. Without the checkout, CMake prints a warning and the core is not
built. DSperate is GPL-3.0-or-later.
