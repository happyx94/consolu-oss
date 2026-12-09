#!/usr/bin/env bash
# Fetch the third-party jars that are not committed, and check their SHA-256 (Maven Central).
# Downloads retry with exponential backoff (curl honours Retry-After on 429/503) and fall back to Google's
# Maven Central mirror; a file is kept only if its SHA-256 matches.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
MAVEN_MIRRORS=(https://repo1.maven.org/maven2 https://maven-central.storage-download.googleapis.com/maven2)
f() {  # dest, maven path, sha256
  mkdir -p "$(dirname "$1")"
  if [ -f "$1" ] && echo "$3  $1" | sha256sum -c --status -; then echo "$1: OK (cached)"; return; fi
  local m r n=0
  for m in "${MAVEN_MIRRORS[@]}"; do
    n=$((n+1)); r=2; [ "$n" -eq "${#MAVEN_MIRRORS[@]}" ] && r=6  # few retries while another mirror is left
    if curl -fsSL --retry "$r" --retry-all-errors --retry-max-time 300 --connect-timeout 30 -o "$1.part" "$m/$2" \
       && echo "$3  $1.part" | sha256sum -c --quiet -; then
      mv "$1.part" "$1"; echo "$1: OK"; return
    fi
    rm -f "$1.part"; echo "retrying $1 from the next mirror" >&2
  done
  echo "could not fetch $1" >&2; return 1
}
f libs/jsch-2.28.8.jar com/github/mwiede/jsch/2.28.8/jsch-2.28.8.jar 2afca1357d816028f2ac33f22407d2488a68406682973949cebb1b8ea6688a8b
f libs/bcprov-jdk18on-1.86.jar org/bouncycastle/bcprov-jdk18on/1.86/bcprov-jdk18on-1.86.jar 2af190b300cbb0b35e248ccf5f4a06b6072030aeb3da7a98ec73abe5b4cb371f
f test/jvm/term/lib/junit-4.13.2.jar junit/junit/4.13.2/junit-4.13.2.jar 8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3
f test/jvm/term/lib/hamcrest-core-1.3.jar org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar 66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9
