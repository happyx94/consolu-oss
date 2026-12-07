#!/usr/bin/env bash
# Fetch the third-party jars that are not committed, and check their SHA-256 (Maven Central).
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
f() { mkdir -p "$(dirname "$1")"; [ -f "$1" ] || curl -fsSL -o "$1" "$2"; echo "$3  $1" | sha256sum -c -; }
f libs/jsch-2.28.8.jar https://repo1.maven.org/maven2/com/github/mwiede/jsch/2.28.8/jsch-2.28.8.jar 2afca1357d816028f2ac33f22407d2488a68406682973949cebb1b8ea6688a8b
f libs/bcprov-jdk18on-1.86.jar https://repo1.maven.org/maven2/org/bouncycastle/bcprov-jdk18on/1.86/bcprov-jdk18on-1.86.jar 2af190b300cbb0b35e248ccf5f4a06b6072030aeb3da7a98ec73abe5b4cb371f
f test/jvm/term/lib/junit-4.13.2.jar https://repo1.maven.org/maven2/junit/junit/4.13.2/junit-4.13.2.jar 8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3
f test/jvm/term/lib/hamcrest-core-1.3.jar https://repo1.maven.org/maven2/org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar 66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9
