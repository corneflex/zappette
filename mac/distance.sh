#!/bin/bash
# Makes Zappette reachable from the Claude app (phone and web), through a Tailscale Funnel HTTPS tunnel.
#   bash distance.sh            turns access on
#   bash distance.sh arreter    turns it off
set -e
ZAPPETTE="$HOME/.zappette/zappette"
PLIST=/Library/LaunchDaemons/fr.zappette.mcp.plist
PORT=8765

TAILSCALE=$(command -v tailscale || true)
[ -z "$TAILSCALE" ] && [ -x /Applications/Tailscale.app/Contents/MacOS/Tailscale ] && TAILSCALE=/Applications/Tailscale.app/Contents/MacOS/Tailscale

if [ "$1" = "arreter" ]; then
  [ -n "$TAILSCALE" ] && "$TAILSCALE" funnel --https=443 off || true
  sudo launchctl bootout system "$PLIST" 2>/dev/null || true
  sudo rm -f "$PLIST"
  echo "Remote access is off. Remember to remove the connector in Claude."
  exit 0
fi

if [ ! -x "$ZAPPETTE" ] || ! grep -q '"tv.host"' "$HOME/.zappette/zappette.json" 2>/dev/null; then
  echo "Run installer.sh first to pair this Mac with the TV."
  exit 1
fi
if [ -z "$TAILSCALE" ]; then
  echo "Tailscale is missing. Install it from https://tailscale.com/download, sign in, then run this command again."
  exit 1
fi

cat <<FIN
This Mac will publish an Internet address that leads to Zappette and nothing else.
It needs a secret token, but anyone who got hold of it could control your TV.
The server will start with the Mac, which requires your login password.
FIN
read -r -p "Continue? (y/N) " accord
case "$accord" in y*|Y*|o*|O*) ;; *) echo "Nothing was changed."; exit 0 ;; esac

# A system service rather than a login one: macOS lets it reach the local network without asking.
sudo tee "$PLIST" >/dev/null <<FIN
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>fr.zappette.mcp</string>
  <key>ProgramArguments</key><array><string>$ZAPPETTE</string><string>service</string></array>
  <key>UserName</key><string>$(id -un)</string>
  <key>EnvironmentVariables</key><dict><key>HOME</key><string>$HOME</string></dict>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>ThrottleInterval</key><integer>10</integer>
  <key>StandardErrorPath</key><string>$HOME/.zappette/service.log</string>
</dict></plist>
FIN
sudo chown root:wheel "$PLIST"
sudo chmod 644 "$PLIST"
JETON=$("$ZAPPETTE" jeton 2>/dev/null)
sudo launchctl bootout system "$PLIST" 2>/dev/null || true
sudo launchctl bootstrap system "$PLIST"

echo "Starting the server…"
for _ in 1 2 3 4 5 6 7 8 9 10; do
  code=$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$PORT/mcp" || true)
  [ "$code" = 401 ] && break
  sleep 1
done
if [ "$code" != 401 ]; then echo "The server does not answer. Details in ~/.zappette/service.log"; exit 1; fi

"$TAILSCALE" funnel --bg "$PORT"
ADRESSE=$("$TAILSCALE" funnel status 2>/dev/null | grep -o 'https://[^ /]*' | head -1)

cat <<FIN

All set. On https://claude.ai/customize/connectors:
  1. Add > Add custom connector
  2. Address: ${ADRESSE:-https://your-mac.your-network.ts.net}/mcp
  3. Sign-in method: API key, sent as "Authorization: Bearer"
  4. Key: $JETON

The Mac must stay on and awake. The address can take ten minutes to work the first time.
To turn it all off: bash distance.sh arreter
FIN
