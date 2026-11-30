package com.arscm.explorer;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Асинхронная загрузка миниатюр с LRU-кэшем. */
public class Thumbs {

    public interface Source {
        byte[] get(String key) throws Exception;
    }

    private final LruCache<String, Bitmap> cache =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 16)) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };
    private final ExecutorService ex = Executors.newFixedThreadPool(2);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Set<String> failed = Collections.synchronizedSet(new HashSet<String>());

    public void bind(final ImageView iv, final String key, final Source src, int fallbackIcon) {
        iv.setTag(key);
        Bitmap b = cache.get(key);
        if (b != null) {
            iv.setImageBitmap(b);
            return;
        }
        iv.setImageResource(fallbackIcon);
        if (failed.contains(key) || ex.isShutdown()) return;
        ex.execute(() -> {
            if (!key.equals(iv.getTag())) return; // строка уже прокручена
            Bitmap bm = null;
            try {
                bm = Utils.decodeSampled(src.get(key), 128);
            } catch (Throwable ignored) {
            }
            if (bm == null) {
                failed.add(key);
                return;
            }
            cache.put(key, bm);
            final Bitmap fb = bm;
            ui.post(() -> {
                if (key.equals(iv.getTag())) iv.setImageBitmap(fb);
            });
        });
    }

    public void shutdown() {
        ex.shutdownNow();
    }
}
