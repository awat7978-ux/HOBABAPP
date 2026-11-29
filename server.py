"""Dependency-free HTTPS + WebSocket server (asyncio).
LAN port  : HTTPS, phone page + /ws (needs pairing key)
Admin port: HTTP bound to 127.0.0.1 only, desktop dashboard"""
import asyncio, base64, hashlib, json, os, secrets, socket, ssl, struct, sys, time
from pathlib import Path
from urllib.parse import urlsplit, parse_qs
import numpy as np
import audio, qr, system

VERSION = "1.1.0"
ROOT = Path(__file__).parent / "web"
DEFAULTS = {"lang": "fa", "name": socket.gethostname(), "dark": True, "minimize_tray": True,
            "autostart": False, "continuous": False, "mode": "audio", "quality": "high",
            "capture": "", "mic_output": "", "adb": "", "port": 8765, "key": ""}
TYPES = {".html": "text/html", ".css": "text/css", ".js": "text/javascript"}

async def ws_read(reader, limit=65536):
    a, b = await reader.readexactly(2)
    op, n = a & 15, b & 127
    if not a & 0x80 or not b & 0x80: raise ConnectionError("bad frame")
    if n == 126: n = struct.unpack(">H", await reader.readexactly(2))[0]
    elif n == 127: n = struct.unpack(">Q", await reader.readexactly(8))[0]
    if n > limit: raise ConnectionError("frame too large")
    mask = await reader.readexactly(4)
    data = await reader.readexactly(n)
    if n:
        m = np.frombuffer((mask * (n // 4 + 1))[:n], np.uint8)
        data = (np.frombuffer(data, np.uint8) ^ m).tobytes()
    return op, data

def ws_frame(op, data):
    n = len(data)
    if n < 126: head = bytes([0x80 | op, n])
    elif n < 65536: head = bytes([0x80 | op, 126]) + struct.pack(">H", n)
    else: head = bytes([0x80 | op, 127]) + struct.pack(">Q", n)
    return head + data

class Client:
    def __init__(self, writer, name, ip):
        self.writer, self.name, self.ip = writer, name, ip
        self.id = secrets.token_hex(4)
        self.quality = "high"; self.listening = False; self.mic = False
        self.seq = 0; self.dropped = 0; self.stats = {}
        self.rs = {}
    def send(self, op, data):
        if not self.writer.is_closing(): self.writer.write(ws_frame(op, data))
    def json(self, obj): self.send(1, json.dumps(obj).encode())

class App:
    def __init__(self, data_dir: Path, demo=False):
        data_dir.mkdir(parents=True, exist_ok=True)
        self.dir = data_dir; self.file = data_dir / "settings.json"
        self.cfg = dict(DEFAULTS)
        try:
            saved = json.loads(self.file.read_text("utf-8"))
            self.cfg.update({k: v for k, v in saved.items() if k in DEFAULTS})
        except (OSError, ValueError): pass
        if not self.cfg["key"]: self.cfg["key"] = secrets.token_urlsafe(12)
        self.save()
        self.admin_token = secrets.token_urlsafe(24)
        self.clients = {}; self.mic_owner = None
        self.level = 0.0; self.mic_level = 0.0
        self.resamplers = {}; self.buf = np.zeros((0, 2), np.float32)
        self.engine = audio.Engine(self._from_thread, demo)
        self.on_show = None
        self.pin = ""
        if getattr(sys, "frozen", False) and self.cfg["autostart"]:
            system.set_autostart(True)          # keep startup entry pointing at this exe
        self.port = self.cfg["port"]

    def save(self):
        tmp = self.file.with_suffix(".tmp")
        tmp.write_text(json.dumps(self.cfg, ensure_ascii=False, indent=2), "utf-8")
        os.replace(tmp, self.file)

    # ---- audio fan-out ----
    def _from_thread(self, frames):
        self.loop.call_soon_threadsafe(self._broadcast, frames.copy())

    def _broadcast(self, frames):
        self.buf = np.vstack([self.buf, frames])
        while len(self.buf) >= 480:
            chunk, self.buf = self.buf[:480], self.buf[480:]
            self._send_chunk(chunk)

    def _send_chunk(self, chunk):
        self.level = float(np.sqrt(np.mean(chunk ** 2)))
        if self.cfg["mode"] == "mic": return
        cache = {}
        for c in list(self.clients.values()):
            if not c.listening: continue
            q = c.quality
            if q not in cache:
                rate, ch = audio.QUALITY[q]
                rs = self.resamplers.setdefault(q, audio.Resampler(audio.RATE, rate))
                y = rs(chunk)
                if ch == 1: y = y.mean(1, keepdims=True)
                cache[q] = (rate, ch, audio.pcm16(y))
            rate, ch, data = cache[q]
            c.seq = (c.seq + 1) & 0xFFFFFFFF
            # Weak link: skip packets rather than let the delay pile up.
            if c.writer.transport.get_write_buffer_size() > rate * ch * 2 // 4:
                c.dropped += 1; continue
            c.send(2, struct.pack("<IIB3x", c.seq, rate, ch) + data)

    def sync_engine(self):
        want = self.cfg["continuous"] or (self.cfg["mode"] != "mic" and any(c.listening for c in self.clients.values()))
        if want: self.engine.start(self.cfg["capture"])
        elif self.engine.running:
            self.engine.stop(); self.level = 0.0

    def push_config(self):
        for c in self.clients.values():
            c.json({"t": "config", "name": self.cfg["name"], "mode": self.cfg["mode"], "lang": self.cfg["lang"]})
        if self.cfg["mode"] == "audio": self.release_mic()

    def release_mic(self):
        c = self.clients.get(self.mic_owner)
        if c: c.mic = False; c.json({"t": "mic", "on": False})
        self.mic_owner = None; self.mic_level = 0.0
        self.engine.mic_stop_all()

    # ---- links ----
    def links(self):
        port, key = self.port, self.cfg["key"] + "~" + self.pin
        return {"wifi": [f"https://{ip}:{port}/#{key}" for ip in system.lan_ips()],
                "usb": f"https://localhost:{port}/#{key}"}

    # ---- HTTP ----
    async def request(self, reader):
        head = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), 10)
        lines = head.decode("latin-1").split("\r\n")
        method, target, _ = lines[0].split(" ", 2)
        headers = {k.lower(): v.strip() for k, v in (l.split(":", 1) for l in lines[1:] if ":" in l)}
        return method, urlsplit(target), headers

    def reply(self, w, body, ctype="application/json", status="200 OK"):
        if isinstance(body, (dict, list)): body = json.dumps(body).encode()
        elif isinstance(body, str): body = body.encode()
        w.write((f"HTTP/1.1 {status}\r\nContent-Type: {ctype}; charset=utf-8\r\nContent-Length: {len(body)}\r\n"
                 "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n"
                 "X-Frame-Options: DENY\r\nConnection: close\r\n\r\n").encode() + body)

    def static(self, w, name):
        f = ROOT / name
        if name in {p.name for p in ROOT.iterdir()}:
            self.reply(w, f.read_bytes(), TYPES.get(f.suffix, "application/octet-stream"))
        else: self.reply(w, "not found", "text/plain", "404 Not Found")

    async def handle_phone(self, reader, writer):
        try:
            method, url, h = await self.request(reader)
            if url.path == "/ws" and h.get("upgrade", "").lower() == "websocket":
                await self.websocket(reader, writer, url, h)
            else:
                name = "phone.html" if url.path == "/" else url.path.lstrip("/")
                if name in ("phone.html", "common.css", "phone.js", "bubble.js", "worklet.js"):
                    self.static(writer, name)
                else: self.reply(writer, "not found", "text/plain", "404 Not Found")
                await writer.drain()
        except (OSError, ValueError, KeyError, asyncio.IncompleteReadError, asyncio.TimeoutError,
                asyncio.LimitOverrunError): pass
        finally: writer.close()

    async def websocket(self, reader, writer, url, h):
        q = parse_qs(url.query)
        key = q.get("key", [""])[0]
        if not secrets.compare_digest(key.encode(), self.cfg["key"].encode()) or len(self.clients) >= 8:
            self.reply(writer, "forbidden", "text/plain", "403 Forbidden"); return
        origin = h.get("origin")
        if origin and urlsplit(origin).netloc != h.get("host"):
            self.reply(writer, "forbidden", "text/plain", "403 Forbidden"); return
        acc = base64.b64encode(hashlib.sha1((h["sec-websocket-key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()).decode()
        writer.write(f"HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {acc}\r\n\r\n".encode())
        sock = writer.get_extra_info("socket")
        if sock: sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        c = Client(writer, q.get("name", ["Phone"])[0][:40], writer.get_extra_info("peername")[0])
        self.clients[c.id] = c
        self.push_config()
        try:
            while True:
                op, data = await asyncio.wait_for(ws_read(reader), 20)
                if op == 8: break
                if op == 9: c.send(10, data)
                elif op == 2:
                    if c.mic and self.mic_owner == c.id and len(data) % 2 == 0 and data:
                        s = np.frombuffer(data, "<i2").astype(np.float32) / 32768
                        self.mic_level = float(np.sqrt(np.mean(s ** 2)))
                        self.engine.mic_push(data)
                elif op == 1:
                    self.message(c, json.loads(data))
        finally:
            self.clients.pop(c.id, None)
            if self.mic_owner == c.id: self.release_mic()
            self.sync_engine()

    def message(self, c, m):
        t = m.get("t")
        if t == "ping":
            c.json({"t": "pong", "ts": m.get("ts"), "dropped": c.dropped})
        elif t == "listen":
            c.listening = bool(m.get("on")); self.sync_engine()
        elif t == "quality" and m.get("q") in audio.QUALITY:
            c.quality = m["q"]
        elif t == "stats":
            c.stats = {k: m[k] for k in ("rtt", "buffer", "underruns") if isinstance(m.get(k), (int, float))}
        elif t == "mic":
            if m.get("on") and self.cfg["mode"] != "audio":
                self.release_mic()
                self.mic_owner = c.id; c.mic = True
                self.engine.mic_start(self.cfg["mic_output"])
                c.json({"t": "mic", "on": True})
            elif self.mic_owner == c.id: self.release_mic()
            else: c.json({"t": "mic", "on": False})

    # ---- desktop dashboard API ----
    def state(self):
        return {"version": VERSION, "settings": {k: v for k, v in self.cfg.items() if k != "key"},
                "links": self.links(), "level": self.level, "mic_level": self.mic_level,
                "running": self.engine.running, "error": self.engine.error, "mic_error": self.engine.mic_error,
                "clients": [{"id": c.id, "name": c.name, "ip": c.ip, "listening": c.listening, "mic": c.mic,
                             "quality": c.quality, "dropped": c.dropped, **c.stats} for c in self.clients.values()]}

    def update_settings(self, patch):
        for k, v in patch.items():
            if k in ("key", "port") or k not in DEFAULTS or type(v) is not type(DEFAULTS[k]): continue
            if k == "lang" and v not in ("fa", "en"): continue
            if k == "mode" and v not in ("audio", "mic", "both"): continue
            if k == "quality" and v not in audio.QUALITY: continue
            if k == "name": v = v.strip()[:40] or socket.gethostname()
            if k == "autostart": system.set_autostart(v)
            self.cfg[k] = v
            if k == "quality":
                for c in self.clients.values(): c.quality = v; c.json({"t": "quality", "q": v})
            if k == "mic_output" and self.mic_owner: self.engine.mic_start(v)
        self.save(); self.push_config(); self.sync_engine()

    async def handle_admin(self, reader, writer):
        try:
            method, url, h = await self.request(reader)
            port = writer.get_extra_info("sockname")[1]
            if h.get("host") not in (f"127.0.0.1:{port}", f"localhost:{port}"):
                self.reply(writer, "forbidden", "text/plain", "403 Forbidden")
            elif url.path.startswith("/api/"):
                if not secrets.compare_digest(h.get("x-token", "").encode(), self.admin_token.encode()):
                    self.reply(writer, "forbidden", "text/plain", "403 Forbidden")
                else:
                    n = min(int(h.get("content-length", 0)), 65536)
                    body = json.loads(await reader.readexactly(n)) if n else {}
                    p = url.path[5:]
                    if p == "state": self.reply(writer, self.state())
                    elif p == "devices": self.reply(writer, await asyncio.to_thread(self.engine.devices))
                    elif p == "settings" and method == "POST":
                        self.update_settings(body); self.reply(writer, self.state())
                    elif p == "qr":
                        which = parse_qs(url.query).get("i", ["0"])[0]
                        l = self.links()
                        text = l["usb"] if which == "usb" else l["wifi"][min(int(which), len(l["wifi"]) - 1)]
                        self.reply(writer, qr.svg(text), "image/svg+xml")
                    elif p == "usb" and method == "POST":
                        self.reply(writer, await asyncio.to_thread(system.usb_connect, self.port, self.cfg["adb"]))
                    elif p == "show" and method == "POST":
                        if self.on_show: self.on_show()
                        self.reply(writer, {"app": "hobab"})
                    elif p == "kick" and method == "POST":
                        c = self.clients.get(body.get("id"))
                        if c: c.send(8, b""); c.writer.close()
                        self.reply(writer, {})
                    elif p == "reset_key" and method == "POST":
                        self.cfg["key"] = secrets.token_urlsafe(12); self.save()
                        for c in list(self.clients.values()): c.writer.close()
                        self.reply(writer, {})
                    else: self.reply(writer, "not found", "text/plain", "404 Not Found")
            else:
                name = "desktop.html" if url.path == "/" else url.path.lstrip("/")
                self.static(writer, name)
            await writer.drain()
        except (OSError, ValueError, asyncio.IncompleteReadError, asyncio.TimeoutError,
                asyncio.LimitOverrunError): pass
        finally: writer.close()

    async def serve(self, admin_port=0, ready=None):
        self.loop = asyncio.get_running_loop()
        crt, key = system.ensure_cert(self.dir, system.lan_ips())
        self.pin = system.cert_pin(crt)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); ctx.load_cert_chain(crt, key)
        phone = None
        for port in range(self.cfg["port"], self.cfg["port"] + 20):
            try:
                phone = await asyncio.start_server(self.handle_phone, "0.0.0.0", port, ssl=ctx)
                self.port = port; break
            except OSError as e: error = e          # taken by another program: try the next one
        if not phone: raise error
        admin = await asyncio.start_server(self.handle_admin, "127.0.0.1", admin_port)
        port = admin.sockets[0].getsockname()[1]
        self.admin_url = f"http://127.0.0.1:{port}/#{self.admin_token}"
        self.sync_engine()
        if ready: ready(self.admin_url)
        async with phone, admin:
            await asyncio.gather(phone.serve_forever(), admin.serve_forever())
