package com.arscm.explorer;

import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.CircularProgressIndicator;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Общая база: фоновые задачи, Material 3 диалоги, тосты. */
public abstract class BaseActivity extends AppCompatActivity {

    public interface Job<T> {
        T run() throws Exception;
    }

    protected final ExecutorService exec = Executors.newSingleThreadExecutor();
    protected final Handler ui = new Handler(Looper.getMainLooper());
    protected final Thumbs thumbs = new Thumbs();

    public MaterialAlertDialogBuilder dialog() {
        return new MaterialAlertDialogBuilder(this);
    }

    /** M3-диалог с круговым индикатором. */
    public AlertDialog progress(String msg) {
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        int p = (int) (24 * dp);
        l.setPadding(p, p, p, p);
        CircularProgressIndicator ind = new CircularProgressIndicator(this);
        ind.setIndeterminate(true);
        l.addView(ind);
        TextView t = new TextView(this);
        t.setText(msg);
        t.setTextSize(16);
        t.setPadding((int) (20 * dp), 0, 0, 0);
        l.addView(t);
        return dialog().setView(l).setCancelable(false).show();
    }

    /** Выполнить job в фоне; msg != null — показать индикатор. */
    public <T> void async(String msg, final Job<T> job, final Utils.Callback<T> done) {
        final AlertDialog pd = msg == null ? null : progress(msg);
        exec.execute(() -> {
            try {
                final T r = job.run();
                ui.post(() -> {
                    dismiss(pd);
                    if (!isFinishing()) done.on(r);
                });
            } catch (final Throwable e) {
                ui.post(() -> {
                    dismiss(pd);
                    if (!isFinishing()) error(e);
                });
            }
        });
    }

    public interface ProgressSink {
        void update(String text, int percent);
    }

    public interface ProgressJob<T> {
        T run(ProgressSink p) throws Exception;
    }

    /** Фоновая задача с полосой прогресса (percent < 0 — бесконечная). */
    public <T> void asyncProgress(String title, final ProgressJob<T> job, final Utils.Callback<T> done) {
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (24 * dp);
        l.setPadding(p, p / 2, p, 0);
        final TextView t = new TextView(this);
        t.setText("…");
        l.addView(t);
        final com.google.android.material.progressindicator.LinearProgressIndicator bar =
                new com.google.android.material.progressindicator.LinearProgressIndicator(this);
        bar.setMax(100);
        bar.setIndeterminate(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = (int) (12 * dp);
        l.addView(bar, lp);
        final AlertDialog pd = dialog().setTitle(title).setView(l).setCancelable(false).show();
        final long[] last = {0};
        final ProgressSink sink = (text, percent) -> {
            long now = System.currentTimeMillis();
            if (now - last[0] < 150 && percent < 100) return;
            last[0] = now;
            ui.post(() -> {
                t.setText(text);
                if (percent < 0) {
                    bar.setIndeterminate(true);
                } else {
                    if (bar.isIndeterminate()) {
                        bar.setVisibility(android.view.View.INVISIBLE);
                        bar.setIndeterminate(false);
                        bar.setVisibility(android.view.View.VISIBLE);
                    }
                    bar.setProgressCompat(percent, true);
                }
            });
        };
        exec.execute(() -> {
            try {
                final T r = job.run(sink);
                ui.post(() -> {
                    dismiss(pd);
                    if (!isFinishing()) done.on(r);
                });
            } catch (final Throwable e) {
                ui.post(() -> {
                    dismiss(pd);
                    if (!isFinishing()) error(e);
                });
            }
        });
    }

    private void dismiss(AlertDialog pd) {
        try {
            if (pd != null && pd.isShowing()) pd.dismiss();
        } catch (Exception ignored) {
        }
    }

    public void error(Throwable e) {
        if (e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null) e = e.getCause();
        String m = e instanceof OutOfMemoryError ? "Недостаточно памяти для этого файла" :
                (e.getMessage() != null ? e.getMessage() : e.toString());
        dialog().setTitle("Ошибка").setMessage(m).setPositiveButton("OK", null).show();
    }

    public void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        exec.shutdownNow();
        thumbs.shutdown();
    }
}
