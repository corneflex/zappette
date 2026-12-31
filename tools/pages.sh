#!/bin/bash
# Scripts of one page share their names: a duplicate would make Android reject a whole file.
set -e
cd "$(dirname "$0")/.."
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
page() { local module=$1; shift; : > "$tmp/page.js"; for j in "$@"; do cat "$module/src/main/assets/$j.js" >> "$tmp/page.js"; echo >> "$tmp/page.js"; done; node --check "$tmp/page.js"; echo "ok   $module: $*"; }
page app app a2ui viewer plus updates beam alone day quick rooms scenarios
page tv qrcode sounds scenes pulse visu tv
page tv sounds player
