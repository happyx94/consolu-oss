#!/usr/bin/env bash
# Consolu lane ui04-power (0.4 "Power"): JVM tests of the pure helpers ui/snippets/SnippetText.kt and
# ui/workspace/ForwardTester.kt (no android.*), with core/model/*.kt + core/power/SnippetTemplate.kt (data04) and, for the
# sec-0.4 SN-2 builtin quoting, core/edit/Validators.kt (+ EditTypes.kt, sftp/RemoteFs.kt it needs; all pure JVM).
# ForwardTesterTest opens throwaway loopback servers on 127.0.0.1 (ephemeral ports) only; nothing leaves the machine.
# Small (8 files): locally it runs under /tmp/consolu-kotlinc.lock with -J-Xmx700m; on a build host under /tmp/pg-heavy.lock.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=/dev/null
source "$ROOT/tools/env.sh"
OUT="$ROOT/build-ui04power-test"
SRC="$ROOT/app/src/main/java/$PKG_PATH"
rm -rf "$OUT"; mkdir -p "$OUT/classes"
exec > >(tee "$OUT/report.txt") 2>&1
echo "== ui04power JVM test on $(hostname) $(uname -m)"
UNDER=("$SRC/ui/snippets/SnippetText.kt" "$SRC/ui/workspace/ForwardTester.kt")
for f in "${UNDER[@]}"; do
  if grep -n -E '^import android\.' "$f"; then echo "GATE FAIL: android.* import in $f"; exit 1; fi
done
echo "gate: SnippetText.kt + ForwardTester.kt have no android.* import"
if [ -n "${CONSOLU_RUN_ID:-}" ] || [ -n "${CONSOLU_HEAVY_LOCK:-}" ]; then
  exec 7>/tmp/pg-heavy.lock; T=$(date +%s); flock -w 1800 7 || { echo "pg-heavy lock busy" >&2; exit 3; }
  echo "pg-heavy lock after $(( $(date +%s) - T )) s"
else
  exec 7>/tmp/consolu-kotlinc.lock; flock -w 600 7 || { echo "kotlinc lock busy" >&2; exit 3; }
fi
T=$(date +%s)
"$KOTLINC" -J-Xmx700m "${UNDER[@]}" "$SRC"/core/model/*.kt "$SRC/core/power/SnippetTemplate.kt" \
  "$SRC/core/edit/Validators.kt" "$SRC/core/edit/EditTypes.kt" "$SRC/core/sftp/RemoteFs.kt" \
  "$ROOT/test/jvm/p4p/SnippetTextTest.kt" "$ROOT/test/jvm/p4p/ForwardTesterTest.kt" \
  -jvm-target 1.8 -no-reflect -nowarn -d "$OUT/classes" > "$OUT/kotlinc.log" 2>&1 || { cat "$OUT/kotlinc.log"; echo "COMPILE FAILED"; exit 1; }
echo "compile: $(( $(date +%s) - T )) s"
rc=0
# -Djava.net.preferIPv4Stack=true: on the dev VM every IPv6 / v4-mapped TCP connect (the JVM's default dual-stack socket)
# is transparently redirected to the runtime's egress proxy, so a loopback test would talk to the proxy instead of its own
# throwaway server (measured 14:53 Nov 13: ::ffff:127.0.0.1:<closed> "connects" to the proxy). Plain AF_INET is not touched.
# Harmless on a build host. The app itself is unaffected (Android, no such proxy).
JOPT=(-Xmx256m -Djava.net.preferIPv4Stack=true)
"$JAVA_HOME/bin/java" "${JOPT[@]}" -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.ui.snippets.SnippetTextTestKt || rc=1
"$JAVA_HOME/bin/java" "${JOPT[@]}" -cp "$OUT/classes:$KSTDLIB" com.lulabs.consolu.ui.workspace.ForwardTesterTestKt || rc=1
echo "ui04power_test exit $rc"
exit $rc
