#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
bash ci/perf-v84/paired.sh . "${1:-debug}" "${2:-x86_64}"
