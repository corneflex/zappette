#!/bin/bash
# Lets the Zappette phone app ask Claude Code questions, over the same Wi-Fi.
#   bash relais.sh            turns the relay on and gives the code to pair a phone
#   bash relais.sh arreter    turns it off and forgets the phones
set -e
DOSSIER="$HOME/.zappette"
ZAPPETTE="$DOSSIER/zappette"
NOM=fr.zappette.relais
PLIST="$HOME/Library/LaunchAgents/$NOM.plist"

if [ "$1" = "arreter" ]; then
  launchctl bootout "gui/$(id -u)/$NOM" 2>/dev/null || true
  rm -f "$PLIST" "$DOSSIER/relais.json" "$DOSSIER/relais-mcp.json"
  echo "Relay off, phones forgotten."
  exit 0
fi

if [ ! -x "$ZAPPETTE" ] || ! grep -q '"tv.host"' "$DOSSIER/zappette.json" 2>/dev/null || ! "$ZAPPETTE" aide | grep -q associer; then
  echo "Run installer.sh first, from the same folder."
  exit 1
fi
CLAUDE=$(command -v claude || true)
for c in "$HOME/.local/bin/claude" /opt/homebrew/bin/claude /usr/local/bin/claude; do
  [ -z "$CLAUDE" ] && [ -x "$c" ] && CLAUDE="$c"
done
if [ -z "$CLAUDE" ]; then
  echo "Claude Code was not found. Install it, run 'claude' once to sign in, then run this command again."
  exit 1
fi

cat <<FIN
The phones you pair will be able to ask Claude Code questions on this Mac.
It can search the web and control the TV, with no access to your files or the Terminal,
unless you open a folder with "~/.zappette/zappette acces <folder>".
Questions count towards your Claude plan's limits.
FIN

xml() { printf '%s' "$1" | sed 's/&/\&amp;/g; s/</\&lt;/g; s/>/\&gt;/g'; }
mkdir -p "$HOME/Library/LaunchAgents"
# A login agent rather than a system service: the Claude sign-in lives in the login keychain.
cat > "$PLIST" <<FIN
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>$NOM</string>
  <key>ProgramArguments</key><array><string>$(xml "$ZAPPETTE")</string><string>relais</string><string>$(xml "$CLAUDE")</string></array>
  <key>EnvironmentVariables</key><dict><key>PATH</key><string>$(xml "$PATH")</string></dict>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>ThrottleInterval</key><integer>10</integer>
  <key>StandardErrorPath</key><string>$(xml "$DOSSIER/relais.log")</string>
</dict></plist>
FIN
launchctl bootout "gui/$(id -u)/$NOM" 2>/dev/null || true
sleep 1
launchctl bootstrap "gui/$(id -u)" "$PLIST"

echo
echo "Test question to Claude Code. If macOS asks for local network or keychain access, accept."
pret=
for _ in 1 2 3 4 5 6 7 8 9 10; do
  if nc -z 127.0.0.1 8766 2>/dev/null; then pret=1; break; fi
  sleep 1
done
if [ -z "$pret" ]; then echo "The relay does not start. Details in ~/.zappette/relais.log"; exit 1; fi
if ! "$ZAPPETTE" essai; then
  echo "The test failed. Fix what is shown above, then run this command again."
  exit 1
fi
echo
"$ZAPPETTE" associer
echo
echo "For another phone: ~/.zappette/zappette associer. To turn it all off: bash relais.sh arreter"
