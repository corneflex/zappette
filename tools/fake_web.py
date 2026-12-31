#!/usr/bin/env python3
"""Simulated services for Zappette TV: weather, Spotify, Google Photos album and calendar. Usage: fake_web.py PORT"""
import datetime as d, http.server, json, math, sys, urllib.parse as u

P = int(sys.argv[1]); BASE = f"http://127.0.0.1:{P}"
now = d.datetime.now().replace(minute=0, second=0, microsecond=0)
LOG = []; PLAY = {"next": [], "on": False, "i": 0, "ctx": "", "shuffle": False, "device": "tv123456"}
ARTISTS = ["Nuit Boréale", "Les Mandarines", "Clara Voss", "Atlas Mineur", "Sonia Lune", "Café Cobalt"]
SONGS = ["Dernier métro", "Soleil pâle", "Rue des Lilas", "Marée haute", "Kilomètre zéro", "Papillon noir", "Sous la verrière", "Minuit moins une", "Les grandes lignes", "Ocre", "Tempête douce", "Belle étoile"]
LISTS = ["Dimanche matin", "Années 80", "Apéro", "Concentration", "Road trip", "Jazz du soir", "Électro douce", "Chansons françaises"]
def img(n): return [{"url": f"https://i.scdn.co/image/{n}", "width": 640, "height": 640}, {"url": f"https://i.scdn.co/image/{n}s", "width": 64, "height": 64}]
def album(i): return {"type": "album", "uri": f"spotify:album:al{i}", "name": SONGS[(i * 5 + 1) % 12], "artists": [{"name": ARTISTS[i % 6]}], "images": img(f"a{i % 12}")}
def track(i): return {"type": "track", "uri": f"spotify:track:tr{i}", "name": SONGS[i % 12], "artists": [{"name": ARTISTS[i % 6]}], "album": album(i), "duration_ms": 180000 + i * 7000}
def plist(i): return {"type": "playlist", "uri": f"spotify:playlist:pl{i}", "name": LISTS[i], "owner": {"display_name": "Camille"}, "images": img(f"p{i}")}

def forecast():
    hs = [now.replace(hour=0) + d.timedelta(hours=i) for i in range(192)]
    codes = [2, 2, 3, 61, 61, 3, 1, 0]
    ds = [now.date() + d.timedelta(days=i) for i in range(8)]
    return {"current": {"time": now.strftime("%Y-%m-%dT%H:%M"), "temperature_2m": 7.4, "apparent_temperature": 4.6, "relative_humidity_2m": 71, "weather_code": 2, "is_day": int(8 < now.hour < 17), "wind_speed_10m": 14.2},
        "hourly": {"time": [h.strftime("%Y-%m-%dT%H:%M") for h in hs], "temperature_2m": [round(6 + 4 * math.sin((h.hour - 9) / 24 * 6.28), 1) for h in hs], "weather_code": [codes[(h.hour // 3) % 8] for h in hs], "precipitation_probability": [[5, 10, 30, 80, 65, 20, 5, 0][(h.hour // 3) % 8] for h in hs], "is_day": [int(8 < h.hour < 17) for h in hs]},
        "daily": {"time": [x.isoformat() for x in ds], "weather_code": [2, 61, 3, 71, 0, 1, 95, 2], "temperature_2m_max": [9, 8, 6, 2, 4, 7, 10, 9], "temperature_2m_min": [3, 4, 1, -2, -4, 0, 5, 4], "precipitation_probability_max": [30, 85, 20, 70, 0, 5, 90, 10], "sunrise": [f"{x}T08:44" for x in ds], "sunset": [f"{x}T17:01" for x in ds]}}

def ics():
    z = lambda t: t.strftime("%Y%m%dT%H%M%S"); day = now.replace(hour=0)
    ev = [("Dentiste", 14, 0.75, "12 rue des Lilas"), ("Appel avec Paul", 17, 0.5, ""), ("Dîner chez Marie", 20, 3, "Chez Marie"), ("Courses du réveillon", 34, 1.5, "Marché"), ("Réveillon", 44, 6, "À la maison"), ("Yoga", 58 + 24, 1, "Studio"), ("Train pour Lyon", 24 * 4 + 8, 2, "Gare de Lyon"), ("Cinéma avec Léa", 24 * 5 + 20, 2.5, "")]
    out = ["BEGIN:VCALENDAR", "VERSION:2.0"]
    for i, (t, h, n, p) in enumerate(ev): out += ["BEGIN:VEVENT", f"UID:e{i}", *(["DESCRIPTION:Apporter <b>le dessert</b>\\, code 12.\\nSonner deux fois."] if i % 2 else []), f"DTSTART;TZID=Europe/Paris:{z(day + d.timedelta(hours=h))}", f"DTEND;TZID=Europe/Paris:{z(day + d.timedelta(hours=h + n))}", f"SUMMARY:{t}", f"LOCATION:{p}", "END:VEVENT"]
    out += ["BEGIN:VEVENT", "UID:j", f"DTSTART;VALUE=DATE:{(day + d.timedelta(days=2)):%Y%m%d}", "SUMMARY:Jour férié", "END:VEVENT", "BEGIN:VEVENT", "UID:s", "DTSTART;TZID=Europe/Paris:20250106T183000", "DURATION:PT1H", "RRULE:FREQ=WEEKLY;BYDAY=MO,TH", "SUMMARY:Piscine", "END:VEVENT", "END:VCALENDAR"]
    return "\r\n".join(out)

def photos():
    rows = [[f"AF1QipFake{i}", [f"https://lh3.googleusercontent.com/pw/photo{i}", *((3024, 4032) if i % 5 == 3 else (4032, 3024)), None, [1]], 1750000000000 + i * 86400000, "hash", 3600000, 1751000000000] for i in range(40)]
    return "<html><head><meta property=\"og:title\" content=\"Vacances d&#39;été · 12 juil.\"></head><script>AF_initDataCallback({key: 'ds:1', data:" + json.dumps([None, rows, ""]) + ", sideChannel: {}});</script>"

VIDEOS = ["Les abysses, dernier monde inconnu", "Concert intégral à la Philharmonie", "Traverser l'Islande à pied", "Pourquoi le ciel est noir la nuit", "La recette du pain au levain", "Bande-annonce : Le Phare", "Une nuit dans le train le plus long du monde", "Comment on accorde un orgue", "Fjords de Norvège en 4K", "L'histoire secrète du métro"]
def youtube(p, q):
    seed = sum(map(ord, q.get("search_query", "") + q.get("v", "") + q.get("list", "") + q.get("channel_id", "")))
    chan = lambda i: "UC" + f"chaine{i % 6}".ljust(22, "x"); run = lambda t, i=None: {"runs": [{"text": t, **({"navigationEndpoint": {"browseEndpoint": {"browseId": chan(i)}}} if i is not None else {})}]}
    ids = [(seed + i * 7) % 90 for i in range(12)]; vid = lambda i: f"photo{i:02d}_vid"[:11].ljust(11, "0"); title = lambda i: VIDEOS[i % 10]
    if p.startswith("/feeds/"): return "<feed>" + "".join(f"<entry><yt:videoId>{vid(i)}</yt:videoId><title>{title(i)}</title><name>{ARTISTS[i % 6]}</name><published>{(now - d.timedelta(days=k * 3)):%Y-%m-%dT%H:%M:%S}+00:00</published></entry>" for k, i in enumerate(ids)) + "</feed>"
    if p == "/watch": items = [{"lockupViewModel": {"contentId": vid(i), "contentType": "LOCKUP_CONTENT_TYPE_VIDEO", "contentImage": {"b": [{"text": f"{i % 50 + 3}:12"}]}, "metadata": {"lockupMetadataViewModel": {"title": {"content": title(i)}, "x": {"browseId": chan(i)}, "metadata": {"contentMetadataViewModel": {"metadataRows": [{"metadataParts": [{"text": {"content": ARTISTS[i % 6]}}]}, {"metadataParts": [{"text": {"content": "120 k vues"}}, {"text": {"content": "il y a 2 mois"}}]}]}}}}}} for i in ids]
    else: items = [{("playlistVideoRenderer" if p == "/playlist" else "videoRenderer"): {"videoId": vid(i), "title": run(title(i)), "ownerText": run(ARTISTS[i % 6], i), "lengthText": {"simpleText": f"{i % 50 + 3}:47"}, "shortViewCountText": {"simpleText": "1,2 M de vues"}, "publishedTimeText": {"simpleText": "il y a 5 mois"}}} for i in ids]
    return '<meta property="og:title" content="Soirée découverte"><script>var ytInitialData = ' + json.dumps({"contents": items}) + ';</script>'

class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def out(self, body, status=200, type="application/json"):
        b = b"" if body is None else (body if isinstance(body, str) else json.dumps(body)).encode()
        self.send_response(status); self.send_header("Content-Type", type); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def go(self):
        n = int(self.headers.get("Content-Length") or 0); sent = self.rfile.read(n).decode(); url = u.urlparse(self.path); q = dict(u.parse_qsl(url.query)); p = url.path
        if p == "/log": return self.out(LOG)
        if p == "/forecast": return self.out(forecast())
        if p == "/cities": return self.out({"results": [] if q["name"] == "Nulleville" else [{"name": q["name"].title(), "admin1": "Rhône", "latitude": 45.75, "longitude": 4.85}]})
        if p == "/agenda.ics": return self.out(ics(), type="text/calendar")
        if p == "/album": return self.out(photos(), type="text/html")
        if p == "/accounts/api/token":
            f = dict(u.parse_qsl(sent)); LOG.append(["token", f])
            return self.out({"access_token": "acces", "refresh_token": "renouvelle", "expires_in": 3600}) if f.get("code") == "bon" and len(f["code_verifier"]) >= 43 or f.get("refresh_token") == "renouvelle" else self.out({"error": "invalid_grant"}, 400)
        if p.startswith("/youtube/"): return self.out(youtube(p[8:], q), type="text/html")
        if p.startswith("/lyrics/"):
            one = {"trackName": q["track_name"], "artistName": q["artist_name"], "duration": 180.0, "instrumental": False, "plainLyrics": "x", "syncedLyrics": "\n".join("[%02d:%02d.50] %s" % (s // 60, s % 60, w) for s, w in zip(range(10, 400, 5), ["Une ligne inventée pour l'essai", "Une autre, un peu plus longue, qui doit passer sur deux lignes à l'écran", "Et la suivante", ""] * 20))}
            return self.out(None, 404) if p == "/lyrics/get" else self.out([one, dict(one, duration=int(q.get("duration", 187)))])
        if p.startswith("/spotify"): return self.spotify(p[8:], q, json.loads(sent) if sent else {})
        self.out(None, 404)
    def spotify(self, p, q, b):
        if self.headers.get("Authorization") != "Bearer acces": return self.out({"error": {"status": 401}}, 401)
        if self.command != "GET": LOG.append([self.command, p, q, b])
        items = lambda l: self.out({"items": l})
        if p == "/me/playlists": return items([plist(i) for i in range(8)])
        if p == "/me/player/recently-played": return items([{"track": track(i)} for i in range(9)])
        if p == "/me/top/tracks": return items([track(i) for i in range(3, 13)])
        if p == "/me/albums": return items([{"album": album(i)} for i in range(6, 12)])
        if p == "/search": return self.out({"tracks": {"items": [track(i) for i in range(10)]}, "albums": {"items": [album(i) for i in range(6)]}, "playlists": {"items": [None] + [plist(i) for i in range(4)]}, "artists": {"items": [{"type": "artist", "uri": f"spotify:artist:ar{i}", "name": a, "images": img(f"r{i}")} for i, a in enumerate(ARTISTS)]}})
        if p.startswith("/playlists/"): return items([{"item": track(i)} for i in range(12)])
        if p.startswith("/albums/"): return items([{k: v for k, v in track(i).items() if k != "album"} for i in range(8)])
        if p == "/me/player/devices": return self.out({"devices": [{"id": "tv123456", "name": "Séjour", "type": "TV", "is_active": PLAY["on"]}, {"id": "cuisine1", "name": "Cuisine", "type": "CAST_VIDEO", "is_active": False}]})
        if p == "/me/player" and self.command == "GET":
            if not PLAY["ctx"]: return self.out(None, 204)
            return self.out({"is_playing": PLAY["on"], "progress_ms": 61000, "shuffle_state": PLAY["shuffle"], "repeat_state": "off", "context": {"uri": PLAY["ctx"]}, "device": {"name": "Séjour", "volume_percent": 40}, "item": track(PLAY["i"])})
        if p == "/me/player/queue" and self.command == "GET": return self.out({"currently_playing": track(PLAY["i"]), "queue": [track(i) for i in PLAY["next"]] or [track(PLAY["i"] + k) for k in range(1, 8)]})
        if p == "/me/player/queue": PLAY["next"] = [int(q["uri"].split("tr")[-1])] + (PLAY["next"] or [PLAY["i"] + k for k in range(1, 8)])
        if p == "/me/player/play" and b.get("uris"): PLAY["i"], *PLAY["next"] = [int(u.split("tr")[-1]) for u in b["uris"]]; PLAY["on"] = True; return self.out(None, 204)
        if p == "/me/player/play": PLAY["next"] = []; PLAY["on"] = True; PLAY["ctx"] = b.get("context_uri", PLAY["ctx"] or "x"); PLAY["i"] = int((b.get("offset") or {}).get("uri", "tr%d" % PLAY["i"]).split("tr")[-1])
        if p == "/me/player/pause": PLAY["on"] = False
        if p == "/me/player/next": PLAY["i"] += 1
        if p == "/me/player/previous": PLAY["i"] = max(0, PLAY["i"] - 1)
        if p == "/me/player/shuffle": PLAY["shuffle"] = q["state"] == "true"
        self.out(None, 204)
    do_GET = do_POST = do_PUT = go

print("prêt", flush=True)
http.server.ThreadingHTTPServer(("127.0.0.1", P), H).serve_forever()
