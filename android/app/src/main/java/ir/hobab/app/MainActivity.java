package ir.hobab.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.util.Log;
import android.widget.Toast;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import org.json.JSONObject;

/** The screen is a bundled local page; all audio work happens in AudioService. */
public class MainActivity extends Activity {
    private WebView web;
    private SharedPreferences prefs;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("hobab", MODE_PRIVATE);
        if (!AudioService.State.running) {
            AudioService.State.quality = prefs.getString("quality", "high");
            AudioService.State.baseMs = prefs.getInt("buffer", 120);
            AudioService.State.volume = prefs.getInt("volume", 100) / 100f;
        }
        web = new WebView(this);
        web.setBackgroundColor(0xff0a0a0b);
        web.getSettings().setJavaScriptEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { return true; }
        });
        web.addJavascriptInterface(new Bridge(), "App");
        web.loadUrl("file:///android_asset/ui.html");
        setContentView(web);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        if (b == null) {
            handle(getIntent());
            String saved = prefs.getString("link", "");
            if (getIntent().getData() == null && prefs.getBoolean("auto", false)
                    && !AudioService.State.running && Link.parse(saved) != null) connect(saved);
        }
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); handle(i); }

    @Override protected void onResume() { super.onResume(); web.onResume(); }

    @Override protected void onPause() { web.onPause(); super.onPause(); }

    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }

    /** hobab://connect?u=... Any web page can open such a link, so always ask first. */
    private void handle(Intent i) {
        Uri d = i == null ? null : i.getData();
        if (d == null || !"hobab".equals(d.getScheme())) return;
        String raw = d.getQueryParameter("u");
        Link link = raw == null ? null : Link.parse(raw);
        if (link == null) return;
        new AlertDialog.Builder(this).setTitle("اتصال · Connect")
                .setMessage(link.host + ":" + link.port)
                .setPositiveButton("وصل شو · Connect", (x, y) -> connect(raw))
                .setNegativeButton("لغو · Cancel", null).show();
    }

    private void scan() {
        // Ask for the camera ourselves first, so a refusal is handled here and not inside the scanner.
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 3);
            return;
        }
        try {
            new IntentIntegrator(this).setCaptureActivity(ScanActivity.class)
                    .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                    .setPrompt(prefs.getString("lang", "fa").equals("fa") ? "QR برنامه‌ی کامپیوتر را در کادر بگیرید" : "Point at the QR code on your PC")
                    .setBeepEnabled(false).setOrientationLocked(false).initiateScan();
        } catch (Exception e) {
            prefs.edit().putString("crash", "scanner: " + Log.getStackTraceString(e)).apply();
            Toast.makeText(this, "Scanner error: " + e, Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        IntentResult r = IntentIntegrator.parseActivityResult(request, result, data);
        if (r == null) { super.onActivityResult(request, result, data); return; }
        String text = r.getContents();
        if (text == null) return;                       // user closed the camera
        if (Link.parse(text) == null) {
            Toast.makeText(this, prefs.getString("lang", "fa").equals("fa")
                    ? "این QR مربوط به Hobab نیست" : "Not a Hobab QR code", Toast.LENGTH_LONG).show();
            return;
        }
        connect(text.trim());
    }

    private void connect(String link) {
        Link next = Link.parse(link), old = Link.parse(prefs.getString("link", ""));
        if (next == null) return;
        SharedPreferences.Editor e = prefs.edit().putString("link", link);
        if (old == null || !old.pin.equals(next.pin)) { e.remove("pc"); AudioService.State.pc = ""; }
        e.apply();
        Intent s = new Intent(this, AudioService.class).setAction(AudioService.START)
                .putExtra("link", link).putExtra("name", prefs.getString("name", Build.MODEL));
        startForegroundService(s);
    }

    /** Phone camera as a PC webcam. Needs the CAMERA permission, then runs in CameraService. */
    private void cam(boolean on) {
        if (!on) { startService(new Intent(this, CameraService.class).setAction(CameraService.STOP)); return; }
        if (Link.parse(prefs.getString("link", "")) == null) { scan(); return; }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 4); return;
        }
        startForegroundService(new Intent(this, CameraService.class).setAction(CameraService.START)
                .putExtra("link", prefs.getString("link", "")).putExtra("name", prefs.getString("name", Build.MODEL))
                .putExtra("front", prefs.getBoolean("camfront", false)));
    }

    private void mic(boolean on) {
        AudioService.State.micAllowed = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (on && !AudioService.State.micAllowed) { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1); return; }
        if (AudioService.State.running)
            startService(new Intent(this, AudioService.class).setAction(AudioService.MIC).putExtra("on", on));
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        boolean ok = r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED;
        if (code == 1 && ok) mic(true);
        if (code == 4 && ok) cam(true);
        if (code == 4 && !ok) Toast.makeText(this, prefs.getString("lang", "fa").equals("fa")
                ? "اجازه‌ی دوربین داده نشد." : "Camera permission denied.", Toast.LENGTH_LONG).show();
        if (code == 3) {
            if (ok) scan();
            else Toast.makeText(this, prefs.getString("lang", "fa").equals("fa")
                    ? "اجازه‌ی دوربین داده نشد. برای اسکن، در تنظیمات برنامه دوربین را مجاز کنید." : "Camera permission denied. Allow it in app settings to scan.", Toast.LENGTH_LONG).show();
        }
    }

    private final class Bridge {
        @JavascriptInterface public String state() {
            try {
                return new JSONObject()
                        .put("running", AudioService.State.running).put("connected", AudioService.State.connected)
                        .put("mic", AudioService.State.micOn).put("mode", AudioService.State.mode)
                        .put("pc", AudioService.State.pc).put("error", AudioService.State.error)
                        .put("kbps", AudioService.State.kbps).put("rtt", AudioService.State.rtt)
                        .put("buffer", AudioService.State.buffer).put("gaps", AudioService.State.gaps)
                        .put("dropped", AudioService.State.dropped).put("level", AudioService.State.level)
                        .put("quality", AudioService.State.quality).put("base", AudioService.State.baseMs)
                        .put("volume", Math.round(AudioService.State.volume * 100))
                        .put("link", prefs.getString("link", "")).put("name", prefs.getString("name", Build.MODEL))
                        .put("lang", prefs.getString("lang", "fa"))
                        .put("savedPc", prefs.getString("pc", "")).put("auto", prefs.getBoolean("auto", false))
                        .put("version", getPackageManager().getPackageInfo(getPackageName(), 0).versionName)
                        .put("crash", prefs.getString("crash", ""))
                        .put("usb", AudioService.State.usb)
                        .put("camRunning", CameraService.State.running).put("camConnected", CameraService.State.connected)
                        .put("camOn", CameraService.State.on).put("camFps", CameraService.State.fps)
                        .put("camW", CameraService.State.w).put("camH", CameraService.State.h)
                        .put("camError", CameraService.State.error).put("camFront", prefs.getBoolean("camfront", false))
                        .put("battery", getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()))
                        .toString();
            } catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface public boolean start(String link) {
            if (Link.parse(link) == null) return false;
            runOnUiThread(() -> connect(link.trim()));
            return true;
        }

        @JavascriptInterface public void clearCrash() { prefs.edit().remove("crash").apply(); }

        @JavascriptInterface public void copy(String text) {
            runOnUiThread(() -> {
                ClipboardManager c = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (c != null) c.setPrimaryClip(ClipData.newPlainText("Hobab", text));
                Toast.makeText(MainActivity.this, "Copied", Toast.LENGTH_SHORT).show();
            });
        }

        @JavascriptInterface public void scan() { runOnUiThread(MainActivity.this::scan); }

        @JavascriptInterface public void forget() {
            runOnUiThread(() -> {
                prefs.edit().remove("link").remove("pc").apply();
                AudioService.State.pc = "";
                startService(new Intent(MainActivity.this, AudioService.class).setAction(AudioService.STOP));
            });
        }

        @JavascriptInterface public void stop() {
            runOnUiThread(() -> startService(new Intent(MainActivity.this, AudioService.class).setAction(AudioService.STOP)));
        }

        @JavascriptInterface public void cam(boolean on) { runOnUiThread(() -> MainActivity.this.cam(on)); }

        @JavascriptInterface public void camFront(boolean front) {
            runOnUiThread(() -> {
                prefs.edit().putBoolean("camfront", front).apply();
                if (CameraService.State.running)
                    startService(new Intent(MainActivity.this, CameraService.class).setAction(CameraService.FACE).putExtra("front", front));
            });
        }

        @JavascriptInterface public void mic(boolean on) { runOnUiThread(() -> MainActivity.this.mic(on)); }

        @JavascriptInterface public void set(String key, String value) {
            runOnUiThread(() -> {
                AudioService s = AudioService.instance;
                try {
                    switch (key) {
                        case "quality":
                            AudioService.State.quality = value; prefs.edit().putString(key, value).apply();
                            if (s != null && value.matches("high|medium|low")) s.send("{\"t\":\"quality\",\"q\":\"" + value + "\"}");
                            break;
                        case "buffer":
                            AudioService.State.baseMs = Integer.parseInt(value); prefs.edit().putInt(key, AudioService.State.baseMs).apply();
                            if (s != null) s.applyBuffer();
                            break;
                        case "volume":
                            int v = Integer.parseInt(value);
                            AudioService.State.volume = v / 100f; prefs.edit().putInt(key, v).apply();
                            break;
                        case "auto": prefs.edit().putBoolean("auto", value.equals("true")).apply(); break;
                        case "name": case "lang": prefs.edit().putString(key, value).apply(); break;
                    }
                } catch (NumberFormatException ignored) { }
            });
        }

        @JavascriptInterface public void battery() {
            runOnUiThread(() -> {
                try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
                catch (ActivityNotFoundException ignored) { }
            });
        }
    }
}
