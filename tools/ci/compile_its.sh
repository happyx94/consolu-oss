#!/usr/bin/env bash
# Consolu (Lu Labs) - compile every live test-bed IT without running it (CONSOLU_IT_COMPILE_ONLY=1, CONSOLU_IT unset), so
# the opt-in ITs can't rot unnoticed. No network, no secrets. Used by the release workflow and CI's manual "full" run.
set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."
unset CONSOLU_IT
rc=0
for s in core_it fwd_it ws_it sftp_it edit_it net_integration; do
  if CONSOLU_IT_COMPILE_ONLY=1 bash "tools/$s.sh" > "/tmp/consolu-compile-$s.log" 2>&1 \
     && grep -q '^COMPILE ONLY OK' "/tmp/consolu-compile-$s.log"; then
    echo "PASS compile $s"
  else
    echo "FAIL compile $s"; tail -40 "/tmp/consolu-compile-$s.log"; rc=1
  fi
done
rm -rf build-core-it build-fwd-it build-ws-it build-sftp-it build-edit-it build-net-int
exit $rc
