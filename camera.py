"""Phone camera -> Windows virtual webcam.

The phone sends JPEG frames over the /cam WebSocket. A worker thread decodes them, applies
rotation / mirror / fit, keeps a small preview for the dashboard and feeds a virtual camera.
Windows only lets signed drivers add a camera, so we use the OBS Virtual Camera (through
pyvirtualcam), which is already signed and shows up as a normal webcam in Zoom, Meet, Teams..."""
import io, threading, time
import numpy as np
from PIL import Image, ImageOps

try: import pyvirtualcam
except Exception: pyvirtualcam = None

RES = {"480p": (854, 480), "720p": (1280, 720), "1080p": (1920, 1080)}
JPEG_Q = {"low": 0.5, "medium": 0.7, "high": 0.85}
_T = getattr(Image, "Transpose", Image)
_ROT = {0: None, 90: _T.ROTATE_270, 180: _T.ROTATE_180, 270: _T.ROTATE_90}     # clockwise degrees


class FakeCamera:
    """Stands in for the virtual camera in demo mode and tests."""
    def __init__(self, w, h, fps): self.width, self.height, self.fps, self.frames, self.device = w, h, fps, 0, "fake"
    def send(self, frame): self.frames += 1; self.last = frame
    def close(self): pass


def _real_camera(w, h, fps):
    return pyvirtualcam.Camera(width=w, height=h, fps=fps, fmt=pyvirtualcam.PixelFormat.RGB)


class Webcam:
    def __init__(self, get_cfg, factory=None):
        self.cfg, self.factory = get_cfg, factory
        self.cond = threading.Condition()
        self.pending = None; self.phone_rot = 0
        self.active = False; self.phone = ""
        self.cam = None; self.cam_key = None; self.retry_at = 0.0
        self.vcam = "idle"; self.error = ""
        self.frame = None; self.size = (0, 0)
        self.preview = b""; self.preview_at = 0.0
        self.rx = []; self.last_rx = 0.0; self.frames = 0
        self.thread = None

    # ---- called from the network side ----
    def begin(self, phone):
        with self.cond:
            self.phone, self.active, self.pending = phone, True, None
            self.phone_rot = 0; self.rx = []; self.frames = 0
            if not self.thread:
                self.thread = threading.Thread(target=self._run, daemon=True); self.thread.start()
            self.cond.notify()

    def feed(self, jpeg):
        now = time.time()
        with self.cond:
            if not self.active: return
            self.pending = jpeg                      # only the newest frame matters
            self.rx = [t for t in self.rx if now - t < 2] + [now]; self.last_rx = now
            self.cond.notify()

    def set_rot(self, deg):
        if deg in (0, 90, 180, 270): self.phone_rot = deg

    def end(self):
        with self.cond:
            self.active = False; self.pending = None; self.phone = ""; self.rx = []
            self.cond.notify()
        self.release()

    def release(self):
        """Stops feeding the virtual camera (apps see it go idle)."""
        with self.cond:
            cam, self.cam, self.cam_key = self.cam, None, None
            self.frame = None; self.preview = b""; self.vcam = "idle"
        if cam:
            try: cam.close()
            except Exception: pass

    def snapshot(self):
        now = time.time()
        fps = round(len([t for t in self.rx if now - t < 1.5]) / 1.5)
        return {"active": self.active and now - self.last_rx < 3, "connected": self.active, "phone": self.phone,
                "vcam": self.vcam, "error": self.error, "w": self.size[0], "h": self.size[1], "fps": fps}

    # ---- worker ----
    def _target(self):
        c = self.cfg()
        w, h = RES.get(c.get("cam_res"), RES["720p"])
        return w, h, int(c.get("cam_fps", 30)), c

    def _run(self):
        while True:
            with self.cond:
                fps = self._target()[2]
                self.cond.wait_for(lambda: self.pending is not None or not self.active, timeout=1 / max(fps, 1))
                w, h, fps, c = self._target()
                jpeg, rot = self.pending, self.phone_rot
                self.pending = None
                active = self.active
            if not active:
                time.sleep(0.2)
                with self.cond:
                    if not self.active: self.thread = None; return
                continue
            if not c.get("cam_enabled"):
                if self.cam: self.release()
                continue
            if jpeg:
                try: self._decode(jpeg, rot, w, h, c)
                except Exception as e: self.error = f"frame: {e}"
            if self.frame is not None and time.time() - self.last_rx < 3:
                self._send(w, h, fps, c)

    def _decode(self, jpeg, phone_rot, w, h, c):
        im = Image.open(io.BytesIO(jpeg)); im.draft("RGB", (w, h)); im = im.convert("RGB")
        t = _ROT[(int(c.get("cam_rotate", 0)) + phone_rot) % 360]
        if t is not None: im = im.transpose(t)
        if c.get("cam_mirror"): im = ImageOps.mirror(im)
        if c.get("cam_fit") == "cover": im = ImageOps.fit(im, (w, h), Image.BILINEAR)
        else: im = ImageOps.pad(im, (w, h), Image.BILINEAR, color=(0, 0, 0))
        self.frame = np.asarray(im, dtype=np.uint8); self.size = (w, h); self.error = ""
        self.frames += 1
        now = time.time()
        if now - self.preview_at > 0.2:           # small JPEG for the dashboard, ~5 per second
            self.preview_at = now
            p = im.copy(); p.thumbnail((640, 360)); b = io.BytesIO(); p.save(b, "JPEG", quality=70)
            self.preview = b.getvalue()

    def _send(self, w, h, fps, c):
        if not c.get("cam_virtual", True): self.vcam = "idle"; return
        key = (w, h, fps)
        if self.cam is None or self.cam_key != key:
            if time.time() < self.retry_at: return
            old, self.cam = self.cam, None
            if old:
                try: old.close()
                except Exception: pass
            try:
                if self.factory: self.cam = self.factory(w, h, fps)
                elif pyvirtualcam is None: self.vcam = "no_lib"; self.retry_at = time.time() + 5; return
                else: self.cam = _real_camera(w, h, fps)
                self.cam_key = key; self.vcam = "ok"
            except Exception as e:
                self.vcam = "no_obs"; self.error = str(e)[:200]; self.retry_at = time.time() + 3; return
        try: self.cam.send(self.frame)
        except Exception as e:
            self.vcam = "no_obs"; self.error = str(e)[:200]
            try: self.cam.close()
            except Exception: pass
            self.cam = None; self.retry_at = time.time() + 3
