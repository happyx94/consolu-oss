#!/usr/bin/env bash
# Run every offline JVM / JS suite in tools/ (no network, no device, no test bed). Live test-bed ITs
# (tools/*_it.sh, tools/net_integration.sh) are opt-in and NOT run here: see tools/testbed_image/README.md.
#   bash tools/run_all_tests.sh            # all suites
#   bash tools/run_all_tests.sh fix42 net  # a subset (suite = script name without _test.sh)
# Summary: build-all/summary.txt (one "PASS|FAIL <suite> <seconds>s" line each); exit 1 if any suite failed.
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"; cd "$ROOT"
OUT="$ROOT/build-all"; mkdir -p "$OUT"; : > "$OUT/summary.txt"
if [ $# -gt 0 ]; then SUITES=("$@"); else
  mapfile -t SUITES < <(ls tools/*_test.sh | sed -E 's#tools/(.*)_test\.sh#\1#' | LC_ALL=C sort); SUITES+=(net_unit js); fi
run() {  # name, command...
  local n="$1"; shift; local t=$(date +%s)
  if timeout "${SUITE_TIMEOUT:-3600}" "$@" > "$OUT/$n.log" 2>&1; then r=PASS; else r=FAIL; fi
  printf '%s %s %ss\n' "$r" "$n" "$(( $(date +%s) - t ))" | tee -a "$OUT/summary.txt"
}
for s in "${SUITES[@]}"; do
  case "$s" in
    net_unit) run net_unit bash tools/net_unit.sh ;;
    js) for j in tools/*_js_test.mjs; do b=$(basename "$j" .mjs); run "$b" node "$j"; done ;;
    *) run "$s" bash "tools/${s}_test.sh" ;;
  esac
done
P=$(grep -c '^PASS' "$OUT/summary.txt"); F=$(grep -c '^FAIL' "$OUT/summary.txt")
echo "== $P passed, $F failed"; [ "$F" -eq 0 ]
