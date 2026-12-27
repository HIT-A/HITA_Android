#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root"

python3 scripts/test_check_repository.py
python3 scripts/test_android_resources.py
python3 scripts/check_android_resources.py

# A new branch push has no previous commit. Compare it with stable.
if [[ "${LAYER_BASE_SHA:-}" =~ ^0+$ ]]; then
  LAYER_BASE_SHA=origin/main
fi
args=()
if [[ -n "${LAYER_BASE_SHA:-}" ]]; then
  args+=(--base-ref "$LAYER_BASE_SHA")
fi

exec python3 scripts/check_repository.py --root "$root" "${args[@]}"
