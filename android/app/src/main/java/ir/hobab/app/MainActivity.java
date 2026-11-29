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
        if (b == null) handle(getIntent());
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

    private void connect(String link) {
        prefs.edit().putString("link", link).apply();
        Intent s = new Intent(this, AudioService.class).setAction(AudioService.START)
                .putExtra("link", link).putExtra("name", prefs.getString("name", Build.MODEL));
        startForegroundService(s);
    }

    private void mic(boolean on) {
        AudioService.State.micAllowed = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (on && !AudioService.State.micAllowed) { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1); return; }
        if (AudioService.State.running)
            startService(new Intent(this, AudioService.class).setAction(AudioService.MIC).putExtra("on", on));
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (code == 1 && r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) mic(true);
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
                        .put("battery", getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()))
                        .toString();
            } catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface public boolean start(String link) {
            if (Link.parse(link) == null) return false;
            runOnUiThread(() -> connect(link.trim()));
            return true;
        }

        @JavascriptInterface public void stop() {
            runOnUiThread(() -> startService(new Intent(MainActivity.this, AudioService.class).setAction(AudioService.STOP)));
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
