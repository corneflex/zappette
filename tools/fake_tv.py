#!/usr/bin/env python3
"""Simulated Android TV, to try Zappette without a TV.

    pip install androidtvremote2 pyopenssl
    python3 fake_tv.py [--ip 127.0.0.1] [--log tv.jsonl]

Decodes messages with androidtvremote2's protobuf definitions, as an independent check of the protocol
hand-written in core/. The pairing code is printed in the terminal.
"""
import argparse, hashlib, json, os, socket, struct, sys, threading, time
from datetime import datetime, timedelta, timezone

from OpenSSL import SSL, crypto
from cryptography import x509
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID
from androidtvremote2.polo_pb2 import Options, OuterMessage
from androidtvremote2.remotemessage_pb2 import RemoteDirection, RemoteKeyCode, RemoteMessage

ap = argparse.ArgumentParser()
ap.add_argument("--ip", default="0.0.0.0")
ap.add_argument("--log", default="")
ap.add_argument("--code", default="", help="last 4 characters of the code (tests)")
ap.add_argument("--oqee-links", action="store_true", help="accept oq.ee links")
ap.add_argument("--broken-links", action="store_true", help="open apps only through their Play Store page")
args = ap.parse_args()

LAUNCHER, TUNER, STORE = "com.google.android.tvlauncher", "com.tcl.tv", "com.android.vending"
OQEE = "net.oqee.androidtv.store"
APPS = {
    "https://www.netflix.com/title": "com.netflix.ninja", "https://www.disneyplus.com": "com.disney.disneyplus",
    "https://www.youtube.com": "com.google.android.youtube.tv", "spotify://": "com.spotify.tv.android",
}
tv = {"on": True, "app": LAUNCHER, "volume": 23, "muted": False, "channel": 1, "digits": "", "digit_at": 0.0, "radio": None}
paired, clients, lock = {}, [], threading.RLock()


def log(kind, **data):
    line = json.dumps({"kind": kind, **data}, ensure_ascii=False)
    print(line, flush=True)
    if args.log:
        with open(args.log, "a") as f:
            f.write(line + "\n")


key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "atvremote/TCL")])
now = datetime.now(timezone.utc)
cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key()).serial_number(7)
        .not_valid_before(now - timedelta(days=1)).not_valid_after(now + timedelta(days=3650)).sign(key, hashes.SHA256()))


def fp(c):
    return c.digest("sha256").decode()


def context(verify=None):
    ctx = SSL.Context(SSL.TLS_SERVER_METHOD)
    ctx.use_privatekey(crypto.PKey.from_cryptography_key(key))
    ctx.use_certificate(crypto.X509.from_cryptography(cert))
    if verify:
        ctx.set_verify(SSL.VERIFY_PEER | SSL.VERIFY_FAIL_IF_NO_PEER_CERT, lambda conn, c, err, depth, ok: verify(c))
    return ctx


def recv_exact(conn, n):
    data = b""
    while len(data) < n:
        data += conn.recv(n - len(data))
    return data


def read_msg(conn, cls):
    size = shift = 0
    while True:
        b = recv_exact(conn, 1)[0]
        size |= (b & 0x7F) << shift
        shift += 7
        if not b & 0x80:
            break
    m = cls()
    m.ParseFromString(recv_exact(conn, size))
    return m


def write_msg(conn, m):
    data, size, head = m.SerializeToString(), m.ByteSize(), b""
    while size > 0x7F:
        head += bytes([size & 0x7F | 0x80])
        size >>= 7
    conn.sendall(head + bytes([size]) + data)


def serve(port, ctx, handler):
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind((args.ip, port))
    s.listen(8)

    def run():
        while True:
            raw, _ = s.accept()

            def one(raw=raw):
                conn = SSL.Connection(ctx, raw)
                conn.set_accept_state()
                try:
                    conn.do_handshake()
                    handler(conn)
                except (SSL.Error, OSError) as e:
                    log("closed", port=port, reason=type(e).__name__)
                finally:
                    raw.close()
            threading.Thread(target=one, daemon=True).start()
    threading.Thread(target=run, daemon=True).start()


# ---- Appairage
def unsigned(n):
    return n.to_bytes((n.bit_length() + 7) // 8, "big")


def pairing(conn):
    def reply(**_):
        m = OuterMessage(protocol_version=2, status=OuterMessage.STATUS_OK)
        return m
    m = read_msg(conn, OuterMessage)
    assert m.pairing_request.service_name == "atvremote" and m.protocol_version == 2
    client = m.pairing_request.client_name
    r = reply(); r.pairing_request_ack.server_name = "TCL"; write_msg(conn, r)
    m = read_msg(conn, OuterMessage)
    enc = m.options.input_encodings[0]
    assert enc.type == Options.Encoding.ENCODING_TYPE_HEXADECIMAL and enc.symbol_length == 6 and m.options.preferred_role == 1
    r = reply(); e = r.options.output_encodings.add(); e.type = 3; e.symbol_length = 6; write_msg(conn, r)
    m = read_msg(conn, OuterMessage)
    assert m.configuration.client_role == 1 and m.configuration.encoding.symbol_length == 6
    peer = conn.get_peer_certificate()
    c, s = peer.to_cryptography().public_key().public_numbers(), key.public_key().public_numbers()
    nonce = bytes.fromhex(args.code) if args.code else os.urandom(2)
    digest = hashlib.sha256(unsigned(c.n) + unsigned(c.e) + unsigned(s.n) + unsigned(s.e) + nonce).digest()
    log("code", code=(digest[:1] + nonce).hex().upper(), client=client)
    r = reply(); r.configuration_ack.SetInParent(); write_msg(conn, r)
    m = read_msg(conn, OuterMessage)
    if m.secret.secret != digest:
        write_msg(conn, OuterMessage(protocol_version=2, status=OuterMessage.STATUS_BAD_SECRET))
        return
    # Un nouvel appareil du même nom remplace l'ancien, comme sur une vraie TV.
    name = (peer.get_subject().CN, client)
    for old in [k for k, v in paired.items() if v[0] == name[0] or v[1] == name[1]]:
        del paired[old]
    paired[fp(peer)] = name
    r = reply(); r.secret_ack.secret = digest; write_msg(conn, r)
    log("paired")


# ---- Télécommande
def broadcast(m):
    with lock:
        for conn in list(clients):
            try:
                write_msg(conn, m)
            except (SSL.Error, OSError):
                clients.remove(conn)


def volume_msg():
    m = RemoteMessage(); v = m.remote_set_volume_level
    v.volume_max, v.volume_level, v.volume_muted, v.player_model = 100, tv["volume"], tv["muted"], "TCL"
    return m


def app_msg():
    m = RemoteMessage(); m.remote_ime_key_inject.app_info.app_package = tv["app"]; m.remote_ime_key_inject.app_info.counter = 5
    m.remote_ime_key_inject.text_field_status.counter_field = 9
    return m


def start_msg():
    m = RemoteMessage(); m.remote_start.started = tv["on"]
    return m


def set_app(pkg):
    if pkg != tv["app"]:
        tv["app"] = pkg
        log("app", app=pkg)
        broadcast(app_msg())


def on_key(code, direction):
    name = RemoteKeyCode.Name(code)[8:]
    log("key", key=name, press=RemoteDirection.Name(direction))
    if direction == RemoteDirection.END_LONG:
        return
    if name in ("VOLUME_UP", "VOLUME_DOWN"):
        tv["volume"] = max(0, min(100, tv["volume"] + (1 if name == "VOLUME_UP" else -1))); tv["muted"] = False
        broadcast(volume_msg())
    elif name == "VOLUME_MUTE":
        tv["muted"] = not tv["muted"]; broadcast(volume_msg())
    elif name == "POWER":
        tv["on"] = not tv["on"]; broadcast(start_msg())
    elif name == "TV":
        set_app(TUNER)
    elif name == "HOME":
        set_app(LAUNCHER)
    elif name == "DPAD_CENTER" and tv["app"] == STORE:
        threading.Timer(1, set_app, [tv["store"]]).start()
    elif name.isdigit() and tv["app"] in (TUNER, OQEE):
        tv["digits"] += name; tv["digit_at"] = time.time()


def tuner_loop():
    while True:
        time.sleep(0.1)
        with lock:
            if tv["digits"] and time.time() - tv["digit_at"] > 2:
                tv["channel"], tv["digits"] = int(tv["digits"]), ""
                log("channel", channel=tv["channel"])


def remote(conn):
    m = RemoteMessage(); m.remote_configure.code1 = 622
    m.remote_configure.device_info.model, m.remote_configure.device_info.vendor = "Smart TV Pro", "TCL"
    write_msg(conn, m)
    assert read_msg(conn, RemoteMessage).remote_configure.device_info.package_name == "atvremote"
    m = RemoteMessage(); m.remote_set_active.active = 622; write_msg(conn, m)
    active = read_msg(conn, RemoteMessage)
    log("features", active=active.remote_set_active.active)
    with lock:
        for m in (start_msg(), volume_msg(), app_msg()):
            write_msg(conn, m)
        clients.append(conn)

    def ping():
        n = 0
        while conn in clients:
            n += 1
            m = RemoteMessage(); m.remote_ping_request.val1 = n
            with lock:
                try:
                    write_msg(conn, m)
                except (SSL.Error, OSError):
                    return
            time.sleep(5)
    threading.Thread(target=ping, daemon=True).start()
    try:
        while True:
            m = read_msg(conn, RemoteMessage)
            with lock:
                if m.HasField("remote_key_inject"):
                    on_key(m.remote_key_inject.key_code, m.remote_key_inject.direction)
                elif m.HasField("remote_ping_response"):
                    log("pong", val=m.remote_ping_response.val1)
                elif m.HasField("remote_app_link_launch_request"):
                    link = m.remote_app_link_launch_request.app_link
                    log("link", link=link)
                    pkg = None if args.broken_links else APPS.get(link)
                    if args.oqee_links and link.startswith("https://oq.ee/channel/"):
                        pkg = OQEE
                    if link.startswith("https://play.google.com/store/apps/details?id="):
                        tv["store"], pkg = link.split("id=")[1], STORE
                    if pkg:
                        threading.Timer(0.6, set_app, [pkg]).start()
                elif m.HasField("remote_ime_batch_edit"):
                    e = m.remote_ime_batch_edit
                    log("text", text=e.edit_info[0].text_field_status.value, ime=e.ime_counter, field=e.field_counter)
                else:
                    log("other", msg=str(m))
    finally:
        with lock:
            if conn in clients:
                clients.remove(conn)


# ---- Chromecast intégré
def cast(conn):
    def field(num, kind, payload):
        head = bytes([num << 3 | kind])
        return head + bytes([payload]) if kind == 0 else head + varint(len(payload)) + payload

    def varint(n):
        out = b""
        while n > 0x7F:
            out += bytes([n & 0x7F | 0x80]); n >>= 7
        return out + bytes([n])

    def send(src, dst, ns, obj):
        body = field(1, 0, 0) + field(2, 2, src.encode()) + field(3, 2, dst.encode()) + field(4, 2, ns.encode()) + field(5, 0, 0) + field(6, 2, json.dumps(obj).encode())
        conn.sendall(struct.pack(">I", len(body)) + body)

    def parse(data):
        i, out = 0, {}
        def vi():
            nonlocal i
            v = s = 0
            while True:
                b = data[i]; i += 1
                v |= (b & 0x7F) << s; s += 7
                if not b & 0x80:
                    return v
        while i < len(data):
            tag = vi()
            if tag & 7 == 0:
                out[tag >> 3] = vi()
            else:
                n = vi(); out[tag >> 3] = data[i:i + n].decode(); i += n
        return out

    def receiver_status(rid):
        apps = [{"appId": "CC1AD845", "sessionId": "sess-1", "transportId": "web-1"}] if tv["radio"] is not None else []
        return {"type": "RECEIVER_STATUS", "requestId": rid, "status": {"applications": apps, "volume": {"level": 0.2}}}

    R, M, H = "urn:x-cast:com.google.cast.receiver", "urn:x-cast:com.google.cast.media", "urn:x-cast:com.google.cast.tp.heartbeat"
    while True:
        m = parse(recv_exact(conn, struct.unpack(">I", recv_exact(conn, 4))[0]))
        p = json.loads(m[6]); kind = p["type"]
        log("cast", type=kind, to=m[3], url=p.get("media", {}).get("contentId"))
        if kind == "GET_STATUS":
            send("receiver-0", m[2], H, {"type": "PING"})
            send("receiver-0", m[2], R, receiver_status(p["requestId"]))
        elif kind == "LAUNCH":
            tv["radio"] = ""
            send("receiver-0", "*", R, receiver_status(0))
        elif kind == "LOAD":
            if "casse" in p["media"]["contentId"]:
                send("web-1", m[2], M, {"type": "LOAD_FAILED", "requestId": p["requestId"]})
            else:
                tv["radio"] = p["media"]["contentId"]
                send("web-1", "*", M, {"type": "MEDIA_STATUS", "requestId": 0, "status": []})
                send("web-1", m[2], M, {"type": "MEDIA_STATUS", "requestId": p["requestId"], "status": [{"playerState": "BUFFERING"}]})
        elif kind == "STOP":
            tv["radio"] = None
            send("receiver-0", m[2], R, receiver_status(p["requestId"]))


serve(6467, context(lambda c: True), pairing)
serve(6466, context(lambda c: fp(c) in paired), remote)
serve(8009, context(), cast)
threading.Thread(target=tuner_loop, daemon=True).start()
log("ready")
while True:
    # Télécommande d'origine : tape un nom de touche (TV, HOME, POWER…) dans ce terminal.
    line = sys.stdin.readline()
    if not line:
        time.sleep(3600)
    elif line.strip():
        with lock:
            on_key(RemoteKeyCode.Value("KEYCODE_" + line.strip().upper()), RemoteDirection.SHORT)
