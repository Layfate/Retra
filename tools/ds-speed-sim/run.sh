#!/usr/bin/env bash
# Builds and runs the DS Speed Mode pacing benchmark (tools/ds-speed-sim/Sim.kt)
# on a desktop JVM, with the Kotlin compiler from the Gradle cache. No Android
# build. Usage: tools/ds-speed-sim/run.sh [seconds per run]
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
src="$repo/app/src/main/java/com/retra/emulator"
out="$repo/build/ds-speed-sim"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
win() { if command -v cygpath >/dev/null; then cygpath -m "$1"; else printf '%s' "$1"; fi; }
jar() { win "$(find "$cache/$1" -name "$2-*.jar" ! -name "*sources*" ! -name "*javadoc*" | sort | tail -1)"; }
kotlinVersion="$(ls "$cache/org.jetbrains.kotlin/kotlin-compiler-embeddable" | sort -V | tail -1)"
compiler="$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable/$kotlinVersion kotlin-compiler-embeddable)"
stdlib="$(jar org.jetbrains.kotlin/kotlin-stdlib/$kotlinVersion kotlin-stdlib)"
cpc="$compiler;$stdlib;$(jar org.jetbrains.kotlin/kotlin-daemon-embeddable/$kotlinVersion kotlin-daemon-embeddable);$(jar org.jetbrains.kotlin/kotlin-script-runtime/$kotlinVersion kotlin-script-runtime);$(jar org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm kotlinx-coroutines-core-jvm);$(jar org.jetbrains/annotations/13.0 annotations)"
sdk="${ANDROID_HOME:-${LOCALAPPDATA:-}/Android/Sdk}"
android="$(win "$(ls -d "$sdk"/platforms/android-* | sort -V | tail -1)/android.jar")"
[ "$(uname -s | cut -c1-5)" = "MINGW" ] || cpc="${cpc//;/:}"

rm -rf "$out" && mkdir -p "$out/src"
# The real pacing classes; only the parking call moves to the virtual clock.
for f in VsyncFramePacer DsFrameSchedule DsSpeedController TurboSlicePlanner TurboThroughputGovernor \
         EmulationFramePacer FastForwardSpeedContract TurboFramePolicy EmulationSpeedPolicy; do
  sed -e 's/LockSupport\.parkNanos/SimPark.parkNanos/g' -e '/^import java.util.concurrent.locks.LockSupport/d' \
      "$src/$f.kt" > "$out/src/$f.kt"
done
cp "$here/Stubs.kt" "$here/Sim.kt" "$out/src/"
sep=";"; [ "$(uname -s | cut -c1-5)" = "MINGW" ] || sep=":"
java -cp "$cpc" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -cp "$stdlib$sep$android" -d "$(win "$out/classes")" "$out/src"/*.kt 2>&1 | grep -v "^warning:" || true
java -cp "$(win "$out/classes")$sep$stdlib" com.retra.emulator.SimKt "$@"
