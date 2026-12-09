#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
python3 "$ROOT/tools/android/sync_strings.py"
python3 "$ROOT/tools/icons/build.py" --kotlin-only
python3 "$ROOT/tools/android/sync_assets.py"
