# Zappette

[![Build and test](https://github.com/corneflex/zappette/actions/workflows/ci.yml/badge.svg)](https://github.com/corneflex/zappette/actions/workflows/ci.yml)

An Android remote for Android TV and Google TV sets, a companion app for the TV itself, and an MCP server that lets Claude drive it all. Built for French TV; the apps are in French.

![Zappette's home on the TV: tonight's programmes, weather, calendar, music and lights](docs/screenshots/tv-home.jpg)

| Remote | Menus | Music | Lights |
| --- | --- | --- | --- |
| ![D-pad, volume and channels](docs/screenshots/phone-remote.jpg) | ![All the menus](docs/screenshots/phone-menus.jpg) | ![A playlist and the current track](docs/screenshots/phone-music.jpg) | ![Lights by room](docs/screenshots/phone-lights.jpg) |

## What it does

- **Controls the TV** from the phone, a widget, the lock screen or your voice, with nothing to install on the TV.
- **Helps you choose what to watch**: TV guide, films and series from your subscriptions, YouTube.
- **Shows on the TV** the weather, your calendar, photos, and music with lyrics and animations.
- **Controls Smart Life and Tuya lights**, on the beat of the music if you like.
- **Asks Claude**: "a short, beautiful film for tonight", "put Arte on and turn the volume down".

| Tonight on TV | Films |
| --- | --- |
| ![Tonight's programmes](docs/screenshots/tv-tonight.jpg) | ![Films and series from your subscriptions](docs/screenshots/tv-films.jpg) |
| **Music visuals** | **Weather** |
| ![An animated spectrum while a track plays](docs/screenshots/tv-music.jpg) | ![Hour-by-hour weather](docs/screenshots/tv-weather.jpg) |
| **Lights** | **Claude** |
| ![Lights by room](docs/screenshots/tv-lights.jpg) | ![An answer from Claude with three films](docs/screenshots/tv-claude.jpg) |

<details><summary>More screens</summary>

![YouTube on the TV](docs/screenshots/tv-youtube.jpg)

| Films | YouTube | Claude |
| --- | --- | --- |
| ![Films](docs/screenshots/phone-films.jpg) | ![YouTube](docs/screenshots/phone-youtube.jpg) | ![Claude](docs/screenshots/phone-claude.jpg) |

</details>

These are the real screens with made-up content. [Set it up](docs/setup.md), or read about every feature in the [guide](docs/guide.md).

## Install

You need [Android Studio](https://developer.android.com/studio), opened once: it brings Java and the Android SDK.

```
git clone https://github.com/corneflex/zappette.git
cd zappette
./install.sh phone              # phone plugged in, USB debugging on
./install.sh tv 192.168.1.20    # optional: the TV app, network debugging on
./install.sh mac                # optional: drive the TV with Claude from a Mac
```

Then open Zappette on the phone, pick the TV and type the code it shows. That is enough to control the TV.

**Next: the [setup guide](docs/setup.md)**, step by step with pictures: pairing, films (TMDB key), Spotify, calendar, photo album, lights, Claude and the TV app. Each is optional and uses your own keys, explained in [Get your keys and links](docs/accounts.md).

Without building anything: the [Actions](https://github.com/corneflex/zappette/actions/workflows/ci.yml) tab keeps the apps from each successful build for thirty days (file `zappette`, GitHub account required).

## Develop

| Folder | Content |
| --- | --- |
| `core/` | the core in plain Kotlin: TV protocol, guide, films, lights, AI tools |
| `app/` | the phone app |
| `tv/`, `tv-logic/` | the TV app; its logic without Android, for the tests |
| `server/`, `mac/` | the MCP server and the Claude Code relay |
| `tools/` | simulated TV, lights and services, screen checks |

```
pip install -r tools/requirements.txt                  # simulated devices; the light tests are skipped without them
./gradlew :core:test :server:test :tv-logic:test

npm install && npx playwright install chromium
npm run screens                                        # checks the screens in a browser
bash tools/screens.sh --servers                        # try the interface with no phone or TV
```

With `--servers`, the phone is at http://localhost:8080 and the TV at http://localhost:8090. The screenshots can then be redone with `node tools/screenshots/art.js && node tools/screenshots/cap.js`, and those of the setup guide with `node tools/screenshots/setup.js`.

GitHub Actions runs all of this on every push and builds both apps and the Mac package.

### Signing

Android and the Mac only accept an update signed with the same key as the installed version. Put that key in `debug.keystore` at the root; Git ignores it. Without it, the apps carry your computer's own debug key and will not install over a version signed differently.

To have GitHub sign them too, store the key in the repository's `SIGNING_KEY` secret (`base64 -i debug.keystore | gh secret set SIGNING_KEY`). A `v2.24` tag then publishes a downloadable release.

The Mac checks the `SIGNER` fingerprint in `server/…/Updates.kt`: replace it if you distribute your own version.

## Credits

This product uses the TMDB API but is not endorsed or certified by TMDB. Streaming availability comes from JustWatch, the TV guide from [Catch-up TV & More](https://github.com/Catch-up-TV-and-More/xmltv), weather from Open-Meteo, lyrics from LRCLIB. [Barlow](app/src/main/assets/fonts/OFL.txt) typeface (OFL), QR code by Kazuhiko Arase (MIT). Channel and service names and logos belong to their owners; no logo is included here.
