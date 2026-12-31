#!/usr/bin/env python3
"""Fake Tuya bulbs and cloud service, to try the Home screens without hardware.

Messages are read and written by TinyTuya, an implementation independent from Zappette's own: if the two understand
each other, the format is right. Each device has its own 127.0.0.x address.
Usage: fake_tuya.py <cloud port> [log] [--muet] [--murs]   (--muet: no network announcements;
--murs: adds wall switches, one of which cuts the power of the ceiling light)
"""
import hashlib, hmac, json, os, socket, socketserver, sys, threading, time, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from tinytuya.core import header as H, command_types as CT
from tinytuya.core.crypto_helper import AESCipher
from tinytuya.core.message_helper import TuyaMessage, pack_message, parse_header, unpack_message
from tinytuya.core.udp_helper import udpkey, encrypt

ID, SECRET, TOKEN = 'accessidfake12345678', '0123456789abcdef0123456789abcdef', 'jeton-de-test'
LOG = open(sys.argv[2], 'a') if len(sys.argv) > 2 and sys.argv[2][0] != '-' else sys.stdout
QUIET = '--muet' in sys.argv
V2 = {'switch_led': 20, 'work_mode': 21, 'bright_value_v2': 22, 'temp_value_v2': 23, 'colour_data_v2': 24, 'scene_data_v2': 25}
V1 = {'switch_led': 1, 'work_mode': 2, 'bright_value': 3, 'temp_value': 4, 'colour_data': 5}

def log(*a): print(json.dumps(a, ensure_ascii=False), file=LOG, flush=True)

class Device:
    def __init__(self, n, name, version, category, points, values, sub=False, online=True):
        self.id, self.name, self.version, self.category, self.points = ('bf%02d' % n + 'fauxappareil00000000')[:20 + 2 * (n == 4)], name, version, category, points
        self.key, self.ip, self.values, self.sub, self.online = ('clef%02d#$' % n + 'x' * 16)[:16], f'127.0.0.{10 + n}', dict(values), sub, online
        self.lock = threading.Lock()
    def dps(self): return {str(self.points[k]): v for k, v in self.values.items()}
    def set_dps(self, dps, via):
        back = {str(v): k for k, v in self.points.items()}
        self.put({back[k]: v for k, v in dps.items()}, via)
    def put(self, values, via):
        self.values.update(values); log(via, self.name, values)
        if self.name == 'Interrupteur salon' and values.get('switch_1'): DEVICES[0].wakes = time.time() + 3
    def alive(self):
        """Sans courant, une ampoule ne répond plus ; au retour, elle démarre en trois secondes."""
        wall = next((d for d in DEVICES if d.name == 'Interrupteur salon'), None)
        return self is not DEVICES[0] or not wall or wall.values['switch_1'] and time.time() > getattr(self, 'wakes', 0)

BULB = {'switch_led': True, 'work_mode': 'white', 'bright_value_v2': 800, 'temp_value_v2': 300, 'colour_data_v2': '00e103e803e8', 'scene_data_v2': '000e0d0000000000000000c80000'}
DEVICES = [
    Device(1, 'Plafonnier', '3.3', 'dj', V2, BULB),
    Device(2, 'Lampe de lecture', '3.4', 'dj', V2, BULB),
    Device(3, 'Ruban télé', '3.5', 'dd', V2, {**BULB, 'work_mode': 'colour'}),
    Device(4, 'Vieille ampoule', '3.1', 'dj', V1, {'switch_led': False, 'work_mode': 'white', 'bright_value': 140, 'temp_value': 128, 'colour_data': 'ff000000 00ffff'.replace(' ', '')}),
    Device(5, 'Prise sapin', '3.3', 'cz', {'switch_1': 1}, {'switch_1': True}),
    Device(6, 'Veilleuse Zigbee', '3.3', 'dj', {k: V2[k] for k in ('switch_led', 'bright_value_v2')}, {'switch_led': True, 'bright_value_v2': 500}, sub=True),
    Device(7, 'Chauffage', '3.3', 'qn', {'switch': 1}, {'switch': False}, sub=True),
]
if '--murs' in sys.argv: DEVICES += [
    Device(8, 'Interrupteur entrée', '3.3', 'kg', {'switch_1': 1, 'switch_2': 2, 'countdown_1': 9}, {'switch_1': False, 'switch_2': True, 'countdown_1': 0}),
    Device(9, 'Interrupteur salon', '3.4', 'kg', {'switch_1': 1}, {'switch_1': True}),
    Device(10, 'Bouton de chevet', '3.3', 'wxkg', {'switch_mode1': 1}, {'switch_mode1': 'click'}, sub=True),
]

class Session(socketserver.BaseRequestHandler):
    """Un appareil : une connexion à la fois, comme les vrais."""
    def handle(self):
        d = self.server.device
        if not d.alive(): return
        if not d.lock.acquire(blocking=False): return log('occupé', d.name)
        try: self.talk(d)
        except (ConnectionError, OSError, ValueError, KeyError) as e: log('coupure', d.name, type(e).__name__)
        finally: d.lock.release()
    def read(self, key):
        # Deux messages peuvent arriver d'un bloc : le reste sert à la lecture suivante.
        buf, self.rest = getattr(self, 'rest', b''), b''
        while len(buf) < 24:
            part = self.request.recv(4096)
            if not part: raise ConnectionError()
            buf += part
        head = parse_header(buf)
        while len(buf) < head.total_length: buf += self.request.recv(4096)
        buf, self.rest = buf[:head.total_length], buf[head.total_length:]
        m = unpack_message(buf, hmac_key=key, header=head, no_retcode=True)
        if not m.crc_good: raise ValueError('signature')
        return m
    def talk(self, d):
        v, real, seq = float(d.version), d.key.encode(), 100
        key = real
        self.request.settimeout(10)
        def reply(cmd, payload, code=0):
            nonlocal seq
            seq += 1
            if v >= 3.5: data = pack_message(TuyaMessage(seq, cmd, code, payload, 0, True, H.PREFIX_6699_VALUE, True), hmac_key=key)
            else:
                body = AESCipher(key).encrypt(payload, use_base64=False) if v >= 3.2 and payload else payload
                raw = (b'' if code is None else code.to_bytes(4, 'big')) + (d.version.encode() + bytes(12) if cmd == CT.STATUS and 3.2 <= v < 3.4 else b'') + body
                data = pack_message(TuyaMessage(seq, cmd, 0, raw, 0, True, H.PREFIX_55AA_VALUE, None), hmac_key=key if v >= 3.4 else None)
            # En morceaux : une réponse réelle n'arrive pas toujours d'un bloc.
            self.request.sendall(data[:9]); time.sleep(.01); self.request.sendall(data[9:])
        while True:
            m = self.read(key if v >= 3.4 else None)
            if not d.alive(): raise ConnectionError()
            p = m.payload
            if v == 3.4: p = AESCipher(key).decrypt(p, use_base64=False, decode_text=False)
            if m.cmd == CT.SESS_KEY_NEG_START:
                mine, theirs = os.urandom(16), p[:16]
                reply(CT.SESS_KEY_NEG_RESP, mine + hmac.new(real, theirs, hashlib.sha256).digest())
                end = self.read(real)
                q = AESCipher(real).decrypt(end.payload, use_base64=False, decode_text=False) if v == 3.4 else end.payload
                if end.cmd != CT.SESS_KEY_NEG_FINISH or q[:32] != hmac.new(real, mine, hashlib.sha256).digest(): raise ValueError('session')
                mixed = bytes(a ^ b for a, b in zip(theirs, mine))
                key = AESCipher(real).encrypt(mixed, False, pad=False) if v == 3.4 else AESCipher(real).encrypt(mixed, use_base64=False, pad=False, iv=theirs[:12])[12:28]
                continue
            if v < 3.2 and p.startswith(b'3.1'):
                body = p[19:]
                if hashlib.md5(b'data=' + body + b'||lpv=3.1||' + real).hexdigest()[8:24].encode() != p[3:19]: raise ValueError('md5')
                p = AESCipher(real).decrypt(body, use_base64=True, decode_text=False)
            elif v >= 3.2:
                bare = m.cmd in H.NO_PROTOCOL_HEADER_CMDS
                if not bare:
                    if p[:3] != d.version.encode(): raise ValueError('en-tête')
                    p = p[15:]
                if v < 3.4: p = AESCipher(real).decrypt(p, use_base64=False, decode_text=False)
            j = json.loads(p)
            if m.cmd == CT.DP_QUERY and len(d.id) == 22: reply(m.cmd, b'json obj data unvalid', 1); continue
            if m.cmd in (CT.DP_QUERY, CT.DP_QUERY_NEW) or m.cmd == CT.CONTROL_NEW and v < 3.4:
                if v < 3.4 and j['devId'] != d.id: raise ValueError('identifiant')
                reply(m.cmd, json.dumps({'dps': d.dps()}).encode()); continue
            dps = j['data']['dps'] if v >= 3.4 else j['dps']
            if (m.cmd == CT.CONTROL_NEW) != (v >= 3.4): raise ValueError('commande')
            if '25' in dps and v >= 3.2 and not (len(dps['25']) % 26 == 2 and int(dps['25'], 16) >= 0): raise ValueError('scène')
            d.set_dps(dps, 'wifi')
            reply(m.cmd, b'')
            body = {'protocol': 4, 't': int(time.time()), 'data': {'dps': dps}} if v >= 3.4 else {'devId': d.id, 'dps': dps, 't': int(time.time())}
            body = json.dumps(body).encode()
            if v < 3.2:
                e = AESCipher(real).encrypt(body); body = b'3.1' + hashlib.md5(b'data=' + e + b'||lpv=3.1||' + real).hexdigest()[8:24].encode() + e
            elif v >= 3.4: body = d.version.encode() + bytes(12) + body
            reply(CT.STATUS, body, None if v < 3.4 else 0)

class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = daemon_threads = True

def announce():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    while True:
        for d in DEVICES:
            if d.sub or not d.alive(): continue
            body = json.dumps({'ip': d.ip, 'gwId': d.id, 'active': 2, 'encrypt': True, 'productKey': 'k', 'version': d.version}).encode()
            if d.version == '3.1': port, data = 6666, pack_message(TuyaMessage(0, CT.UDP_NEW, 0, bytes(4) + body, 0, True, H.PREFIX_55AA_VALUE, None))
            elif d.version == '3.5': port, data = 7000, pack_message(TuyaMessage(0, CT.UDP_NEW, 0, body, 0, True, H.PREFIX_6699_VALUE, True), hmac_key=udpkey)
            else: port, data = 6667, pack_message(TuyaMessage(0, CT.UDP_NEW, 0, bytes(4) + encrypt(body, udpkey), 0, True, H.PREFIX_55AA_VALUE, None))
            s.sendto(data, ('127.0.0.1', port))
        time.sleep(1)

class Cloud(BaseHTTPRequestHandler):
    """Vérifie la signature de chaque demande comme le décrit la documentation de Tuya."""
    protocol_version = 'HTTP/1.1'
    def log_message(self, *a): pass
    def do_POST(self): self.do_GET()
    def do_GET(self):
        body = self.rfile.read(int(self.headers.get('Content-Length') or 0))
        path = urllib.parse.unquote(self.path)
        token = self.headers.get('access_token') or ''
        text = self.headers.get('client_id', '') + token + self.headers.get('t', '') + f'{self.command}\n{hashlib.sha256(body).hexdigest()}\n\n{path}'
        sign = hmac.new(SECRET.encode(), text.encode(), hashlib.sha256).hexdigest().upper()
        route = path.split('?')[0]
        ok = lambda r: {'success': True, 'result': r, 't': int(time.time() * 1000)}
        bad = lambda c, m: {'success': False, 'code': c, 'msg': m}
        find = lambda i: next(d for d in DEVICES if d.id == route.split('/')[i])
        status = lambda d: [{'code': k, 'value': self.wide(v) if 'colour' in k else v} for k, v in d.values.items()]
        if self.headers.get('client_id') != ID: r = bad(1005, 'clientId is invalid')
        elif self.headers.get('sign') != sign: r = bad(1004, 'sign invalid')
        elif route == '/v1.0/token': r = ok({'access_token': TOKEN, 'expire_time': 7200})
        elif token != TOKEN: r = bad(1010, 'token invalid')
        elif route.endswith('/associated-users/devices'):
            first = 'last_row_key' not in path
            part = DEVICES[:4] if first else DEVICES[4:]
            r = ok({'devices': [{'id': d.id, 'name': d.name, 'category': d.category, 'product_id': 'p%s' % d.id[:4], 'local_key': '' if d.sub else d.key, 'sub': d.sub, 'online': d.online, 'status': status(d)} for d in part], 'has_more': first, 'last_row_key': 'suite=/+' if first else ''})
        elif route.endswith('/shadow/properties'): r = ok({'properties': [{'code': k.replace('_v2', '') if find(4).name == 'Lampe de lecture' else k, 'dp_id': v, 'value': 0} for k, v in find(4).points.items()]})
        elif route.endswith('/multiple-names'): r = ok([{'identifier': 'switch_1', 'name': 'Couloir'}, {'identifier': 'switch_2', 'name': ''}])
        elif route.endswith('/specification'): r = ok({'functions': [{'code': k, 'type': 'Integer', 'values': json.dumps({'min': 25 if k == 'bright_value' else 10 if 'bright' in k else 0, 'max': 1000 if k.endswith('v2') else 255})} for k in find(4).points if 'value' in k]})
        elif route.endswith('/iot-03/devices/status'): r = ok([{'id': d.id, 'status': status(d)} for d in DEVICES if d.id in path])
        elif route.endswith('/commands'): find(4).put({c['code']: c['value'] for c in json.loads(body)['commands']}, 'internet'); r = ok(True)
        else: r = bad(1108, 'uri path invalid')
        log('cloud', self.command, route, r.get('code', 0))
        out = json.dumps(r).encode()
        self.send_response(200); self.send_header('Content-Length', str(len(out))); self.end_headers(); self.wfile.write(out)
    @staticmethod
    def wide(v):
        if isinstance(v, dict): return json.dumps(v)
        return json.dumps({'h': int(v[:4], 16), 's': int(v[4:8], 16), 'v': int(v[8:], 16)} if len(v) == 12 else {'h': int(v[6:10], 16), 's': int(v[10:12], 16), 'v': int(v[12:], 16)})

if __name__ == '__main__':
    for d in DEVICES:
        if d.sub: continue
        s = Server((d.ip, 6668), Session); s.device = d
        threading.Thread(target=s.serve_forever, daemon=True).start()
    if not QUIET: threading.Thread(target=announce, daemon=True).start()
    log('prêt')
    ThreadingHTTPServer(('127.0.0.1', int(sys.argv[1])), Cloud).serve_forever()
