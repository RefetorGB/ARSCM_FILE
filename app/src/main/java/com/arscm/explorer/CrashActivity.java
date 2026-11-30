package com.arscm.explorer;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Environment;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Экран отчёта о падении. Работает в отдельном процессе (:crash) и
 * намеренно не использует AppCompat/Material — чтобы показаться, даже если сломаны они.
 */
public class CrashActivity extends Activity {

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final String report = getIntent().getStringExtra("report") != null
                ? getIntent().getStringExtra("report") : "Нет данных";

        String saved = "";
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "ARSCM");
            dir.mkdirs();
            File f = new File(dir, "crash.txt");
            try (FileOutputStream o = new FileOutputStream(f)) {
                o.write(report.getBytes(StandardCharsets.UTF_8));
            }
            saved = "\nСохранено: " + f.getAbsolutePath();
        } catch (Throwable ignored) {
        }

        float dp = getResources().getDisplayMetrics().density;
        int pad = (int) (16 * dp);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("ARSCM упал 😵");
        title.setTextSize(22);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("Нажмите «Копировать» и отправьте этот текст разработчику." + saved);
        hint.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(hint);

        LinearLayout buttons = new LinearLayout(this);
        Button copy = new Button(this);
        copy.setText("Копировать");
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("ARSCM crash", report));
            Toast.makeText(this, "Скопировано", Toast.LENGTH_SHORT).show();
        });
        Button restart = new Button(this);
        restart.setText("Перезапустить");
        restart.setOnClickListener(v -> {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            android.os.Process.killProcess(android.os.Process.myPid());
        });
        Button close = new Button(this);
        close.setText("Закрыть");
        close.setOnClickListener(v -> {
            finish();
            android.os.Process.killProcess(android.os.Process.myPid());
        });
        buttons.addView(copy);
        buttons.addView(restart);
        buttons.addView(close);
        root.addView(buttons);

        TextView tv = new TextView(this);
        tv.setText(report);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(11);
        tv.setTextIsSelectable(true);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.addView(tv);
        ScrollView sv = new ScrollView(this);
        sv.addView(hs);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }
}
