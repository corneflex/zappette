"""Fake adbd for tests: checks the signature and public key as Android does, then runs the command in sh.
Usage: fake_adbd.py port folder (folder holds fake dumpsys and logcat, put first in PATH)"""
import base64, os, socket, struct, subprocess, sys, threading
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import padding, rsa, utils
C = {n: int.from_bytes(n.encode(), "little") for n in ("CNXN", "AUTH", "OPEN", "OKAY", "WRTE", "CLSE")}
known = []
ENV = {**os.environ, "PATH": os.path.abspath(sys.argv[2]) + ":" + os.environ["PATH"]}


def client(s):
    def recv(n):
        b = b""
        while len(b) < n:
            part = s.recv(n - len(b))
            if not part: raise EOFError
            b += part
        return b
    def read():
        c, a, b, n, crc, magic = struct.unpack("<6I", recv(24)); d = recv(n)
        assert magic == c ^ 0xFFFFFFFF and crc == sum(d) & 0xFFFFFFFF
        return c, a, b, d
    def send(name, a, b, d=b""):
        s.sendall(struct.pack("<6I", C[name], a, b, len(d), sum(d), C[name] ^ 0xFFFFFFFF) + d)
    try:
        assert read()[0] == C["CNXN"]
        while True:
            token = os.urandom(20); send("AUTH", 1, 0, token); c, kind, _, d = read()
            if kind == 2:
                def ok(k):
                    try: k.verify(d, token, padding.PKCS1v15(), utils.Prehashed(hashes.SHA1())); return True
                    except Exception: return False
                if any(map(ok, known)): print("signature acceptee", flush=True); break
            else:
                raw = base64.b64decode(d.split(b" ")[0]); assert len(raw) == 524
                words, inv = struct.unpack("<II", raw[:8]); n = int.from_bytes(raw[8:264], "little"); rr = int.from_bytes(raw[264:520], "little"); e = struct.unpack("<I", raw[520:])[0]
                assert words == 64 and rr == pow(2, 4096, n) and (inv * n + 1) % 2**32 == 0
                known.append(rsa.RSAPublicNumbers(e, n).public_key()); print("cle acceptee", flush=True); break
        send("CNXN", 0x01000000, 4096, b"device::")
        while True:
            c, a, b, d = read()
            if c == C["OPEN"]:
                print("commande", d.rstrip(b"\0").decode(), flush=True)
                send("OKAY", 7, a); out = subprocess.run(["sh", "-c", d.rstrip(b"\0").decode()[6:]], env=ENV, capture_output=True).stdout
                for i in range(0, len(out), 4000):
                    send("WRTE", 7, a, out[i:i + 4000]); assert read()[0] == C["OKAY"]
                send("CLSE", 7, a)
    except (EOFError, ConnectionError): pass


srv = socket.create_server(("127.0.0.1", int(sys.argv[1])))
print("pret", flush=True)
while True: threading.Thread(target=client, args=(srv.accept()[0],), daemon=True).start()
