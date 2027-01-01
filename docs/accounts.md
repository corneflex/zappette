# Get your keys and links

[Set up Zappette](setup.md)

Nothing here is required. Each section stands alone, is done once, and ends with one thing to copy. Where to paste it is in the [setup guide](setup.md).

| For | You will copy | Cost |
| --- | --- | --- |
| [Films and series](#tmdb-films-and-series) | a TMDB API key | free |
| [Music](#spotify-music) | a Spotify Client ID | Spotify Premium |
| [Calendar](#calendar) | a secret address | free |
| [Photos](#photo-album) | a Google Photos album link | free |
| [Lights and plugs](#smart-life-and-tuya-lights-and-plugs) | a Tuya Access ID and Access Secret | free, to renew |
| [Claude with an API key](#claude-api-key) | a Claude API key | pay as you go |

**Treat all of these like passwords.** Never put them in an issue, a screenshot or a public repository.

These pages change. If a button has moved, each section links to the official help. Written in January 2027.

## TMDB: films and series

1. Create a free account on [themoviedb.org](https://www.themoviedb.org/signup) and sign in.
2. Open [Settings > API](https://www.themoviedb.org/settings/api).
3. Ask for a key, accept the terms and fill in the short form. This is a personal, non-commercial use.
4. Copy the **API Key** (32 characters). The longer **API Read Access Token** works too.

Official help: [TMDB, getting started](https://developer.themoviedb.org/docs/getting-started).

## Spotify: music

Spotify asks each person to create their own small "app". It takes five minutes, and the account that creates it must be **Premium**.

1. Open the [Spotify dashboard](https://developer.spotify.com/dashboard), sign in and choose **Create app**.
2. Give it any name and description, for example "Zappette" and "My TV remote".
3. In **Redirect URIs**, add exactly this address, then click **Add**:

   ```
   http://127.0.0.1:8899/zappette
   ```

   Keep `http`, and write `127.0.0.1`, not `localhost`.
4. Tick **Web API**, accept the terms and save.
5. Copy the **Client ID** (32 characters) from the app's page. You never need the Client secret.

Good to know:

- Spotify allows **one** such app per person: use the same Client ID on the phone, on the TV and in every version of Zappette.
- Someone else at home wants to connect their own Spotify? Add their name and Spotify email in the app's **User Management** tab first (five people at most). You do not need to add yourself.

Official help: [apps](https://developer.spotify.com/documentation/web-api/concepts/apps), [limits](https://developer.spotify.com/blog/2026-02-06-update-on-developer-access-and-platform-security).

## Calendar

Zappette only reads the calendar. Anyone with the address can read it too, so keep it to yourself.

**Google Calendar** (on a computer)

1. Open [Google Calendar](https://calendar.google.com), then **Settings**.
2. On the left, under **Settings for my calendars**, choose the calendar, then **Integrate calendar**.
3. Copy **Secret address in iCal format**. It ends with `/basic.ics`. Do not take the public address: it only works for a public calendar.

If the address leaks, **Reset** on the same page makes a new one. On a work or school account, the administrator may hide it. [Official help](https://support.google.com/calendar/answer/37648?hl=en)

**iCloud**

1. Open [icloud.com/calendar](https://www.icloud.com/calendar) and click the info button next to the calendar.
2. Turn on **Public Calendar** and copy the link (`webcal://…`). [Official help](https://support.apple.com/guide/icloud/share-a-calendar-mm6b1a9479/icloud)

**Outlook**

1. In Outlook on the web, open **Settings > Calendar > Shared calendars**.
2. Under **Publish a calendar**, choose the calendar and the level of detail, then **Publish**.
3. Copy the **ICS** link, not the HTML one. [Official help](https://support.microsoft.com/en-us/outlook/introduction-to-publishing-internet-calendars)

## Photo album

Zappette shows one Google Photos album, about 300 photos at most.

1. In Google Photos, create an album with only the photos you want on the TV.
2. Open it, then **Share > Create link**.
3. Copy the link (`https://photos.app.goo.gl/…`).

**Anyone with this link can see the album.** To stop, open the album's sharing settings and turn **Link sharing** off. Official help: [share](https://support.google.com/photos/answer/6131416), [stop sharing](https://support.google.com/photos/answer/6280921).

## Smart Life and Tuya: lights and plugs

Your devices must already work in the **Smart Life** or **Tuya Smart** app. Allow ten minutes and use a computer: you will scan a code on its screen with the phone.

1. Create a free account on [platform.tuya.com](https://platform.tuya.com/cloud), then **Cloud > Create Cloud Project**.
2. Choose **Smart Home**, and the data center of your region: **Central Europe Data Center** for France. Accept the suggested services, including **IoT Core**.
3. In the project, open **Devices > Link App Account > Add App Account**. A QR code appears.
4. In Smart Life on the phone, open **Me**, tap the scan icon at the top and scan that code. Your devices now appear in the project.
5. In the **Overview** tab, copy the **Access ID** and the **Access Secret**.

The free IoT Core access expires after a while. When Zappette says so, extend it in the project's **Service API** tab: it stays free. Lights that answer on your Wi-Fi keep working in the meantime.

## Claude API key

Only needed if you do not use Claude Code on a Mac, which relies on your Claude plan instead.

1. Sign in to the [Claude Console](https://platform.claude.com/) and add credit.
2. Open **API keys**, create a key and copy it (`sk-ant-…`). It is shown only once.

Each question is billed to that account. You can set a spending limit, and delete the key at any time.
