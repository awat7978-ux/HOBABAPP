package ir.hobab.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.net.wifi.WifiManager;
import android.os.*;
import android.os.Process;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * Keeps streaming with the screen off (foreground service + CPU and Wi-Fi locks).
 * It deliberately never requests audio focus, so Instagram, YouTube, games etc. keep
 * playing alongside it, and they do not pause it either. Only the user stops it.
 */
public class AudioService extends Service {
    static final String START = "start", STOP = "stop", MIC = "mic";
    private static final String CHANNEL = "stream";

    /** Read by the UI (same process). */
    static final class State {
        static volatile boolean running, connected, micOn, micAllowed, usb;
        static volatile String pc = "", mode = "audio", error = "";
        static volatile int kbps, rtt, buffer, gaps, dropped;
        static volatile float level, volume = 1f;
        static volatile String quality = "high";
        static volatile int baseMs = 120;
    }

    static volatile AudioService instance;
    private final JitterBuffer jitter = new JitterBuffer();
    private volatile Session session;
    private volatile Thread micThread;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    private static final class Session {
        volatile boolean alive = true;
        volatile WsClient ws;
        Link link; String name;
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String action = intent == null ? STOP : String.valueOf(intent.getAction());
        if (STOP.equals(action)) { shutdown(); return START_NOT_STICKY; }
        if (MIC.equals(action)) {
            if (session != null) setMic(intent.getBooleanExtra("on", false));
            else stopSelf();
            return START_NOT_STICKY;
        }
        Link link = Link.parse(String.valueOf(intent.getStringExtra("link")));
        instance = this;
        foreground(false);
        if (link == null) { shutdown(); return START_NOT_STICKY; }
        endSession();
        lock();
        Session s = new Session();
        s.link = link; s.name = String.valueOf(intent.getStringExtra("name"));
        session = s;
        State.running = true; State.error = ""; State.gaps = 0; jitter.gaps = 0;
        jitter.setBase(State.baseMs);
        new Thread(() -> network(s), "hobab-net").start();
        new Thread(() -> speaker(s), "hobab-speaker").start();
        new Thread(() -> heartbeat(s), "hobab-ping").start();
        return START_NOT_STICKY;
    }

    private void foreground(boolean mic) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Hobab", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, AudioService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_drop)
                .setContentTitle("Hobab").setContentText(mic ? "صدا و میکروفون فعال است" : "اتصال صدا فعال است")
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "توقف · Stop", stop).build()).build();
        if (Build.VERSION.SDK_INT >= 29) {
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
            if (mic && Build.VERSION.SDK_INT >= 30) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            startForeground(1, n, type);
        } else startForeground(1, n);
    }

    @SuppressWarnings("deprecation")
    private void lock() {
        if (wake == null) {
            wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hobab:audio");
            wake.setReferenceCounted(false);
            wifi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE))
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "hobab:wifi");
            wifi.setReferenceCounted(false);
        }
        wake.acquire(); wifi.acquire();
    }

    // ---- network ----
    private void network(Session s) {
        int fails = 0;
        Link target = s.link;
        while (s.alive) {
            try (WsClient ws = WsClient.open(target, s.name)) {
                s.ws = ws; fails = 0; State.usb = ws.viaUsb;
                if (!s.alive) break;
                if (!target.url().equals(s.link.url())) {      // found at a new address: remember it
                    s.link = target;
                    getSharedPreferences("hobab", MODE_PRIVATE).edit().putString("link", target.url()).apply();
                }
                State.connected = true; State.error = "";
                ws.text("{\"t\":\"quality\",\"q\":\"" + State.quality + "\"}");
                ws.text("{\"t\":\"listen\",\"on\":true}");
                if (State.micOn) ws.text("{\"t\":\"mic\",\"on\":true}");
                long since = SystemClock.elapsedRealtime(); int bytes = 0;
                while (s.alive) {
                    WsClient.Message m = ws.read();
                    long now = SystemClock.elapsedRealtime();
                    if (m.op == 8) break;
                    if (m.op == 2 && m.data.length > 12) {
                        ByteBuffer b = ByteBuffer.wrap(m.data).order(ByteOrder.LITTLE_ENDIAN);
                        int rate = b.getInt(4), ch = b.get(8);
                        if (rate < 8000 || rate > 96000 || ch < 1 || ch > 2) continue;
                        b.position(12);
                        short[] pcm = new short[b.remaining() / 2];
                        b.asShortBuffer().get(pcm);
                        jitter.push(pcm, rate, ch, now);
                        bytes += m.data.length;
                    } else if (m.op == 1) onJson(s, new JSONObject(new String(m.data, StandardCharsets.UTF_8)));
                    if (now - since >= 1000) { State.kbps = (int) (bytes * 8L / (now - since)); bytes = 0; since = now; }
                }
            } catch (Exception e) {
                if (s.alive) {
                    fails++;
                    boolean auth = e instanceof javax.net.ssl.SSLHandshakeException || "rejected".equals(e.getMessage());
                    State.error = auth ? "rescan" : fails > 3 ? "connect" : "";   // wrong key or other PC: QR must be scanned again
                }
            }
            s.ws = null; State.connected = false; State.usb = false; State.kbps = 0; State.level = 0; jitter.clear();
            if (s.alive) SystemClock.sleep(Math.min(4000, 500 * Math.max(1, fails)));
            // Alternate between the saved address and wherever the PC answers from now.
            target = s.link;
            if (s.alive && fails % 2 == 1 && !s.link.isUsb()) {
                Link found = Discovery.find(s.link, Discovery.broadcastTargets());
                if (found != null) target = found;
            }
        }
    }

    private void onJson(Session s, JSONObject m) {
        switch (m.optString("t")) {
            case "config":
                getSharedPreferences("hobab", MODE_PRIVATE).edit().putString("pc", m.optString("name")).apply();
                State.pc = m.optString("name"); State.mode = m.optString("mode", "audio");
                if (State.mode.equals("audio") && State.micOn) setMic(false);
                break;
            case "pong":
                State.rtt = (int) (SystemClock.elapsedRealtime() - m.optLong("ts")); State.dropped = m.optInt("dropped");
                break;
            case "quality": State.quality = m.optString("q", "high"); break;
            case "mic": if (!m.optBoolean("on") && State.micOn) setMic(false); break;
        }
    }

    void send(String json) {
        Session s = session;
        if (s == null) return;
        new Thread(() -> { WsClient w = s.ws; if (w != null) try { w.text(json); } catch (Exception ignored) { } }).start();
    }

    void applyBuffer() { jitter.setBase(State.baseMs); }

    private void heartbeat(Session s) {
        while (s.alive) {
            WsClient w = s.ws;
            if (w != null) try {
                w.text("{\"t\":\"ping\",\"ts\":" + SystemClock.elapsedRealtime() + "}");
                w.text("{\"t\":\"stats\",\"rtt\":" + State.rtt + ",\"buffer\":" + State.buffer + ",\"underruns\":" + State.gaps + "}");
            } catch (Exception ignored) { }
            SystemClock.sleep(1000);
        }
    }

    // ---- speaker ----
    private void speaker(Session s) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioTrack track = null; int rate = 0, ch = 0; boolean fadeIn = true;
        try {
            while (s.alive) {
                short[] p = jitter.pull(SystemClock.elapsedRealtime());
                State.buffer = jitter.bufferedMs(); State.gaps = jitter.gaps;
                if (p == null) { State.level = 0; fadeIn = true; SystemClock.sleep(4); continue; }
                int r = jitter.rate(), c = jitter.channels();
                if (track == null || r != rate || c != ch || track.getState() != AudioTrack.STATE_INITIALIZED) {
                    if (track != null) track.release();
                    rate = r; ch = c; track = newTrack(r, c); track.play();
                }
                if (fadeIn) {
                    for (int i = 0; i < p.length; i++) p[i] = (short) (p[i] * (float) i / p.length);
                    fadeIn = false;
                }
                double sum = 0;
                for (short v : p) sum += (double) v * v;
                State.level = (float) Math.sqrt(sum / Math.max(1, p.length)) / 32768f;
                track.setVolume(State.volume);
                if (track.write(p, 0, p.length) < 0) { track.release(); track = null; SystemClock.sleep(100); }
            }
        } catch (Exception e) {
            State.error = "audio";
        } finally {
            if (track != null) track.release();
        }
    }

    private AudioTrack newTrack(int rate, int ch) {
        int mask = ch == 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
        int min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT);
        int size = Math.max(min, rate * ch * 2 * 60 / 1000);
        return new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate).setChannelMask(mask).build())
                .setBufferSizeInBytes(size).setTransferMode(AudioTrack.MODE_STREAM).build();
    }

    // ---- microphone ----
    private synchronized void setMic(boolean on) {
        if (on == State.micOn) return;
        if (on && (State.mode.equals("audio") || !State.micAllowed)) return;
        State.micOn = on;
        try { foreground(on); }
        catch (Exception e) { State.micOn = false; State.error = "mic"; return; }
        if (on) {
            send("{\"t\":\"mic\",\"on\":true}");
            micThread = new Thread(this::record, "hobab-mic"); micThread.start();
        } else {
            send("{\"t\":\"mic\",\"on\":false}");
            micThread = null;
        }
    }

    @SuppressWarnings("MissingPermission")
    private void record() {
        Thread me = Thread.currentThread();
        AudioRecord rec = null; NoiseSuppressor ns = null; AcousticEchoCanceler aec = null;
        try {
            int min = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(MediaRecorder.AudioSource.MIC, 48000, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 7680));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException();
            if (NoiseSuppressor.isAvailable()) { ns = NoiseSuppressor.create(rec.getAudioSessionId()); if (ns != null) ns.setEnabled(true); }
            if (AcousticEchoCanceler.isAvailable()) { aec = AcousticEchoCanceler.create(rec.getAudioSessionId()); if (aec != null) aec.setEnabled(true); }
            rec.startRecording();
            byte[] buf = new byte[1920];                       // 20 ms
            while (micThread == me && State.micOn) {
                int n = rec.read(buf, 0, buf.length);
                if (n <= 0) throw new IllegalStateException();
                Session s = session; WsClient w = s == null ? null : s.ws;
                if (w != null) try { w.send(2, buf, n); } catch (Exception ignored) { }
            }
        } catch (Exception e) {
            if (micThread == me) { State.error = "mic"; setMic(false); }
        } finally {
            if (ns != null) ns.release();
            if (aec != null) aec.release();
            if (rec != null) rec.release();
        }
    }

    private void endSession() {
        Session s = session;
        session = null; State.micOn = false; micThread = null;
        if (s != null) {
            s.alive = false;
            WsClient w = s.ws;
            if (w != null) new Thread(w::close).start();
        }
        jitter.clear();
    }

    private void shutdown() {
        endSession();
        State.running = State.connected = false; State.level = 0; State.kbps = 0;
        if (wake != null) { wake.release(); wifi.release(); }
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        endSession();
        State.running = State.connected = false;
        if (wake != null) { wake.release(); wifi.release(); }
        instance = null;
    }
}
