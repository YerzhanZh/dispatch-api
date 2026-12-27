#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
bash scripts/build.sh
exec java -cp build/classes dev.dispatch.DispatchServer "${1:-8080}"
