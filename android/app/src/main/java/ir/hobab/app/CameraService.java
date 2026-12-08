package ir.hobab.app;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.*;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.display.DisplayManager;
import android.media.Image;
import android.media.ImageReader;
import android.net.wifi.WifiManager;
import android.os.*;
import android.util.Range;
import android.util.Size;
import android.view.Display;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/**
 * Phone as a PC webcam. Camera2 frames are turned into JPEGs and sent to the PC on /cam,
 * over Wi-Fi or over the USB cable (adb reverse), exactly like the audio link.
 * The camera is only opened while the PC has "Camera mode" switched on.
 */
public class CameraService extends Service {
    static final String START = "cam_start", STOP = "cam_stop", FACE = "cam_face";
    private static final String CHANNEL = "stream";

    static final class State {
        static volatile boolean running, connected, on, usb, front;
        static volatile String error = "";
        static volatile int w, h, fps;
    }

    private volatile boolean alive;
    private volatile WsClient ws;
    private Link link; private String name = "Phone";
    private PowerManager.WakeLock wake; private WifiManager.WifiLock wifi;
    private HandlerThread bgThread; private Handler bg;
    private CameraDevice device; private CameraCaptureSession session; private ImageReader reader;
    private volatile boolean wantOn; private volatile int cfgW = 1280, cfgH = 720, cfgFps = 30, cfgQ = 70;
    private boolean capturing; private int openW, openH;
    private long lastFrame; private int lastRot = -1; private int counted; private long countStart;
    private final AtomicBoolean sending = new AtomicBoolean();
    private Thread netThread, pingThread;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String action = intent == null ? STOP : String.valueOf(intent.getAction());
        if (STOP.equals(action)) { shutdown(); return START_NOT_STICKY; }
        if (FACE.equals(action)) {
            State.front = intent.getBooleanExtra("front", false);
            if (bg != null) bg.post(() -> { if (capturing) { closeCamera(); openCamera(); } });
            return START_NOT_STICKY;
        }
        Link l = Link.parse(String.valueOf(intent.getStringExtra("link")));
        foreground();
        if (l == null || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            State.error = "permission"; shutdown(); return START_NOT_STICKY;
        }
        endSession();
        link = l; name = String.valueOf(intent.getStringExtra("name"));
        State.front = intent.getBooleanExtra("front", false);
        State.running = true; State.error = ""; State.connected = false; State.on = false;
        alive = true; wantOn = false;
        lock();
        bgThread = new HandlerThread("hobab-cam"); bgThread.start(); bg = new Handler(bgThread.getLooper());
        netThread = new Thread(this::network, "hobab-cam-net"); netThread.start();
        pingThread = new Thread(this::pinger, "hobab-cam-ping"); pingThread.start();
        return START_NOT_STICKY;
    }

    private void foreground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Hobab", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, CameraService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_drop)
                .setContentTitle("Hobab").setContentText("دوربین گوشی برای کامپیوتر فعال است · Camera mode")
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "توقف · Stop", stop).build()).build();
        if (Build.VERSION.SDK_INT >= 30) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
        else startForeground(2, n);
    }

    @SuppressWarnings("deprecation")
    private void lock() {
        if (wake == null) {
            wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hobab:cam");
            wake.setReferenceCounted(false);
            wifi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE))
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "hobab:camwifi");
            wifi.setReferenceCounted(false);
        }
        wake.acquire(); wifi.acquire();
    }

    // ---- network: control messages from the PC, reconnects by itself ----
    private void network() {
        int fails = 0;
        while (alive) {
            try (WsClient c = WsClient.open(link, "/cam", name)) {
                ws = c; fails = 0; State.connected = true; State.usb = c.viaUsb; State.error = "";
                c.text("{\"t\":\"ping\",\"ts\":0}");
                while (alive) {
                    WsClient.Message m = c.read();
                    if (m.op == 8) break;
                    if (m.op == 9) c.send(10, m.data, m.data.length);
                    else if (m.op == 1) config(new String(m.data, "UTF-8"));
                }
            } catch (Exception e) {
                if (!alive) break;
                if (fails == 0) State.error = "connect";
            }
            ws = null; State.connected = false; State.on = false; wantOn = false;
            if (bg != null) bg.post(this::closeCamera);
            try { Thread.sleep(Math.min(4000, 500L * ++fails)); } catch (InterruptedException e) { break; }
        }
    }

    private void pinger() {
        while (alive) {
            try { Thread.sleep(3000); WsClient c = ws; if (c != null) c.text("{\"t\":\"ping\",\"ts\":" + System.currentTimeMillis() + "}"); }
            catch (Exception ignored) { }
        }
    }

    private void config(String json) {
        try {
            JSONObject m = new JSONObject(json);
            if (!"cfg".equals(m.optString("t"))) return;
            cfgW = m.optInt("w", 1280); cfgH = m.optInt("h", 720);
            cfgFps = Math.max(5, Math.min(60, m.optInt("fps", 30)));
            cfgQ = (int) Math.round(Math.max(0.3, Math.min(0.95, m.optDouble("q", 0.7))) * 100);
            wantOn = m.optBoolean("on", false); State.on = wantOn;
            bg.post(() -> {
                if (wantOn && (!capturing || openW != cfgW || openH != cfgH)) { closeCamera(); openCamera(); }
                else if (!wantOn && capturing) closeCamera();
            });
        } catch (Exception ignored) { }
    }

    // ---- Camera2 ----
    private String pickCamera(CameraManager cm) throws CameraAccessException {
        int want = State.front ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
        for (String id : cm.getCameraIdList()) {
            Integer f = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if (f != null && f == want) return id;
        }
        String[] all = cm.getCameraIdList();
        return all.length > 0 ? all[0] : null;
    }

    private static Size pickSize(StreamConfigurationMap map, int tw, int th) {
        Size[] all = map.getOutputSizes(ImageFormat.YUV_420_888);
        Size best = null, any = null;
        for (Size z : all) {
            if (z.getWidth() > tw || z.getHeight() > th) continue;
            long a = (long) z.getWidth() * z.getHeight();
            if (any == null || a > (long) any.getWidth() * any.getHeight()) any = z;
            boolean wide = Math.abs(z.getWidth() * 9 - z.getHeight() * 16) <= z.getWidth() / 50;
            if (wide && (best == null || a > (long) best.getWidth() * best.getHeight())) best = z;
        }
        if (best != null) return best;
        if (any != null) return any;
        Size small = all[0];
        for (Size z : all) if ((long) z.getWidth() * z.getHeight() < (long) small.getWidth() * small.getHeight()) small = z;
        return small;
    }

    @SuppressWarnings("MissingPermission")
    private void openCamera() {
        if (!alive || !wantOn || capturing) return;
        try {
            CameraManager cm = getSystemService(CameraManager.class);
            String id = pickCamera(cm);
            if (id == null) { State.error = "nocamera"; return; }
            CameraCharacteristics ch = cm.getCameraCharacteristics(id);
            Size size = pickSize(ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP), cfgW, cfgH);
            openW = cfgW; openH = cfgH; State.w = size.getWidth(); State.h = size.getHeight();
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 3);
            reader.setOnImageAvailableListener(r -> onImage(r, ch), bg);
            capturing = true;
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    device = d;
                    if (!capturing) { d.close(); device = null; return; }
                    try {
                        d.createCaptureSession(Arrays.asList(reader.getSurface()), new CameraCaptureSession.StateCallback() {
                            @Override public void onConfigured(CameraCaptureSession s) {
                                if (!capturing || device == null) { s.close(); return; }
                                session = s;
                                try {
                                    CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                                    b.addTarget(reader.getSurface());
                                    b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                                    b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new Range<>(Math.min(cfgFps, 30), cfgFps));
                                    s.setRepeatingRequest(b.build(), null, bg);
                                } catch (Exception e) { fail("camera: " + e); }
                            }
                            @Override public void onConfigureFailed(CameraCaptureSession s) { fail("camera: configure failed"); }
                        }, bg);
                    } catch (Exception e) { fail("camera: " + e); }
                }
                @Override public void onDisconnected(CameraDevice d) { d.close(); device = null; capturing = false; }
                @Override public void onError(CameraDevice d, int e) { d.close(); device = null; fail("camera error " + e); }
            }, bg);
        } catch (Exception e) { fail("camera: " + e); }
    }

    private void fail(String msg) { State.error = msg; closeCamera(); }

    private void closeCamera() {
        capturing = false; lastRot = -1;
        try { if (session != null) session.close(); } catch (Exception ignored) { }
        try { if (device != null) device.close(); } catch (Exception ignored) { }
        try { if (reader != null) reader.close(); } catch (Exception ignored) { }
        session = null; device = null; reader = null; State.fps = 0;
    }

    /** Clockwise rotation the PC must apply so the picture is upright. */
    private int rotation(CameraCharacteristics ch) {
        Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
        int sensor = so == null ? 90 : so, disp = 0;
        Display d = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        if (d != null) switch (d.getRotation()) {
            case Surface.ROTATION_90: disp = 90; break;
            case Surface.ROTATION_180: disp = 180; break;
            case Surface.ROTATION_270: disp = 270; break;
            default: disp = 0;
        }
        return State.front ? (sensor + disp) % 360 : (sensor - disp + 360) % 360;
    }

    private void onImage(ImageReader r, CameraCharacteristics ch) {
        Image img = null;
        try {
            img = r.acquireLatestImage();
            if (img == null) return;
            long now = SystemClock.elapsedRealtime();
            WsClient c = ws;
            if (c == null || !wantOn || now - lastFrame < 1000 / cfgFps - 4 || !sending.compareAndSet(false, true)) return;
            lastFrame = now;
            int w = img.getWidth(), h = img.getHeight();
            byte[] nv = nv21(img);
            img.close(); img = null;
            int rot = rotation(ch);
            YuvImage yuv = new YuvImage(nv, ImageFormat.NV21, w, h, null);
            ByteArrayOutputStream o = new ByteArrayOutputStream(w * h / 6);
            yuv.compressToJpeg(new Rect(0, 0, w, h), cfgQ, o);
            byte[] jpg = o.toByteArray();
            try {
                if (rot != lastRot) { c.text("{\"t\":\"rot\",\"deg\":" + rot + "}"); lastRot = rot; }
                c.send(2, jpg, jpg.length);
                if (now - countStart > 1000) { State.fps = counted; counted = 0; countStart = now; }
                counted++;
            } catch (Exception e) { c.close(); }
            finally { sending.set(false); }
        } catch (Exception e) {
            sending.set(false);
        } finally { if (img != null) img.close(); }
    }

    private static byte[] nv21(Image img) {
        int w = img.getWidth(), h = img.getHeight();
        byte[] out = new byte[w * h * 3 / 2];
        Image.Plane[] p = img.getPlanes();
        ByteBuffer yb = p[0].getBuffer();
        int ys = p[0].getRowStride();
        for (int r = 0; r < h; r++) { yb.position(r * ys); yb.get(out, r * w, w); }
        ByteBuffer ub = p[1].getBuffer(), vb = p[2].getBuffer();
        int us = p[1].getRowStride(), up = p[1].getPixelStride(), vs = p[2].getRowStride(), vp = p[2].getPixelStride();
        int o = w * h;
        for (int r = 0; r < h / 2; r++)
            for (int c = 0; c < w / 2; c++) {
                out[o++] = vb.get(r * vs + c * vp);
                out[o++] = ub.get(r * us + c * up);
            }
        return out;
    }

    // ---- shutdown ----
    private void endSession() {
        alive = false;
        WsClient c = ws; if (c != null) c.close();
        if (bg != null) { Handler h = bg; HandlerThread t = bgThread; h.post(() -> { closeCamera(); t.quitSafely(); }); }
        bg = null; bgThread = null;
        State.running = false; State.connected = false; State.on = false; State.fps = 0;
    }

    private void shutdown() {
        endSession();
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        stopForeground(true); stopSelf();
    }

    @Override public void onDestroy() { endSession(); super.onDestroy(); }
}
