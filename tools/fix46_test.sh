#!/usr/bin/env bash
# Consolu 1.0 round-8 lane fix46 (coordinator C22): review-ux-vc43 (UX43-1/-2/-3/-5/-6/-8 + header audit) and review-sec-vc43
# SEC43-1 fixes for vc44. Lane fix46b (replacement) adds: A6 tightening (switchedToKey), O43c-2 (Recent files of deleted
# hosts: RecentRules + core/edit RecentFiles in the pure set) and the item 9–12 rules (TileRules, NameLine, QuickRowRules in the
# pure set; see the design notes).
#   Phase 1 — Fix46Test (JVM, no android.*): HeaderRules (+ FitRules), GlanceCaption, HostSearch (+ core/model),
#     SessionCardRules (ConnFields) and the REAL `object PasswordSaveBack`, extracted below from service/SessionRegistry.kt
#     (it stays there); plus the code shapes of every call site. Compiled with those pure sources only.
#   Phase 2 — Fix46RegistryTest (JUnit): SEC43-1 on a real SessionRegistry, compiled with tools/core_test.sh's source list
#     + test/jvm/core (its fakes); only Fix46RegistryTest runs.
#   Phase 3 — string parity.
#   bash tools/fix46_test.sh
# Locally under /tmp/consolu-kotlinc.lock; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-fix46-test"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/gen" "$OUT/rclasses" "$OUT/jclasses"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== fix46 tests on $(hostname) $(uname -m) $(date -u +%FT%TZ)"
TEST="$ROOT/test/jvm/fix46/Fix46Test.kt"
RTEST="$ROOT/test/jvm/fix46/registry/Fix46RegistryTest.kt"
APP="$ROOT/app/src/main/java/com/lulabs/consolu"
REG="$APP/service/SessionRegistry.kt"
SAVEBACK="$OUT/gen/PasswordSaveBack.kt"
{
  echo "package com.lulabs.consolu.service"
  echo
  echo "import com.lulabs.consolu.core.model.Host"
  echo
  awk '/^object PasswordSaveBack \{/{f=1} f{print} f&&/^\}/{exit}' "$REG"
} > "$SAVEBACK"
SL=$(wc -l < "$SAVEBACK")
if [ "$SL" -lt 8 ] || ! tail -1 "$SAVEBACK" | grep -qx '}' || ! grep -q 'fun moved(answeredFor: Host, stored: Host?)' "$SAVEBACK"; then
  echo "GATE FAIL: could not extract object PasswordSaveBack ($SL lines)"; exit 1
fi
echo "extracted object PasswordSaveBack from service/SessionRegistry.kt: $SL lines"
PURE=("$SAVEBACK" "$APP/ui/kit/HeaderRules.kt" "$APP/ui/kit/FitRules.kt" "$APP/ui/glance/GlanceCaption.kt" "$APP/ui/hosts/HostSearch.kt"
      "$APP/ui/sessions/SessionCardRules.kt"
      "$APP/ui/edit/recent/RecentRules.kt" "$APP/core/edit/RecentFiles.kt"    # fix46b: O43c-2
      "$APP/ui/kit/TileRules.kt" "$APP/ui/kit/NameLine.kt" "$APP/ui/hosts/QuickRowRules.kt")   # fix46b: N43-1, F43b-1, F43b-2
for f in "$APP"/core/model/*.kt; do PURE+=("$f"); done
if grep -n -E '^import android\.' "$TEST" "$RTEST" "${PURE[@]}"; then echo "GATE FAIL: android.* import in a test or its pure sources"; exit 1; fi
if grep -n -E 'android\.[a-z]+\.[A-Za-z]' "$SAVEBACK" "$APP/ui/kit/HeaderRules.kt" "$APP/ui/glance/GlanceCaption.kt" "$APP/ui/hosts/HostSearch.kt" \
    "$APP/ui/edit/recent/RecentRules.kt" "$APP/ui/kit/TileRules.kt" "$APP/ui/kit/NameLine.kt" "$APP/ui/hosts/QuickRowRules.kt"; then
  echo "GATE FAIL: android reference in a pure source"; exit 1
fi
echo "gate: the tests and their ${#PURE[@]} pure sources have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${PURE[@]}" "$TEST" -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 \
  || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED (phase 1)"; exit 1; }
echo "compile phase 1: $(( $(date +%s) - T )) s"
# Phase 2 sources = tools/core_test.sh's list (kept in step by hand; see that script) + test/jvm/core (non-it) + the fix46 test.
LIB="$ROOT/test/jvm/term/lib"
JARS="$ROOT/libs/jsch-2.28.8.jar:$ROOT/libs/bcprov-jdk18on-1.86.jar"
CP_TEST="$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar"
T=$(date +%s)
"$JAVA_HOME/bin/javac" -J-Xmx256m -encoding UTF-8 -nowarn -d "$OUT/jclasses" "$APP/term/TerminalTransport.java" "$APP/term/TerminalExit.java"
mapfile -t KT < <(
  find "$APP/core/model" "$APP/core/keys" -name '*.kt'
  printf '%s\n' "$APP/data/StoreBase.kt" "$APP/data/Vault.kt" "$APP/data/Stores.kt" \
    "$APP/core/ssh/RawChannel.kt" "$APP/service/SshConnector.kt" "$APP/service/SessionRegistry.kt" "$APP/ui/kit/OverlayKeys.kt" \
    "$APP/ui/hosts/HostStatus.kt" "$APP/ui/common/BatteryHint.kt" "$APP/ui/connect/PromptQueue.kt" "$APP/service/PauseDetector.kt" "$APP/service/BackgroundHold.kt"
  find "$ROOT/test/jvm/core" -name '*.kt' -not -path '*/it/*'
  echo "$RTEST"
)
echo "kotlinc phase 2: ${#KT[@]} files"
"$KOTLINC" -J-Xmx${KOTLIN_HEAP:-1200m} "${KT[@]}" -classpath "$OUT/jclasses:$JARS:$CP_TEST" -jvm-target 1.8 -no-reflect \
  -nowarn -d "$OUT/rclasses" > "$OUT/kotlinc2.log" 2>&1 || { cat "$OUT/kotlinc2.log"; echo "COMPILE FAILED (phase 2)"; exit 1; }
echo "compile phase 2: $(( $(date +%s) - T )) s"
exec 7>&-
rc=0
echo "== 1 Fix46Test"
"$JAVA_HOME/bin/java" -Xmx256m -Dfix46.src="$ROOT/app/src/main/java" -Dfix46.test="$ROOT/test/jvm" -Dfix46.tools="$ROOT/tools" \
  -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.fix46.Fix46TestKt || rc=1
echo "== 2 Fix46RegistryTest"
"$JAVA_HOME/bin/java" -Xmx384m -cp "$OUT/rclasses:$OUT/jclasses:$JARS:$CP_TEST:$KSTDLIB" \
  com.lulabs.consolu.coretest.CoreTestMain com.lulabs.consolu.service.Fix46RegistryTest || rc=1
echo "== 3 parity"
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" | head -5 || rc=1
python3 "$ROOT/tools/parity_check.py" --res "$ROOT/app/src/main/res" > /dev/null || rc=1
echo "FIX46 TESTS rc=$rc"
exit $rc
