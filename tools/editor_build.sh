#!/usr/bin/env bash
# Consolu editor bundle build (lane editor-web). Builds editor-src/ (pinned package-lock.json, esbuild) into ONE sealed
# file app/src/main/assets/editor/editor.html + editor.html.sha256, and the licence texts
# app/src/main/assets/licenses/editor-LICENSES.txt. Fails on any sealing gate (URLs, non-data src/href, CSS url(),
# </script in the bundle, licence outside MIT/ISC/BSD/Apache). Deterministic: same lockfile + sources => same bytes.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/editor-src"
cd "$SRC"
if [ ! -d node_modules ] || ! npm ls --all --omit=optional >/dev/null 2>&1; then
  echo "editor_build: installing pinned dependencies (npm ci)"
  npm ci --no-audit --no-fund >/dev/null
fi
# lockfile must pin every package exactly (no ranges in package.json)
if grep -E '"[~^]|"\*"|latest' package.json >/dev/null; then echo "editor_build: package.json has a version range" >&2; exit 1; fi
node build.mjs "$ROOT"
