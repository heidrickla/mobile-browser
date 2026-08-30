#!/usr/bin/env bash
# Vendors Mozilla's Readability.js (Apache-2.0) into the reader extension.
# Safe to re-run; overwrites the placeholder.
set -euo pipefail

DEST="$(dirname "$0")/../app/src/main/assets/extensions/reader/vendor"
mkdir -p "$DEST"

curl -fL --retry 3 \
  -o "$DEST/Readability.js" \
  https://raw.githubusercontent.com/mozilla/readability/main/Readability.js

curl -fL --retry 3 \
  -o "$DEST/LICENSE-readability.md" \
  https://raw.githubusercontent.com/mozilla/readability/main/LICENSE.md

echo "Vendored Readability.js -> $DEST"
