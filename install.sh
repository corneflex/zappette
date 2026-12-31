#!/bin/bash
# Builds and installs Zappette. Needs Java 17+ (the one in Android Studio is fine) and the Android SDK.
#   ./install.sh phone              on the phone plugged in over USB
#   ./install.sh tv 192.168.1.20    on the TV, with network debugging on
#   ./install.sh mac                Mac part: pairs with the TV and registers with Claude
#   ./install.sh package            builds everything into dist/, installs nothing
set -e
cd "$(dirname "$0")"
stop() { echo "$1" >&2; exit 1; }
usage() { sed -n '3,6s/^# *//p' "$0"; exit "${1:-0}"; }

java_ok() { [ -x "$1/bin/java" ] && [ "$("$1/bin/java" -XshowSettings:properties -version 2>&1 | sed -n 's/.*java.specification.version = //p' | cut -d. -f1)" -ge 17 ] 2>/dev/null; }
find_java() {
  local d
  for d in "$JAVA_HOME" "$(/usr/libexec/java_home -v 17+ 2>/dev/null)" /Applications/Android\ Studio*.app/Contents/jbr/Contents/Home "$HOME"/Applications/Android\ Studio*.app/Contents/jbr/Contents/Home /opt/homebrew/opt/openjdk*/libexec/openjdk.jdk/Contents/Home /opt/android-studio/jbr /usr/lib/jvm/*; do
    java_ok "$d" && { export JAVA_HOME="$d"; return; }
  done
  stop "Java 17 or later is missing. Install Android Studio, or run \"brew install openjdk@21\"."
}
find_sdk() {
  local d
  for d in "$ANDROID_HOME" "$ANDROID_SDK_ROOT" "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do
    [ -n "$d" ] && [ -d "$d" ] && { export ANDROID_HOME="$d"; return; }
  done
  [ -f local.properties ] || stop "The Android SDK is missing. Open Android Studio once: it installs it."
}
adb_() { if command -v adb >/dev/null; then adb "$@"; else "$ANDROID_HOME/platform-tools/adb" "$@"; fi; }
put() { # put <device or empty> <apk>
  local out
  out=$(adb_ ${1:+-s "$1"} install -r "$2" 2>&1) && { echo "Installed."; return; }
  echo "$out" >&2
  case "$out" in
    *UPDATE_INCOMPATIBLE*) stop "A version signed with another key is already there. Put its key in debug.keystore, or uninstall it first (its settings will be lost)." ;;
    *"no devices"*) stop "No device found. Plug in the phone and turn on USB debugging." ;;
    *) stop "Installation failed." ;;
  esac
}
version() { sed -n 's/.*versionName = "\(.*\)".*/\1/p' "$1/build.gradle.kts"; }

case "$1" in
  phone) find_java; find_sdk; ./gradlew :app:assembleDebug; put "" app/build/outputs/apk/debug/app-debug.apk ;;
  tv)
    [ -n "$2" ] || stop "Give the TV's address: ./install.sh tv 192.168.1.20"
    find_java; find_sdk; ./gradlew :tv:assembleDebug
    adb_ connect "$2:5555"
    echo "If the TV asks for permission, accept it."; adb_ -s "$2:5555" wait-for-device
    put "$2:5555" tv/build/outputs/apk/debug/tv-debug.apk ;;
  mac)
    [ "$(uname)" = Darwin ] || stop "The Mac part only installs on a Mac."
    find_java; find_sdk; ./gradlew :server:macZip
    tmp=$(mktemp -d); unzip -q server/build/distributions/zappette-mac.zip -d "$tmp"
    bash "$tmp/zappette-mac/installer.sh"; rm -rf "$tmp" ;;
  package)
    find_java; find_sdk; ./gradlew :app:assembleDebug :tv:assembleDebug :server:macZip
    v=$(version app); t=$(version tv); name=zappette-mac-$v
    rm -rf dist; mkdir -p dist
    cp app/build/outputs/apk/debug/app-debug.apk "dist/Zappette-$v.apk"
    cp tv/build/outputs/apk/debug/tv-debug.apk "dist/Zappette-TV-$t.apk"
    unzip -q server/build/distributions/zappette-mac.zip -d dist; mv dist/zappette-mac "dist/$name"
    cp dist/*.apk "dist/$name/"; echo "$v" > "dist/$name/VERSION"
    (cd dist && zip -qr "$name.zip" "$name" && rm -r "$name")
    # An installed Mac only accepts an update signed with the same key as the apps.
    if [ -f debug.keystore ]; then "$JAVA_HOME/bin/jarsigner" -keystore debug.keystore -storepass android "dist/$name.zip" androiddebugkey >/dev/null; echo "Mac package signed."; fi
    ls -l dist ;;
  ""|-h|--help) usage ;;
  *) usage 1 ;;
esac
