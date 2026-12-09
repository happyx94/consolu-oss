#!/usr/bin/env bash
# Consolu (Lu Labs) - fetch the pinned non-JDK, non-SDK part of the build toolchain into $CONSOLU_TOOLCHAIN
# (default ~/consolu-toolchain), SHA-256 checked:
#   kotlinc/          Kotlin compiler 1.9.22 (JetBrains GitHub release)
#   kotlin-stdlib.jar Kotlin stdlib 1.9.22 (Maven Central)
#   annotations.jar   org.jetbrains:annotations 13.0 (Maven Central)
# If ANDROID_HOME has an sdkmanager, it also installs platforms;android-36 and build-tools;36.1.0 there.
# The JDK (17) comes from your system / actions/setup-java. Used by .github/workflows/*.yml; works locally too.
set -euo pipefail
TC="${CONSOLU_TOOLCHAIN:-$HOME/consolu-toolchain}"; mkdir -p "$TC"
KOTLIN_VER=1.9.22
KOTLINC_SHA=88b39213506532c816ff56348c07bbeefe0c8d18943bffbad11063cf97cac3e6
STDLIB_SHA=6abe146c27864138b874ccccfe5f534e3eb923c99a1b7b5d45494ee5694f3e0a
ANNOT_SHA=ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478

# Downloads retry with exponential backoff (curl honours Retry-After on 429/503) and fall back to Google's
# Maven Central mirror; every file is SHA-256 checked whichever URL served it.
MAVEN_MIRRORS=(https://repo1.maven.org/maven2 https://maven-central.storage-download.googleapis.com/maven2)
fetch() {  # dest, sha256, url...
  local dest="$1" sha="$2" u r n=0; shift 2
  for u in "$@"; do
    n=$((n+1)); r=2; [ "$n" -eq "$#" ] && r=6  # few retries while another source is left
    if curl -fsSL --retry "$r" --retry-all-errors --retry-max-time 300 --connect-timeout 30 -o "$dest.part" "$u" \
       && echo "$sha  $dest.part" | sha256sum -c --quiet -; then
      mv "$dest.part" "$dest"; echo "ok $dest"; return
    fi
    rm -f "$dest.part"; echo "retrying $dest from the next source" >&2
  done
  echo "could not fetch $dest" >&2; return 1
}
get() {  # url, dest, sha256
  [ -f "$2" ] && echo "$3  $2" | sha256sum -c --status - && { echo "ok (cached) $2"; return; }
  fetch "$2" "$3" "$1"
}
mvn() {  # maven path, dest, sha256
  [ -f "$2" ] && echo "$3  $2" | sha256sum -c --status - && { echo "ok (cached) $2"; return; }
  local m urls=(); for m in "${MAVEN_MIRRORS[@]}"; do urls+=("$m/$1"); done
  fetch "$2" "$3" "${urls[@]}"
}
get "https://github.com/JetBrains/kotlin/releases/download/v$KOTLIN_VER/kotlin-compiler-$KOTLIN_VER.zip" \
    "$TC/kotlin-compiler-$KOTLIN_VER.zip" "$KOTLINC_SHA"
if [ ! -x "$TC/kotlinc/bin/kotlinc" ]; then
  rm -rf "$TC/kotlinc"; (cd "$TC" && unzip -q "kotlin-compiler-$KOTLIN_VER.zip")
fi
mvn "org/jetbrains/kotlin/kotlin-stdlib/$KOTLIN_VER/kotlin-stdlib-$KOTLIN_VER.jar" "$TC/kotlin-stdlib.jar" "$STDLIB_SHA"
mvn "org/jetbrains/annotations/13.0/annotations-13.0.jar" "$TC/annotations.jar" "$ANNOT_SHA"

SDK="${ANDROID_HOME:-}"
if [ -n "$SDK" ]; then
  SDKM=""
  for c in "$SDK/cmdline-tools/latest/bin/sdkmanager" "$SDK"/cmdline-tools/*/bin/sdkmanager; do [ -x "$c" ] && SDKM="$c" && break; done
  if [ -n "$SDKM" ]; then
    { yes 2>/dev/null || true; } | "$SDKM" --licenses > /dev/null 2>&1 || true
    "$SDKM" --install "platforms;android-36" "build-tools;36.1.0" > "$TC/sdkmanager.log" 2>&1 \
      || { tail -20 "$TC/sdkmanager.log" >&2; exit 1; }
  fi
  for f in "$SDK/platforms/android-36/android.jar" "$SDK/build-tools/36.1.0/apksigner"; do
    [ -e "$f" ] || { echo "missing $f" >&2; exit 1; }
  done
  echo "android-36: $(grep -h '^Pkg.Revision' "$SDK/platforms/android-36/source.properties")," \
       "android.jar sha256 $(sha256sum "$SDK/platforms/android-36/android.jar" | cut -c1-16)…;" \
       "build-tools: $(grep -h '^Pkg.Revision' "$SDK/build-tools/36.1.0/source.properties")"
fi
"$TC/kotlinc/bin/kotlinc" -version 2>&1 | tail -1
