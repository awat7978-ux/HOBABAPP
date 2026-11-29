"""Audio engine. Windows: WASAPI (shared mode) through PyAudioWPatch.
Shared mode never takes exclusive ownership, so other apps keep their audio."""
import math, queue, threading, time
import numpy as np

RATE = 48000
QUALITY = {"high": (48000, 2), "medium": (32000, 2), "low": (24000, 1)}

class Resampler:
    """Streaming anti-alias FIR + linear interpolation, stereo float32 @48k."""
    def __init__(self, src, dst):
        self.step = src / dst
        self.pos = 0.0
        self.taps = None
        if dst < src:
            n = 63; fc = 0.45 * dst / src
            t = np.arange(n) - (n - 1) / 2
            h = 2 * fc * np.sinc(2 * fc * t) * np.hamming(n)
            self.taps = (h / h.sum()).astype(np.float32)
        self.hist = None
        self.tail = None
    def __call__(self, x):
        if self.step == 1: return x
        if self.taps is not None:
            if self.hist is None: self.hist = np.zeros((len(self.taps) - 1, x.shape[1]), np.float32)
            y = np.vstack([self.hist, x]); self.hist = y[-(len(self.taps) - 1):]
            x = np.stack([np.convolve(y[:, c], self.taps, "valid") for c in range(y.shape[1])], 1)
        if self.tail is not None: x = np.vstack([self.tail, x])
        idx = np.arange(self.pos, len(x) - 1, self.step)
        i = idx.astype(int); f = (idx - i)[:, None]
        out = x[i] * (1 - f) + x[i + 1] * f
        nxt = idx[-1] + self.step if len(idx) else self.pos
        keep = min(int(nxt), len(x) - 1)
        self.pos = nxt - keep; self.tail = x[keep:]
        return out.astype(np.float32)

def to_stereo(x):
    if x.shape[1] == 1: return np.repeat(x, 2, 1)
    return x[:, :2]          # surround: front left / right

def pcm16(x):
    return (np.clip(x, -1, 1) * 32767).astype("<i2").tobytes()

def _pa():
    import pyaudiowpatch as pyaudio
    return pyaudio

class Engine:
    def __init__(self, on_frames, demo=False):
        self.on_frames = on_frames      # called with float32 (n,2) @48k, from a thread
        self.demo = demo
        self.stop_evt = threading.Event()
        self.thread = None
        self.device = None
        self.error = ""
        self.mic_q = queue.Queue(maxsize=50)
        self.mic_stop = threading.Event()
        self.mic_thread = None
        self.mic_error = ""

    # ---- device lists ----
    def devices(self):
        if self.demo:
            return {"capture": [{"name": "Speakers (Demo)"}], "output": [{"name": "CABLE Input (Demo)"}]}
        try:
            pa = _pa(); p = pa.PyAudio()
            try:
                cap = [{"name": d["name"]} for d in p.get_loopback_device_info_generator()]
                api = p.get_host_api_info_by_type(pa.paWASAPI)["index"]
                out = [{"name": d["name"]} for d in (p.get_device_info_by_index(i) for i in range(p.get_device_count()))
                       if d["hostApi"] == api and d["maxOutputChannels"] > 0 and not d.get("isLoopbackDevice")]
                return {"capture": cap, "output": out}
            finally: p.terminate()
        except Exception as e:
            self.error = str(e); return {"capture": [], "output": []}

    # ---- PC -> phone ----
    def start(self, device=""):
        if self.thread and self.thread.is_alive():
            if device == self.device: return
            self.stop()
        self.device = device; self.error = ""
        self.stop_evt = threading.Event()
        self.thread = threading.Thread(target=self._capture, args=(self.stop_evt,), daemon=True)
        self.thread.start()

    def stop(self):
        self.stop_evt.set()
        if self.thread: self.thread.join(1.5)
        self.thread = None

    @property
    def running(self):
        return bool(self.thread and self.thread.is_alive())

    def _capture(self, stop):
        if self.demo: return self._demo(stop)
        while not stop.is_set():
            try: self._capture_once(stop)
            except Exception as e:          # device unplugged / format changed: reopen
                self.error = str(e); stop.wait(1.0)

    def _pick_loopback(self, p):
        loops = list(p.get_loopback_device_info_generator())
        for d in loops:
            if d["name"] == self.device: return d
        default = p.get_default_wasapi_loopback()
        return default

    def _capture_once(self, stop):
        pa = _pa(); p = pa.PyAudio()
        try:
            d = self._pick_loopback(p)
            rate = int(d["defaultSampleRate"]); ch = int(d["maxInputChannels"])
            block = rate // 100                      # 10 ms
            q = queue.Queue(maxsize=40)
            def cb(data, n, t, status):
                try: q.put_nowait(data)
                except queue.Full: pass
                return (None, pa.paContinue)
            s = p.open(format=pa.paFloat32, channels=ch, rate=rate, input=True,
                       input_device_index=d["index"], frames_per_buffer=block, stream_callback=cb)
            rs = Resampler(rate, RATE); self.error = ""
            idle = 0.0; checked = time.monotonic()
            try:
                while not stop.is_set() and s.is_active():
                    try:
                        data = q.get(timeout=0.1); idle = 0
                    except queue.Empty:
                        idle += 0.1                  # loopback is silent when nothing plays
                        if idle > 3 and time.monotonic() - checked > 5: break
                        continue
                    x = np.frombuffer(data, np.float32).reshape(-1, ch)
                    self.on_frames(rs(to_stereo(x)))
            finally:
                s.stop_stream(); s.close()
        finally: p.terminate()

    def _demo(self, stop):
        n = 0; nxt = time.monotonic()
        while not stop.is_set():
            t = (np.arange(480) + n) / RATE; n += 480
            env = 0.25 + 0.2 * math.sin(n / RATE * 2.3)
            w = (np.sin(2 * np.pi * 220 * t) * env).astype(np.float32)
            self.on_frames(np.stack([w, w], 1))
            nxt += 0.01; time.sleep(max(0, nxt - time.monotonic()))

    # ---- phone mic -> PC output device (e.g. VB-CABLE) ----
    def mic_start(self, device):
        self.mic_stop_all()
        self.mic_error = ""
        self.mic_stop = threading.Event()
        self.mic_thread = threading.Thread(target=self._mic, args=(device, self.mic_stop), daemon=True)
        self.mic_thread.start()

    def mic_push(self, data):
        try: self.mic_q.put_nowait(data)
        except queue.Full:                  # drop oldest, never let delay grow
            try: self.mic_q.get_nowait(); self.mic_q.put_nowait(data)
            except (queue.Empty, queue.Full): pass

    def mic_stop_all(self):
        self.mic_stop.set()
        if self.mic_thread: self.mic_thread.join(1.0)
        self.mic_thread = None
        while not self.mic_q.empty():
            try: self.mic_q.get_nowait()
            except queue.Empty: break

    def _mic(self, device, stop):
        if self.demo: return
        try:
            pa = _pa(); p = pa.PyAudio()
            try:
                api = p.get_host_api_info_by_type(pa.paWASAPI)["index"]
                found = None
                for i in range(p.get_device_count()):
                    d = p.get_device_info_by_index(i)
                    if d["hostApi"] == api and d["name"] == device and d["maxOutputChannels"] > 0: found = d
                if not found: raise RuntimeError("Select a microphone output device")
                rate = int(found["defaultSampleRate"]); ch = min(2, int(found["maxOutputChannels"]))
                s = p.open(format=pa.paInt16, channels=ch, rate=rate, output=True,
                           output_device_index=found["index"], frames_per_buffer=rate // 100)
                rs = Resampler(RATE, rate); primed = False
                while not stop.is_set():
                    if not primed:                  # 3 packets of cushion against jitter
                        if self.mic_q.qsize() < 3: time.sleep(0.005); continue
                        primed = True
                    try: data = self.mic_q.get(timeout=0.15)
                    except queue.Empty: primed = False; continue
                    while self.mic_q.qsize() > 10: data = self.mic_q.get_nowait()
                    x = np.frombuffer(data, "<i2").astype(np.float32)[:, None] / 32768
                    y = rs(x)
                    s.write(pcm16(np.repeat(y, ch, 1)))
                s.stop_stream(); s.close()
            finally: p.terminate()
        except Exception as e:
            self.mic_error = str(e)
