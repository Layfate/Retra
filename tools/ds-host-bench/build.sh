#!/usr/bin/env bash
# Builds the host DS benchmark (bench.cpp) from Retra's DS session and the
# patched melonDS checkout (python tools/prepare_melonds.py) with `zig c++`.
#
#   tools/ds-host-bench/build.sh [out-dir]       -> <out-dir>/ds_host_bench(.exe)
#
# melonDS objects are cached in <out-dir>/melonds and only rebuilt when missing;
# Retra's own files are rebuilt every time, so a before / after comparison is
# two builds of the same tree with only Retra's code changed.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
out="${1:-$root/build/ds-host-bench}"
melon="${MELON_DIR:-$root/third_party/melonDS/src}"
nds="${NDS_DIR:-$root/app/src/main/cpp/nds}"
CXX="${CXX:-zig c++}"
CC="${CC:-zig cc}"
jobs="${JOBS:-8}"
exe=""

mkdir -p "$out/melonds" "$out/gen"
cat > "$out/gen/version.h" <<'EOF'
#ifndef VERSION_H
#define VERSION_H
#define MELONDS_URL "https://melonds.kuribo64.net"
#define MELONDS_VERSION_BASE "1.1"
#define MELONDS_VERSION_SUFFIX ""
#define MELONDS_VERSION MELONDS_VERSION_BASE MELONDS_VERSION_SUFFIX
#endif
EOF

common=(-O2 -DNDEBUG -DARCHITECTURE_x86_64=1 -I"$melon" -I"$melon/teakra/include" -I"$out/gen" -w)
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) common+=(-D_USE_MATH_DEFINES -include "$here/shim/posix_compat.h"); exe=".exe" ;;
esac

core=(ARCodeFile ARDatabaseDAT AREngine ARM ARMInterpreter ARMInterpreter_ALU ARMInterpreter_Branch
      ARMInterpreter_LoadStore CP15 CRC32 DMA DMA_Timings DSi DSi_AES DSi_Camera DSi_DSP DSi_I2C DSi_I2S
      DSi_NAND DSi_NDMA DSi_NWifi DSi_SD DSi_SPI_TSC FATIO FATStorage GBACart GBACartMotionPak GPU GPU2D
      GPU2D_Soft GPU3D GPU3D_Soft GPU3D_Texcache Mic NDS NDSCart NDSCartR4 ROMList FreeBIOS RTC Savestate
      SPI SPI_Firmware SPU Utils Wifi WifiAP DSP_HLE/UcodeBase DSP_HLE/AACUcode DSP_HLE/G711Ucode
      DSP_HLE/GraphicsUcode)
teakra=(ahbm apbp btdmp disassembler dma timer memory_interface mmio parser processor teakra)
cfiles=(fatfs/ff fatfs/ffsystem fatfs/ffunicode sha1/sha1 tiny-AES-c/aes xxhash/xxhash blip-buf/blip_buf)

jobsfile="$out/jobs.txt"
: > "$jobsfile"
for f in "${core[@]}"; do
    o="$out/melonds/${f//\//_}.o"
    [[ -f "$o" ]] || echo "$CXX -std=c++17 ${common[*]} -c '$melon/$f.cpp' -o '$o'" >> "$jobsfile"
done
for f in "${teakra[@]}"; do
    o="$out/melonds/teakra_$f.o"
    [[ -f "$o" ]] || echo "$CXX -std=c++17 ${common[*]} -c '$melon/teakra/src/$f.cpp' -o '$o'" >> "$jobsfile"
done
for f in "${cfiles[@]}"; do
    o="$out/melonds/${f//\//_}.o"
    [[ -f "$o" ]] || echo "$CC ${common[*]} -c '$melon/$f.c' -o '$o'" >> "$jobsfile"
done
if [[ -s "$jobsfile" ]]; then
    echo "building $(wc -l < "$jobsfile") melonDS objects..."
    tr '\n' '\0' < "$jobsfile" | xargs -0 -P "$jobs" -I{} bash -c '{}'
fi

retra=(-std=c++17 "${common[@]}" -DRETRA_NDS_MELONDS=1 -I"$here/shim" -I"$nds")
$CXX "${retra[@]}" \
    "$here/bench.cpp" "$here/host_gl_stub.cpp" \
    "$nds/retra_nds.cpp" "$nds/nds_melonds.cpp" "$nds/nds_melonds_platform.cpp" "$nds/nds_dsperate.cpp" \
    "$out"/melonds/*.o -o "$out/ds_host_bench$exe"
echo "built $out/ds_host_bench$exe"
