#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
src=app/src/main/java/com/fable/browser
java -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -Xlint:all,-options -Werror -d "$temp" \
  "$src/util/DisplayPacing.java" "$src/util/SiteIconBudget.java" "$src/engine/FrameWindow.java" ci/perf-v84/Check.java
java -cp "$temp" Check "$temp"
