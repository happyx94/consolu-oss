#!/usr/bin/env bash
# Consolu (Lu Labs) - APK build without Gradle:
#   tools/term_build.sh (vendored Termux jar) -> aapt2 -> kotlinc + javac -> R8 -> zipalign -> apksigner (v2+v3).
#
#   tools/build_apk.sh <versionCode> <versionName>        e.g. tools/build_apk.sh 93 1.2.46
#
# Toolchain: see tools/env.sh (JDK 17, Android SDK platform 36 + build-tools 36.1.0, kotlinc 1.9.22).
# Runtime jars: libs/*.jar (fetch with tools/fetch_libs.sh). Output: dist/Consolu-<versionName>-vc<versionCode>.apk
#
# Signing (all optional; never put key material inside the tree):
#   CONSOLU_KEYSTORE=/path/release.jks  CONSOLU_KEY_ALIAS=alias  CONSOLU_KS_PASS_FILE=/path/password.txt
#   CONSOLU_KEY_PASS_FILE=/path/keypass.txt  (optional; key password when it differs from the keystore password)
#   Without them the APK is signed with a throwaway key made under build-manual/ (fine for testing, not for release).
# Other knobs: CONSOLU_OBFUSCATE=1 (R8 obfuscation), CONSOLU_R8_HEAP=900m, KOTLIN_HEAP=700m.
set -euo pipefail
die() { echo "BUILD FAILED: $*" >&2; exit 1; }

PERMS_OK="android.permission.ACCESS_NETWORK_STATE
android.permission.FOREGROUND_SERVICE
android.permission.FOREGROUND_SERVICE_SPECIAL_USE
android.permission.INTERNET
android.permission.POST_NOTIFICATIONS
android.permission.USE_BIOMETRIC
android.permission.WAKE_LOCK"

[ $# -eq 2 ] || { echo "usage: $0 <versionCode> <versionName>" >&2; exit 2; }
VC="$1"; VN="$2"
[[ "$VC" =~ ^[1-9][0-9]{0,8}$ ]] || die "versionCode must be a positive integer (got '$VC')"
[[ "$VN" =~ ^[0-9A-Za-z][0-9A-Za-z._-]{0,40}$ ]] || die "versionName has odd characters (got '$VN')"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
KJ="-J-Xmx${KOTLIN_HEAP:-2g}"  # the whole app compiles in one kotlinc call; 700m (env.sh default for test suites) is too small
source "$ROOT/tools/core_tree.sh"
MIN_SDK=31
BUILD="$ROOT/build-manual/release"
DIST="$ROOT/dist"; NAME="Consolu-$VN-vc$VC"; OUT="$DIST/$NAME.apk"
for f in "$BT/aapt2" "$BT/lib/d8.jar" "$BT/zipalign" "$BT/apksigner" "$BT/dexdump" "$ANDROID_JAR" "$KSTDLIB" "$ANNOT" "$KOTLINC"; do
  [ -e "$f" ] || die "missing toolchain file $f (see tools/env.sh)"
done
for j in jsch-2.28.8.jar bcprov-jdk18on-1.86.jar; do [ -f "$ROOT/libs/$j" ] || die "libs/$j missing (run tools/fetch_libs.sh)"; done
step() { echo; echo "== $*  [+$(( $(date +%s) - T0 )) s]"; }
T0=$(date +%s)
rm -rf "$BUILD"; mkdir -p "$BUILD/compiled" "$BUILD/gen" "$BUILD/dex" "$BUILD/classes" "$DIST"

step "tools/term_build.sh -> build-term/termux.jar"
TERM_SKIP_DEX=1 bash "$ROOT/tools/term_build.sh" > "$BUILD/term_build.log" 2>&1 || { tail -40 "$BUILD/term_build.log" >&2; die "term_build.sh failed"; }
[ -f "$ROOT/build-term/termux.jar" ] || die "term_build.sh produced no build-term/termux.jar"

# assets = the tree's assets + libs/licenses (one licence set, rendered by the in-app Licences screen)
ASSETS="$BUILD/assets"; cp -R "$ROOT/app/src/main/assets" "$ASSETS" 2>/dev/null || mkdir -p "$ASSETS"
mkdir -p "$ASSETS/licenses"; cp "$ROOT/libs/licenses/"* "$ASSETS/licenses/"

step "aapt2 compile + link (min $MIN_SDK, target 36, vc $VC, vn $VN)"
"$BT/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$BUILD/compiled/res.zip"
"$BT/aapt2" link -o "$BUILD/base.apk" -I "$ANDROID_JAR" --manifest "$ROOT/app/src/main/AndroidManifest.xml" -A "$ASSETS" \
  --java "$BUILD/gen" --proguard "$BUILD/aapt2-rules.pro" --proguard-conditional-keep-rules \
  --min-sdk-version $MIN_SDK --target-sdk-version 36 --version-code "$VC" --version-name "$VN" "$BUILD/compiled/res.zip"
RJ="$BUILD/gen/$PKG_PATH/R.java"; [ -f "$RJ" ] || die "aapt2 produced no R.java"
mapfile -t RT_JARS < <(core_runtime_jars "$ROOT")
mapfile -t CO_JARS < <(core_compile_only_jars "$ROOT")

step "kotlinc + javac"
mapfile -t KT < <(find "$ROOT/app/src/main/java" -name '*.kt' | LC_ALL=C sort)
mapfile -t JV < <(find "$ROOT/app/src/main/java" -name '*.java' | LC_ALL=C sort)
CP="$ANDROID_JAR:$ANNOT"; for j in "${RT_JARS[@]}" "${CO_JARS[@]}"; do CP="$CP:$j"; done
"$KOTLINC" $KJ "${KT[@]}" "${JV[@]}" "$RJ" -classpath "$CP" -jvm-target 1.8 -no-reflect -d "$BUILD/classes" \
  > "$BUILD/kotlinc.log" 2>&1 || { { grep -E 'error:' "$BUILD/kotlinc.log" | head -80 || true; } >&2; tail -40 "$BUILD/kotlinc.log" >&2; die "kotlinc failed"; }
"$JAVA_HOME/bin/javac" -J-Xmx400m --release 8 -nowarn -encoding UTF-8 -classpath "$BUILD/classes:$CP:$KSTDLIB" \
  -d "$BUILD/classes" "$RJ" "${JV[@]}" > "$BUILD/javac.log" 2>&1 || { head -40 "$BUILD/javac.log" >&2; die "javac failed"; }
CJ="$BUILD/classes.jar"; (cd "$BUILD/classes" && "$JAVA_HOME/bin/jar" cf "$CJ" .)

step "R8 --release --min-api $MIN_SDK"
PG="$BUILD/r8-rules.pro"
{ cat "$BUILD/aapt2-rules.pro" "$ROOT/tools/core_r8_rules.pro"
  for extra in "$ROOT/libs/keep-rules.pro" "$ROOT/tools/term_keep.pro" "$ROOT/tools/ui_keep.pro"; do [ -f "$extra" ] && cat "$extra"; done; } > "$PG"
[ "${CONSOLU_OBFUSCATE:-0}" = 1 ] && sed -i 's/^-dontobfuscate$/# -dontobfuscate/' "$PG"
R8CP=(); for j in "${CO_JARS[@]}"; do R8CP+=(--classpath "$j"); done
"$JAVA_HOME/bin/java" -Xmx${CONSOLU_R8_HEAP:-900m} -XX:+UseSerialGC -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 \
  --release --min-api $MIN_SDK --lib "$ANDROID_JAR" "${R8CP[@]}" --output "$BUILD/dex" --pg-conf "$PG" \
  --pg-map-output "$BUILD/mapping.txt" "$CJ" "$KSTDLIB" "${RT_JARS[@]}" > "$BUILD/r8.log" 2>&1 \
  || { { grep -v "Missing class.*kotlin" "$BUILD/r8.log" | head -60 || true; } >&2; die "R8 failed"; }
"$BT/dexdump" -l plain "$BUILD/dex"/classes*.dex 2>/dev/null | grep "Class descriptor" > "$BUILD/dex-classes.txt"
for c in $(python3 - "$ROOT/app/src/main/AndroidManifest.xml" <<'PY'
import sys, xml.etree.ElementTree as ET
A = "{http://schemas.android.com/apk/res/android}"
m = ET.parse(sys.argv[1]).getroot(); pkg = m.get("package") or "com.lulabs.consolu"
for kind in ("activity", "service", "receiver", "provider"):
    for e in m.iter(kind):
        n = e.get(A + "name"); print(pkg + n if n.startswith(".") else n)
PY
); do grep -q "'L${c//.//};'" "$BUILD/dex-classes.txt" || die "manifest component $c missing from dex"; done

step "package + zipalign + sign (v2+v3)"
cp "$BUILD/base.apk" "$BUILD/unsigned.apk"; python3 - "$BUILD/unsigned.apk" "$BUILD/dex" <<'PY'
import sys, os, glob, zipfile
with zipfile.ZipFile(sys.argv[1], "a", zipfile.ZIP_DEFLATED) as z:
    for f in sorted(glob.glob(os.path.join(sys.argv[2], "classes*.dex"))):
        zi = zipfile.ZipInfo(os.path.basename(f), (1981, 1, 1, 1, 1, 2)); zi.compress_type = zipfile.ZIP_DEFLATED
        z.writestr(zi, open(f, "rb").read())
PY
"$BT/zipalign" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
KEYPASS=()
if [ -n "${CONSOLU_KEYSTORE:-}" ]; then
  KS="$CONSOLU_KEYSTORE"; ALIAS="${CONSOLU_KEY_ALIAS:?set CONSOLU_KEY_ALIAS}"; KP="${CONSOLU_KS_PASS_FILE:?set CONSOLU_KS_PASS_FILE}"
  case "$(cd "$(dirname "$KS")" && pwd)/" in "$ROOT/"*) die "keystore must live outside the project tree";; esac
  [ -n "${CONSOLU_KEY_PASS_FILE:-}" ] && KEYPASS=(--key-pass "file:$CONSOLU_KEY_PASS_FILE")
else
  KS="$BUILD/throwaway.p12"; ALIAS=throwaway; KP="$BUILD/throwaway.pass"
  head -c 18 /dev/urandom | base64 > "$KP"
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KS" -storetype PKCS12 -alias $ALIAS -keyalg EC -groupname secp256r1 \
    -dname "CN=Consolu test build" -validity 365 -storepass:file "$KP" -keypass:file "$KP" >/dev/null 2>&1 || die "keytool failed"
  echo "signing with a throwaway key (set CONSOLU_KEYSTORE for a release key)"
fi
"$BT/apksigner" sign --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
  --ks "$KS" --ks-key-alias "$ALIAS" --ks-pass "file:$KP" "${KEYPASS[@]}" --out "$OUT" "$BUILD/aligned.apk"
rm -f "$OUT.idsig"

step "gates"
"$BT/apksigner" verify "$OUT" || die "apksigner verify failed"
BADGING=$("$BT/aapt2" dump badging "$OUT")
grep -q "^package: name='$PKG' versionCode='$VC' versionName='$VN'" <<< "$BADGING" || die "package/version mismatch"
PERMS=$(grep -oE "^uses-permission: name='[^']+'" <<< "$BADGING" | sed "s/.*name='//; s/'$//" | LC_ALL=C sort)
[ "$PERMS" = "$PERMS_OK" ] || die "unexpected permission set: $(tr '\n' ' ' <<< "$PERMS")"
echo "OK $OUT ($(stat -c %s "$OUT") bytes, sha256 $(sha256sum "$OUT" | cut -c1-64))"
