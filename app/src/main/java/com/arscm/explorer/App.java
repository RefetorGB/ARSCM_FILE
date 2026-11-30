package com.arscm.explorer;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;

public class App extends Application {

    @Override
    protected void attachBaseContext(final Context base) {
        super.attachBaseContext(base);
        // Ставим перехватчик как можно раньше — до ContentProvider'ов и Activity
        if (isCrashProcess()) return;
        final Thread.UncaughtExceptionHandler def = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                String report = buildReport(base, t, e);
                try (FileOutputStream o = new FileOutputStream(new File(base.getFilesDir(), "last_crash.txt"))) {
                    o.write(report.getBytes(StandardCharsets.UTF_8));
                }
                Intent i = new Intent(base, CrashActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        .putExtra("report", report);
                base.startActivity(i);
            } catch (Throwable ignored) {
                if (def != null) def.uncaughtException(t, e);
            }
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(10);
        });
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (isCrashProcess()) return;
        try {
            // Material You: цвета из обоев на Android 12+
            com.google.android.material.color.DynamicColors.applyToActivitiesIfAvailable(this);
        } catch (Throwable ignored) {
        }
    }

    private static String buildReport(Context c, Thread t, Throwable e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String ver = "?";
        try {
            ver = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
        }
        String s = "ARSCM " + ver
                + "\nAndroid " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                + "\nУстройство: " + Build.MANUFACTURER + " " + Build.MODEL
                + "\nПоток: " + t.getName()
                + "\n\n" + sw;
        return s.length() > 100_000 ? s.substring(0, 100_000) : s;
    }

    static boolean isCrashProcess() {
        return processName().endsWith(":crash");
    }

    private static String processName() {
        if (Build.VERSION.SDK_INT >= 28) {
            String n = Application.getProcessName();
            if (n != null) return n;
        }
        try (FileInputStream in = new FileInputStream("/proc/self/cmdline")) {
            byte[] b = new byte[256];
            int n = in.read(b);
            int len = 0;
            while (len < n && b[len] != 0) len++;
            return new String(b, 0, len, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }
}
