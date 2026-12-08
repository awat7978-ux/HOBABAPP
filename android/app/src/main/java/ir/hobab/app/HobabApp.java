package ir.hobab.app;

import android.app.Application;
import android.os.Build;
import java.io.PrintWriter;
import java.io.StringWriter;

/** Saves the stack trace of any crash so the app can show it on the next launch. */
public class HobabApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                StringWriter w = new StringWriter();
                error.printStackTrace(new PrintWriter(w));
                String text = Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE
                        + " (API " + Build.VERSION.SDK_INT + ")\nthread: " + thread.getName() + "\n" + w;
                getSharedPreferences("hobab", MODE_PRIVATE).edit()
                        .putString("crash", text.length() > 6000 ? text.substring(0, 6000) : text).commit();
            } catch (Throwable ignored) { }
            if (old != null) old.uncaughtException(thread, error);
        });
    }
}
