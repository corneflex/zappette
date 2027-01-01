# Set up Zappette

[Overview](../README.md) · [Get your keys and links](accounts.md) · [All the features](guide.md)

Only step 1 is needed to control the TV. Do the rest when you want it, in any order: films, music, calendar, photos, lights and Claude are independent.

1. [Phone and TV](#1-phone-and-tv)
2. [Films and series](#2-films-and-series)
3. [Music](#3-music)
4. [Calendar](#4-calendar)
5. [Photo album](#5-photo-album)
6. [Weather, YouTube and radio](#6-weather-youtube-and-radio)
7. [Lights and plugs](#7-lights-and-plugs)
8. [Claude](#8-claude)
9. [Zappette on the TV](#9-zappette-on-the-tv)
10. [If something does not work](#10-if-something-does-not-work)

The apps are in French. Names in **bold** are what you will see, with their meaning the first time. To open **Réglages** (Settings), tap the sliders icon at the top of the **Touches** (Remote) tab. The pictures show invented names, addresses and codes.

## 1. Phone and TV

You need an Android TV or Google TV set and a phone with Android 8 or later, **on the same Wi-Fi**.

**Install the app.** On a computer with [Android Studio](https://developer.android.com/studio), opened once:

```
git clone https://github.com/corneflex/zappette.git
cd zappette
./install.sh phone
```

The phone must be plugged in, with USB debugging on: in the phone's settings, tap **Build number** seven times (About phone), then turn on **USB debugging** in Developer options.

**Pair the phone.**

1. Turn the TV on and open Zappette on the phone.
2. Tap your TV in the list. If it is missing, type its IP address (on the TV: Settings, Network & Internet).
3. The TV shows a 6-character code. Type it and tap **Appairer** (Pair).

| Choose the TV | Type its code | Show it live TV |
| --- | --- | --- |
| ![The list of TVs](screenshots/setup-tv.jpg) | ![The code field](screenshots/setup-code.jpg) | ![The channel setting](screenshots/setup-channel.jpg) |

**Show it live TV.** Put a channel on the TV, open **Réglages > Changement de chaîne** (Changing channel) and tap **La TV affiche une chaîne en ce moment** (The TV is showing a channel right now). Zappette can then go back to live TV from Netflix or any other app.

**Another phone?** Install and pair it the same way: the TV accepts several. To change TV: **Réglages > Télé > Changer de TV**.

**Optional: let Zappette read the screen.** This starts a film directly in Netflix, for example. On the TV, open Settings > System > About and press OK seven times on the build number, then turn on USB or network debugging in Developer options (names vary by brand). The first time it is needed, the TV asks for permission: tick **Always allow** and accept.

## 2. Films and series

Posters, summaries, and which of your subscriptions has the film.

1. [Get a free TMDB key](accounts.md#tmdb-films-and-series).
2. Open **Réglages > Films et séries**.
3. Turn on your subscriptions, paste the key under **Clé TMDB** and save.

![Subscriptions and the TMDB key](screenshots/setup-films.jpg)

## 3. Music

Your Spotify playlists on the phone, with covers and lyrics on the TV. Needs Spotify **Premium**.

1. [Create your Spotify app](accounts.md#spotify-music) and copy its **Client ID**.
2. In the **Zappette** tab, open **Musique** and tap **Saisir l'identifiant** (Enter the ID). Paste it and tap **Continuer**.
3. Spotify's page opens. Accept, then come back to Zappette.

If that page ends on an error, copy its whole address, open **La page affiche une erreur ?** (The page shows an error?) in Zappette and paste it there.

The phone and the TV each need this once, with the same Client ID.

## 4. Calendar

Your next events, on the phone and on the TV, with reminders. Read only.

1. [Copy your calendar's secret address](accounts.md#calendar).
2. In the **Zappette** tab, open **Agenda**, tap **Coller une adresse** (Paste an address), paste it and save.

Several calendars? One address per line, six at most.

## 5. Photo album

1. [Create a link to a Google Photos album](accounts.md#photo-album). Anyone with the link can see it.
2. In the **Zappette** tab, open **Photos**, tap **Coller un lien** (Paste a link), paste it and save.

| Spotify | Calendar | Photos | Everything at a glance |
| --- | --- | --- | --- |
| ![Spotify Client ID](screenshots/setup-spotify.jpg) | ![Calendar address](screenshots/setup-calendar.jpg) | ![Album link](screenshots/setup-album.jpg) | ![The phone's accounts](screenshots/setup-accounts.jpg) |

To check, change or remove an account later: **Réglages > Zappette TV**, under **Sur ce téléphone, sans la TV** (On this phone, without the TV). If the TV already has your calendar and album, **Copier agenda et album depuis la TV** copies them.

## 6. Weather, YouTube and radio

Nothing to connect.

- **Weather**: choose your town in **Réglages > Zappette TV > Ville de la météo**.
- **YouTube**: no account. Search, follow channels and keep videos in Zappette itself.
- **Radio**: pick one in the list, or add any station.

## 7. Lights and plugs

For devices that already work in the **Smart Life** or **Tuya Smart** app.

1. [Get your Access ID and Access Secret](accounts.md#smart-life-and-tuya-lights-and-plugs), about ten minutes on a computer.
2. In the **Zappette** tab, open **Maison** (Home), scroll down, paste both codes and tap **Trouver mes lumières** (Find my lights).

![The steps in the app](screenshots/setup-lights.jpg)

Added a device in Smart Life later? In **Maison**, open **Réglages** and tap **Relire mes appareils** (Read my devices again).

## 8. Claude

Simple orders such as "mets Arte" work without any of this. To talk freely, choose one way:

| | Claude Code on a Mac | API key |
| --- | --- | --- |
| Cost | included in your Claude plan | billed per question |
| Needs | the Mac on, awake, on the same Wi-Fi | nothing else |

### With a Mac

1. Install [Claude Code](https://code.claude.com/docs/en/quickstart), run `claude` once and sign in.
2. In the `zappette` folder, run `./install.sh mac`. The Mac pairs with the TV too: type the code the TV shows.
3. Run `bash mac/relais.sh`. It shows the Mac's **address** and a **code**, valid for ten minutes.
4. On the phone, open **Réglages > Mac : Claude Code et mises à jour**, type both and tap **Associer** (Pair).
5. Ask a question in the **Demander** (Ask) tab.

![The Mac's address and code](screenshots/setup-mac.jpg)

- Another phone: `~/.zappette/zappette associer` gives a new code.
- Turn it all off: `bash mac/relais.sh arreter`.
- Claude can search the web and control the TV. It cannot see the Mac's files unless you [open a folder](guide.md#asking-claude-code-from-the-phone).

Step 2 also lets Claude Code and Claude Desktop control the TV from the Mac: ask them "put Arte on".

### With an API key

1. [Create a key](accounts.md#claude-api-key).
2. Paste it in **Réglages > Assistant Claude** and tap **Enregistrer la clé** (Save the key).

## 9. Zappette on the TV

Optional: the TV app shows films, weather, calendar, photos and music in large.

1. On the TV, turn on network debugging (see [step 1](#1-phone-and-tv)).
2. On the computer, run `./install.sh tv 192.168.1.20` with your TV's address, and accept on the TV.
3. Open Zappette on the TV, then **Réglages**. Leave this screen open: it shows a QR code and a ten-character code.

![The TV's settings, with the QR code and the ten-character code](screenshots/setup-on-tv.jpg)

4. **Channels, lights, films and Claude come from the phone.** On the phone, open **Réglages > Zappette TV**, go down to **Envoyer tes réglages** (Send your settings), type the ten characters and tap **Envoyer à la TV**.
5. **Calendar, photos, Spotify and town**: scan the QR code with the phone and fill in the page that opens, with the same address, link and Client ID as above. For Spotify, accept on its page, then copy the address of the page that fails to open (this is normal) back into the form.

The first time the phone controls the TV app, the TV asks for permission. Check that both show the same number, then accept.

Use the QR code page on your own Wi-Fi only: it is not encrypted, and it disappears when you leave the TV's settings.

## 10. If something does not work

| Problem | Try |
| --- | --- |
| The TV is not in the list | Turn it on, check that both use the same Wi-Fi (not a guest network), or type its IP address. |
| **Appairage à refaire** (Pair again) | Tap it and type the new code. The TV forgets phones after a reset. |
| The TV does not turn on from the phone | Turn on quick start or network standby in the TV's settings. |
| TMDB refuses the key | Copy the **API Key** again, all 32 characters. |
| Spotify: invalid redirect URI | The address in your Spotify app must be exactly `http://127.0.0.1:8899/zappette`. |
| Spotify refuses another person's account | Add them in your Spotify app's **User Management** tab. |
| Spotify finds no device | Open Spotify once on the phone or the TV, then try again. |
| The calendar stays empty | Use the **secret** iCal address, not the public one. |
| No lights found | In the Tuya project, check that the Smart Life account is linked and the data center is right. |
| Lights stopped updating | Extend the free **IoT Core** access on platform.tuya.com. |
| The Mac does not answer | It must be on, awake and on the same Wi-Fi. Run `bash mac/relais.sh` again for a new code. |
| "Signed with another key" when installing | Uninstall the old version first. Its settings are lost. |

**Where your data goes.** Keys and links are kept encrypted on the phone and the TV. Each service only receives its own key. Controlling the lights through Claude Code copies the lamps' keys to your Mac, never your Tuya codes, and only if you turn it on.
