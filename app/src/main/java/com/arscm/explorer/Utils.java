package com.arscm.explorer;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Environment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class Utils {

    public interface Callback<T> {
        void on(T value);
    }

    static final String[] IMG = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"};
    static final String[] ARCH = {".apk", ".zip", ".jar", ".aar", ".apks", ".xapk", ".apkm", ".obb"};
    static final String[] TXT = {".txt", ".xml", ".json", ".java", ".kt", ".gradle", ".properties",
            ".prop", ".md", ".html", ".htm", ".css", ".js", ".sh", ".rc", ".cfg", ".conf", ".ini",
            ".log", ".csv", ".smali", ".yml", ".yaml", ".pro", ".mf", ".sf", ".c", ".cpp", ".h", ".py"};

    private Utils() {
    }

    static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    static boolean endsWithAny(String n, String[] exts) {
        n = lower(n);
        for (String e : exts) if (n.endsWith(e)) return true;
        return false;
    }

    static final String[] AUDIO = {".ogg", ".mp3", ".wav", ".m4a", ".flac", ".aac", ".opus", ".amr", ".mid", ".midi", ".3gp", ".mka", ".oga"};
    static final String[] MODEL = {".obj", ".stl", ".glb", ".gltf", ".fbx"};
    static final String[] RES = {".resource", ".ress", ".assets", ".bundle", ".unity3d", ".pak", ".fsb", ".bank"};

    static final String[] DISK = {".img", ".iso", ".simg", ".ext4", ".ext2", ".ext3", ".super"};

    /** Образы дисков/разделов: system.img, boot.img, super.img, *.iso … */
    static boolean isDisk(String n) { return endsWithAny(n, DISK); }
    static boolean isAudio(String n) { return endsWithAny(n, AUDIO); }
    static boolean isModel(String n) { return endsWithAny(n, MODEL); }
    /** Игровые ресурсы: resources.resource, sharedassets0.assets.resS, *.bundle, ... */
    static boolean isResource(String n) { return endsWithAny(n, RES); }
    static boolean isImage(String n) { return endsWithAny(n, IMG); }
    static boolean isArchive(String n) { return endsWithAny(n, ARCH); }
    static boolean isText(String n) { return endsWithAny(n, TXT); }
    static boolean isArsc(String n) { return lower(n).endsWith(".arsc"); }
    static boolean isApk(String n) { return lower(n).endsWith(".apk"); }

    static int iconFor(String name, boolean dir) {
        if (dir) return R.drawable.ic_folder;
        if (isApk(name)) return R.drawable.ic_apk;
        if (isArchive(name)) return R.drawable.ic_archive;
        if (isArsc(name)) return R.drawable.ic_arsc;
        if (isImage(name)) return R.drawable.ic_image;
        if (isModel(name)) return R.drawable.ic_model;
        if (isAudio(name)) return R.drawable.ic_audio;
        if (isResource(name)) return R.drawable.ic_resource;
        if (isDisk(name)) return R.drawable.ic_disk;
        if (isText(name)) return R.drawable.ic_text;
        return R.drawable.ic_file;
    }

    static String size(long b) {
        if (b < 0) return "?";
        if (b < 1024) return b + " Б";
        if (b < 1024 * 1024) return String.format(Locale.ROOT, "%.1f КБ", b / 1024f);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f МБ", b / 1048576f);
        return String.format(Locale.ROOT, "%.2f ГБ", b / 1073741824f);
    }

    static String date(long ms) {
        if (ms <= 0) return "";
        return new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(new Date(ms));
    }

    static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            copy(in, bo);
            return bo.toByteArray();
        } finally {
            in.close();
        }
    }

    static byte[] readFile(File f) throws IOException {
        return readAll(new FileInputStream(f));
    }

    static byte[] readHead(File f, int max) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            int len = (int) Math.min(f.length(), max);
            byte[] buf = new byte[len];
            int off = 0;
            while (off < len) {
                int r = in.read(buf, off, len - off);
                if (r < 0) break;
                off += r;
            }
            return buf;
        }
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int r;
        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
    }

    static void writeFile(File f, byte[] data, int off, int len) throws IOException {
        File p = f.getParentFile();
        if (p != null) p.mkdirs();
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(data, off, len);
        }
    }

    static void writeFile(File f, byte[] data) throws IOException {
        writeFile(f, data, 0, data.length);
    }

    /** /sdcard/ARSCM/<sub> */
    @SuppressWarnings("deprecation")
    static File outDir(String sub) {
        File d = new File(Environment.getExternalStorageDirectory(), "ARSCM/" + sub);
        d.mkdirs();
        return d;
    }

    static String fileName(String path) {
        String p = path;
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        int i = p.lastIndexOf('/');
        return i >= 0 ? p.substring(i + 1) : p;
    }

    static String baseName(String path) {
        String n = fileName(path);
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(0, i) : n;
    }

    static String safeName(String s) {
        return s.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    static boolean isZip(byte[] b) {
        return b != null && b.length > 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4;
    }

    /** Определение изображения по сигнатуре. Возвращает расширение или null. */
    static String imageExt(byte[] d) {
        if (d == null || d.length < 12) return null;
        if ((d[0] & 0xff) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') return ".png";
        if ((d[0] & 0xff) == 0xFF && (d[1] & 0xff) == 0xD8) return ".jpg";
        if (d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F' && d[8] == 'W' && d[9] == 'E') return ".webp";
        if (d[0] == 'G' && d[1] == 'I' && d[2] == 'F') return ".gif";
        if (d[0] == 'B' && d[1] == 'M') return ".bmp";
        return null;
    }

    static boolean looksText(byte[] b) {
        int n = Math.min(b.length, 4096);
        int bad = 0;
        for (int i = 0; i < n; i++) {
            int c = b[i] & 0xff;
            if (c == 0) return false;
            if (c < 9 || (c > 13 && c < 32)) bad++;
        }
        return bad <= n / 50;
    }

    static String hexDump(byte[] b, int max) {
        int n = Math.min(b.length, max);
        StringBuilder sb = new StringBuilder(n * 4 + 64);
        for (int i = 0; i < n; i += 16) {
            sb.append(String.format(Locale.ROOT, "%08X  ", i));
            StringBuilder asc = new StringBuilder();
            for (int j = 0; j < 16; j++) {
                if (i + j < n) {
                    int c = b[i + j] & 0xff;
                    sb.append(String.format(Locale.ROOT, "%02X ", c));
                    asc.append(c >= 32 && c < 127 ? (char) c : '.');
                } else {
                    sb.append("   ");
                }
            }
            sb.append(' ').append(asc).append('\n');
        }
        if (b.length > n) sb.append("\n… показано ").append(size(n)).append(" из ").append(size(b.length));
        return sb.toString();
    }

    static Bitmap decodeSampled(byte[] d, int off, int len, int maxSide) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(d, off, len, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int s = 1;
        while (o.outWidth / s > maxSide || o.outHeight / s > maxSide) s *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = s;
        return BitmapFactory.decodeByteArray(d, off, len, o2);
    }

    static Bitmap decodeSampled(byte[] d, int maxSide) {
        return decodeSampled(d, 0, d.length, maxSide);
    }

    static int[] imageSize(byte[] d, int off, int len) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(d, off, len, o);
        return new int[]{o.outWidth, o.outHeight};
    }

    static boolean deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] ch = f.listFiles();
            if (ch != null) for (File c : ch) deleteRecursive(c);
        }
        return f.delete();
    }

    static void copyRecursive(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (dst.getCanonicalPath().startsWith(src.getCanonicalPath() + File.separator)) {
                throw new IOException("Нельзя копировать папку внутрь самой себя");
            }
            dst.mkdirs();
            File[] ch = src.listFiles();
            if (ch != null) for (File c : ch) copyRecursive(c, new File(dst, c.getName()));
        } else {
            try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
                copy(in, out);
            }
        }
    }
}
