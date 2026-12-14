#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "${1:?expected source directory}"
variant=${2:-debug}; abi=${3:-x86_64}
case "$variant" in debug) task=:app:assembleDebug ;; release) task=:app:assembleRelease ;; *) echo 'Expected debug or release' >&2; exit 2;; esac
case "$abi" in arm64-v8a|x86_64) ;; *) echo 'Expected arm64-v8a or x86_64' >&2; exit 2;; esac
start=$SECONDS
bash ./gradlew "$task" :app:testDebugUnitTest "-Pfable.abis=$abi" --build-cache --stacktrace
cd "app/build/outputs/apk/$variant"
file="app-$abi-$variant.apk"
test -s "$file"
python3 -B "$here/verify_apk.py" "$file" "$abi" | tee native-check.txt
tail -n 1 native-check.txt > SHA256SUMS
printf 'Gradle through APK preflight: %ss\n' "$((SECONDS-start))"
