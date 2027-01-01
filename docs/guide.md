# Zappette guide

[Back to the overview](../README.md) · [Set up Zappette](setup.md)

An Android remote for TCL and other TVs running Android TV or Google TV, with an assistant and an MCP server so an AI can drive the TV. The apps are in French: names in **bold** below are the labels you will see, followed by their meaning where it helps.

## First use

Step by step, with pictures and every account: [Set up Zappette](setup.md). In short:

1. Install Zappette on the phone (Android 8 or later), on the same Wi-Fi as the TV.
2. Pick the TV in the list, then type the 6-character code it shows.
3. Put a broadcast channel on screen and tap **Réglages > La TV affiche une chaîne en ce moment** (Settings > The TV is showing a channel right now). Zappette then knows how to get back to live TV before changing channel from Netflix or the home screen.

To add an app missing from the list: open it on the TV, then **Applis > Ajouter l'appli affichée sur la TV** (Apps > Add the app shown on the TV).

On first launch the app downloads official channel logos from the [tv-logos](https://github.com/tv-logo/tv-logos) collection and keeps them on the phone. They are in neither the APK nor this project: they are their owners' trademarks. **Programmes > Modifier** (Edit) lets you find another one or use a picture from the phone.

## Day to day

Three tabs: **Touches** (the remote), **Zappette** (all the menus: programmes, films, YouTube, music, weather, calendar, photos, home, apps, radio, scenarios) and **Demander** (Ask).

- **Touchpad** (pink button, left of the favourites): slide to move the selection, tap to confirm, hold for a long OK. The app remembers your choice.
- **Poster** (orange button, right): the programme's picture full screen, with volume, pause and previous/next channel. It is the guide's picture, not the TV image.
- **Films**: posters, summaries, ratings, cast and trailers, with the platforms that carry each title in France. Filters keep one subscription, one genre or rentals. "Regarder sur Netflix" (Watch on Netflix) goes through the Google TV page and needs the screen reading permission; the first time, a sheet asks for it, then starts the title. Zappette never rents or buys anything.
  You need a free [TMDB](https://www.themoviedb.org/settings/api) key, pasted once; it stays encrypted on the phone. This product uses the TMDB API but is not endorsed or certified by TMDB. Platforms come from JustWatch.
- **Pour toi** (For you): ideas based on titles you like or keep, available in your subscriptions, minus those you have seen. These choices stay on the phone; they are attached to your AI questions about what to watch.
- **Netflix, Prime Video and Disney+** (Applis): the app opens on the TV and its catalogue shows on the phone. Their own lists and resume points are not accessible.
- **Pictures in Demander**: films, series, current or evening programmes and YouTube videos the AI mentions appear below its answer; tap one for its page or to play it.
- **Actor photos**: "show me the cast of Dune" shows the cast in pictures. Tapping a face opens their page and films, as in a film's page. Photos come from TMDB, otherwise Wikipedia; a person with no exact match has none.
- **Full-screen pictures**: any picture from an answer, film or actor page opens large. Swipe for the next, pinch or double-tap to zoom, pull down to close. You also get the description, the author, a slideshow, the page, "ask Claude", and sending to the TV through its Chromecast (it replaces what is on, and goes away when you close). The AI can also compose a gallery about a film, person or place, as a strip, a mosaic or a slideshow.
- **AI-composed interfaces** (Demander, with the Mac or an API key): Claude can answer with choices, sliders, lists, tabs, pictures, lights or channels, using Google's open [A2UI 1.0](https://a2ui.org) standard. The phone draws them itself: no AI code runs, a button only acts when tapped, and pictures only come from TMDB, Wikipedia, YouTube and TV guides. No password fields, no purchases. In a voice conversation the AI answers without an interface. Mac and phone must both be on 2.3, or 2.4 for galleries.
- **YouTube** (Applis > YouTube): search by keyboard or voice, choose among thumbnails, and the video opens on the TV. The bookmark keeps it for later. A long press on the tile shows the other pages.
- **Programmes**: shows what is on now or tonight, with its picture. Tap an evening programme to read its summary, switch to it on time, or be told two minutes before. The guide comes from [Catch-up TV & More](https://github.com/Catch-up-TV-and-More/xmltv), with Télérama's stars; Free's other channels come from OQEE's public guide, without ratings.
- **Grille** (Grid): Programmes > Grille shows all your channels on a timeline, from now to tomorrow evening. Tap a programme for its picture, summary, director and cast when the guide has them.
  The **Favorites**, **Films** and **Sport** buttons narrow it down; a genre is shown as a list by time, and combines with your favourites.
- **Tonight's films**: around 8:30 pm, a notification lists the films Télérama rates 4 or 5 stars that are on your channels that evening. **Réglages > Notifications** to keep only 5 stars, or none.
- **Updates**: share the `zappette-mac-<version>.zip` package to Zappette on the phone (or drop it in `~/.zappette/a-installer` on the Mac), then **Tout mettre à jour** (Update everything) updates the Mac, the TV and the phone, in that order. The Mac only accepts a package signed with Zappette's certificate, never an older version, keeps the old program in `~/.zappette/sauvegarde-<version>` and goes back to it by itself if the new one does not start. On the TV, installation goes through ADB from the Mac; otherwise Android asks for confirmation on the TV. The first time, you must allow Zappette to install apps on the phone.
- **Scenes**: "Bonne nuit" (Good night) turns off the lights then the TV, "Matin" (Morning) shows the time, weather and today's calendar on the TV and starts a radio station. They can be edited and scheduled like any scenario.
- **Swiping**: Touches, Zappette and Demander sit side by side. Move between them by finger or with the bottom bar; keys, touchpads, sliders and scrolling rows keep their own gesture.
- **Resuming**: the Zappette tab reopens the screen you left less than half an hour ago; tapped again, it shows all the menus.
- **Zappette TV menus**: tapping a menu opens its screen on the phone without changing the TV; "Afficher sur la TV" (Show on the TV) sends it there. A setting in Zappette > Zappette TV settings makes that automatic. A video started with the TV remote opens its controls on the phone.
- **Lock screen**: when the TV is on, the phone shows the current programme, with previous and next channel, pause and volume. The phone's volume buttons then control the TV. You must have opened the app once since the TV came on. **Réglages > Télé** turns it off.
- **Pour toi ce soir** (For you tonight): three ideas, based on the stars, your favourites and films.
- **Chercher** (Search): your channels, apps and radios, programmes until tomorrow evening, then YouTube or Google TV on the TV (Google TV needs the screen reading permission).
- **Adding a channel**: the Programmes menu offers all of Free's channels, with number and logo. The list comes from OQEE's public service plan; the app keeps a copy. Manual entry remains possible.
- **Applis** (Apps): the top card shows the app on screen, what it is playing if the TV allows it, and goes back to the last channel. A long press on an app lets you close it, put it first or remove it; **Modifier** shows arrows to sort them.
- **Netflix and YouTube**: a long press on the app opens a title, a shared link, or the Films, Series and Subscriptions pages. "Films Netflix" has its own tile, and "Ajouter un raccourci depuis un lien" (Add a shortcut from a link) creates more. "Mets Lupin sur Netflix" (Play Lupin on Netflix) works in Demander even without AI, as for Prime Video and Disney+: Zappette opens the title's page in Google TV and presses "Watch", never a rental or purchase. It needs the screen reading permission. Netflix may ask for the profile before playing.
- **Keep it for later**: ask the AI. The list is shared by all the apps and stays on the device that answers (the Mac with Claude Code, the phone with an API key).
- **TV photo** (Demander, with the Mac or an API key): Netflix hides its screen from every app. Photograph the TV, and Claude says what is shown or sends the arrow keys. A long press on the camera takes a picture from the gallery. The photo is shrunk, then deleted from the phone; it stays in the Claude Code conversation on the Mac.
- **Scénarios** (Zappette tab): several things in one tap. Each card starts its scenario; a second tap, even while it is running, puts everything back as it was: lights, channel or app, volume, music, TV on or off. Only what the scenario touched comes back; an app is reopened, not the film inside it. The pencil opens the editor, the clock schedules.
  - **Editor**: choose lights, switches and plugs by room and what they do (off, on, mood, white, colour), a channel, an app, a page of Zappette, a remote key, a radio, Spotify, a YouTube video, the volume, a pause, or a written order. The clock on a step delays it, the handle moves it. "Essayer" (Try) runs the draft without saving it, then puts things back. An unsaved draft waits at the top of the list.
  - **Créer avec l'IA** (with the Mac or an API key): describe the moment, Claude writes the steps from your own devices, channels and apps; what does not exist is removed and named. Nothing is saved or run before you do it. "Crée un scénario pour…" works in Demander too. Mac and phone must both be on 2.24.
  - By voice, "lance Soirée film" always starts, and "annule le scénario" or "remets comme avant" goes back. Data and rules: [scenarios.md](scenarios.md).
- **Timer** (clock at the top): "éteins dans 30 minutes" (turn off in 30 minutes), "mets TF1 à 21h05", "enregistre France 2 à 21h10" (record). Orders survive a phone restart.
- **Logos**: app logos come from [dashboard-icons](https://github.com/homarr-labs/dashboard-icons) and Wikimedia, radio logos from Wikimedia and Wikipedia. They are downloaded once, then kept on the phone.
- **Vibration**: every button vibrates, on all screens and on the widget. OK and long presses feel stronger, a repeat weaker, and a tab change gives two beats. **Réglages > Télé** sets the strength or turns it off. It does not depend on the system's touch feedback.
- **Sharing**: from YouTube or a browser, Share > **Ouvrir sur la TV** (Open on the TV).
- **Maison** (Home, Zappette tab): turns Smart Life or Tuya lights and plugs on and off, dims and colours them, by room. Sliding on a tile sets the brightness, and the ⋯ button opens whites, colour wheel and moods (normal, dimmed, night club, alternating colours). Recent lamps play these colour sequences by themselves; older ones need Zappette to stay open. Claude can compose a mood you describe freely, after the "Piloter avec l'IA" (Control with AI) consent if it goes through the Mac. "Ambiance cinéma" (Cinema mood) lowers the lights that are on and raises them during a pause made from Zappette. In Demander: "éteins le salon" (turn off the living room), "lampe de lecture à 30 %", "mode cinéma". The first connection goes through a free project on platform.tuya.com (the app walks you through it), only to get each device's key; orders then go straight over Wi-Fi, and through Tuya if the device does not answer. Heating, locks and shutters are left out on purpose.
- **Wall switches** (Maison): one item per button. If a switch feeds smart bulbs, choose them in its settings: it stays on when the room is off and turns back on when a bulb needs it.
- **Voice conversation** (Demander, waves button): you speak, Claude acts, answers aloud, then listens again. "Merci, c'est tout" (Thanks, that's all) or "stop" ends it, and two silences close the microphone. Listening and speech are the phone's own.
- **Widget and tile**: three widgets to choose from (bar, standard, remote), all resizable. Depending on space: programme title and picture, volume, pause, channels, favourites, d-pad and OK, off. The "TV muette" (Mute TV) tile can be added to the quick settings.

## Zappette on the TV

Without the TV, or when Zappette is not on its screen, the phone plays YouTube, weather, calendar, photos and Spotify itself (`core/…/Contents.kt`, the same class as on the TV, and `alone.js`). Its accounts are its own: calendar and album are copied from the TV on request, Spotify is connected on the phone. Started and kept videos merge as soon as the two meet again.

`Zappette-TV.apk` (`tv/` folder, id `fr.zappette.tv`) is a separate Android TV app, version 1.17.1. It works on its own; Zappette 2.24.1 on the phone or Mac can also drive it (`core/Pilot.kt`: port 8771, open only while Zappette is on screen, requests encrypted with a key that the person approves on the TV) and send it channels, lights and films (subscriptions, ratings and TMDB key).

- **Programmes**: now, tonight, tomorrow, films, grid. OK opens the page, then the channel in OQEE by Free. Keys 0 to 9 also change channel.
- **Pour toi**: films and series from your subscriptions, with posters, ratings, trailer and opening on the platform. Disney+ and Prime Video open on a search for the title, the others on its Google TV page. Data from TMDB and JustWatch.
- **YouTube**: resume, news from followed channels, suggestions, search, playlists. No account: Google gives no app an account's history or recommendations, so what is started, followed or kept stays on the TV. Playlists, channels and videos are added by address, on the settings page. The player is YouTube's own, driven by the remote; a video that refuses to play there opens in the YouTube app.
- **Music visuals**: 32 animations sorted by family (`tv/src/main/assets/scenes.js`, thumbnails in `fonds/`), with favourites and "Automatique" (a different one per track, in the cover's colours), clip, and timed lyrics from LRCLIB (free, no account: it receives title, artist and length; nothing is kept on the TV). Lamps can follow the animation, each with its own colour (up to twelve, over Wi-Fi only, never a plug or switch); each then goes back to its previous setting.
- **Queue**: Spotify lets an app read what is next and add a track, not reorder it. A new order therefore restarts playback at the same position, with a short gap.
- **Reminders**: an upcoming programme ("Me le rappeler", Remind me) five minutes before, and calendar events one hour before (adjustable). The banner shows over other apps if the TV allows it; otherwise `adb shell appops set fr.zappette.tv SYSTEM_ALERT_WINDOW allow`. Nothing shows while the screen is off.
- **Updates**: included in the phone's "Tout mettre à jour". Without it, "Envoyer à la TV" (Send to the TV) also pairs the TV with the Mac, with rights limited to its updates.
- **Navigation**: Back returns to the previous page, on the same card. The menu keeps pinned pages, "Tout" (All) shows the rest, and a long press pins or removes a page.
- **Sounds**: generated by the page (`sounds.js`), adjustable or off in the settings.
- **Music**: playlists, liked tracks, search and playback through Spotify, with a turntable. It needs a Premium account and an app created on developer.spotify.com (redirect address `http://127.0.0.1:8899/zappette`); the settings page walks you through it. Sound comes from Spotify itself, not Zappette. Radios work without an account.
- **Photos**: a Google Photos album shared by link, about 300 photos at most. Anyone with that link can see the album. It also serves as a screensaver.
- **Weather**: Open-Meteo, no account. **Calendar**: the secret iCal address from Google Calendar, iCloud or Outlook, read only.
- **Maison**: Smart Life lights, switches and plugs, controlled over Wi-Fi from the TV.
- **Settings**: the TV shows a QR code and a ten-character code. The settings page only exists while that screen is open. In Zappette on the phone: **Réglages > Zappette sur la TV**. That transfer is encrypted with the code; the page opened by the QR code travels unencrypted over your home Wi-Fi.
- **Search**: by voice or keyboard, all at once in channels, programmes until tomorrow evening, films and series, YouTube and Spotify. "Un film de Miyazaki" or "avec Omar Sy" searches for a person.
- **Claude**: the question goes through the Mac relay (Mac part 2.8). With the TV button lit, a question asked in Demander appears there at once, with the wait, what Claude is looking up, then its answer. The TV never reaches the folder opened to the phone, and quoted titles come back with their poster.
- **Followed series**: "Suivre les épisodes" (Follow episodes) on a page. Reminder at 6 pm on the day of a new episode (first air dates from TMDB), and five minutes before it is on one of your channels.
- **Film evening**: lights go down, come up during a pause and return at the end. To see other apps' pauses: `adb shell cmd notification allow_listener fr.zappette.tv/fr.zappette.tv.PlaybackListenerService`.
- **TV screensaver**: choose it in Android TV's settings, or with `adb shell settings put secure screensaver_components fr.zappette.tv/fr.zappette.tv.ScreensaverService`. Note the old value first, so you can go back.
- **TV home screen**: the "Ce soir à la télé" (Tonight on TV) row and started videos are offered to the home screen, which may or may not show them (Google TV often limits this).
- "Affiche la météo sur la TV" (Demander), the `tv_zappette` tool or the `zappette://tv/meteo` link open a page.

Installation: `./install.sh tv <TV address>`, `adb install Zappette-TV.apk`, or a USB stick and a file manager on the TV.

## What depends on the TV

- **Recording**: the app sends the Record key. You need a broadcast channel, a USB stick on the TV and a TCL model with PVR. Netflix, Disney+ and other apps cannot be recorded.
- **Channels**: the number goes to the TV's tuner. With an operator box on HDMI, it usually has no effect.
- **Radio**: goes through the built-in Chromecast, with no app to install on the TV. Stream addresses may change; edit them in Applis > Radio.
- **Power on**: only possible if the TV stays reachable in standby (quick start or network standby in its settings).

## Letting an AI drive the TV

**In the app**, Demander tab: simple orders in French ("mets Arte et baisse le son") are understood without a network or account. With a Claude API key, the conversation becomes free-form.

**From a Mac, without the phone**: the Mac pairs with the TV itself and Claude starts the server on demand, with no open port and no token. `./install.sh mac` from the sources, or `bash installer.sh` in the `zappette-mac` package, does everything; `~/.zappette/zappette "mets Arte"` also works from the Terminal. It needs Java 11 or later (Android Studio's is fine).

**From a computer, through the phone**: turn on **Réglages > Serveur MCP**, then copy the command for Claude Code or the configuration for Claude Desktop. The server listens on `http://<phone>:8765/mcp` and requires a token. It is meant for the local network: the connection is not encrypted, so do not expose it to the Internet.

**From the Claude app (phone and web)**: on the Mac, `bash distance.sh` installs a permanent server and publishes it through Tailscale Funnel, over HTTPS and protected by a token. The server only listens to the Mac itself; only the tunnel leads to it. `bash distance.sh arreter` turns it all off.

## Asking Claude Code from the phone

On the Mac, after `installer.sh`, `bash relais.sh` starts a permanent relay and shows an address and a code. Type them in **Réglages > Mac**: the Demander tab then offers Claude Code, with no API key. Questions count towards the limits of the Mac's Claude plan, and the Mac must be on, awake and on the same Wi-Fi.

- **What Claude Code can do**: search and read the web, drive the TV. It has no files, no Terminal, and none of the session's settings, extensions or connectors. If a future version offered another tool, the relay would block the request.
- **Who can ask**: paired phones only. The connection uses TLS on port 8766, and each side checks the other's certificate. The pairing code works once, expires in ten minutes and is cancelled after five errors.
- **Opening a folder**: by default, Claude Code has neither files nor Terminal. `~/.zappette/zappette acces ~/repo/MyProject` opens that folder and the Terminal to paired phones, without asking each time. Its commands are confined by macOS protection: no writing elsewhere, no reading the rest of the home folder, no network (so no `git push`, no `adb`). `acces non` closes it all.
- **Commands**: `~/.zappette/zappette associer` for another phone, `dissocier` to remove one, `essai "question"` to check, `bash relais.sh arreter` to turn everything off.

## OQEE by Free

- **Changing channel**: Zappette opens the channel's link (`oq.ee/channel/…`). If its player is closed, OQEE first reopens the last channel watched, so Zappette sends the link again. Otherwise, the "Ouvrir les chaînes par leur lien OQEE" (Open channels by their OQEE link) setting goes back to numbers.
- **Reading the channel on screen**: the Android TV remote protocol does not give it. With consent, Zappette reads it from OQEE's log over adb (TV network debugging, port 5555), without sending any key. On the phone: Réglages, "Lire la chaîne affichée sur la TV". On the Mac: `~/.zappette/zappette ecran` (`ecran non` to stop). Each device asks the TV for its own approval.
- **Player**: when OQEE is on screen and reading is allowed, the Touches tab shows Start, Skip, Pause, Live and OQEE (languages, info, recording, replay, favourites). In writing: "reprends du début" (start over), "recule de 2 minutes" (back 2 minutes), "reviens au direct" (back to live). OQEE's screen can only be read while stopped: Zappette pauses, aims for the time wanted, confirms once and resumes. Allow about twenty seconds. "Direct" (Live) was only measured for OQEE 3.21.0 and refuses other versions.
- **Limits**: OQEE logs the channel every 10 s, and not for every channel (nothing for RMC Sport or Eurosport, for example). Zappette then shows the last channel requested.

## Where the gestures come from

The OQEE and Google TV gestures come from the AndroidTv project (`scripts/tv.sh` and its skills). Equivalents for the AI:

| Skill | Zappette tools |
| --- | --- |
| tv-on | `tv_power` |
| tv-channel | `tv_channel` |
| tv-guide | `tv_guide`, `tv_oqee_menu` (guide, guide_evening) |
| tv-remote | `tv_oqee_player`, `tv_seek`, `tv_press_key`, `tv_playback` |
| tv-settings | `tv_oqee_menu` (settings) for OQEE, `tv_settings` for the TV, then `tv_select` |
| tv-browse | `tv_oqee_menu`, `tv_search` (oqee), `tv_later`, `tv_youtube` |

`tv_watch` and `tv_title_info` go through Google TV, `tv_screen` and `tv_screenshot` read the screen.

## Tools and code

Tools: `tv_guide`, `tv_scenario`, `tv_timer`, `tv_status`, `tv_power`, `tv_volume`, `tv_channel`, `tv_launch_app`, `tv_open_link`, `tv_zappette`, `tv_radio`, `tv_record`, `tv_playback`, `tv_press_key`, `tv_type_text`.

Over adb, once screen reading is allowed (see OQEE by Free): `tv_screen`, `tv_select`, `tv_search`, `tv_installed_apps`, `tv_start_app`, `tv_hdmi`, `tv_settings`, `tv_now_playing`. None takes a free-form command, and `tv_select` refuses purchase, subscription and deletion buttons. In OQEE's player, `tv_screen` finds no text.

### Code

AI interfaces: `a2ui/catalog.json` describes the components and gestures added to A2UI's basic catalogue, `Ui.kt` the rules given to the AI and how its answer is split, `assets/a2ui.js` the drawing, `assets/viewer.js` full screen and galleries.

Evening: `Follow.kt` matches the lights to the TV (a film is recognised after 40 steady seconds) and keeps the schedules (`Plans`); `assets/plus.js` draws "Lumières et TV", "Ce soir", "Mes images" and the radio; `assets/quick.js` is the Menus screen, which opens when Zappette is on the TV or with the Touches / Menus switch; `assets/rooms.js` holds each menu's dedicated screen. Their content comes from the TV (`read` in `TvHub.kt`), over the encrypted link and only for an approved device. A page's scripts share their names: `tools/pages.sh`, run by GitHub Actions, refuses a duplicate.

- `core/`: plain Kotlin, no Android and no bundled dependency. Android TV Remote v2 protocol (`Pairing`, `TvRemote`), Google Cast (`Cast`), high-level gestures (`TvActions`), AI tools (`Tools`), TV guide (`Guide`), scheduled orders (`Timers`), MCP server (`Mcp`, `HttpServer`), assistant (`Assistant`, `LocalCommands`), films and series (`Cinema`), Mac link (`Relay`). `AppController` is the interface's only entry point.
- `server/`: MCP server for a computer (stdio), relay to Claude Code (`RelayServer`, `ClaudeCode`), and the scripts in `mac/`. The package is built with `./gradlew :server:macZip`.
- `app/`: Android shell (WebView, mDNS discovery, Keystore encryption, foreground service, widget, tile and sharing in `Shortcuts`) and interface in `assets/`.
- `tv/`: the TV app. `TvHub` is the core (with `Weather`, `Agenda`, `Album`, `Spotify`, `Videos`, `Reminders`, `SetupServer`), `TvActivity` the Android shell, `assets/tv.js` the interface drawn for 960 x 540. `core/Handover.kt` handles links and transfers from the phone. `tv-logic/` compiles its Android-free part for the tests; `TvDev.kt` there and `tools/fake_web.py` run it on a computer.
- `commun/`: encrypted storage and crash report, shared by both Android apps.
- `tools/fake_tv.py`: simulated TV, to develop without one.
- `tools/fake_tuya.py`: simulated bulbs and Tuya service, used by `HouseTest`. The local protocol is in `Tuya`, rooms and orders in `House`.

To install, test and build, see the [overview](../README.md).
