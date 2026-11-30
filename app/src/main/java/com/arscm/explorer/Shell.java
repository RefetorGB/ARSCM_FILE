package com.arscm.explorer;

import android.content.pm.PackageManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import rikka.shizuku.Shizuku;

/**
 * Командная оболочка с повышенными правами.
 *  ROOT    — через su. Чтение и запись во всей системе (включается пользователем).
 *  SHIZUKU — через Shizuku (uid shell). Даёт чтение/запись /sdcard/Android/data и /obb.
 */
public abstract class Shell {

    public final String name;

    protected Shell(String name) {
        this.name = name;
    }

    protected abstract Process start(String cmd) throws Exception;

    public abstract boolean isReady();

    // ------------------------------------------------------------ ROOT

    public static final Shell ROOT = new Shell("root") {
        private Boolean available;

        @Override
        protected Process start(String cmd) throws Exception {
            return new ProcessBuilder("su", "-c", cmd).start();
        }

        @Override
        public synchronized boolean isReady() {
            if (available == null) {
                try {
                    available = exec("id").contains("uid=0");
                } catch (Exception e) {
                    available = false;
                }
            }
            return available;
        }

        @Override
        public synchronized void reset() {
            available = null;
        }
    };

    // ------------------------------------------------------------ SHIZUKU

    public static final Shell SHIZUKU = new Shell("shizuku") {
        private Method newProcess;

        @Override
        protected Process start(String cmd) throws Exception {
            if (!isReady()) throw new IOException("Shizuku не запущен или нет разрешения");
            if (newProcess == null) {
                // Shizuku.newProcess скрыт в API 13, но работает — вызываем через reflection
                newProcess = Shizuku.class.getDeclaredMethod("newProcess",
                        String[].class, String[].class, String.class);
                newProcess.setAccessible(true);
            }
            return (Process) newProcess.invoke(null, new String[]{"sh", "-c", cmd}, null, null);
        }

        @Override
        public boolean isReady() {
            return ShizukuHelper.granted();
        }
    };

    public void reset() {
    }

    // ------------------------------------------------------------ общие операции

    public static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** Выполнить и вернуть stdout. */
    public String exec(String cmd) throws Exception {
        Process p = start(cmd);
        p.getOutputStream().close();
        byte[] out = Utils.readAll(p.getInputStream());
        p.waitFor();
        return new String(out, StandardCharsets.UTF_8);
    }

    /** Выполнить; при ненулевом коде — исключение с текстом ошибки. */
    public String run(String cmd) throws Exception {
        String out = exec("(" + cmd + ") 2>&1; echo \"__RC=$?\"");
        int i = out.lastIndexOf("__RC=");
        int rc = i >= 0 ? parseInt(out.substring(i + 5).trim()) : 0;
        String text = i >= 0 ? out.substring(0, i).trim() : out.trim();
        if (rc != 0) throw new IOException(name + ": " + (text.isEmpty() ? "код " + rc : text));
        return text;
    }

    /** Листинг папки. src — FileItem.ROOT / FileItem.SHIZUKU. */
    public List<FileItem> list(String dir, int src) throws Exception {
        String script = "cd " + q(dir) + " 2>/dev/null || exit 1; "
                + "for f in * .*; do case \"$f\" in .|..) continue;; esac; "
                + "[ -e \"$f\" ] || [ -L \"$f\" ] || continue; "
                + "if [ -d \"$f\" ]; then t=d; else t=f; fi; "
                + "echo \"$t|$(stat -c '%s|%Y' \"$f\" 2>/dev/null)|$f\"; done";
        String out = exec(script);
        List<FileItem> r = new ArrayList<>();
        String base = dir.endsWith("/") ? dir : dir + "/";
        for (String line : out.split("\n")) {
            String[] p = line.split("\\|", 4);
            if (p.length < 4 || p[3].isEmpty()) continue;
            r.add(new FileItem(p[3], base + p[3], "d".equals(p[0]),
                    parseLong(p[1]), parseLong(p[2]) * 1000L, src));
        }
        return r;
    }

    /** Скопировать файл в кэш приложения (поток через `cat`). */
    public File copyToCache(String path, File cacheDir) throws Exception {
        cacheDir.mkdirs();
        File out = new File(cacheDir, Integer.toHexString(path.hashCode()) + "_" + Utils.fileName(path));
        Process p = start("cat " + q(path) + " 2>/dev/null");
        p.getOutputStream().close();
        try (InputStream in = p.getInputStream(); OutputStream o = new FileOutputStream(out)) {
            Utils.copy(in, o);
        }
        int code = p.waitFor();
        if (code != 0 && out.length() == 0) throw new IOException(name + ": не удалось прочитать " + path);
        return out;
    }

    /** Записать данные в файл через `cat >` (stdin процесса). */
    public void write(String path, byte[] data) throws Exception {
        Process p = start("cat > " + q(path));
        try (OutputStream o = p.getOutputStream()) {
            o.write(data);
        }
        byte[] err = Utils.readAll(p.getErrorStream());
        if (p.waitFor() != 0) {
            throw new IOException(name + ": не удалось записать " + path + "\n" + new String(err, StandardCharsets.UTF_8));
        }
    }

    /** Существует ли путь. */
    public boolean exists(String path) throws Exception {
        return exec("[ -e " + q(path) + " ] && echo Y").contains("Y");
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.split("\\s")[0]);
        } catch (Exception e) {
            return 0;
        }
    }

    // ------------------------------------------------------------ Shizuku helper

    public static final class ShizukuHelper {
        private ShizukuHelper() {
        }

        /** Сервис Shizuku запущен. */
        public static boolean running() {
            try {
                return Shizuku.pingBinder();
            } catch (Throwable t) {
                return false;
            }
        }

        public static boolean granted() {
            try {
                return running() && !Shizuku.isPreV11()
                        && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
            } catch (Throwable t) {
                return false;
            }
        }

        public static void request(int code) {
            try {
                Shizuku.requestPermission(code);
            } catch (Throwable ignored) {
            }
        }
    }
}
