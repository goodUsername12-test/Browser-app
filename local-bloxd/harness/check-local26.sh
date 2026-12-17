#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
for f in local-bloxd/src/main/assets/bloxd/local_bloxd_engine.js local-bloxd/src/main/assets/bloxd/local26/*.js local-bloxd/harness/*.js; do
    node --check "$f"
done
node local-bloxd/harness/local_room_harness.js
node --test local-bloxd/harness/local26.test.js local-bloxd/harness/challenges.test.js
python3 local-bloxd/harness/static_audit.py
