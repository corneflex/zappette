#!/bin/bash
# Installs the Zappette MCP server in ~/.zappette, pairs it with the TV and registers it with Claude.
set -e
cd "$(dirname "$0")"
DOSSIER="$HOME/.zappette"

version_java() { "$1" -XshowSettings:properties -version 2>&1 | sed -n 's/.*java.specification.version = //p' | cut -d. -f1; }

trouver_java() {
  local candidats=()
  [ -n "$JAVA_HOME" ] && candidats+=("$JAVA_HOME/bin/java")
  # /usr/bin/java always exists on a Mac, even without Java: ask java_home instead.
  local officiel
  officiel=$(/usr/libexec/java_home -v 11+ 2>/dev/null) && candidats+=("$officiel/bin/java")
  candidats+=(/opt/homebrew/opt/openjdk*/bin/java /usr/local/opt/openjdk*/bin/java)
  local app
  for app in /Applications "$HOME/Applications"; do
    candidats+=("$app"/Android\ Studio*.app/Contents/jbr/Contents/Home/bin/java "$app"/IntelliJ\ IDEA*.app/Contents/jbr/Contents/Home/bin/java)
  done
  candidats+=("$HOME"/.sdkman/candidates/java/current/bin/java "$HOME"/Library/Java/JavaVirtualMachines/*/Contents/Home/bin/java)
  local j v
  for j in "${candidats[@]}"; do
    [ -x "$j" ] || continue
    v=$(version_java "$j")
    if [ -n "$v" ] && [ "$v" -ge 11 ]; then echo "$j"; return 0; fi
  done
  return 1
}

if ! JAVA=$(trouver_java); then
  echo "Java 11 or later is missing. Install it with 'brew install openjdk', then run this command again."
  exit 1
fi
echo "Java: $JAVA"

mkdir -p "$DOSSIER" && chmod 700 "$DOSSIER"
cp zappette.jar "$DOSSIER/zappette.jar"
# The phone app travels with the Mac one: the relay offers it to paired phones.
if ls Zappette-*.apk >/dev/null 2>&1; then
  rm -f "$DOSSIER"/Zappette-*.apk
  cp Zappette-*.apk "$DOSSIER/"
  echo "The phone and TV updates are ready: open Zappette on them to install."
fi
# Full path to Java: Claude Desktop does not know the Terminal's PATH.
cat > "$DOSSIER/zappette" <<FIN
#!/bin/bash
exec "$JAVA" -Xmx128m -XX:TieredStopAtLevel=1 -Djava.awt.headless=true -Djava.net.preferIPv4Stack=true -Dfile.encoding=UTF-8 -jar "$DOSSIER/zappette.jar" "\$@"
FIN
chmod 755 "$DOSSIER/zappette"

echo
# An old version still running would overwrite the new settings. Claude restarts its own.
pkill -f "$DOSSIER/zappette.jar (mcp|appairer)" 2>/dev/null || true
if grep -q '"tv.host"' "$DOSSIER/zappette.json" 2>/dev/null && ! grep -q '"secret.identity.tv.cert"' "$DOSSIER/zappette.json"; then
  echo "Pairing must be done once more: this Mac now has its own name, so it is no longer mistaken for the phone."
  refaire=o
elif [ -f "$DOSSIER/zappette.json" ] && grep -q '"tv.host"' "$DOSSIER/zappette.json"; then
  read -r -p "This Mac is already paired. Pair again? (y/N) " refaire
else
  refaire=o
fi
case "$refaire" in y*|Y*|o*|O*) "$DOSSIER/zappette" appairer "$1" ;; esac

echo
CLAUDE=$(command -v claude || true)
[ -z "$CLAUDE" ] && [ -x "$HOME/.local/bin/claude" ] && CLAUDE="$HOME/.local/bin/claude"
if [ -n "$CLAUDE" ]; then
  "$CLAUDE" mcp remove --scope user zappette-mac >/dev/null 2>&1 || true
  "$CLAUDE" mcp add --scope user zappette-mac -- "$DOSSIER/zappette" mcp >/dev/null
  echo "Zappette was added to Claude Code."
fi
if [ -d "$HOME/Library/Application Support/Claude" ]; then
  "$DOSSIER/zappette" desktop "$DOSSIER/zappette"
  echo "Quit Claude Desktop (Cmd+Q) and reopen it to see Zappette."
fi
if [ -z "$CLAUDE" ] && [ ! -d "$HOME/Library/Application Support/Claude" ]; then
  echo "Neither Claude Code nor Claude Desktop was found. Command to give them: $DOSSIER/zappette mcp"
fi
# The Claude Code relay, if active, must pick up the new version.
launchctl kickstart -k "gui/$(id -u)/fr.zappette.relais" >/dev/null 2>&1 || true
echo
echo "Done. Try: ~/.zappette/zappette \"mets Arte\""
