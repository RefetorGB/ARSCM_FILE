package com.arscm.explorer;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.widget.SeekBar;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Просмотрщики: изображения, текст, HEX. */
public final class Viewers {

    private Viewers() {
    }

    /** Автоматически выбрать просмотрщик по содержимому. */
    public static void openBytes(BaseActivity a, String name, byte[] data, Map<Integer, String> names) {
        if (Utils.imageExt(data) != null) {
            showImage(a, name, data, 0, data.length);
        } else if (AxmlParser.isBinaryXml(data)) {
            try {
                showText(a, name + " (декодирован)", AxmlParser.decode(data, names));
            } catch (Exception e) {
                showHex(a, name, data);
            }
        } else if (Utils.looksText(data)) {
            showText(a, name, new String(data, 0, Math.min(data.length, 2 * 1024 * 1024), StandardCharsets.UTF_8));
        } else {
            showHex(a, name, data);
        }
    }

    public static void showImage(final BaseActivity a, final String name, final byte[] data,
                                 final int off, final int len) {
        Bitmap bm;
        try {
            bm = Utils.decodeSampled(data, off, len, 4096);
        } catch (OutOfMemoryError e) {
            bm = null;
        }
        if (bm == null) {
            a.toast("Не удалось декодировать изображение");
            return;
        }
        int[] real = Utils.imageSize(data, off, len);
        float dp = a.getResources().getDisplayMetrics().density;
        int screenH = a.getResources().getDisplayMetrics().heightPixels;

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * dp);
        root.setPadding(pad, pad, pad, 0);

        TextView info = new TextView(a);
        info.setText(real[0] + " × " + real[1] + " px • " + Utils.size(len));
                root.addView(info);

        FrameLayout frame = new FrameLayout(a);
        frame.setBackground(checker(dp));
        ImageView iv = new ImageView(a);
        iv.setImageBitmap(bm);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        // мелкие текстуры (pixel-art) увеличиваем без размытия
        if (bm.getWidth() < 256 && bm.getHeight() < 256) {
            BitmapDrawable bd = new BitmapDrawable(a.getResources(), bm);
            bd.setFilterBitmap(false);
            iv.setImageDrawable(bd);
        }
        frame.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                (int) (screenH * 0.55f), Gravity.CENTER));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (8 * dp);
        root.addView(frame, lp);

        new MaterialAlertDialogBuilder(a)
                .setTitle(name)
                .setView(root)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Сохранить", (d, w) -> saveBytes(a, name, data, off, len))
                .show();
    }

    public static void saveBytes(final BaseActivity a, final String name, final byte[] data,
                                 final int off, final int len) {
        a.async("Сохранение…", () -> {
            String n = Utils.safeName(Utils.fileName(name));
            byte[] head = new byte[Math.min(16, len)];
            System.arraycopy(data, off, head, 0, head.length);
            String ext = Utils.imageExt(head);
            if (ext != null && !Utils.lower(n).endsWith(ext) && !(ext.equals(".jpg") && Utils.lower(n).endsWith(".jpeg"))) {
                n = n + ext;
            }
            File f = new File(Utils.outDir("saved"), n);
            Utils.writeFile(f, data, off, len);
            return f;
        }, f -> a.toast("Сохранено: " + f.getAbsolutePath()));
    }

    private static BitmapDrawable checker(float dp) {
        int s = (int) (8 * dp);
        Bitmap b = Bitmap.createBitmap(s * 2, s * 2, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint();
        c.drawColor(0xFF3A3A3A);
        p.setColor(0xFF505050);
        c.drawRect(0, 0, s, s, p);
        c.drawRect(s, s, s * 2, s * 2, p);
        BitmapDrawable d = new BitmapDrawable(null, b);
        d.setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        return d;
    }

    public static void showText(final Context c, String title, final String text) {
        final String shown = text.length() > 400_000
                ? text.substring(0, 400_000) + "\n\n… обрезано (" + text.length() + " символов)" : text;
        float dp = c.getResources().getDisplayMetrics().density;
        TextView tv = new TextView(c);
        tv.setText(shown);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(12);
                tv.setTextIsSelectable(true);
        int pad = (int) (10 * dp);
        tv.setPadding(pad, pad, pad, pad);
        HorizontalScrollView hs = new HorizontalScrollView(c);
        hs.addView(tv);
        ScrollView sv = new ScrollView(c);
        sv.addView(hs);
        new MaterialAlertDialogBuilder(c)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Копировать", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("ARSCM", shown));
                })
                .show();
    }

    public static void showHex(Context c, String title, byte[] data) {
        showText(c, title + " (HEX)", Utils.hexDump(data, 64 * 1024));
    }

    /** Простой аудиоплеер (OGG / MP3 / WAV / M4A / FLAC). */
    public static void playAudio(final BaseActivity a, final File f, final String title) {
        final MediaPlayer mp = new MediaPlayer();
        try {
            mp.setDataSource(f.getAbsolutePath());
            mp.prepare();
        } catch (Exception e) {
            mp.release();
            a.error(new Exception("Не удалось воспроизвести: " + e.getMessage()));
            return;
        }
        float dp = a.getResources().getDisplayMetrics().density;
        int pad = (int) (20 * dp);
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad / 2, pad, 0);
        final TextView time = new TextView(a);
        root.addView(time);
        final SeekBar bar = new SeekBar(a);
        bar.setMax(Math.max(1, mp.getDuration()));
        root.addView(bar);
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            public void run() {
                try {
                    int pos = mp.getCurrentPosition();
                    bar.setProgress(pos);
                    time.setText(fmt(pos) + " / " + fmt(mp.getDuration()) + "  •  " + Utils.size(f.length()));
                    h.postDelayed(this, 250);
                } catch (Exception ignored) {
                }
            }
        };
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int v, boolean user) { if (user) mp.seekTo(v); }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        final androidx.appcompat.app.AlertDialog d = new MaterialAlertDialogBuilder(a)
                .setTitle(title)
                .setView(root)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Пауза", null)
                .setNegativeButton("Сохранить", null)
                .setOnDismissListener(x -> {
                    h.removeCallbacks(tick);
                    try { mp.stop(); } catch (Exception ignored) { }
                    mp.release();
                })
                .show();
        d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v -> {
            if (mp.isPlaying()) {
                mp.pause();
                ((android.widget.Button) v).setText("Играть");
            } else {
                mp.start();
                ((android.widget.Button) v).setText("Пауза");
            }
        });
        d.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setOnClickListener(v -> a.async("Сохранение…", () -> {
            File out = new File(Utils.outDir("saved"), Utils.safeName(f.getName()));
            Utils.writeFile(out, Utils.readFile(f));
            return out;
        }, o -> a.toast("Сохранено: " + o.getAbsolutePath())));
        mp.setOnCompletionListener(x -> {
            android.widget.Button b = d.getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
            if (b != null) b.setText("Играть");
        });
        mp.start();
        h.post(tick);
    }

    private static String fmt(int ms) {
        int s = ms / 1000;
        return String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
}
