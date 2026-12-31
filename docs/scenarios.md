# Scenarios

The reference for both Zappette apps: same data, same actions, same behaviour. On-screen text is French.

## Data

A scenario is stored in the catalogue under `scenarios`. Its name is its key: unique without accents or case.

```json
{"name": "Soirée film", "icon": "film", "color": "mauve", "actions": [
  {"do": "lights", "ids": ["bf12…", "bf34…"], "set": {"bright": 15, "warmth": 0}},
  {"do": "app", "name": "Netflix", "pkg": "com.netflix.ninja"},
  {"do": "volume", "level": 25},
  {"do": "power", "on": false, "after": 120}
]}
```

- `icon`: `film`, `sun`, `moon`, `music`, `bulb`, `tv`, `game`, `book`, `party`, `food`, `heart`, `home`.
- `color`: `jaune`, `rouge`, `vert`, `bleu`, `mandarine`, `rose`, `mauve`, `tilleul`.
- From 1 to 30 actions, run in order. An action that fails does not stop the next ones; the run fails only if all fail.
- `after`, allowed on any action except `wait`: minutes after the start, 1 to 720. It becomes a scheduled order.
- `summary` is computed, never read back: one French phrase per action, for the list and for `tv_status`.

### Actions

| `do` | Fields | Notes |
| --- | --- | --- |
| `lights` | one of `ids: [device id]`, `room: "Salon"`, `all: true`; and `set` | `ids` accepts lamps, wall switches and plugs. `room` and `all` mean lights only. |
| `cinema` | `room` (empty for all) | The existing film mood. |
| `power` | `on` | The TV. |
| `channel` | `number`, `name` | `number` decides, `name` is only shown. |
| `app` | `name`, `pkg` | Found by name in the person's apps, then by package. |
| `page` | `page` | A page of Zappette TV. |
| `video` | `url` or `query`, `title` | YouTube. |
| `radio` | `name`, `url`; or `stop: true` | |
| `music` | `uri`, `name`, `on: "tv"` or `"phone"`; or `stop: true` | Spotify playlist, album, artist or track. |
| `volume` | `level` 0 to 100 | |
| `mute` | `on` | |
| `key` | `key`: `PLAY`, `PAUSE`, `HOME`, `BACK`, `CHANNEL_UP`, `CHANNEL_DOWN` | |
| `wait` | `seconds` 1 to 60 | |
| `order` | `text` | Any order in French understood by the local commands. |

`set` is exactly one of:

- `{"on": false}` or `{"on": true}`
- `{"mood": "normal|dim|read|night|disco|cycle|sunset|ocean", "speed": 1-100}` (`speed` for the last four only)
- `{"bright": 1-100, "warmth": 0-100}`, either may be missing
- `{"hue": 0-359, "saturation": 0-100, "bright": 1-100}`, `bright` may be missing

In a group, each device takes what it can: a plain bulb just turns on.

If the TV is asleep and `channel`, `app`, `page`, `video`, `radio` or `music` on the TV needs it, it is turned on first. `volume`, `mute` and `key` never wake it.

### Old scenarios

They hold `steps`, a sentence. At the first load, each comma-separated order becomes an action when it is recognised without doubt (TV on or off, channel, app, radio, volume, wait, film mood, all lights off), otherwise an `order` with its text. Nothing is lost. "… dans N minutes" becomes `after`.

## Second tap: back to how it was

Before running, the app saves what the scenario's actions can touch. Tapping an active scenario gives it back.

- **Only what was touched** by the actions already run is restored, whatever was changed by hand in between. The rest is left alone.
- Lights: on or off, brightness, white, colour, named colour show, for each device. Wall switches feeding smart bulbs are included. A device already back in its state receives nothing. A show composed by Claude cannot be restored; the lamp gets its last plain setting.
- Screen: the radio that was playing if it was started from Zappette, else the channel, else the Zappette TV page, else the app. An app is reopened, not the film inside it. Unknown screen: the TV's home.
- Volume and mute. TV on or off. If the TV was off, it is turned off last.
- Spotify: paused if nothing was playing before; otherwise the previous playlist and track start again at the saved position.
- Orders scheduled by `after` are cancelled.
- The answer names what could not be restored.

Life of an active scenario:

- One at a time. Starting another one replaces it, and its "before" is the state at that moment, so it includes what the first one did.
- Starting the active one again by voice keeps the first "before".
- It ends after 6 hours, or, if it touched the TV, when the TV is turned on or off by something other than the scenario (after 5 seconds, since a TV sometimes reports itself off for a moment). "Bonne nuit" can thus be used again the next evening.
- The saved state survives a restart of the app.
- **Only a tap on the scenario toggles.** Voice, schedules, widgets and Claude always start it. "Annule le scénario" and "remets comme avant" undo it.

## Editor

1. **List.** One card per scenario: icon on its colour, name, summary. Tap to start; while active the card is lit and says « Actif, touche pour revenir comme avant ». A pencil opens the editor, a clock schedules. Below: « Créer un scénario » and « Créer avec l'IA ».
2. **Editor.** Name, icon and colour, then the steps as cards with an icon, a title and a detail. Tap a step to change it, drag its handle to move it, also with the arrow keys. « Ajouter une étape » opens the families. At the bottom, « Essayer » (runs the draft without saving, then becomes « Remettre comme avant ») and « Enregistrer ». Then duplicate and delete. Leaving without saving keeps the draft, offered at the top of the list.
3. **Families.** Maison (devices, moods, film mood), TV (on, off, channel, app, Zappette page, playback key), Son (radio, Spotify, YouTube video, volume, mute), Autre (wait, written order).
4. **Devices.** Rooms and devices with check marks, several at once; a room's line checks the room itself, so a lamp added later follows. Then Éteindre, Allumer, Ambiance, Blanc, Couleur: only what at least one chosen device supports.
5. Every action except `wait` has « Quand » : tout de suite, or after 5, 10, 15, 30, 45, 60, 90 or 120 minutes.

## Creation by Claude

- The person describes the scenario, or a change to the one being edited. The app gives Claude the list of devices (id, name, room, abilities), channels, apps, radios and pages, plus the current draft, and asks for JSON only: `{"scenario": {…}, "note": "one sentence"}`.
- Claude has no tools for this request and cannot act on the home. Through the Mac: relay message `compose` (`text`, up to 40,000 characters), answered like `ask`, in no conversation. With an API key: one request without tools.
- The app checks every action: unknown device, channel, app or radio, or value out of range, is removed and named. If the JSON is unreadable or no action is left, one retry with the reason, then an error.
- The result opens in the editor. **Nothing is saved or run before the person does it.**
- "Crée un scénario …" in Demander does the same.
- Without Claude configured, the button explains how to connect it.
