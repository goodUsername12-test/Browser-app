#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
src=app/src/main/java/com/fable/browser
java -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -Xlint:-options -d "$temp" \
  "$src/util/SiteIconBudget.java" "$src/engine/FrameWindow.java" ci/perf-v84/Measure.java
java -Xms128m -Xmx128m -cp "$temp" Measure
